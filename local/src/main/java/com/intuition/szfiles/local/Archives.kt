package com.intuition.szfiles.local

import com.github.junrar.Archive
import com.github.junrar.exception.RarException
import com.intuition.szfiles.core.ops.ArchiveFormat
import com.intuition.szfiles.core.vfs.VPath
import com.intuition.szfiles.core.vfs.VfsException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import net.lingala.zip4j.io.outputstream.ZipOutputStream
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.PasswordRequiredException
import org.apache.commons.compress.archivers.ArchiveInputStream
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.Charset
import kotlin.coroutines.coroutineContext

/** One entry inside an archive, for previews. [path] is relative, `/`-separated, no leading slash. */
data class ArchiveItem(val path: String, val isDir: Boolean, val size: Long, val mtime: Long)

/** Thrown when an archive needs a password (or the one given is wrong). */
class ArchivePasswordException(message: String = "password needed") : java.io.IOException(message)

/**
 * Compress (zip, 7z, tar.gz) and extract (zip, 7z, tar, tar.gz/xz/bz2, gz/xz single files, rar read-only) local files.
 * Libraries: commons-compress (+xz), zip4j (zip, incl. encrypted), junrar.
 */
object Archives {
    private enum class Kind { ZIP, SEVEN_Z, RAR, TAR, TAR_GZ, TAR_XZ, TAR_BZ2, GZ, XZ, BZ2 }

    private val SUFFIXES = listOf(
        ".tar.gz" to Kind.TAR_GZ, ".tgz" to Kind.TAR_GZ, ".tar.xz" to Kind.TAR_XZ, ".txz" to Kind.TAR_XZ,
        ".tar.bz2" to Kind.TAR_BZ2, ".tbz2" to Kind.TAR_BZ2, ".tbz" to Kind.TAR_BZ2, ".tar" to Kind.TAR,
        ".zip" to Kind.ZIP, ".7z" to Kind.SEVEN_Z, ".rar" to Kind.RAR,
        ".gz" to Kind.GZ, ".xz" to Kind.XZ, ".bz2" to Kind.BZ2,
    )

    private fun kindOf(name: String): Pair<Kind, String>? {
        val lower = name.lowercase()
        for ((suffix, kind) in SUFFIXES) {
            if (lower.endsWith(suffix) && lower.length > suffix.length) return kind to name.dropLast(suffix.length)
        }
        return null
    }

    /** True if [name] is an archive [extract] can open. */
    fun canExtract(name: String): Boolean = kindOf(name) != null

    // ---- compress --------------------------------------------------------------------------------------------

    /**
     * Writes [sources] (local files/folders, folders recursively) into the new archive [archive].
     * [progress] gets the bytes of source data done so far and the file being added.
     * Cancellation (coroutine cancel) stops promptly and deletes the partial archive.
     */
    suspend fun compress(
        sources: List<VPath>, archive: VPath, format: ArchiveFormat, password: CharArray? = null,
        progress: (bytesDone: Long, bytesTotal: Long, current: VPath?) -> Unit = { _, _, _ -> },
    ): VPath = withContext(Dispatchers.IO) {
        val out = File(local(archive))
        if (out.exists()) throw VfsException.AlreadyExists(archive)
        val pw = password?.takeIf { it.isNotEmpty() }
        if (pw != null && format != ArchiveFormat.ZIP) throw VfsException.NotSupported(archive, "password for ${format.extension}")
        val items = ArrayList<Pair<File, String>>() // file, name inside the archive
        for (s in sources) {
            val root = File(local(s))
            if (!root.exists()) throw VfsException.NotFound(s)
            val base = root.parentFile
            root.walkTopDown().forEach { f ->
                if (f.path != out.path) items += f to f.relativeTo(base ?: f).invariantSeparatorsPath
            }
        }
        val total = items.sumOf { if (it.first.isFile) it.first.length() else 0L }
        val job = coroutineContext.job
        var done = 0L
        val copy = { f: File, os: OutputStream ->
            FileInputStream(f).use { ins ->
                val buf = ByteArray(BUF)
                while (true) {
                    job.ensureActive()
                    val n = ins.read(buf)
                    if (n < 0) break
                    os.write(buf, 0, n)
                    done += n
                    progress(done, total, null)
                }
            }
        }
        try {
            when (format) {
                ArchiveFormat.ZIP -> ZipOutputStream(BufferedOutputStream(FileOutputStream(out), BUF), pw).use { zos ->
                    for ((f, name) in items) {
                        job.ensureActive()
                        progress(done, total, VPath.file(f))
                        val p = ZipParameters().apply {
                            lastModifiedFileTime = f.lastModified()
                            if (f.isDirectory) {
                                fileNameInZip = "$name/"
                                compressionMethod = CompressionMethod.STORE
                                entrySize = 0
                            } else {
                                fileNameInZip = name
                                compressionMethod = CompressionMethod.DEFLATE
                                if (pw != null) {
                                    isEncryptFiles = true
                                    encryptionMethod = EncryptionMethod.AES
                                    aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                                }
                            }
                        }
                        zos.putNextEntry(p)
                        if (f.isFile) copy(f, zos)
                        zos.closeEntry()
                    }
                }
                ArchiveFormat.SEVEN_Z -> SevenZOutputFile(out).use { z ->
                    for ((f, name) in items) {
                        job.ensureActive()
                        progress(done, total, VPath.file(f))
                        z.putArchiveEntry(z.createArchiveEntry(f, name))
                        if (f.isFile) {
                            FileInputStream(f).use { ins ->
                                val buf = ByteArray(BUF)
                                while (true) {
                                    job.ensureActive()
                                    val n = ins.read(buf)
                                    if (n < 0) break
                                    z.write(buf, 0, n)
                                    done += n
                                    progress(done, total, null)
                                }
                            }
                        }
                        z.closeArchiveEntry()
                    }
                }
                ArchiveFormat.TAR_GZ -> TarArchiveOutputStream(
                    GzipCompressorOutputStream(BufferedOutputStream(FileOutputStream(out), BUF)), "UTF-8",
                ).use { tar ->
                    tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                    tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
                    for ((f, name) in items) {
                        job.ensureActive()
                        progress(done, total, VPath.file(f))
                        tar.putArchiveEntry(TarArchiveEntry(f, name))
                        if (f.isFile) copy(f, tar)
                        tar.closeArchiveEntry()
                    }
                }
            }
        } catch (t: Throwable) {
            out.delete()
            throw if (t is IOException && t !is VfsException) VfsException.Io(archive, t.message ?: "could not compress", t) else t
        }
        progress(total, total, null)
        VPath.file(out)
    }

    // ---- extract ---------------------------------------------------------------------------------------------

    /**
     * Extracts [archive] into [targetDir], Nautilus-style: a single top-level item lands as itself, several land in a
     * new folder named after the archive; names already taken get " (2)" etc. Returns what was created at the top level.
     * Throws [ArchivePasswordException] when a password is needed or wrong. Entries escaping the folder ("../") are skipped.
     */
    suspend fun extract(
        archive: VPath, targetDir: VPath, password: CharArray? = null,
        progress: (bytesDone: Long, bytesTotal: Long, current: String?) -> Unit = { _, _, _ -> },
    ): List<VPath> = withContext(Dispatchers.IO) {
        val src = File(local(archive))
        if (!src.isFile) throw VfsException.NotFound(archive)
        val (kind, base) = kindOf(src.name) ?: throw VfsException.NotSupported(archive, "extract")
        val dir = File(local(targetDir))
        if (!dir.isDirectory) throw VfsException.NotFound(targetDir)
        val staging = File(dir, ".szf-extract-" + System.nanoTime())
        if (!staging.mkdir()) throw VfsException.AccessDenied(targetDir)
        val job = coroutineContext.job
        try {
            val sink = Sink(staging, job, progress)
            try {
                when (kind) {
                    Kind.ZIP -> extractZip(src, password, sink)
                    Kind.SEVEN_Z -> extract7z(src, password, sink)
                    Kind.RAR -> extractRar(src, password, sink)
                    Kind.TAR, Kind.TAR_GZ, Kind.TAR_XZ, Kind.TAR_BZ2 -> extractTar(src, kind, sink)
                    Kind.GZ, Kind.XZ, Kind.BZ2 -> {
                        sink.total = src.length()
                        val counting = Counting(BufferedInputStream(FileInputStream(src), BUF))
                        decompressor(kind, counting).use { ins ->
                            sink.write(base.substringAfterLast('/'), ins, src.lastModified(), counting)
                        }
                    }
                }
            } catch (e: ArchivePasswordException) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: VfsException) {
                throw e
            } catch (e: Exception) {
                throw VfsException.Io(archive, e.message ?: "could not extract", e)
            }
            val top = staging.listFiles()?.toList() ?: emptyList()
            when {
                top.isEmpty() -> {
                    staging.deleteRecursively()
                    emptyList()
                }
                top.size == 1 -> {
                    val f = top[0]
                    val dest = File(dir, Trash.uniqueName(dir, f.name, f.isDirectory))
                    if (!f.renameTo(dest)) throw VfsException.Io(targetDir, "could not move into place")
                    staging.delete()
                    listOf(VPath.file(dest))
                }
                else -> {
                    val dest = File(dir, Trash.uniqueName(dir, base.substringAfterLast('/'), true))
                    if (!staging.renameTo(dest)) throw VfsException.Io(targetDir, "could not move into place")
                    listOf(VPath.file(dest))
                }
            }
        } catch (t: Throwable) {
            staging.deleteRecursively()
            throw t
        }
    }

    /** Writes entries under [root], refusing names that leave it, and reports progress. */
    private class Sink(
        val root: File, val job: Job,
        val progress: (Long, Long, String?) -> Unit,
    ) {
        var total = -1L
        var done = 0L
        private val dirTimes = ArrayList<Pair<File, Long>>()

        fun target(name: String): File? {
            val parts = name.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
            if (parts.isEmpty() || parts.any { it == ".." }) return null
            return File(root, parts.joinToString("/"))
        }

        fun dir(name: String, mtime: Long) {
            val f = target(name) ?: return
            f.mkdirs()
            if (mtime > 0) dirTimes += f to mtime
        }

        /** Copies [ins] to the entry [name]. With [counting], progress follows the compressed bytes read. */
        fun write(name: String, ins: InputStream, mtime: Long, counting: Counting? = null) {
            job.ensureActive()
            val f = target(name) ?: return
            f.parentFile?.mkdirs()
            progress(done, total, name)
            FileOutputStream(f).use { os ->
                val buf = ByteArray(BUF)
                while (true) {
                    job.ensureActive()
                    val n = ins.read(buf)
                    if (n < 0) break
                    os.write(buf, 0, n)
                    if (counting == null) done += n
                    progress(counting?.count ?: done, total, name)
                }
            }
            if (mtime > 0) f.setLastModified(mtime)
        }

        fun finish() {
            for ((f, t) in dirTimes.asReversed()) f.setLastModified(t)
        }
    }

    private fun zipFile(src: File, password: CharArray?): ZipFile {
        var zip = ZipFile(src, password)
        // Names without the UTF-8 flag are usually GBK when they come from Chinese Windows.
        if (zip.fileHeaders.any { !it.isFileNameUTF8Encoded && '�' in it.fileName }) {
            zip.close()
            zip = ZipFile(src, password).apply { charset = Charset.forName("GBK") }
        }
        return zip
    }

    private fun extractZip(src: File, password: CharArray?, sink: Sink) {
        zipFile(src, password).use { zip ->
            val headers = zip.fileHeaders
            if (headers.any { it.isEncrypted } && (password == null || password.isEmpty())) throw ArchivePasswordException()
            sink.total = headers.sumOf { it.uncompressedSize }
            for (h in headers) {
                if (h.isDirectory) {
                    sink.dir(h.fileName, h.lastModifiedTimeEpoch)
                    continue
                }
                try {
                    zip.getInputStream(h).use { sink.write(h.fileName, it, h.lastModifiedTimeEpoch) }
                } catch (e: ZipException) {
                    if (e.type == ZipException.Type.WRONG_PASSWORD) throw ArchivePasswordException("wrong password")
                    throw e
                }
            }
            sink.finish()
        }
    }

    private fun sevenZ(src: File, password: CharArray?): SevenZFile =
        SevenZFile.builder().setFile(src).apply { if (password != null && password.isNotEmpty()) setPassword(password) }.get()

    private fun extract7z(src: File, password: CharArray?, sink: Sink) {
        val z = try {
            sevenZ(src, password)
        } catch (e: PasswordRequiredException) {
            throw ArchivePasswordException()
        } catch (e: IOException) {
            if (password != null) throw ArchivePasswordException("wrong password") else throw e
        }
        z.use {
            sink.total = z.entries.sumOf { if (it.isDirectory) 0L else it.size }
            while (true) {
                val e = try { z.nextEntry } catch (x: PasswordRequiredException) { throw ArchivePasswordException() } ?: break
                val mtime = if (e.hasLastModifiedDate) e.lastModifiedDate.time else 0L
                if (e.isDirectory) {
                    sink.dir(e.name, mtime)
                    continue
                }
                val ins = object : InputStream() {
                    override fun read(): Int = z.read()
                    override fun read(b: ByteArray, off: Int, len: Int): Int = z.read(b, off, len)
                }
                try {
                    sink.write(e.name, ins, mtime)
                } catch (x: PasswordRequiredException) {
                    throw ArchivePasswordException()
                } catch (x: IOException) {
                    if (password != null && x !is VfsException) throw ArchivePasswordException("wrong password") else throw x
                }
            }
            sink.finish()
        }
    }

    private fun rar(src: File, password: CharArray?): Archive = try {
        Archive(src, password?.takeIf { it.isNotEmpty() }?.let { String(it) })
    } catch (e: RarException) {
        throw IOException("could not read this RAR archive (${e.message})", e)
    }

    private fun extractRar(src: File, password: CharArray?, sink: Sink) {
        rar(src, password).use { a ->
            val headers = a.fileHeaders
            if ((a.isEncrypted || headers.any { it.isEncrypted }) && (password == null || password.isEmpty())) {
                throw ArchivePasswordException()
            }
            sink.total = headers.sumOf { if (it.isDirectory) 0L else it.fullUnpackSize }
            for (h in headers) {
                val mtime = h.mTime?.time ?: 0L
                if (h.isDirectory) {
                    sink.dir(h.fileName, mtime)
                    continue
                }
                try {
                    a.getInputStream(h).use { sink.write(h.fileName, it, mtime) }
                } catch (e: IOException) {
                    if (password != null && h.isEncrypted && e !is VfsException) throw ArchivePasswordException("wrong password")
                    throw e
                }
            }
            sink.finish()
        }
    }

    private fun decompressor(kind: Kind, ins: InputStream): InputStream = when (kind) {
        Kind.TAR -> ins
        Kind.TAR_GZ, Kind.GZ -> GzipCompressorInputStream(ins, true)
        Kind.TAR_XZ, Kind.XZ -> XZCompressorInputStream(ins)
        Kind.TAR_BZ2, Kind.BZ2 -> BZip2CompressorInputStream(ins)
        else -> error("not a stream format: $kind")
    }

    private fun tarStream(src: File, kind: Kind, counting: Counting? = null): ArchiveInputStream<TarArchiveEntry> {
        val raw = counting ?: BufferedInputStream(FileInputStream(src), BUF)
        return TarArchiveInputStream(BufferedInputStream(decompressor(kind, raw), BUF), "UTF-8")
    }

    private fun extractTar(src: File, kind: Kind, sink: Sink) {
        val counting = Counting(BufferedInputStream(FileInputStream(src), BUF))
        sink.total = src.length()
        tarStream(src, kind, counting).use { tar ->
            while (true) {
                val e = tar.nextEntry ?: break
                val mtime = e.lastModifiedDate?.time ?: 0L
                when {
                    e.isDirectory -> sink.dir(e.name, mtime)
                    e.isFile -> sink.write(e.name, tar, mtime, counting)
                    else -> {} // links and devices are skipped
                }
            }
            sink.finish()
        }
    }

    /** Counts bytes read, for progress over compressed streams. */
    private class Counting(ins: InputStream) : FilterInputStream(ins) {
        @Volatile var count = 0L
        override fun read(): Int = super.read().also { if (it >= 0) count++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count += it }
        override fun skip(n: Long): Long = super.skip(n).also { count += it }
    }

    // ---- list ------------------------------------------------------------------------------------------------

    /** Lists an archive's entries (for the preview), at most [limit]. */
    suspend fun list(archive: VPath, limit: Int = 5000): List<ArchiveItem> = withContext(Dispatchers.IO) {
        val src = File(local(archive))
        if (!src.isFile) throw VfsException.NotFound(archive)
        val (kind, base) = kindOf(src.name) ?: throw VfsException.NotSupported(archive, "list")
        val out = ArrayList<ArchiveItem>()
        val job = coroutineContext.job
        fun add(name: String, isDir: Boolean, size: Long, mtime: Long): Boolean {
            val clean = name.replace('\\', '/').trim('/')
            if (clean.isNotEmpty()) out += ArchiveItem(clean, isDir, if (isDir) -1 else size, mtime)
            job.ensureActive()
            return out.size < limit
        }
        try {
            when (kind) {
                Kind.ZIP -> zipFile(src, null).use { zip ->
                    for (h in zip.fileHeaders) if (!add(h.fileName, h.isDirectory, h.uncompressedSize, h.lastModifiedTimeEpoch)) break
                }
                Kind.SEVEN_Z -> try {
                    sevenZ(src, null).use { z ->
                        for (e in z.entries) {
                            if (!add(e.name, e.isDirectory, e.size, if (e.hasLastModifiedDate) e.lastModifiedDate.time else 0)) break
                        }
                    }
                } catch (e: PasswordRequiredException) {
                    throw ArchivePasswordException()
                }
                Kind.RAR -> rar(src, null).use { a ->
                    for (h in a.fileHeaders) if (!add(h.fileName, h.isDirectory, h.fullUnpackSize, h.mTime?.time ?: 0)) break
                }
                Kind.TAR, Kind.TAR_GZ, Kind.TAR_XZ, Kind.TAR_BZ2 -> tarStream(src, kind).use { tar ->
                    while (true) {
                        val e = tar.nextEntry ?: break
                        if (!add(e.name, e.isDirectory, e.size, e.lastModifiedDate?.time ?: 0)) break
                    }
                }
                Kind.GZ, Kind.XZ, Kind.BZ2 -> add(base.substringAfterLast('/'), false, -1, src.lastModified())
            }
        } catch (e: ArchivePasswordException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: VfsException) {
            throw e
        } catch (e: Exception) {
            throw VfsException.Io(archive, e.message ?: "could not read the archive", e)
        }
        out
    }

    private fun local(p: VPath): String = p.localPath ?: throw VfsException.NotSupported(p, "archives outside this device")

    private const val BUF = 64 * 1024
}
