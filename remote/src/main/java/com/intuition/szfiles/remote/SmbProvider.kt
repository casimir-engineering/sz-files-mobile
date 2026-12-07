package com.intuition.szfiles.remote

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.protocol.commons.EnumWithValue
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.security.bc.BCSecurityProvider
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.File
import com.intuition.szfiles.core.vfs.Capabilities
import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.core.vfs.ListOptions
import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath
import com.intuition.szfiles.core.vfs.VfsException
import com.rapid7.client.dcerpc.mssrvs.ServerService
import com.rapid7.client.dcerpc.transport.SMBTransportFactories
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.EnumSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * SMB 2/3 over smbj. One connection and session per server, one tree connection per share. Paths are
 * `/share/folder/file`; the root lists the server's shares.
 */
class SmbProvider : NetworkProvider {
    override val schemes = setOf(Schemes.SMB)

    private val client: SMBClient by lazy {
        Crypto.ensure()
        SMBClient(
            SmbConfig.builder()
                .withTimeout(30, TimeUnit.SECONDS)
                .withSoTimeout(30, TimeUnit.SECONDS)
                .withMultiProtocolNegotiate(true)
                .withSecurityProvider(BCSecurityProvider())
                .withDfsEnabled(false)
                .build(),
        )
    }

    private class Conn(val server: Server, val connection: Connection, val session: Session) {
        val shares = ConcurrentHashMap<String, DiskShare>()
        val alive: Boolean get() = connection.isConnected
    }

    private val conns = ConcurrentHashMap<String, Conn>()
    private val locks = ConcurrentHashMap<String, Any>()

    override fun capabilities(path: VPath): Capabilities =
        if (path.isRoot) Capabilities(remote = true) else NETWORK_CAPS.copy(copyWithin = true)

    override fun disconnect(key: String) {
        conns.remove(key)?.let { c ->
            runCatching { c.session.close() }
            runCatching { c.connection.close() }
        }
        Remote.setConnected(key, false)
    }

    private fun conn(s: Server): Conn = synchronized(locks.getOrPut(s.key) { Any() }) {
        conns[s.key]?.takeIf { it.alive && it.server == s }?.let { return it }
        disconnect(s.key)
        val connection = client.connect(s.host, s.effectivePort)
        try {
            val (domain, user) = s.user.split('\\', ';').let { if (it.size == 2) it[0] to it[1] else "" to s.user }
            val auth = if (user.isEmpty()) AuthenticationContext.guest()
            else AuthenticationContext(user, (s.password ?: "").toCharArray(), domain)
            val session = try {
                connection.authenticate(auth)
            } catch (e: SMBApiException) {
                if (e.status == NtStatus.STATUS_LOGON_FAILURE || e.status == NtStatus.STATUS_ACCESS_DENIED) {
                    throw AuthFailed(e.message ?: "logon failure")
                }
                throw e
            }
            // Many servers let an unknown user in as a guest; to the person that is a wrong user name or password.
            if (user.isNotEmpty() && session.sessionContext.isGuest) {
                runCatching { session.close() }
                throw AuthFailed("signed in as guest")
            }
            Conn(s, connection, session).also {
                conns[s.key] = it
                Remote.setConnected(s.key, true)
            }
        } catch (t: Throwable) {
            runCatching { connection.close() }
            throw t
        }
    }

    private fun share(c: Conn, name: String): DiskShare {
        c.shares[name]?.takeIf { it.isConnected }?.let { return it }
        val sh = c.session.connectShare(name) as? DiskShare
            ?: throw VfsException.NotSupported(null, "share $name is not a disk")
        c.shares[name] = sh
        return sh
    }

    private class Target(val share: DiskShare, val rel: String)

    /** Runs [block] on the share holding [path]; reconnects once if the connection had dropped. */
    private suspend fun <T> op(path: VPath, block: (Conn, Target?) -> T): T {
        val server = Remote.serverFor(path)
        return remoteIo(path) {
            fun run(): T {
                val c = conn(server)
                val segs = path.segments
                val t = if (segs.isEmpty()) null else Target(share(c, segs[0]), segs.drop(1).joinToString("\\"))
                return block(c, t)
            }
            try {
                run()
            } catch (e: Exception) {
                val dropped = e !is SMBApiException && e !is VfsException && conns[server.key]?.alive != true
                if (!dropped) throw e
                disconnect(server.key)
                run()
            }
        }
    }

    private fun isDir(attrs: Long) = EnumWithValue.EnumUtils.isSet(attrs, FileAttributes.FILE_ATTRIBUTE_DIRECTORY)
    private fun isHidden(attrs: Long) = EnumWithValue.EnumUtils.isSet(attrs, FileAttributes.FILE_ATTRIBUTE_HIDDEN)

    override fun list(dir: VPath, options: ListOptions): Flow<List<FileEntry>> = flow {
        emit(op(dir) { c, t ->
            if (t == null) {
                val svc = ServerService(SMBTransportFactories.SRVSVC.getTransport(c.session))
                svc.shares1.filter { (it.type and 0xFF) == 0 && !it.netName.endsWith("$") }
                    .map { FileEntry(dir.resolve(it.netName), isDir = true) }
            } else {
                t.share.list(t.rel).filter { it.fileName != "." && it.fileName != ".." }.map { f ->
                    val d = isDir(f.fileAttributes)
                    FileEntry(
                        path = dir.resolve(f.fileName), isDir = d, size = if (d) -1 else f.endOfFile,
                        mtime = f.lastWriteTime.toEpochMillis(), mime = if (d) null else mimeOf(f.fileName),
                        hidden = isHidden(f.fileAttributes) || f.fileName.startsWith("."),
                    )
                }
            }
        })
    }

    override suspend fun stat(path: VPath): FileEntry = op(path) { _, t ->
        if (t == null || t.rel.isEmpty()) return@op FileEntry(path, isDir = true)
        val info = t.share.getFileInformation(t.rel)
        val d = info.standardInformation.isDirectory
        FileEntry(
            path = path, isDir = d, size = if (d) -1 else info.standardInformation.endOfFile,
            mtime = info.basicInformation.lastWriteTime.toEpochMillis(), mime = if (d) null else mimeOf(path.name),
            hidden = isHidden(info.basicInformation.fileAttributes) || path.name.startsWith("."),
        )
    }

    private fun needFile(path: VPath, t: Target?): Target {
        if (t == null || t.rel.isEmpty()) throw VfsException.NotSupported(path, "not a file")
        return t
    }

    private fun openFile(t: Target, access: AccessMask, disposition: SMB2CreateDisposition): File =
        t.share.openFile(
            t.rel, EnumSet.of(access), null, SMB2ShareAccess.ALL, disposition,
            EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE),
        )

    override suspend fun openRead(path: VPath, offset: Long): InputStream = op(path) { _, t0 ->
        val f = openFile(needFile(path, t0), AccessMask.GENERIC_READ, SMB2CreateDisposition.FILE_OPEN)
        val raw = object : InputStream() {
            private var pos = offset
            override fun read(): Int {
                val b = ByteArray(1)
                return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xFF
            }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                val n = f.read(b, pos, off, len)
                if (n <= 0) return -1
                pos += n
                return n
            }
            override fun skip(n: Long): Long { pos += n; return n }
            override fun close() = f.close()
        }
        BufferedInputStream(raw, 256 * 1024)
    }

    override suspend fun openWrite(path: VPath, append: Boolean): OutputStream = op(path) { _, t0 ->
        val f = openFile(
            needFile(path, t0), AccessMask.GENERIC_WRITE,
            if (append) SMB2CreateDisposition.FILE_OPEN_IF else SMB2CreateDisposition.FILE_OVERWRITE_IF,
        )
        try {
            ClosingOutputStream(f.getOutputStream(append)) { f.close() }
        } catch (t: Throwable) {
            runCatching { f.close() }; throw t
        }
    }

    override suspend fun mkdir(path: VPath): FileEntry = op(path) { _, t0 ->
        val t = needFile(path, t0)
        if (t.share.folderExists(t.rel) || t.share.fileExists(t.rel)) throw VfsException.AlreadyExists(path)
        t.share.mkdir(t.rel)
        FileEntry(path, isDir = true)
    }

    override suspend fun delete(path: VPath, recursive: Boolean) = op(path) { _, t0 ->
        val t = needFile(path, t0)
        if (t.share.folderExists(t.rel)) t.share.rmdir(t.rel, recursive) else t.share.rm(t.rel)
    }

    override suspend fun rename(path: VPath, newName: String): VPath = move(path, path.withName(newName))

    override suspend fun move(from: VPath, to: VPath): VPath {
        if (from.segments.firstOrNull() != to.segments.firstOrNull() || to.segments.size < 2) {
            throw VfsException.NotSupported(from, "move between shares")
        }
        return op(from) { _, t0 ->
            val t = needFile(from, t0)
            val dest = to.segments.drop(1).joinToString("\\")
            if (t.share.fileExists(dest) || t.share.folderExists(dest)) throw VfsException.AlreadyExists(to)
            val entry = t.share.open(
                t.rel, EnumSet.of(AccessMask.DELETE, AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN, null,
            )
            entry.use { it.rename(dest, false) }
            to
        }
    }

    override suspend fun copy(from: VPath, to: VPath, progress: (bytesDone: Long) -> Unit): VPath {
        if (from.segments.firstOrNull() != to.segments.firstOrNull() || to.segments.size < 2) {
            return streamCopy(from, to, progress)
        }
        return op(from) { _, t0 ->
            val t = needFile(from, t0)
            val dest = Target(t.share, to.segments.drop(1).joinToString("\\"))
            if (t.share.fileExists(dest.rel) || t.share.folderExists(dest.rel)) throw VfsException.AlreadyExists(to)
            openFile(t, AccessMask.GENERIC_READ, SMB2CreateDisposition.FILE_OPEN).use { src ->
                openFile(dest, AccessMask.GENERIC_WRITE, SMB2CreateDisposition.FILE_CREATE).use { dst ->
                    src.remoteCopyTo(dst)
                }
                progress(src.fileInformation.standardInformation.endOfFile)
            }
            to
        }
    }

    companion object {
        internal fun error(path: VPath, e: SMBApiException): VfsException = when (e.status) {
            NtStatus.STATUS_OBJECT_NAME_NOT_FOUND, NtStatus.STATUS_OBJECT_PATH_NOT_FOUND,
            NtStatus.STATUS_NO_SUCH_FILE, NtStatus.STATUS_BAD_NETWORK_NAME -> VfsException.NotFound(path, e)
            NtStatus.STATUS_ACCESS_DENIED -> VfsException.AccessDenied(path, e)
            NtStatus.STATUS_OBJECT_NAME_COLLISION -> VfsException.AlreadyExists(path, e)
            NtStatus.STATUS_DIRECTORY_NOT_EMPTY -> VfsException.NotEmpty(path)
            NtStatus.STATUS_LOGON_FAILURE -> VfsException.AuthRequired(path, e)
            NtStatus.STATUS_DISK_FULL -> VfsException.NoSpace(path, e)
            else -> VfsException.Io(path, e.message ?: "smb error", e)
        }
    }
}
