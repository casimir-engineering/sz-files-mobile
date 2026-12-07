package com.intuition.szfiles.remote

import android.annotation.SuppressLint
import android.util.Base64
import android.webkit.MimeTypeMap
import com.intuition.szfiles.core.vfs.Capabilities
import com.intuition.szfiles.core.vfs.VPath
import com.intuition.szfiles.core.vfs.VfsException
import com.intuition.szfiles.core.vfs.VfsProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Security
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.coroutines.coroutineContext

internal val NETWORK_CAPS = Capabilities(
    write = true, rename = true, delete = true, moveWithin = true, copyWithin = false, seek = true, remote = true,
)

internal fun mimeOf(name: String): String? {
    val ext = name.substringAfterLast('.', "").lowercase()
    if (ext.isEmpty()) return null
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
}

/** Wrong user name, password or key. */
internal class AuthFailed(message: String = "authentication failed") : IOException(message)

/** The person did not trust the server's key or certificate, or it changed since they did. */
class TrustRefused(val host: String, val changed: Boolean) : IOException(if (changed) "key changed" else "not trusted")

/** Runs blocking network work on the IO dispatcher, turning failures into [VfsException]s. */
internal suspend fun <T> remoteIo(path: VPath, block: () -> T): T = withContext(Dispatchers.IO) {
    try {
        runInterruptible { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        coroutineContext.ensureActive()
        throw failure(path, t)
    }
}

/** Maps any exception from a network library to the [VfsException] the UI understands. */
internal fun failure(path: VPath, t: Throwable): VfsException {
    val e = rootOf(t)
    val mapped = when {
        t is VfsException -> t
        e is TrustRefused -> VfsException.Io(path, e.message ?: "not trusted", e)
        e is AuthFailed || e is net.schmizz.sshj.userauth.UserAuthException -> VfsException.AuthRequired(path, t)
        e is UnknownHostException || e is ConnectException || e is NoRouteToHostException ||
            e is PortUnreachableException || e is SocketTimeoutException -> VfsException.Unavailable(path, t)
        e is net.schmizz.sshj.sftp.SFTPException -> sftpError(path, e)
        e is com.hierynomus.mssmb2.SMBApiException -> SmbProvider.error(path, e)
        e is java.io.FileNotFoundException -> VfsException.NotFound(path, t)
        e is SecurityException -> VfsException.AccessDenied(path, t)
        e is net.schmizz.sshj.transport.TransportException || e is java.io.EOFException ||
            e is java.net.SocketException -> VfsException.Unavailable(path, t)
        else -> VfsException.Io(path, e.message ?: e.javaClass.simpleName, t)
    }
    if (mapped is VfsException.Io || mapped is VfsException.Unavailable) android.util.Log.w("szf.remote", "$path: $mapped", t)
    return mapped
}

private fun rootOf(t: Throwable): Throwable {
    var e = t
    repeat(8) {
        if (e is TrustRefused || e is AuthFailed || e is VfsException) return e
        val c = e.cause ?: return firstMeaningful(t)
        e = c
    }
    return firstMeaningful(t)
}

private fun firstMeaningful(t: Throwable): Throwable {
    var e: Throwable? = t
    while (e != null) {
        if (e is UnknownHostException || e is ConnectException || e is NoRouteToHostException ||
            e is SocketTimeoutException || e is net.schmizz.sshj.userauth.UserAuthException ||
            e is net.schmizz.sshj.sftp.SFTPException || e is com.hierynomus.mssmb2.SMBApiException
        ) return e
        e = e.cause
    }
    return t
}

private fun sftpError(path: VPath, e: net.schmizz.sshj.sftp.SFTPException): VfsException {
    return when (e.statusCode) {
        net.schmizz.sshj.sftp.Response.StatusCode.NO_SUCH_FILE,
        net.schmizz.sshj.sftp.Response.StatusCode.NO_SUCH_PATH -> VfsException.NotFound(path, e)
        net.schmizz.sshj.sftp.Response.StatusCode.PERMISSION_DENIED -> VfsException.AccessDenied(path, e)
        net.schmizz.sshj.sftp.Response.StatusCode.FILE_ALREADY_EXISTS -> VfsException.AlreadyExists(path, e)
        net.schmizz.sshj.sftp.Response.StatusCode.DIR_NOT_EMPTY -> VfsException.NotEmpty(path)
        net.schmizz.sshj.sftp.Response.StatusCode.NO_SPACE_ON_FILESYSTEM,
        net.schmizz.sshj.sftp.Response.StatusCode.QUOTA_EXCEEDED -> VfsException.NoSpace(path, e)
        else -> VfsException.Io(path, e.message ?: "sftp error", e)
    }
}

/** An input stream that runs [onClose] once after closing [inner]. */
internal class ClosingInputStream(inner: InputStream, private val onClose: () -> Unit) : FilterInputStream(inner) {
    private var closed = false
    override fun read(b: ByteArray, off: Int, len: Int): Int = `in`.read(b, off, len)
    override fun close() {
        if (closed) return
        closed = true
        try { super.close() } finally { onClose() }
    }
}

/** An output stream that runs [onClose] once after closing [inner] (which may throw to fail the write). */
internal class ClosingOutputStream(inner: OutputStream, private val onClose: () -> Unit) : FilterOutputStream(inner) {
    private var closed = false
    override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
    override fun close() {
        if (closed) return
        closed = true
        try { out.flush(); out.close() } finally { onClose() }
    }
}

/** Copy inside one provider by streaming through the phone (for servers without a server-side copy). */
internal suspend fun VfsProvider.streamCopy(from: VPath, to: VPath, progress: (Long) -> Unit): VPath {
    if (stat(from).isDir) throw VfsException.NotSupported(from, "copy folder")
    if (exists(to)) throw VfsException.AlreadyExists(to)
    val input = openRead(from)
    try {
        val output = openWrite(to)
        withContext(Dispatchers.IO) {
            output.use { o ->
                val buf = ByteArray(256 * 1024)
                var done = 0L
                while (true) {
                    coroutineContext.ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    o.write(buf, 0, n)
                    done += n
                    progress(done)
                }
            }
        }
    } finally {
        withContext(Dispatchers.IO) { runCatching { input.close() } }
    }
    return to
}

/** Full BouncyCastle under the name "BC" (Android ships a cut-down one); sshj and smbj need it. */
internal object Crypto {
    @Volatile private var done = false
    fun ensure() {
        if (done) return
        synchronized(this) {
            if (done) return
            Security.removeProvider("BC")
            Security.addProvider(BouncyCastleProvider())
            done = true
        }
    }
}

internal fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

internal fun sha256Base64(bytes: ByteArray) = "SHA256:" + Base64.encodeToString(sha256(bytes), Base64.NO_WRAP or Base64.NO_PADDING)

/** Colon-separated hex, the way browsers show certificate fingerprints. */
internal fun sha256Hex(bytes: ByteArray) = sha256(bytes).joinToString(":") { "%02X".format(it) }

/**
 * Trusts what Android trusts; otherwise asks the person once (trust on first use) and remembers the certificate's
 * fingerprint for [host]:[port]. A different certificate later is refused with a warning.
 */
@SuppressLint("CustomX509TrustManager")
internal class TofuTrustManager(private val host: String, private val port: Int) : X509TrustManager {
    private val system: X509TrustManager = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        .apply { init(null as KeyStore?) }.trustManagers.filterIsInstance<X509TrustManager>().first()

    /** True after this manager accepted a certificate the system would not (so the host name check is skipped too). */
    @Volatile var pinned = false
        private set

    override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) =
        system.checkClientTrusted(chain, authType)

    override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
        try {
            system.checkServerTrusted(chain, authType); return
        } catch (_: CertificateException) {
        }
        val fp = sha256Hex(chain[0].encoded)
        val id = KnownHosts.id("tls", host, port)
        val known = KnownHosts.get(id)
        when {
            known == fp -> pinned = true
            known != null -> {
                Prompts.warnChanged(host)
                throw CertificateException(TrustRefused(host, changed = true))
            }
            Prompts.askTrustBlocking(host, fp, Prompts.Kind.CERTIFICATE) -> {
                KnownHosts.put(id, fp); pinned = true
            }
            else -> throw CertificateException(TrustRefused(host, changed = false))
        }
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = system.acceptedIssuers

    fun sslContext(): SSLContext = SSLContext.getInstance("TLS").apply { init(null, arrayOf(this@TofuTrustManager), null) }
}
