package com.intuition.szfiles.local

import android.net.Uri
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath
import com.intuition.szfiles.core.vfs.VfsException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * The Trash, freedesktop-style, one per volume: `<volume root>/.Trash/files/<name>` with
 * `<volume root>/.Trash/info/<name>.trashinfo` (`[Trash Info]`, `Path=`, `DeletionDate=`).
 * Trashed items are seen through `trash:///` ([TrashProvider]): `trash:///<volumeKey>/<name>[/inside...]`, where
 * volumeKey is the volume's uuid or "primary".
 */
object Trash {
    /** True if [path] is on a volume that has a Trash (any local `file:` path on a mounted volume). */
    fun supports(path: VPath): Boolean {
        if (path.scheme != Schemes.FILE) return false
        val v = volumeOf(path.path) ?: return false
        return path.path != v.root.path && !File(path.path).startsWith(v.trashDir)
    }

    /** Moves the local file or folder [path] into its volume's Trash (rename, no copy); returns its `trash:///` path. */
    suspend fun trash(path: VPath): VPath = withContext(Dispatchers.IO) {
        if (!supports(path)) throw VfsException.NotSupported(path, "trash")
        val v = volumeOf(path.path)!!
        val src = File(path.path)
        if (!exists(src)) throw VfsException.NotFound(path)
        val files = File(v.trashDir, "files")
        val info = File(v.trashDir, "info")
        if (!files.isDirectory && !files.mkdirs() || !info.isDirectory && !info.mkdirs()) {
            throw VfsException.AccessDenied(path)
        }
        runCatching { File(v.trashDir, ".nomedia").createNewFile() }
        // Reserve a name: the .trashinfo is created exclusively, so two trash operations never pick the same one.
        var infoFile: File
        var name = src.name
        var n = 1
        while (true) {
            infoFile = File(info, "$name.trashinfo")
            if (!exists(File(files, name)) && infoFile.createNewFile()) break
            n++
            name = numbered(src.name, n, src.isDirectory)
        }
        infoFile.writeText(
            "[Trash Info]\nPath=${Uri.encode(path.path, "/")}\nDeletionDate=" +
                LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS).format(DATE) + "\n",
        )
        try {
            Os.rename(src.path, File(files, name).path)
        } catch (e: ErrnoException) {
            infoFile.delete()
            throw when (e.errno) {
                OsConstants.ENOENT -> VfsException.NotFound(path, e)
                OsConstants.EACCES, OsConstants.EPERM -> VfsException.AccessDenied(path, e)
                else -> VfsException.Io(path, e.message ?: "could not move to the Trash", e)
            }
        }
        VPath(Schemes.TRASH, "", "/${v.key}/$name")
    }

    /** Puts a top-level Trash item back where it was (keeps both names if that place is taken); returns the restored path. */
    suspend fun restore(item: VPath): VPath = withContext(Dispatchers.IO) {
        val (v, name) = topLevel(item) ?: throw VfsException.NotSupported(item, "restore")
        val src = File(v.trashDir, "files/$name")
        if (!exists(src)) throw VfsException.NotFound(item)
        val original = readInfo(v, name)?.first ?: throw VfsException.Io(item, "original place unknown")
        val target = File(original)
        val parent = target.parentFile ?: throw VfsException.Io(item, "original place unknown")
        if (!parent.isDirectory && !parent.mkdirs()) throw VfsException.AccessDenied(VPath.file(parent))
        val dest = File(parent, uniqueName(parent, target.name, src.isDirectory))
        try {
            Os.rename(src.path, dest.path)
        } catch (e: ErrnoException) {
            throw VfsException.Io(item, e.message ?: "could not restore", e)
        }
        File(v.trashDir, "info/$name.trashinfo").delete()
        VPath.file(dest)
    }

    /** Where a top-level Trash item came from, or null if unknown. */
    suspend fun originalPath(item: VPath): VPath? = withContext(Dispatchers.IO) {
        val (v, name) = topLevel(item) ?: return@withContext null
        readInfo(v, name)?.first?.let { VPath.file(it) }
    }

    /** Permanently deletes everything in every volume's Trash. */
    suspend fun empty(): Unit = withContext(Dispatchers.IO) {
        for (v in volumes()) {
            File(v.trashDir, "files").listFiles()?.forEach { it.deleteRecursively() }
            File(v.trashDir, "info").listFiles()?.forEach { it.delete() }
        }
    }

    // ---- shared with TrashProvider ---------------------------------------------------------------------------

    internal class Volume(val key: String, val root: File) {
        val trashDir = File(root, ".Trash")
    }

    private val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

    internal fun volumes(): List<Volume> {
        val locs = AppGraph.vfs.locations.value.filter { it.id.startsWith(LocalFeature.VOLUME_PREFIX) }
            .ifEmpty { LocalFeature.volumes(AppGraph.context) }
        return locs.map { Volume(it.id.removePrefix(LocalFeature.VOLUME_PREFIX), File(it.root.path)) }
    }

    internal fun volume(key: String): Volume? = volumes().firstOrNull { it.key == key }

    private fun volumeOf(localPath: String): Volume? = volumes()
        .filter { localPath == it.root.path || localPath.startsWith(it.root.path.trimEnd('/') + "/") }
        .maxByOrNull { it.root.path.length }

    /** The real file behind a `trash:///<key>/<name>/...` path, or null for `/` and `/<key>`. */
    internal fun realFile(item: VPath): File? {
        val seg = item.segments
        if (seg.size < 2) return null
        val v = volume(seg[0]) ?: return null
        return File(v.trashDir, "files/" + seg.drop(1).joinToString("/"))
    }

    internal fun topLevel(item: VPath): Pair<Volume, String>? {
        if (item.scheme != Schemes.TRASH) return null
        val seg = item.segments
        if (seg.size != 2) return null
        return (volume(seg[0]) ?: return null) to seg[1]
    }

    /** Original absolute path and deletion time (epoch ms, 0 if unknown) of a top-level item. */
    internal fun readInfo(v: Volume, name: String): Pair<String?, Long>? {
        val f = File(v.trashDir, "info/$name.trashinfo")
        val lines = runCatching { f.readLines() }.getOrNull() ?: return null
        var path: String? = null
        var date = 0L
        for (l in lines) {
            if (l.startsWith("Path=")) {
                val p = Uri.decode(l.substring(5))
                path = if (p.startsWith("/")) p else File(v.root, p).path
            } else if (l.startsWith("DeletionDate=")) {
                date = runCatching {
                    LocalDateTime.parse(l.substring(13), DATE).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                }.getOrDefault(0L)
            }
        }
        if (date == 0L) date = f.lastModified()
        return path to date
    }

    private fun exists(f: File): Boolean = try {
        Os.lstat(f.path); true
    } catch (_: ErrnoException) {
        false
    }

    private fun numbered(name: String, n: Int, isDir: Boolean): String {
        val dot = if (isDir) -1 else name.lastIndexOf('.')
        return if (dot > 0) "${name.substring(0, dot)} ($n)${name.substring(dot)}" else "$name ($n)"
    }

    /** [name] if free in [dir], else "name (2).ext", "name (3).ext"... */
    internal fun uniqueName(dir: File, name: String, isDir: Boolean): String {
        if (!exists(File(dir, name))) return name
        var n = 2
        while (true) {
            val c = numbered(name, n, isDir)
            if (!exists(File(dir, c))) return c
            n++
        }
    }
}
