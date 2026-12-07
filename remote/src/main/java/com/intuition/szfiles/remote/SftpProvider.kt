package com.intuition.szfiles.remote

import com.intuition.szfiles.core.vfs.Capabilities
import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.core.vfs.ListOptions
import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath
import com.intuition.szfiles.core.vfs.VfsException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import net.schmizz.sshj.DefaultConfig
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.common.KeyType
import net.schmizz.sshj.sftp.FileAttributes
import net.schmizz.sshj.sftp.FileMode
import net.schmizz.sshj.sftp.OpenMode
import net.schmizz.sshj.sftp.SFTPClient
import net.schmizz.sshj.sftp.SFTPException
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.userauth.password.PasswordUtils
import java.io.InputStream
import java.io.OutputStream
import java.security.PublicKey
import java.util.EnumSet
import java.util.concurrent.ConcurrentHashMap

/** SFTP over sshj: one SSH connection per server, shared by every operation (SFTP requests are multiplexed). */
class SftpProvider : NetworkProvider {
    override val schemes = setOf(Schemes.SFTP)

    private class Conn(val ssh: SSHClient, val sftp: SFTPClient) {
        val alive: Boolean get() = ssh.isConnected && ssh.isAuthenticated
    }

    private val conns = ConcurrentHashMap<String, Conn>()
    private val locks = ConcurrentHashMap<String, Any>()

    override fun capabilities(path: VPath): Capabilities = NETWORK_CAPS

    override fun disconnect(key: String) {
        conns.remove(key)?.let { c ->
            runCatching { c.sftp.close() }
            runCatching { c.ssh.disconnect() }
        }
        Remote.setConnected(key, false)
    }

    private fun conn(server: Server): Conn = synchronized(locks.getOrPut(server.key) { Any() }) {
        conns[server.key]?.takeIf { it.alive }?.let { return it }
        disconnect(server.key)
        open(server).also {
            conns[server.key] = it
            Remote.setConnected(server.key, true)
        }
    }

    private fun open(server: Server): Conn {
        Crypto.ensure()
        val ssh = SSHClient(DefaultConfig())
        ssh.connectTimeout = 10_000
        ssh.timeout = 30_000
        val verifier = Verifier(server.host, server.effectivePort)
        ssh.addHostKeyVerifier(verifier)
        try {
            ssh.connect(server.host, server.effectivePort)
        } catch (t: Throwable) {
            runCatching { ssh.disconnect() }
            verifier.refused?.let { throw it }
            throw t
        }
        try {
            val key = server.privateKey
            if (key != null) {
                val finder = server.password?.takeIf { it.isNotEmpty() }?.let { PasswordUtils.createOneOff(it.toCharArray()) }
                ssh.authPublickey(server.user, ssh.loadKeys(key, null, finder))
            } else {
                ssh.authPassword(server.user, server.password ?: "")
            }
            ssh.connection.keepAlive.keepAliveInterval = 30
            return Conn(ssh, ssh.newSFTPClient())
        } catch (t: Throwable) {
            runCatching { ssh.disconnect() }
            throw t
        }
    }

    /** Runs [block] on the server's connection, reconnecting once if the connection had dropped. */
    private suspend fun <T> op(path: VPath, block: (SFTPClient) -> T): T {
        val server = Remote.serverFor(path)
        return remoteIo(path) {
            val c = conn(server)
            try {
                block(c.sftp)
            } catch (e: java.io.IOException) {
                if (e is SFTPException || c.alive) throw e
                disconnect(server.key)
                block(conn(server).sftp)
            }
        }
    }

    private fun entry(path: VPath, a: FileAttributes, isLink: Boolean = false) = FileEntry(
        path = path,
        isDir = a.type == FileMode.Type.DIRECTORY,
        size = if (a.type == FileMode.Type.DIRECTORY) -1 else a.size,
        mtime = a.mtime * 1000,
        mime = if (a.type == FileMode.Type.DIRECTORY) null else mimeOf(path.name),
        isSymlink = isLink,
        extras = mapOf("permissions" to Integer.toOctalString(a.mode.permissionsMask)),
    )

    override fun list(dir: VPath, options: ListOptions): Flow<List<FileEntry>> = flow {
        emit(op(dir) { s ->
            s.ls(dir.path).map { r ->
                val p = dir.resolve(r.name)
                if (r.attributes.type == FileMode.Type.SYMLINK) {
                    val target = runCatching { s.stat(p.path) }.getOrNull()
                    if (target != null) entry(p, target, isLink = true) else entry(p, r.attributes, isLink = true)
                } else entry(p, r.attributes)
            }
        })
    }

    override suspend fun stat(path: VPath): FileEntry = op(path) { s -> entry(path, s.stat(path.path)) }

    override suspend fun openRead(path: VPath, offset: Long): InputStream = op(path) { s ->
        val rf = s.open(path.path, EnumSet.of(OpenMode.READ))
        try {
            ClosingInputStream(rf.ReadAheadRemoteFileInputStream(16, offset)) { runCatching { rf.close() } }
        } catch (t: Throwable) {
            runCatching { rf.close() }; throw t
        }
    }

    override suspend fun openWrite(path: VPath, append: Boolean): OutputStream = op(path) { s ->
        val modes = if (append) EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.APPEND)
        else EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.TRUNC)
        val rf = s.open(path.path, modes)
        try {
            val start = if (append) rf.length() else 0L
            ClosingOutputStream(ChunkedOutputStream(rf.RemoteFileOutputStream(start, 16), 32 * 1024)) { rf.close() }
        } catch (t: Throwable) {
            runCatching { rf.close() }; throw t
        }
    }

    override suspend fun mkdir(path: VPath): FileEntry = op(path) { s ->
        if (s.statExistence(path.path) != null) throw VfsException.AlreadyExists(path)
        s.mkdir(path.path)
        entry(path, s.stat(path.path))
    }

    override suspend fun delete(path: VPath, recursive: Boolean) = op(path) { s ->
        fun rm(p: String) {
            val a = s.lstat(p)
            if (a.type == FileMode.Type.DIRECTORY) {
                val kids = s.ls(p)
                if (kids.isNotEmpty() && !recursive) throw VfsException.NotEmpty(path)
                for (k in kids) rm(k.path)
                s.rmdir(p)
            } else s.rm(p)
        }
        rm(path.path)
    }

    override suspend fun rename(path: VPath, newName: String): VPath = move(path, path.withName(newName))

    override suspend fun move(from: VPath, to: VPath): VPath = op(from) { s ->
        if (s.statExistence(to.path) != null) throw VfsException.AlreadyExists(to)
        s.rename(from.path, to.path)
        to
    }

    override suspend fun copy(from: VPath, to: VPath, progress: (bytesDone: Long) -> Unit): VPath =
        streamCopy(from, to, progress)

    /** Trust on first use: asks the person about a new key, refuses a changed one. */
    private class Verifier(private val host: String, private val port: Int) : HostKeyVerifier {
        @Volatile var refused: TrustRefused? = null

        override fun verify(hostname: String, port: Int, key: PublicKey): Boolean {
            val blob = Buffer.PlainBuffer().putPublicKey(key).compactData
            val fp = sha256Base64(blob)
            val id = KnownHosts.id("ssh", host, this.port)
            val known = KnownHosts.get(id)
            return when {
                known == fp -> true
                known != null -> {
                    refused = TrustRefused(host, changed = true)
                    Prompts.warnChanged(host)
                    false
                }
                Prompts.askTrustBlocking(host, "${KeyType.fromKey(key)} $fp", Prompts.Kind.SSH_KEY) -> {
                    KnownHosts.put(id, fp); true
                }
                else -> {
                    refused = TrustRefused(host, changed = false); false
                }
            }
        }

        override fun findExistingAlgorithms(hostname: String, port: Int): List<String> = emptyList()
    }
}

/** SFTP servers drop the session on packets over their limit (OpenSSH: 256 KB), so writes go out in chunks. */
private class ChunkedOutputStream(out: OutputStream, private val chunk: Int) : java.io.FilterOutputStream(out) {
    override fun write(b: ByteArray, off: Int, len: Int) {
        var o = off
        var left = len
        while (left > 0) {
            val n = minOf(left, chunk)
            out.write(b, o, n)
            o += n; left -= n
        }
    }
}
