package com.intuition.szfiles.local

import android.os.FileObserver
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
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.AccessDeniedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
import java.nio.file.Paths
import kotlin.coroutines.coroutineContext

/** `file:` paths on this device's storage, through java.nio (one lstat per entry, no MediaStore). */
class LocalProvider : VfsProvider {
    override val schemes = setOf(Schemes.FILE)

    override fun capabilities(path: VPath) = Capabilities.LOCAL

    override fun list(dir: VPath, options: ListOptions): Flow<List<FileEntry>> = flow {
        val batch = if (options.pageSize > 0) options.pageSize else 2000
        val prefix = if (dir.isRoot) "/" else dir.path + "/"
        var out = ArrayList<FileEntry>(256)
        try {
            coroutineScope {
                // One lstat per entry; on FUSE-backed shared storage each is a round trip. Chunks are stat'ed in
                // parallel while the folder is still being read.
                val chunks = ArrayList<Deferred<List<FileEntry>>>()
                Files.newDirectoryStream(Paths.get(dir.path)).use { stream ->
                    var names = ArrayList<String>(CHUNK)
                    val submit = {
                        val chunk = names
                        chunks += async(STAT_DISPATCHER) {
                            chunk.mapNotNull { name ->
                                val p = prefix + name
                                entry(dir.copy(path = p, query = ""), p, name)
                            }
                        }
                        names = ArrayList(CHUNK)
                    }
                    for (p in stream) {
                        val name = p.fileName.toString()
                        if (!options.includeHidden && name.startsWith(".")) continue
                        names.add(name)
                        if (names.size >= CHUNK) submit()
                    }
                    if (names.isNotEmpty()) submit()
                }
                for (c in chunks) {
                    for (e in c.await()) {
                        out.add(e)
                        if (out.size >= batch) {
                            coroutineContext.ensureActive()
                            emit(out); out = ArrayList(batch)
                        }
                    }
                }
            }
        } catch (e: IOException) {
            throw map(dir, e)
        } catch (e: SecurityException) {
            throw VfsException.AccessDenied(dir, e)
        }
        emit(out)
    }.flowOn(Dispatchers.IO)

    override suspend fun stat(path: VPath): FileEntry = io(path) {
        entry(path, path.path, path.name) ?: throw VfsException.NotFound(path)
    }

    override suspend fun exists(path: VPath): Boolean = io { File(path.path).exists() }

    override suspend fun openRead(path: VPath, offset: Long): InputStream = io(path) {
        val f = File(path.path)
        if (f.isDirectory) throw VfsException.Io(path, "is a folder")
        FileInputStream(f).also { if (offset > 0) it.channel.position(offset) }
    }

    override suspend fun openWrite(path: VPath, append: Boolean): OutputStream = io(path) {
        FileOutputStream(File(path.path), append)
    }

    override suspend fun mkdir(path: VPath): FileEntry = io(path) {
        Files.createDirectory(Paths.get(path.path))
        entry(path, path.path, path.name)!!
    }

    override suspend fun delete(path: VPath, recursive: Boolean) = io(path) {
        val f = File(path.path)
        if (!f.exists() && !Files.isSymbolicLink(f.toPath())) throw VfsException.NotFound(path)
        if (f.isDirectory && !Files.isSymbolicLink(f.toPath())) {
            if (!recursive && (f.list()?.isNotEmpty() == true)) throw VfsException.NotEmpty(path)
            if (!f.deleteRecursively()) throw VfsException.Io(path, "could not delete everything")
        } else {
            Files.delete(f.toPath())
        }
    }

    override suspend fun rename(path: VPath, newName: String): VPath = move(path, path.withName(newName))

    override suspend fun move(from: VPath, to: VPath): VPath = io(from) {
        if (File(to.path).exists()) throw VfsException.AlreadyExists(to)
        try {
            Os.rename(from.path, to.path)
        } catch (e: ErrnoException) {
            throw when (e.errno) {
                OsConstants.EXDEV -> VfsException.NotSupported(from, "move across volumes")
                OsConstants.ENOENT -> VfsException.NotFound(from, e)
                OsConstants.EACCES, OsConstants.EPERM -> VfsException.AccessDenied(from, e)
                else -> VfsException.Io(from, e.message ?: "rename failed", e)
            }
        }
        to
    }

    override suspend fun copy(from: VPath, to: VPath, progress: (Long) -> Unit): VPath = io(from) {
        if (File(to.path).exists()) throw VfsException.AlreadyExists(to)
        FileInputStream(from.path).channel.use { src ->
            FileOutputStream(to.path).channel.use { dst ->
                val size = src.size()
                var pos = 0L
                while (pos < size) {
                    coroutineContext.ensureActive()
                    pos += src.transferTo(pos, minOf(8L shl 20, size - pos), dst)
                    progress(pos)
                }
            }
        }
        File(to.path).setLastModified(File(from.path).lastModified())
        to
    }

    override fun changes(dir: VPath): Flow<Unit> = callbackFlow {
        val mask = FileObserver.CREATE or FileObserver.DELETE or FileObserver.MOVED_FROM or
            FileObserver.MOVED_TO or FileObserver.CLOSE_WRITE or FileObserver.ATTRIB
        val obs = object : FileObserver(File(dir.path), mask) {
            override fun onEvent(event: Int, path: String?) { trySend(Unit) }
        }
        obs.startWatching()
        awaitClose { obs.stopWatching() }
    }.buffer(1, BufferOverflow.DROP_OLDEST)

    /** Facts about [localPath] (shown as [path] named [name]); null if it vanished. Follows a symlink for its target's facts. */
    private fun entry(path: VPath, localPath: String, name: String): FileEntry? {
        val st = try {
            Os.lstat(localPath)
        } catch (e: ErrnoException) {
            if (e.errno == OsConstants.ENOENT) return null
            if (e.errno == OsConstants.EACCES || e.errno == OsConstants.EPERM) throw AccessDeniedException(localPath)
            throw IOException("$localPath: ${e.message}", e)
        }
        val isLink = OsConstants.S_ISLNK(st.st_mode)
        val target = if (isLink) runCatching { Os.stat(localPath) }.getOrNull() ?: st else st
        val isDir = OsConstants.S_ISDIR(target.st_mode)
        return FileEntry(
            path = path,
            isDir = isDir,
            name = name,
            size = if (isDir) -1 else target.st_size,
            mtime = target.st_mtim.tv_sec * 1000 + target.st_mtim.tv_nsec / 1_000_000,
            mime = if (isDir) null else mimeOf(path.extension),
            isSymlink = isLink,
        )
    }

    private fun mimeOf(ext: String): String? {
        if (ext.isEmpty()) return null
        val cached = MIME_CACHE[ext]
        if (cached != null) return cached.ifEmpty { null }
        val m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        MIME_CACHE[ext] = m ?: ""
        return m
    }

    private suspend fun <T> io(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    private suspend fun <T> io(path: VPath, block: suspend () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: VfsException) {
            throw e
        } catch (e: IOException) {
            throw map(path, e)
        } catch (e: SecurityException) {
            throw VfsException.AccessDenied(path, e)
        }
    }

    private fun map(path: VPath, e: IOException): VfsException = when (e) {
        is VfsException -> e
        is NoSuchFileException, is java.io.FileNotFoundException ->
            if (e.message?.contains("EACCES") == true) VfsException.AccessDenied(path, e) else VfsException.NotFound(path, e)
        is AccessDeniedException -> VfsException.AccessDenied(path, e)
        is FileAlreadyExistsException -> VfsException.AlreadyExists(path, e)
        is NotDirectoryException -> VfsException.Io(path, "not a folder", e)
        else -> if (e.message?.contains("ENOSPC") == true) VfsException.NoSpace(path, e)
        else VfsException.Io(path, e.message ?: "I/O error", e)
    }

    private companion object {
        const val CHUNK = 512
        val STAT_DISPATCHER = Dispatchers.IO.limitedParallelism(8)
        val MIME_CACHE = java.util.concurrent.ConcurrentHashMap<String, String>()
    }
}
