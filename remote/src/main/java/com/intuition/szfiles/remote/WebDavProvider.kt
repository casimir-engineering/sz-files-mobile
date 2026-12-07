package com.intuition.szfiles.remote

import android.net.Uri
import android.util.Xml
import com.intuition.szfiles.core.vfs.Capabilities
import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.core.vfs.ListOptions
import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath
import com.intuition.szfiles.core.vfs.VfsException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.internal.tls.OkHostnameVerifier
import okio.BufferedSink
import okio.Pipe
import okio.buffer
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * WebDAV over OkHttp (http and https; Nextcloud is WebDAV under `remote.php/dav/files/<user>`). OkHttp pools the
 * connections. Paths are relative to the server's [Server.davBase].
 */
class WebDavProvider : NetworkProvider {
    override val schemes = setOf(Schemes.WEBDAV, Schemes.DAVS)

    private val base: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    private class Client(val server: Server, val http: OkHttpClient)

    private val clients = ConcurrentHashMap<String, Client>()

    override fun capabilities(path: VPath): Capabilities = NETWORK_CAPS.copy(copyWithin = true)

    override fun disconnect(key: String) {
        clients.remove(key)?.http?.connectionPool?.evictAll()
        Remote.setConnected(key, false)
    }

    private fun client(s: Server): Client {
        clients[s.key]?.takeIf { it.server == s }?.let { return it }
        val b = base.newBuilder()
        if (s.user.isNotEmpty()) {
            val auth = Credentials.basic(s.user, s.password ?: "", Charsets.UTF_8)
            b.addInterceptor { chain -> chain.proceed(chain.request().newBuilder().header("Authorization", auth).build()) }
        }
        if (s.secure) {
            val tm = TofuTrustManager(s.host, s.effectivePort)
            b.sslSocketFactory(tm.sslContext().socketFactory, tm)
            b.hostnameVerifier { host, session -> tm.pinned || OkHostnameVerifier.verify(host, session) }
        }
        return Client(s, b.build()).also { old -> clients.put(s.key, old)?.http?.connectionPool?.evictAll() }
    }

    private fun url(s: Server, path: VPath, dir: Boolean = false): HttpUrl {
        val b = HttpUrl.Builder().scheme(if (s.secure) "https" else "http").host(s.host).port(s.effectivePort)
        val segs = VPath.normalize(s.davBase).trim('/').split('/').filter { it.isNotEmpty() } + relSegments(s, path)
        for (seg in segs) b.addPathSegment(seg)
        if (dir || segs.isEmpty()) b.addPathSegment("")
        return b.build()
    }

    /** Path segments under the base; a typed path that repeats the base (`/remote.php/dav/files/mei/x`) is accepted. */
    private fun relSegments(s: Server, path: VPath): List<String> {
        val baseSegs = VPath.normalize(s.davBase).trim('/').split('/').filter { it.isNotEmpty() }
        val segs = path.segments
        return if (baseSegs.isNotEmpty() && segs.size >= baseSegs.size && segs.subList(0, baseSegs.size) == baseSegs) {
            segs.drop(baseSegs.size)
        } else segs
    }

    private suspend fun <T> op(path: VPath, block: (Server, OkHttpClient) -> T): T {
        val server = Remote.serverFor(path)
        return remoteIo(path) {
            val c = client(server)
            block(server, c.http).also { Remote.setConnected(server.key, true) }
        }
    }

    private fun Response.check(path: VPath, vararg ok: Int): Response {
        if (code in ok || (ok.isEmpty() && isSuccessful)) return this
        val e = when (code) {
            401 -> VfsException.AuthRequired(path)
            403 -> VfsException.AccessDenied(path)
            404, 409 -> VfsException.NotFound(path)
            412 -> VfsException.AlreadyExists(path)
            423 -> VfsException.AccessDenied(path)
            507 -> VfsException.NoSpace(path)
            else -> VfsException.Io(path, "HTTP $code $message")
        }
        close()
        throw e
    }

    // ---- PROPFIND ------------------------------------------------------------------------------------------

    private class Prop(val href: String, val isDir: Boolean, val size: Long, val mtime: Long, val mime: String?)

    private fun propfind(http: OkHttpClient, s: Server, path: VPath, depth: Int, dir: Boolean): List<Prop> {
        val req = Request.Builder().url(url(s, path, dir))
            .method("PROPFIND", PROPFIND_BODY.toRequestBody("application/xml; charset=utf-8".toMediaTypeOrNull()))
            .header("Depth", depth.toString())
            .build()
        http.newCall(req).execute().check(path, 207).use { r -> return parse(r.body!!.byteStream()) }
    }

    private fun parse(input: InputStream): List<Prop> {
        val p = Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        p.setInput(input, null)
        val out = ArrayList<Prop>()
        var href = ""; var isDir = false; var size = -1L; var mtime = 0L; var mime: String? = null
        var okStatus = true
        var inProp = false
        var tIsDir = false; var tSize = -1L; var tMtime = 0L; var tMime: String? = null
        var text = StringBuilder()
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG -> {
                    text = StringBuilder()
                    if (p.namespace != "DAV:" && !inProp) continue
                    when (p.name) {
                        "response" -> { href = ""; isDir = false; size = -1; mtime = 0; mime = null }
                        "propstat" -> { okStatus = true; tIsDir = false; tSize = -1; tMtime = 0; tMime = null }
                        "prop" -> inProp = true
                        "collection" -> if (inProp) tIsDir = true
                    }
                }
                XmlPullParser.TEXT -> text.append(p.text)
                XmlPullParser.END_TAG -> {
                    if (p.namespace != "DAV:") continue
                    val t = text.toString().trim()
                    when (p.name) {
                        "href" -> if (href.isEmpty()) href = t
                        "status" -> okStatus = t.contains(" 200 ")
                        "getcontentlength" -> tSize = t.toLongOrNull() ?: -1
                        "getlastmodified" -> tMtime = parseDate(t)
                        "getcontenttype" -> tMime = t.substringBefore(';').trim().ifEmpty { null }
                        "prop" -> inProp = false
                        "propstat" -> if (okStatus) {
                            isDir = isDir || tIsDir
                            if (tSize >= 0) size = tSize
                            if (tMtime > 0) mtime = tMtime
                            if (tMime != null) mime = tMime
                        }
                        "response" -> out += Prop(href, isDir, size, mtime, mime)
                    }
                    text = StringBuilder()
                }
            }
        }
        return out
    }

    private fun parseDate(s: String): Long = runCatching {
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT") }
            .parse(s)!!.time
    }.getOrDefault(0L)

    /** Decoded last segment of an href (`/dav/My%20file.txt` -> `My file.txt`). */
    private fun hrefName(href: String): String {
        val path = if (href.contains("://")) href.substringAfter("://").substringAfter('/', "") else href
        return Uri.decode(path.trimEnd('/').substringAfterLast('/'))
    }

    private fun hrefPath(href: String): String {
        val path = if (href.contains("://")) "/" + href.substringAfter("://").substringAfter('/', "") else href
        return Uri.decode(path).trimEnd('/')
    }

    private fun entry(path: VPath, p: Prop) = FileEntry(
        path = path, isDir = p.isDir, size = if (p.isDir) -1 else p.size, mtime = p.mtime,
        mime = if (p.isDir) null else (p.mime?.takeIf { it != "application/octet-stream" } ?: mimeOf(path.name)),
    )

    override fun list(dir: VPath, options: ListOptions): Flow<List<FileEntry>> = flow {
        emit(op(dir) { s, http ->
            val self = Uri.decode(url(s, dir, true).encodedPath).trimEnd('/')
            propfind(http, s, dir, 1, dir = true)
                .filter { hrefPath(it.href) != self && hrefName(it.href).isNotEmpty() }
                .map { entry(dir.resolve(hrefName(it.href)), it) }
        })
    }

    override suspend fun stat(path: VPath): FileEntry = op(path) { s, http ->
        val p = propfind(http, s, path, 0, dir = false).firstOrNull() ?: throw VfsException.NotFound(path)
        entry(path, p)
    }

    override suspend fun openRead(path: VPath, offset: Long): InputStream = op(path) { s, http ->
        val req = Request.Builder().url(url(s, path)).apply { if (offset > 0) header("Range", "bytes=$offset-") }.build()
        val r = http.newCall(req).execute().check(path, 200, 206)
        val ins = r.body!!.byteStream()
        if (offset > 0 && r.code == 200) { // server ignored Range
            var left = offset
            while (left > 0) {
                val n = ins.skip(left)
                if (n <= 0) { if (ins.read() < 0) break else left-- } else left -= n
            }
        }
        ClosingInputStream(ins) { r.close() }
    }

    /**
     * Streams the upload: what is written goes through a pipe into a chunked PUT running on its own thread;
     * closing the stream waits for the server's answer.
     */
    override suspend fun openWrite(path: VPath, append: Boolean): OutputStream {
        if (append) throw VfsException.NotSupported(path, "append")
        return op(path) { s, http ->
            val pipe = Pipe(256 * 1024)
            val body = object : RequestBody() {
                override fun contentType() = (mimeOf(path.name) ?: "application/octet-stream").toMediaTypeOrNull()
                override fun isOneShot() = true
                override fun writeTo(sink: BufferedSink) {
                    sink.writeAll(pipe.source)
                }
            }
            val call = http.newCall(Request.Builder().url(url(s, path)).put(body).build())
            val done = CountDownLatch(1)
            var failure: Throwable? = null
            thread(name = "webdav-put", isDaemon = true) {
                try {
                    call.execute().check(path, 200, 201, 204).close()
                } catch (t: Throwable) {
                    failure = t
                    pipe.cancel()
                } finally {
                    done.countDown()
                }
            }
            val sink = pipe.sink.buffer()
            object : OutputStream() {
                private var closed = false
                private fun fail(e: IOException): Nothing {
                    failure?.let { throw (it as? IOException) ?: IOException(it) }
                    throw e
                }
                override fun write(b: Int) = try { sink.writeByte(b); Unit } catch (e: IOException) { fail(e) }
                override fun write(b: ByteArray, off: Int, len: Int) =
                    try { sink.write(b, off, len); Unit } catch (e: IOException) { fail(e) }
                override fun close() {
                    if (closed) return
                    closed = true
                    try { sink.close() } catch (e: IOException) { if (failure == null) { call.cancel(); throw e } }
                    done.await()
                    failure?.let { throw (it as? IOException) ?: IOException(it) }
                }
            }
        }
    }

    override suspend fun mkdir(path: VPath): FileEntry = op(path) { s, http ->
        val r = http.newCall(Request.Builder().url(url(s, path, dir = true)).method("MKCOL", null).build()).execute()
        if (r.code == 405) { r.close(); throw VfsException.AlreadyExists(path) }
        r.check(path, 201, 200, 204).close()
        FileEntry(path, isDir = true)
    }

    override suspend fun delete(path: VPath, recursive: Boolean) {
        if (!recursive) {
            val e = stat(path)
            if (e.isDir && listAll(path).isNotEmpty()) throw VfsException.NotEmpty(path)
        }
        op(path) { s, http ->
            http.newCall(Request.Builder().url(url(s, path)).delete().build()).execute().check(path, 200, 204).close()
        }
    }

    override suspend fun rename(path: VPath, newName: String): VPath = move(path, path.withName(newName))

    override suspend fun move(from: VPath, to: VPath): VPath = transfer("MOVE", from, to)

    override suspend fun copy(from: VPath, to: VPath, progress: (bytesDone: Long) -> Unit): VPath =
        transfer("COPY", from, to).also { runCatching { progress(stat(to).size.coerceAtLeast(0)) } }

    private suspend fun transfer(method: String, from: VPath, to: VPath): VPath = op(from) { s, http ->
        val req = Request.Builder().url(url(s, from)).method(method, null)
            .header("Destination", url(s, to).toString())
            .header("Overwrite", "F")
            .build()
        val r = http.newCall(req).execute()
        if (r.code == 412) { r.close(); throw VfsException.AlreadyExists(to) }
        r.check(from, 201, 204).close()
        to
    }

    private companion object {
        const val PROPFIND_BODY = """<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:getcontentlength/><d:getlastmodified/><d:getcontenttype/></d:prop></d:propfind>"""
    }
}
