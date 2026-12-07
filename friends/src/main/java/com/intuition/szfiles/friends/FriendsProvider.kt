package com.intuition.szfiles.friends

import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.friends.FriendsException
import com.intuition.szfiles.core.vfs.Capabilities
import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.core.vfs.ListOptions
import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath
import com.intuition.szfiles.core.vfs.VfsException
import com.intuition.szfiles.core.vfs.VfsProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Friends' shared folders as a read-only file system: `friends://<conversation id>/<folder>/<path inside it>`.
 * The root lists the folders the friend shares with this person; everything below asks the friend's device
 * (`browse_shared`, `stat_shared`). Reading a file copies it here first through Friends (`copy_shared`, the same
 * transfer any file takes, which shows in the conversation on both sides), then reads the copy.
 */
object FriendsProvider : VfsProvider {
    override val schemes = setOf(Schemes.FRIENDS)

    override fun capabilities(path: VPath) = Capabilities(seek = false, remote = true)

    /** Folder id by the name the root shows, per friend. */
    private val folderIds = ConcurrentHashMap<String, Map<String, String>>()

    private suspend fun roots(path: VPath): Map<String, String> = guard(path) {
        Shares.roots(path.authority).toMap().also { folderIds[path.authority] = it }
    }

    /** (folder id, path inside the folder) for anything below the root. */
    private suspend fun locate(path: VPath): Pair<String, String> {
        val segments = path.path.trim('/').split('/').filter { it.isNotEmpty() }
        val name = segments.first()
        val id = folderIds[path.authority]?.get(name) ?: roots(path)[name] ?: throw VfsException.NotFound(path)
        return id to segments.drop(1).joinToString("/")
    }

    override fun list(dir: VPath, options: ListOptions): Flow<List<FileEntry>> = flow {
        if (dir.isRoot) {
            emit(roots(dir).keys.map { FileEntry(dir.resolve(it), isDir = true) })
            return@flow
        }
        val (folder, inside) = locate(dir)
        // Page by page, each shown as it comes: the friend's device sends what fits in one message at a time.
        var from = 0L
        while (true) {
            val result = guard(dir) {
                FriendsHost.call("browse_shared", fields(dir, folder, inside).put("from", from), 30_000)
            }
            val entries = result.optJSONArray("entries") ?: return@flow emit(emptyList())
            emit((0 until entries.length()).mapNotNull { i -> entries.optJSONObject(i)?.let { entry(dir.resolve(it.optString("name")), it) } })
            from = if (result.isNull("next")) break else result.optLong("next", -1).takeIf { it > from } ?: break
        }
    }

    override suspend fun stat(path: VPath): FileEntry {
        if (path.isRoot) return FileEntry(path, isDir = true, name = Shares.sharedFoldersLabel(Shares.nameOf(path.authority)))
        val (folder, inside) = locate(path)
        if (inside.isEmpty()) return FileEntry(path, isDir = true)
        val result = guard(path) { FriendsHost.call("stat_shared", fields(path, folder, inside), 30_000) }
        return entry(path, result.optJSONObject("entry") ?: throw VfsException.NotFound(path))
    }

    override suspend fun openRead(path: VPath, offset: Long): InputStream {
        val entry = stat(path)
        if (entry.isDir) throw VfsException.Io(path, "is a folder")
        val (folder, inside) = locate(path)
        val into = File(AppGraph.context.cacheDir, "friends-copies/" + java.util.UUID.randomUUID())
        into.mkdirs()
        guard(path) {
            FriendsHost.call("copy_shared", fields(path, folder, inside).put("destination", into.absolutePath), 30_000)
        }
        val file = File(into, path.name)
        // The copy arrives as any file from a friend does, published here whole once it is complete.
        val patience = 120_000L + entry.size.coerceAtLeast(0) / 50   // at least 50 kB/s
        val start = System.currentTimeMillis()
        withContext(Dispatchers.IO) {
            while (!(file.isFile && (entry.size < 0 || file.length() == entry.size))) {
                if (System.currentTimeMillis() - start > patience) {
                    into.deleteRecursively()
                    throw VfsException.Unavailable(path)
                }
                delay(250)
            }
        }
        val stream = FileInputStream(file)
        if (offset > 0) stream.skip(offset)
        return object : FilterInputStream(stream) {
            override fun close() {
                super.close()
                into.deleteRecursively()
            }
        }
    }

    private fun fields(path: VPath, folder: String, inside: String) = JSONObject()
        .put("conversation_id", path.authority).put("folder_id", folder).put("path", inside)

    private fun entry(path: VPath, e: JSONObject): FileEntry {
        val modified = e.optLong("modified", 0)
        return FileEntry(
            path = path,
            isDir = e.optString("kind") == "folder",
            size = if (e.has("size") && !e.isNull("size")) e.optLong("size") else -1,
            // Seconds since 1970 (milliseconds when the number is already that large).
            mtime = if (modified in 1 until 100_000_000_000L) modified * 1000 else modified,
        )
    }

    private suspend fun <T> guard(path: VPath, block: suspend () -> T): T = try {
        block()
    } catch (e: FriendsException) {
        android.util.Log.w("SZFiles.Friends", "shared folder $path: ${e.code} ${e.message ?: ""}")
        throw when (e.code) {
            "not_found", "not_allowed", "file_missing" -> VfsException.NotFound(path, e)
            "friend_unsupported" -> unreachable(path, e, "needs a newer version of their app to share folders.")
            "friend_offline", "not_ready", "connection_lost" -> unreachable(path, e)
            else -> VfsException.Io(path, e.message ?: e.code, e)
        }
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        android.util.Log.w("SZFiles.Friends", "shared folder $path: no answer in time")
        throw unreachable(path, e)
    }

    /** The friend's device didn't answer: said for the person browsing, about that friend. */
    private fun unreachable(path: VPath, e: Throwable, why: String? = null): VfsException.Unavailable {
        val name = Shares.nameOf(path.authority)
        val title = "${Shares.sharedFoldersLabel(name)} can’t be opened right now"
        val detail = if (why != null) "$name $why" else "$name’s device needs to be on, and online or nearby."
        return VfsException.Unavailable(path, e, title.replaceFirstChar { it.uppercase() }, detail)
    }
}
