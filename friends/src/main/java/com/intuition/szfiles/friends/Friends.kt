package com.intuition.szfiles.friends

import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.friends.FriendsApi
import com.intuition.szfiles.core.friends.FriendsException
import com.intuition.szfiles.core.friends.FriendsRecipient
import com.intuition.szfiles.core.vfs.VPath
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
data class Person(
    val id: String,
    val name: String,
    val you: Boolean,
    val avatar: JSONObject?,
    /** Connected now: nearby or online. */
    val reachable: Boolean,
    /** Takes files (friends and the You row; not requests or people blocked). */
    val takesFiles: Boolean,
)

internal fun people(list: JSONObject?): List<Person> {
    val rows = list?.optJSONArray("rows") ?: return emptyList()
    val out = ArrayList<Person>()
    for (i in 0 until rows.length()) {
        val r = rows.optJSONObject(i) ?: continue
        val kind = r.optJSONObject("route")?.optString("kind")
        out += Person(
            id = r.optString("conversation_id"),
            name = r.optString("title"),
            you = r.optString("kind") == "you",
            avatar = r.optJSONObject("avatar"),
            reachable = kind == "local" || kind == "online",
            takesFiles = !r.isNull("drop_label") && !r.optBoolean("blocked"),
        )
    }
    // The person's own devices first, then friends in the list's order.
    return out.sortedBy { if (it.you) 0 else 1 }
}

/** What the app sends and shares through Friends; also [FriendsApi] for the other modules. */
object Friends : FriendsApi {
    val people: StateFlow<List<Person>> =
        FriendsHost.list.map { people(it) }.stateIn(AppGraph.scope, SharingStarted.Eagerly, emptyList())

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
        val result = FriendsHost.call(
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
