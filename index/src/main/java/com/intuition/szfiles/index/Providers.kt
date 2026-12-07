package com.intuition.szfiles.index

import com.intuition.szfiles.core.feature.FileType
import com.intuition.szfiles.core.vfs.Capabilities
import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.core.vfs.ListOptions
import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath
import com.intuition.szfiles.core.vfs.VfsException
import com.intuition.szfiles.core.vfs.VfsProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.InputStream

/** What the home rows and the virtual folders show, straight from the index. */
/** The owner's name for the merged downloads view: home row, places entry, folder title. */
internal const val UNIFIED_LABEL = "Unified Download"

internal object Views {
    /** Downloads from every app, newest first (optionally one source app). */
    fun downloads(limit: Int, sourceId: String? = null): List<FileEntry> {
        val c = NameIndex.Criteria(
            downloadsOnly = true,
            sources = sourceId?.let { setOf(NameIndex.sourceCodeOrZero(it)) } ?: emptySet(),
        )
        return Entries.load(Indexer.names.newest(c, limit, System.currentTimeMillis())).map { it.second }
    }

    /**
     * Every download, newest first (optionally one source app), in batches: the first [first] at once, then the
     * rest, so a folder of thousands shows its newest files without waiting for all of them.
     */
    suspend fun allDownloads(sourceId: String?, first: Int, emit: suspend (List<FileEntry>) -> Unit) {
        val code = sourceId?.let { NameIndex.sourceCodeOrZero(it) }
        val c = NameIndex.Criteria(downloadsOnly = true, sources = code?.let { setOf(it) } ?: emptySet())
        val now = System.currentTimeMillis()
        val head = Indexer.names.newest(c, first, now)
        emit(Entries.load(head).map { it.second })
        if (head.size < first) return
        val total = downloadCount(code)
        if (total <= head.size) return
        val shown = head.toHashSet()
        val rest = Indexer.names.newest(c, total, now).filter { it !in shown }
        for (chunk in rest.chunked(5000)) emit(Entries.load(chunk).map { it.second })
    }

    /** How many downloads the index holds (an upper bound for one source app's: hidden folders still count). */
    private fun downloadCount(code: Int?): Int {
        val s = Indexer.names.store
        var n = 0
        for (i in 0 until s.count) {
            val fl = s.flags[i].toInt()
            if (fl and NameIndex.DELETED != 0 || fl and NameIndex.DOWNLOAD == 0) continue
            if (code == null || s.source[i].toInt() == code) n++
        }
        return n
    }

    /** Source apps that have downloads, with how many and the newest time, most recent first. */
    fun downloadSources(): List<Triple<String, Int, Long>> {
        val s = Indexer.names.store
        val counts = HashMap<Int, Int>()
        val newest = HashMap<Int, Long>()
        for (i in 0 until s.count) {
            val fl = s.flags[i].toInt()
            if (fl and NameIndex.DELETED != 0 || fl and NameIndex.DOWNLOAD == 0 || fl and NameIndex.HIDDEN != 0) continue
            val src = s.source[i].toInt()
            counts[src] = (counts[src] ?: 0) + 1
            if (s.mtime[i] > (newest[src] ?: 0)) newest[src] = s.mtime[i]
        }
        return counts.mapNotNull { (code, n) -> NameIndex.sourceIdOf(code)?.let { Triple(it, n, newest[code] ?: 0) } }
            .sortedByDescending { it.third }
    }

    /** The rows the index has for the children of [dir] (a local folder), or null when it has none. */
    fun folder(dir: VPath): List<FileEntry>? {
        if (dir.scheme != Schemes.FILE) return null
        val db = Indexer.dbOrNull() ?: return null
        val base = if (dir.path.endsWith("/")) dir.path else dir.path + "/"
        val rows = db.query("SELECT name, is_dir, size, mtime, hidden FROM files WHERE parent=? ORDER BY name", dir.path) { c ->
            val isDir = c.getLong(1) != 0L
            val name = c.getText(0)
            // Built directly: the index stores normalised paths, so VPath.file's normalising is not needed.
            FileEntry(
                path = VPath(Schemes.FILE, "", base + name), isDir = isDir, name = name,
                size = if (isDir) -1 else c.getLong(2), mtime = c.getLong(3), hidden = c.getLong(4) != 0L,
            )
        }
        return rows.ifEmpty { null }
    }

    /** Apps files came from (package, label), most files first: the search App chip's choices. */
    fun sourceApps(): List<Pair<String, String>> {
        if (!Indexer.ready.value) return emptyList()
        val s = Indexer.names.store
        val counts = HashMap<Int, Int>()
        for (i in 0 until s.count) {
            if (s.flags[i].toInt() and NameIndex.DELETED != 0) continue
            val src = s.source[i].toInt()
            if (src > 0) counts[src] = (counts[src] ?: 0) + 1
        }
        return counts.entries.sortedByDescending { it.value }.mapNotNull { (code, _) ->
            val id = NameIndex.sourceIdOf(code) ?: return@mapNotNull null
            val src = Sources.byId[id] ?: return@mapNotNull null
            val pkg = Sources.packageFor(id, null) ?: return@mapNotNull null
            pkg to src.label
        }.distinctBy { it.first }
    }

    private val recentTypes = NameIndex.typeMask(
        listOf(FileType.IMAGE, FileType.VIDEO, FileType.AUDIO, FileType.DOCUMENT, FileType.ARCHIVE, FileType.APK),
    )

    /**
     * Recent files: opened in this app or modified by any app in the last 30 days (no app internals under
     * Android/, nothing hidden), by the later of the two times: (file, time, true if that time is an open).
     */
    fun recent(limit: Int): List<Triple<FileEntry, Long, Boolean>> {
        val now = System.currentTimeMillis()
        val opened = UsageStore.recentFiles(limit).filter { java.io.File(it.first).isFile }
        val c = NameIndex.Criteria(types = recentTypes, after = now - 30 * NameIndex.DAY_MS)
        val modifiedIds = Indexer.names.newest(c, limit * 2, now)
        val modified = Entries.load(modifiedIds).map { it.second }.filter { "/Android/" !in it.path.path }
        val out = LinkedHashMap<String, Triple<FileEntry, Long, Boolean>>()
        val openedIds = opened.mapNotNull { (p, t) -> Indexer.db.idByPath(p)?.let { it to t } }
        val openedEntries = Entries.load(openedIds.map { it.first }).associate { it.first to it.second }
        for ((id, t) in openedIds) openedEntries[id]?.let { out[it.path.path] = Triple(it, t, true) }
        for (e in modified) {
            val prev = out[e.path.path]
            if (prev == null || e.mtime > prev.second) out[e.path.path] = Triple(e, e.mtime, false)
        }
        return out.values.sortedByDescending { it.second }.take(limit)
    }

    /** Most used folders: frecency of opens; until there are some, the folders where most recent files are. */
    fun mostUsedFolders(limit: Int): List<FileEntry> {
        val used = UsageStore.topFolders(limit)
        val paths = if (used.size >= 4) used else {
            val now = System.currentTimeMillis()
            val s = Indexer.names.store
            val score = HashMap<Int, Double>()
            for (i in 0 until s.count) {
                val fl = s.flags[i].toInt()
                if (fl and (NameIndex.DELETED or NameIndex.HIDDEN or NameIndex.DIR) != 0) continue
                val age = (now - s.mtime[i]).coerceAtLeast(0) / NameIndex.DAY_MS.toDouble()
                if (age > 90) continue
                score[s.folder[i]] = (score[s.folder[i]] ?: 0.0) + Math.exp(-age / 30)
            }
            val roots = Indexer.roots.map { it.first }.toSet()
            val guessed = score.entries.sortedByDescending { it.value }
                .mapNotNull { Indexer.names.folders.getOrNull(it.key) }
                .filter { it !in roots && "/Android/" !in "$it/" && "/." !in it }
            (used + guessed).distinct().take(limit)
        }
        return Entries.load(paths.mapNotNull { Indexer.db.idByPath(it) }).map { it.second }
    }
}

/**
 * `unified:///`: every app's downloads in one folder, newest first, after one folder per source app
 * (`unified:///wechat`). Files keep their real `file:` paths, so every file action works on them.
 */
internal class UnifiedProvider : VfsProvider {
    override val schemes = setOf(Schemes.UNIFIED)
    private val FIRST_PAGE = 500

    override fun capabilities(path: VPath) = Capabilities.READ_ONLY.copy(watch = true)

    override fun list(dir: VPath, options: ListOptions): Flow<List<FileEntry>> = flow {
        Indexer.awaitReady()
        if (dir.isRoot) {
            emit(Views.downloadSources().map { (id, n, newest) ->
                FileEntry(VPath(Schemes.UNIFIED, "", "/$id"), isDir = true, name = Sources.byId[id]?.label ?: id,
                    mtime = newest, childCount = n, sourceApp = Sources.packageFor(id, null))
            })
            Views.allDownloads(null, FIRST_PAGE) { emit(it) }
        } else {
            val id = dir.segments.first()
            if (id !in Sources.byId) throw VfsException.NotFound(dir)
            Views.allDownloads(id, FIRST_PAGE) { emit(it) }
        }
    }.flowOn(Dispatchers.Default)

    override suspend fun stat(path: VPath): FileEntry = when {
        path.isRoot -> FileEntry(path, isDir = true, name = UNIFIED_LABEL)
        path.segments.size == 1 && path.segments[0] in Sources.byId ->
            FileEntry(path, isDir = true, name = Sources.byId.getValue(path.segments[0]).label)
        else -> throw VfsException.NotFound(path)
    }

    override suspend fun openRead(path: VPath, offset: Long): InputStream = throw VfsException.NotSupported(path, "read")

    override fun changes(dir: VPath): Flow<Unit> = Indexer.changes
}

/** `recent:///`: files opened here or changed anywhere lately, newest first, at their real paths. */
internal class RecentProvider : VfsProvider {
    override val schemes = setOf(Schemes.RECENT)

    override fun capabilities(path: VPath) = Capabilities.READ_ONLY.copy(watch = true)

    override fun list(dir: VPath, options: ListOptions): Flow<List<FileEntry>> = flow {
        if (!dir.isRoot) throw VfsException.NotFound(dir)
        Indexer.awaitReady()
        emit(Views.recent(300).map { it.first })
    }.flowOn(Dispatchers.Default)

    override suspend fun stat(path: VPath): FileEntry =
        if (path.isRoot) FileEntry(path, isDir = true, name = "Recent") else throw VfsException.NotFound(path)

    override suspend fun openRead(path: VPath, offset: Long): InputStream = throw VfsException.NotSupported(path, "read")

    override fun changes(dir: VPath): Flow<Unit> = Indexer.changes
}
