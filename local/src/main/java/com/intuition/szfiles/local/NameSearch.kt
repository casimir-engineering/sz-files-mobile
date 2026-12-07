package com.intuition.szfiles.local

import android.webkit.MimeTypeMap
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.feature.FileType
import com.intuition.szfiles.core.feature.SearchHit
import com.intuition.szfiles.core.feature.SearchQuery
import com.intuition.szfiles.core.feature.SearchSource
import com.intuition.szfiles.core.settings.CoreSettings
import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.core.vfs.VPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * Name search by walking the folders, used only while no other feature (the index) offers search.
 * Walks the scoped folder or home, breadth first, skipping hidden and Android/data|obb, up to 60k entries.
 */
object NameSearch : SearchSource {
    override val id = "local.names"

    override fun search(query: SearchQuery): Flow<List<SearchHit>> = flow {
        if (AppGraph.features.searchSources().any { it !== this@NameSearch }) return@flow
        val q = query.text.trim().lowercase()
        if (q.isEmpty()) return@flow
        if (query.within != null && query.within!!.localPath == null) return@flow
        val root = query.within?.localPath ?: AppGraph.vfs.home.path
        val starred = if (query.filters.starredOnly) AppGraph.settings.flow(CoreSettings.starred).first() else null
        val f = query.filters
        val hits = ArrayList<SearchHit>()
        val queue = ArrayDeque<File>().apply { add(File(root)) }
        var seen = 0
        var lastEmit = System.currentTimeMillis()
        while (queue.isNotEmpty() && seen < 60_000 && hits.size < query.limit) {
            coroutineContext.ensureActive()
            val dir = queue.removeFirst()
            val kids = dir.listFiles() ?: continue
            for (k in kids) {
                seen++
                val name = k.name
                if (name.startsWith(".")) continue
                val isDir = k.isDirectory
                if (isDir && !(k.path.endsWith("/Android/data") || k.path.endsWith("/Android/obb"))) queue.add(k)
                if (!name.lowercase().contains(q)) continue
                val e = FileEntry(VPath.file(k.path), isDir, size = if (isDir) -1 else k.length(), mtime = k.lastModified(),
                    mime = if (isDir) null else MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()))
                if (!matches(e, f.types, f.minSize, f.maxSize, f.modifiedAfter, f.modifiedBefore)) continue
                if (starred != null && e.path.toString() !in starred) continue
                val score = if (name.lowercase().startsWith(q)) 0.6f else 0.4f
                hits += SearchHit(e, score, id)
                if (hits.size >= query.limit) break
            }
            val now = System.currentTimeMillis()
            if (now - lastEmit > 150 && hits.isNotEmpty()) { emit(hits.toList()); lastEmit = now }
        }
        emit(hits.toList())
    }.flowOn(Dispatchers.IO)

    private fun matches(e: FileEntry, types: Set<FileType>, min: Long?, max: Long?, after: Long?, before: Long?): Boolean {
        if (types.isNotEmpty() && typeOf(e) !in types) return false
        if (min != null && (e.isDir || e.size < min)) return false
        if (max != null && (e.isDir || e.size > max)) return false
        if (after != null && e.mtime < after) return false
        if (before != null && e.mtime > before) return false
        return true
    }

    private fun typeOf(e: FileEntry): FileType {
        if (e.isDir) return FileType.FOLDER
        val m = e.mime ?: ""
        val ext = e.extension
        return when {
            m.startsWith("image/") -> FileType.IMAGE
            m.startsWith("video/") -> FileType.VIDEO
            m.startsWith("audio/") -> FileType.AUDIO
            ext == "apk" -> FileType.APK
            ext in setOf("zip", "7z", "rar", "tar", "gz", "xz", "bz2", "tgz", "zst") -> FileType.ARCHIVE
            ext in setOf("pdf", "doc", "docx", "odt", "rtf", "txt", "md", "xls", "xlsx", "ods", "csv", "ppt", "pptx", "odp", "epub") -> FileType.DOCUMENT
            else -> FileType.OTHER
        }
    }
}
