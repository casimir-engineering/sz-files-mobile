package com.intuition.szfiles.friends

import app.shenzhen.friends.plugin.FriendsHost
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.friends.FriendsException
import com.intuition.szfiles.core.settings.Setting
import com.intuition.szfiles.core.vfs.Location
import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One folder this person shares with a friend (Settings › Shared with friends). */
data class Grant(val folderId: String, val name: String, val path: String?, val unified: Boolean)

/** One friend's grants. */
data class FriendGrants(val conversationId: String, val name: String, val folders: List<Grant>)

/** A friend who shares folders with this person: their "<Name>'s shared folders" in the left pane. */
data class Sharer(val conversationId: String, val name: String)

/**
 * Folder sharing (ADR 0029, PROTOCOL.md § Shared folders): what this person shares, kept by the core; the virtual
 * "Unified Download", sent again whenever its items change; and which friends share folders back.
 */
object Shares {
    const val UNIFIED_NAME = "Unified Download"
    private const val ASK_EVERY_MS = 30_000L
    /** One shared list's items at most (the core's limit), and their paths' weight in the message that carries them. */
    private const val LIST_ITEMS_MAX = 100_000
    private const val LIST_BYTES_MAX = 6_000_000
    private val sharersSetting = Setting.stringSet("friends.sharers")

    private val _grants = MutableStateFlow<List<FriendGrants>>(emptyList())
    val grants: StateFlow<List<FriendGrants>> = _grants.asStateFlow()

    private val _sharers = MutableStateFlow<List<Sharer>>(emptyList())
    val sharers: StateFlow<List<Sharer>> = _sharers.asStateFlow()

    private var unifiedJob: Job? = null

    fun start() {
        AppGraph.scope.launch {
            // Friends who shared before, shown at once (their folders open when they are reachable).
            _sharers.value = AppGraph.settings.get(sharersSetting).mapNotNull {
                val (id, name) = it.split('\t', limit = 2).takeIf { p -> p.size == 2 } ?: return@mapNotNull null
                Sharer(id, name)
            }
            publish()
            FriendsHost.ready.first { it }
            runCatching { refreshGrants() }
            resendUnified()
        }
        // Whenever the list changes (someone new, someone came online), ask again who shares with this person.
        AppGraph.scope.launch {
            combine(FriendsHost.ready, Friends.people) { ready, people -> if (ready) people else null }
                .filter { it != null }
                .debounce(2_000)
                .collect { people -> runCatching { discover(people!!) } }
        }
        // Nothing tells this person when a friend starts sharing, so ask again every half minute while the app runs.
        AppGraph.scope.launch {
            while (true) {
                delay(ASK_EVERY_MS)
                if (FriendsHost.ready.value) runCatching { discover(Friends.people.value) }
            }
        }
        watchDownloads()
    }

    // --- What this person shares ---------------------------------------------------------------------------------

    suspend fun refreshGrants(): List<FriendGrants> {
        val result = friendsCall("list_shared_folders")
        val friends = result.optJSONArray("friends") ?: JSONArray()
        val out = ArrayList<FriendGrants>()
        for (i in 0 until friends.length()) {
            val f = friends.optJSONObject(i) ?: continue
            val folders = f.optJSONArray("folders") ?: JSONArray()
            val grants = (0 until folders.length()).mapNotNull { j ->
                val g = folders.optJSONObject(j) ?: return@mapNotNull null
                Grant(
                    folderId = g.optString("folder_id"),
                    name = g.optString("name"),
                    path = g.optString("path").takeIf { !g.isNull("path") && it.isNotEmpty() },
                    unified = g.optString("kind") == "list",
                )
            }
            if (grants.isEmpty()) continue
            val name = f.optString("name").takeIf { !f.isNull("name") && it.isNotEmpty() }
                ?: Friends.people.value.firstOrNull { it.id == f.optString("conversation_id") }?.name ?: "A friend"
            out += FriendGrants(f.optString("conversation_id"), name, grants)
        }
        _grants.value = out
        return out
    }

    /** Gives [conversationId] exactly [folders] (absolute paths, or null for Unified Download). */
    private suspend fun setFor(conversationId: String, folders: List<String?>) {
        val list = JSONArray()
        for (f in folders.distinct()) {
            if (f == null) list.put(JSONObject().put("name", UNIFIED_NAME).put("items", JSONArray(unifiedItems())))
            else list.put(JSONObject().put("path", f))
        }
        friendsCall("set_shared_folders", JSONObject().put("conversation_id", conversationId).put("folders", list))
        refreshGrants()
    }

    private fun current(conversationId: String): List<String?> =
        grants.value.firstOrNull { it.conversationId == conversationId }?.folders?.map { if (it.unified) null else it.path }
            ?: emptyList()

    /** Shares [folder] (an absolute path, or null for Unified Download) with exactly [friends] among [everyone]. */
    suspend fun share(folder: String?, friends: Set<String>, everyone: List<String>) {
        refreshGrants()
        for (id in everyone) {
            val now = current(id)
            val has = folder in now
            if (id in friends && !has) setFor(id, now + folder)
            else if (id !in friends && has) setFor(id, now - folder)
        }
    }

    suspend fun revoke(conversationId: String, grant: Grant) {
        refreshGrants()
        setFor(conversationId, current(conversationId) - (if (grant.unified) null else grant.path))
    }

    /** Who [folder] is shared with now (null: Unified Download). */
    fun sharedWith(folder: String?): Set<String> =
        grants.value.filter { g -> g.folders.any { if (folder == null) it.unified else it.path == folder } }
            .map { it.conversationId }.toSet()

    // --- Unified Download ----------------------------------------------------------------------------------------

    /** The files of Unified Download, as the index lists `unified:///` (every app's downloads, newest first). */
    private suspend fun unifiedItems(): List<String> {
        val unified = VPath(Schemes.UNIFIED)
        val provider = AppGraph.vfs.providerOrNull(unified) ?: return emptyList()
        val paths = runCatching { provider.listAll(unified) }.getOrDefault(emptyList())
            .filter { !it.isDir }.mapNotNull { it.path.localPath }
        // The newest that fit the one message carrying the list (the core takes up to LIST_ITEMS_MAX).
        var bytes = 0
        return paths.asSequence().takeWhile { bytes += it.length * 3 / 2 + 4; bytes <= LIST_BYTES_MAX }
            .take(LIST_ITEMS_MAX).toList()
    }

    /** The list last sent, so index changes that don't touch downloads (opens, text) send nothing. */
    @Volatile private var lastUnified: List<String>? = null

    /** Sends the Unified Download list again to every friend it is shared with, when it changed. */
    private fun resendUnified() {
        unifiedJob?.cancel()
        unifiedJob = AppGraph.scope.launch {
            delay(3_000)
            val with = grants.value.filter { g -> g.folders.any { it.unified } }
            if (with.isEmpty()) return@launch
            val items = unifiedItems()
            if (items == lastUnified) return@launch
            lastUnified = items
            for (g in with) runCatching { setFor(g.conversationId, current(g.conversationId)) }
        }
    }

    /** The index says when Unified Download may have changed (a download arrived, one was deleted...). */
    private fun watchDownloads() {
        val unified = VPath(Schemes.UNIFIED)
        AppGraph.scope.launch {
            val provider = AppGraph.vfs.providerOrNull(unified) ?: return@launch
            provider.changes(unified).collect {
                if (grants.value.any { g -> g.folders.any { it.unified } }) resendUnified()
            }
        }
    }

    // --- Friends who share with this person ----------------------------------------------------------------------

    private val lastAsked = HashMap<String, Long>()

    private suspend fun discover(people: List<Person>) {
        val now = System.currentTimeMillis()
        val known = _sharers.value.associateBy { it.conversationId }.toMutableMap()
        for (p in people.filter { !it.you && it.takesFiles && it.reachable }) {
            if (now - (lastAsked[p.id] ?: 0) < ASK_EVERY_MS - 5_000) continue
            lastAsked[p.id] = now
            val folders = try {
                roots(p.id)
            } catch (e: FriendsException) {
                if (e.code == "friend_unsupported") known.remove(p.id)
                continue
            }
            if (folders.isEmpty()) known.remove(p.id) else known[p.id] = Sharer(p.id, p.name)
        }
        // A friend who left the list (removed) no longer shows.
        val listed = people.map { it.id }.toSet()
        val next = known.values.filter { it.conversationId in listed || people.isEmpty() }
            .map { s -> people.firstOrNull { it.id == s.conversationId }?.let { s.copy(name = it.name) } ?: s }
            .sortedBy { it.name.lowercase() }
        if (next != _sharers.value) {
            _sharers.value = next
            AppGraph.settings.set(sharersSetting, next.map { "${it.conversationId}\t${it.name}" }.toSet())
            publish()
        }
    }

    /** A friend's shared folders: folder id by the name shown, as their device answers now. */
    suspend fun roots(conversationId: String): List<Pair<String, String>> {
        val result = friendsCall("browse_shared", JSONObject().put("conversation_id", conversationId), 30_000)
        val folders = result.optJSONArray("folders") ?: JSONArray()
        val seen = HashMap<String, Int>()
        return (0 until folders.length()).mapNotNull { i ->
            val f = folders.optJSONObject(i) ?: return@mapNotNull null
            val base = f.optString("name").ifEmpty { "Shared folder" }
            val n = (seen[base] ?: 0) + 1
            seen[base] = n
            (if (n == 1) base else "$base ($n)") to f.optString("folder_id")
        }
    }

    private fun publish() {
        AppGraph.vfs.publishLocations("friends", _sharers.value.map {
            Location(
                id = "friends:${it.conversationId}",
                label = sharedFoldersLabel(it.name),
                root = VPath(Schemes.FRIENDS, it.conversationId),
                kind = Location.Kind.FRIEND,
            )
        })
    }

    fun sharedFoldersLabel(name: String) = if (name.endsWith("s")) "$name’ shared folders" else "$name’s shared folders"

    fun nameOf(conversationId: String): String =
        _sharers.value.firstOrNull { it.conversationId == conversationId }?.name
            ?: Friends.people.value.firstOrNull { it.id == conversationId }?.name ?: "Friend"

    internal fun localFolderName(path: String) = File(path).name
}
