package com.intuition.szfiles.remote

import com.intuition.szfiles.core.vfs.Capabilities
import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.core.vfs.ListOptions
import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath
import com.intuition.szfiles.core.vfs.VfsException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPConnectionClosedException
import org.apache.commons.net.ftp.FTPFile
import org.apache.commons.net.ftp.FTPReply
import org.apache.commons.net.ftp.FTPSClient
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.SocketException
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore

/**
 * FTP and FTPS (explicit TLS) over Apache commons-net: passive mode, UTF-8, binary. A small pool of control
 * connections per server, because FTP does one transfer per connection at a time.
 */
class FtpProvider : NetworkProvider {
    override val schemes = setOf(Schemes.FTP, Schemes.FTPS)

    private class Pool(val server: Server) {
        val idle = ArrayDeque<FTPClient>()
        val permits = Semaphore(MAX_CONNECTIONS)
        @Volatile var mlsd: Boolean? = null
        /** FTPS: TLS from the first byte (port 990 style) rather than AUTH TLS; found on the first connection. */
        @Volatile var implicitTls: Boolean? = null
    }

    private val pools = ConcurrentHashMap<String, Pool>()

    override fun capabilities(path: VPath): Capabilities = NETWORK_CAPS

    override fun disconnect(key: String) {
        val p = pools.remove(key) ?: return
        val clients = synchronized(p) { p.idle.toList().also { p.idle.clear() } }
        for (c in clients) close(c)
        Remote.setConnected(key, false)
    }

    private fun pool(server: Server): Pool {
        val p = pools.getOrPut(server.key) { Pool(server) }
        if (p.server != server) { // credentials or settings changed
            disconnect(server.key)
            return pools.getOrPut(server.key) { Pool(server) }
        }
        return p
    }

    private fun borrow(p: Pool): FTPClient {
        p.permits.acquire()
        try {
            synchronized(p) { p.idle.removeFirstOrNull() }?.let { return it }
            return connectAny(p).also { c ->
                if (p.mlsd == null) p.mlsd = runCatching { c.hasFeature("MLSD") }.getOrDefault(false)
                Remote.setConnected(p.server.key, true)
            }
        } catch (t: Throwable) {
            p.permits.release(); throw t
        }
    }

    private fun giveBack(p: Pool, c: FTPClient, reuse: Boolean) {
        if (reuse && c.isConnected && pools[p.server.key] === p) synchronized(p) { p.idle.addLast(c) } else close(c)
        p.permits.release()
    }

    private fun close(c: FTPClient) {
        runCatching { if (c.isConnected) c.logout() }
        runCatching { c.disconnect() }
    }

    /** FTPS servers use explicit TLS (AUTH TLS) or implicit TLS; an implicit one never sends a plain greeting. */
    private fun connectAny(p: Pool): FTPClient {
        val s = p.server
        if (s.type != ServerType.FTPS) return connect(s, implicit = false)
        p.implicitTls?.let { return connect(s, it) }
        val remembered = KnownHosts.id("ftps-implicit", s.host, s.effectivePort)
        if (s.effectivePort == 990 || KnownHosts.get(remembered) != null) {
            return connect(s, implicit = true).also { p.implicitTls = true }
        }
        return try {
            connect(s, implicit = false, greetingTimeout = 5_000).also { p.implicitTls = false }
        } catch (e: IOException) {
            val noGreeting = generateSequence(e as Throwable) { it.cause }.any { it is java.net.SocketTimeoutException }
            if (!noGreeting) throw e
            connect(s, implicit = true).also { p.implicitTls = true; KnownHosts.put(remembered, "1") }
        }
    }

    private fun connect(s: Server, implicit: Boolean, greetingTimeout: Int = 30_000): FTPClient {
        val c = if (s.type == ServerType.FTPS) {
            FTPSClient("TLS", implicit).apply {
                trustManager = TofuTrustManager(s.host, s.effectivePort)
            }
        } else FTPClient()
        c.controlEncoding = "UTF-8"
        c.connectTimeout = 10_000
        c.setDefaultTimeout(greetingTimeout)
        c.setDataTimeout(Duration.ofSeconds(30))
        c.setControlKeepAliveTimeout(Duration.ofSeconds(60))
        c.isRemoteVerificationEnabled = false
        try {
            c.connect(s.host, s.effectivePort)
            if (!FTPReply.isPositiveCompletion(c.replyCode)) throw IOException("server refused: ${c.replyString}")
            c.soTimeout = 30_000
            val user = s.user.ifEmpty { "anonymous" }
            val pass = s.password ?: (if (s.user.isEmpty()) "anonymous@" else "")
            if (!c.login(user, pass)) throw AuthFailed(c.replyString ?: "login failed")
            if (c is FTPSClient) {
                // Encrypt file transfers too. Some implicit-TLS servers protect them already and reject these.
                try {
                    c.execPBSZ(0)
                    c.execPROT("P")
                } catch (e: javax.net.ssl.SSLException) {
                    if (!implicit) throw e
                }
            }
            runCatching { c.sendCommand("OPTS UTF8 ON") }
            c.enterLocalPassiveMode()
            c.setFileType(FTP.BINARY_FILE_TYPE)
            c.listHiddenFiles = true
            return c
        } catch (t: Throwable) {
            runCatching { c.disconnect() }
            throw t
        }
    }

    /** Runs [block] with a pooled connection; retries once on a connection the server had closed. */
    private suspend fun <T> op(path: VPath, block: (FTPClient, Pool) -> T): T {
        val server = Remote.serverFor(path)
        return remoteIo(path) {
            val p = pool(server)
            var attempt = 0
            while (true) {
                val c = borrow(p)
                var reuse = false
                try {
                    val r = block(c, p)
                    reuse = true
                    return@remoteIo r
                } catch (e: IOException) {
                    if (attempt++ == 0 && (e is FTPConnectionClosedException || e is SocketException)) continue
                    reuse = e !is FTPConnectionClosedException && e !is SocketException
                    throw e
                } finally {
                    giveBack(p, c, reuse)
                }
            }
            @Suppress("UNREACHABLE_CODE") error("unreachable")
        }
    }

    private fun replyError(c: FTPClient, path: VPath): VfsException {
        val msg = c.replyString?.trim() ?: ""
        return when (c.replyCode) {
            530 -> VfsException.AuthRequired(path)
            550 -> if (msg.contains("ermission") || msg.contains("denied", true)) VfsException.AccessDenied(path)
            else VfsException.NotFound(path)
            552 -> VfsException.NoSpace(path)
            553 -> VfsException.Io(path, msg)
            else -> VfsException.Io(path, msg.ifEmpty { "ftp error ${c.replyCode}" })
        }
    }

    private fun entry(dir: VPath, f: FTPFile): FileEntry {
        val p = dir.resolve(f.name)
        return FileEntry(
            path = p, isDir = f.isDirectory, size = if (f.isDirectory) -1 else f.size,
            mtime = f.timestamp?.timeInMillis ?: 0, mime = if (f.isDirectory) null else mimeOf(f.name),
            isSymlink = f.isSymbolicLink,
        )
    }

    private fun listRaw(c: FTPClient, p: Pool, dir: VPath): List<FTPFile> {
        val files = if (p.mlsd == true) c.mlistDir(dir.path) else c.listFiles(dir.path)
        if (!FTPReply.isPositiveCompletion(c.replyCode)) throw replyError(c, dir)
        return files.filterNotNull().filter { it.name != "." && it.name != ".." && it.name.isNotEmpty() }
    }

    override fun list(dir: VPath, options: ListOptions): Flow<List<FileEntry>> = flow {
        emit(op(dir) { c, p -> listRaw(c, p, dir).map { entry(dir, it) } })
    }

    private fun statRaw(c: FTPClient, p: Pool, path: VPath): FTPFile? {
        if (path.isRoot) return FTPFile().apply { type = FTPFile.DIRECTORY_TYPE; name = "" }
        if (p.mlsd == true) {
            val f = c.mlistFile(path.path)
            if (f != null) return f
            if (c.replyCode == 550 || c.replyCode == 501) return null
        }
        return listRaw(c, p, path.parent!!).firstOrNull { it.name == path.name }
    }

    override suspend fun stat(path: VPath): FileEntry = op(path) { c, p ->
        val f = statRaw(c, p, path) ?: throw VfsException.NotFound(path)
        entry(path.parent ?: path, f).copy(path = path, name = path.name)
    }

    override suspend fun openRead(path: VPath, offset: Long): InputStream {
        val server = Remote.serverFor(path)
        return remoteIo(path) {
            val p = pool(server)
            val c = borrow(p)
            try {
                c.restartOffset = offset
                val ins = c.retrieveFileStream(path.path) ?: throw replyError(c, path)
                ClosingInputStream(ins) {
                    val ok = runCatching { c.completePendingCommand() }.getOrDefault(false)
                    giveBack(p, c, ok)
                }
            } catch (t: Throwable) {
                giveBack(p, c, false); throw t
            }
        }
    }

    override suspend fun openWrite(path: VPath, append: Boolean): OutputStream {
        val server = Remote.serverFor(path)
        return remoteIo(path) {
            val p = pool(server)
            val c = borrow(p)
            try {
                val out = (if (append) c.appendFileStream(path.path) else c.storeFileStream(path.path))
                    ?: throw replyError(c, path)
                ClosingOutputStream(out) {
                    var ok = false
                    try {
                        ok = c.completePendingCommand()
                        if (!ok) throw replyError(c, path)
                    } finally {
                        giveBack(p, c, ok)
                    }
                }
            } catch (t: Throwable) {
                giveBack(p, c, false); throw t
            }
        }
    }

    override suspend fun mkdir(path: VPath): FileEntry = op(path) { c, p ->
        if (statRaw(c, p, path) != null) throw VfsException.AlreadyExists(path)
        if (!c.makeDirectory(path.path)) throw replyError(c, path)
        FileEntry(path, isDir = true)
    }

    override suspend fun delete(path: VPath, recursive: Boolean) = op(path) { c, p ->
        fun rm(target: VPath, isDir: Boolean) {
            if (isDir) {
                val kids = listRaw(c, p, target)
                if (kids.isNotEmpty() && !recursive) throw VfsException.NotEmpty(path)
                for (k in kids) rm(target.resolve(k.name), k.isDirectory)
                if (!c.removeDirectory(target.path)) throw replyError(c, target)
            } else if (!c.deleteFile(target.path)) throw replyError(c, target)
        }
        val f = statRaw(c, p, path) ?: throw VfsException.NotFound(path)
        rm(path, f.isDirectory)
    }

    override suspend fun rename(path: VPath, newName: String): VPath = move(path, path.withName(newName))

    override suspend fun move(from: VPath, to: VPath): VPath = op(from) { c, p ->
        if (statRaw(c, p, to) != null) throw VfsException.AlreadyExists(to)
        if (!c.rename(from.path, to.path)) throw replyError(c, from)
        to
    }

    override suspend fun copy(from: VPath, to: VPath, progress: (bytesDone: Long) -> Unit): VPath =
        streamCopy(from, to, progress)

    private companion object {
        const val MAX_CONNECTIONS = 3
    }
}
