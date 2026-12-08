package com.intuition.szfiles.friends

import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.friends.FriendsApi
import com.intuition.szfiles.core.friends.FriendsException
import com.intuition.szfiles.core.friends.FriendsRecipient
import com.intuition.szfiles.core.vfs.VPath
import app.shenzhen.friends.plugin.FriendsHost
import app.shenzhen.friends.plugin.FriendsPerson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A row of the Friends list as the app's own screens use it (Send to a friend, Share with a friend). */
typealias Person = FriendsPerson

/**
 * An intent to Friends from the app's own Kotlin (the library's FriendsHost.call), its refusal as the app's own
 * [FriendsException] so every module reads it the same way.
 */
internal suspend fun friendsCall(kind: String, fields: JSONObject = JSONObject(), timeoutMs: Long = 30_000): JSONObject =
    try {
        FriendsHost.call(kind, fields, timeoutMs)
    } catch (e: app.shenzhen.friends.plugin.FriendsException) {
        throw FriendsException(e.code, e.message)
    }

/** What the app sends and shares through Friends; also [FriendsApi] for the other modules. */
object Friends : FriendsApi {
    val people: StateFlow<List<Person>> = FriendsHost.people

    override val recipients: StateFlow<List<FriendsRecipient>> = people
        .map { list -> list.filter { it.takesFiles }.map { FriendsRecipient(it.id, it.name, it.you, it.reachable) } }
        .stateIn(AppGraph.scope, SharingStarted.Eagerly, emptyList())

    override suspend fun send(recipientId: String, files: List<VPath>): List<String> = withContext(Dispatchers.IO) {
        val objects = JSONArray()
        for (p in files) {
            val local = File(p.localPath ?: throw FriendsException("not_local", "Only files on this device can be sent"))
            when {
                local.isFile -> objects.put(JSONObject().put("path", local.absolutePath).put("display_name", local.name))
                local.isDirectory -> {
                    val zip = zipFolder(local)
                    objects.put(JSONObject().put("path", zip.absolutePath).put("display_name", zip.name))
                }
                else -> throw FriendsException("file_missing", "${local.name} isn't there anymore")
            }
        }
        val token = java.util.UUID.randomUUID().toString()
        val result = friendsCall(
            "send_files",
            JSONObject().put("conversation_id", recipientId).put("files", objects).put("client_token", token),
        )
        val ids = result.optJSONArray("transfer_ids") ?: JSONArray()
        (0 until ids.length()).map { ids.optString(it) }
    }

    /** A folder goes as "<name>.zip", made among Friends' staged files. */
    private fun zipFolder(folder: File): File {
        val zip = File(FriendsHost.newOutgoingFolder(), folder.name + ".zip")
        ZipOutputStream(zip.outputStream().buffered()).use { out ->
            folder.walkTopDown().filter { it.isFile }.forEach { f ->
                out.putNextEntry(ZipEntry(folder.name + "/" + f.relativeTo(folder).invariantSeparatorsPath))
                f.inputStream().use { it.copyTo(out) }
                out.closeEntry()
            }
        }
        return zip
    }

    /** Whether the core here shares folders (the helper capability `folders.share`). */
    val sharesFolders: Boolean get() = "folders.share" in FriendsHost.helperCapabilities()
}
