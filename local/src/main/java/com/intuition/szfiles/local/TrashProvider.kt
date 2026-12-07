package com.intuition.szfiles.local

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.webkit.MimeTypeMap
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
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.file.Files

/**
 * `trash:///`: every volume's Trash merged. Top-level items are `trash:///<volumeKey>/<trashName>`, named after the
 * original file, with extras "originalPath" (VPath string) and "deletedAt" (epoch ms); mtime is the deletion time.
 */
class TrashProvider : VfsProvider {
    override val schemes = setOf(Schemes.TRASH)

    override fun capabilities(path: VPath) = Capabilities(delete = true)

    override fun list(dir: VPath, options: ListOptions): Flow<List<FileEntry>> = flow {
        val seg = dir.segments
        val out = ArrayList<FileEntry>()
        when (seg.size) {
            0 -> for (v in Trash.volumes()) out += volumeItems(v)
            1 -> out += volumeItems(Trash.volume(seg[0]) ?: throw VfsException.NotFound(dir))
            else -> {
                val real = Trash.realFile(dir) ?: throw VfsException.NotFound(dir)
                val names = real.list() ?: throw VfsException.NotFound(dir)
                for (n in names) out += entry(dir.resolve(n), File(real, n)) ?: continue
            }
        }
        emit(out)
    }.flowOn(Dispatchers.IO)

    override suspend fun stat(path: VPath): FileEntry = withContext(Dispatchers.IO) {
        val seg = path.segments
        when (seg.size) {
            0 -> FileEntry(path, isDir = true, name = "Trash")
            1 -> Trash.volume(seg[0])?.let { FileEntry(path, isDir = true) } ?: throw VfsException.NotFound(path)
            2 -> {
                val (v, name) = Trash.topLevel(path) ?: throw VfsException.NotFound(path)
                topItem(v, name) ?: throw VfsException.NotFound(path)
            }
            else -> entry(path, Trash.realFile(path)!!) ?: throw VfsException.NotFound(path)
        }
    }

    override suspend fun openRead(path: VPath, offset: Long): InputStream = withContext(Dispatchers.IO) {
        val f = Trash.realFile(path) ?: throw VfsException.Io(path, "is a folder")
        if (!f.exists()) throw VfsException.NotFound(path)
        if (f.isDirectory) throw VfsException.Io(path, "is a folder")
        FileInputStream(f).also { if (offset > 0) it.channel.position(offset) }
    }

    override suspend fun delete(path: VPath, recursive: Boolean) = withContext(Dispatchers.IO) {
        val f = Trash.realFile(path) ?: throw VfsException.NotSupported(path, "delete")
        if (!f.exists() && !Files.isSymbolicLink(f.toPath())) throw VfsException.NotFound(path)
        if (f.isDirectory && !Files.isSymbolicLink(f.toPath())) {
            if (!recursive && f.list()?.isNotEmpty() == true) throw VfsException.NotEmpty(path)
            if (!f.deleteRecursively()) throw VfsException.Io(path, "could not delete everything")
        } else if (!f.delete()) {
            throw VfsException.Io(path, "could not delete")
        }
        Trash.topLevel(path)?.let { (v, name) -> File(v.trashDir, "info/$name.trashinfo").delete() }
        Unit
    }

    private fun volumeItems(v: Trash.Volume): List<FileEntry> =
        File(v.trashDir, "files").list()?.mapNotNull { topItem(v, it) } ?: emptyList()

    private fun topItem(v: Trash.Volume, name: String): FileEntry? {
        val path = VPath(Schemes.TRASH, "", "/${v.key}/$name")
        val e = entry(path, File(v.trashDir, "files/$name")) ?: return null
        val (orig, deletedAt) = Trash.readInfo(v, name) ?: (null to 0L)
        val extras = buildMap {
            if (orig != null) put("originalPath", VPath.file(orig).toString())
            if (deletedAt > 0) put("deletedAt", deletedAt.toString())
        }
        val shown = orig?.substringAfterLast('/')?.takeIf { it.isNotEmpty() } ?: name
        return e.copy(
            name = shown,
            hidden = false,
            mtime = if (deletedAt > 0) deletedAt else e.mtime,
            mime = if (e.isDir) null else mimeOf(shown),
            extras = extras,
        )
    }

    private fun entry(path: VPath, f: File): FileEntry? {
        val st = try { Os.lstat(f.path) } catch (_: ErrnoException) { return null }
        val isDir = OsConstants.S_ISDIR(st.st_mode)
        return FileEntry(
            path = path,
            isDir = isDir,
            size = if (isDir) -1 else st.st_size,
            mtime = st.st_mtim.tv_sec * 1000 + st.st_mtim.tv_nsec / 1_000_000,
            mime = if (isDir) null else mimeOf(path.name),
            isSymlink = OsConstants.S_ISLNK(st.st_mode),
        )
    }

    private fun mimeOf(name: String): String? {
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.length - 1) return null
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot + 1).lowercase())
    }
}
