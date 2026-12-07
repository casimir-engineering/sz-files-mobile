package com.intuition.szfiles.local

import android.content.ContentResolver
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.settings.CoreSettings
import com.intuition.szfiles.core.vfs.Capabilities
import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.core.vfs.ListOptions
import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath
import com.intuition.szfiles.core.vfs.VfsException
import com.intuition.szfiles.core.vfs.VfsProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.io.File
import java.io.InputStream

/** `starred:///`: the starred files and folders ([CoreSettings.starred]) at their real paths. */
class StarredProvider : VfsProvider {
    override val schemes = setOf(Schemes.STARRED)

    override fun capabilities(path: VPath) = Capabilities.READ_ONLY

    override fun list(dir: VPath, options: ListOptions): Flow<List<FileEntry>> = flow {
        if (!dir.isRoot) throw VfsException.NotFound(dir)
        val out = ArrayList<FileEntry>()
        for (s in AppGraph.settings.get(CoreSettings.starred)) {
            val p = VPath.parse(s) ?: continue
            val provider = AppGraph.vfs.providerOrNull(p) ?: continue
            out += try { provider.stat(p) } catch (_: VfsException) { continue }
        }
        emit(out)
    }

    override suspend fun stat(path: VPath): FileEntry =
        if (path.isRoot) FileEntry(path, isDir = true, name = "Starred") else throw VfsException.NotFound(path)

    override suspend fun openRead(path: VPath, offset: Long): InputStream = throw VfsException.NotSupported(path, "read")

    override fun changes(dir: VPath): Flow<Unit> =
        AppGraph.settings.flow(CoreSettings.starred).drop(1).map { }
}

/**
 * `recent:///` when no better provider is registered: the 200 most recently modified files MediaStore knows about
 * (no folders, nothing hidden or in a Trash), newest first, at their real `file:` paths.
 */
class RecentProvider : VfsProvider {
    override val schemes = setOf(Schemes.RECENT)

    override fun capabilities(path: VPath) = Capabilities.READ_ONLY

    override fun list(dir: VPath, options: ListOptions): Flow<List<FileEntry>> = flow {
        if (!dir.isRoot) throw VfsException.NotFound(dir)
        emit(query())
    }.flowOn(Dispatchers.IO)

    override suspend fun stat(path: VPath): FileEntry =
        if (path.isRoot) FileEntry(path, isDir = true, name = "Recent") else throw VfsException.NotFound(path)

    override suspend fun openRead(path: VPath, offset: Long): InputStream = throw VfsException.NotSupported(path, "read")

    // _data is still the way to get a real path with all-files access.
    private fun query(): List<FileEntry> {
        val uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val cols = arrayOf("_data")
        val sel = "(format IS NULL OR format != 12289) AND _data NOT LIKE '%/.%'"
        val order = "date_modified DESC"
        val cr = AppGraph.context.contentResolver
        val cursor = if (Build.VERSION.SDK_INT >= 30) {
            cr.query(uri, cols, Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, sel)
                putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, order)
                putInt(ContentResolver.QUERY_ARG_LIMIT, LIMIT * 2)
            }, null)
        } else {
            cr.query(uri, cols, sel, null, "$order LIMIT ${LIMIT * 2}")
        } ?: return emptyList()
        val out = ArrayList<FileEntry>(LIMIT)
        cursor.use { c ->
            while (c.moveToNext() && out.size < LIMIT) {
                val data = c.getString(0) ?: continue
                val file = File(data)
                if (!file.isFile) continue
                val path = VPath.file(data)
                out += FileEntry(
                    path = path,
                    isDir = false,
                    size = file.length(),
                    mtime = file.lastModified(),
                    mime = path.extension.takeIf { it.isNotEmpty() }?.let { MimeTypeMap.getSingleton().getMimeTypeFromExtension(it) },
                )
            }
        }
        return out
    }

    private companion object {
        const val LIMIT = 200
    }
}
