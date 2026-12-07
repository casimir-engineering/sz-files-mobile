package com.intuition.szfiles.agents

import com.intuition.szfiles.core.ui.deviceNoun
import android.provider.Settings
import com.intuition.szfiles.core.AppGraph
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The MCP server for USB (adb forward to 127.0.0.1) and, when the person turns it on, the same Wi-Fi.
 * `POST /pair` raises the approval sheet and answers a bearer token; `/mcp` is the MCP endpoint.
 */
class LocalServer(private val allInterfaces: Boolean) : NanoHTTPD(if (allInterfaces) null else "127.0.0.1", PORT) {
    companion object {
        const val PORT = 47333
        private const val MAX_BODY = 8 * 1024 * 1024
        private val pairing = AtomicBoolean(false)
        private val pairTimes = ArrayDeque<Long>()
    }

    override fun serve(session: IHTTPSession): Response {
        val remote = session.remoteIpAddress ?: ""
        val loopback = runCatching { InetAddress.getByName(remote).isLoopbackAddress }.getOrDefault(false)
        // A web page must never reach this server (DNS rebinding): browsers always send Origin.
        val origin = session.headers["origin"]
        if (origin != null && !origin.startsWith("http://127.0.0.1") && !origin.startsWith("http://localhost")) {
            return json(403, Mcp.rpcError(null, -32000, "Forbidden origin"))
        }
        val usbOn = AiAccess.state.value.usb
        val wifiOn = AiAccess.state.value.wifi
        if ((loopback && !usbOn && !wifiOn) || (!loopback && !wifiOn)) return json(403, Mcp.rpcError(null, -32000, "AI access is off on the $deviceNoun."))
        return when (session.uri) {
            "/pair" -> if (session.method == Method.POST) pair(session, loopback, remote) else plain(405)
            "/mcp" -> mcp(session, loopback)
            else -> plain(404)
        }
    }

    private fun readBody(session: IHTTPSession): ByteArray? {
        val len = session.headers["content-length"]?.toIntOrNull() ?: return ByteArray(0)
        if (len > MAX_BODY) return null
        val buf = ByteArray(len)
        var n = 0
        val input = session.inputStream
        while (n < len) { val r = input.read(buf, n, len - n); if (r < 0) break; n += r }
        return buf.copyOf(n)
    }

    private fun pair(session: IHTTPSession, loopback: Boolean, remote: String): Response {
        val body = runCatching { JSONObject(String(readBody(session) ?: ByteArray(0))) }.getOrNull()
            ?: return json(400, JSONObject().put("error", "Send JSON: {\"name\": \"...\"}"))
        val name = body.optString("name").filter { !it.isISOControl() }.trim().take(60).ifEmpty { "An AI program" }
        val askedWrite = body.optString("access", "write") != "read"
        val how: String
        val via: Via
        if (loopback) {
            if (!AiAccess.state.value.usb) return json(403, JSONObject().put("error", "Turn on \"Computer over USB\" in SZ Files › Settings › AI access."))
            val adb = Settings.Global.getInt(AppGraph.context.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1
            if (!adb) return json(403, JSONObject().put("error", "USB debugging is off on the $deviceNoun."))
            how = "From a computer connected by USB"; via = Via.USB
        } else {
            if (!WifiPairing.check(body.optString("code"))) return json(403, JSONObject().put("error", "Wrong or expired pairing code."))
            how = "From a device on this Wi-Fi ($remote)"; via = Via.WIFI
        }
        synchronized(pairTimes) {
            val now = System.currentTimeMillis()
            while (pairTimes.isNotEmpty() && now - pairTimes.first() > 3_600_000) pairTimes.removeFirst()
            if (pairTimes.size >= 10) return json(429, JSONObject().put("error", "Too many requests; try again later."))
            if (!pairing.compareAndSet(false, true)) return json(429, JSONObject().put("error", "The $deviceNoun is already asking about another app."))
            pairTimes.addLast(now)
        }
        try {
            val req = ApprovalRequest(
                id = b64url(randomBytes(9)), name = name, nameChecked = false, how = how,
                askedWrite = askedWrite, initialWrite = false,
            )
            val d = runBlocking { Approvals.ask(req) } ?: return json(403, JSONObject().put("error", "Not allowed on the $deviceNoun."))
            val token = b64url(randomBytes(32))
            Store.add(Grant(
                id = b64url(randomBytes(16)), via = via, name = name, tokenHash = sha256Hex(token.toByteArray()),
                write = d.write, folders = d.folders, expires = Approvals.expiryFor(d),
            ))
            AiAccess.announceAllowed(name, d.write)
            val host = if (loopback) "127.0.0.1" else (WifiPairing.address() ?: "127.0.0.1")
            return json(200, JSONObject().put("token", token).put("url", "http://$host:$PORT/mcp"))
        } finally {
            pairing.set(false)
        }
    }

    private fun mcp(session: IHTTPSession, loopback: Boolean): Response {
        val auth = session.headers["authorization"].orEmpty()
        val token = if (auth.startsWith("Bearer ", ignoreCase = true)) auth.substring(7).trim() else ""
        val grant = if (token.isEmpty()) null else Store.byToken(token)
        if (grant == null || (grant.via == Via.USB && !loopback) || (grant.via == Via.WIFI && loopback) ||
            grant.via == Via.REMOTE || grant.via == Via.DEVICE) {
            return json(401, Mcp.rpcError(null, -32001, "Not paired with this $deviceNoun: run tools/szfiles-mcp again.")).apply {
                addHeader("WWW-Authenticate", "Bearer")
            }
        }
        val body = if (session.method == Method.POST) readBody(session) ?: return json(413, Mcp.rpcError(null, -32000, "Too large")) else null
        val answer = runBlocking { Mcp.http(session.method.name, session.headers, body, grant.id) }
        return toResponse(answer)
    }

    private fun toResponse(a: HttpAnswer): Response =
        newFixedLengthResponse(StatusCode(a.status), a.contentType, ByteArrayInputStream(a.body), a.body.size.toLong())

    private fun json(status: Int, o: JSONObject) = toResponse(HttpAnswer.json(status, o))
    private fun plain(status: Int) = toResponse(HttpAnswer.empty(status))

    private class StatusCode(private val code: Int) : Response.IStatus {
        override fun getRequestStatus() = code
        override fun getDescription() = "$code ${Response.Status.lookup(code)?.description?.substringAfter(' ') ?: ""}".trim()
    }
}

/** Same Wi-Fi pairing: a 6-digit code valid 5 minutes; 5 wrong tries make a new one. */
object WifiPairing {
    private const val VALID_MS = 5 * 60_000L
    private val _code = MutableStateFlow("")
    val code: StateFlow<String> = _code
    private var created = 0L
    private var wrong = 0

    @Synchronized
    fun refresh() {
        _code.value = (100000 + java.security.SecureRandom().nextInt(900000)).toString()
        created = System.currentTimeMillis(); wrong = 0
    }

    /** Keeps the shown code fresh; call from the settings page every few seconds. */
    @Synchronized
    fun current(): String {
        if (_code.value.isEmpty() || System.currentTimeMillis() - created > VALID_MS) refresh()
        return _code.value
    }

    @Synchronized
    fun check(given: String): Boolean {
        if (_code.value.isEmpty() || System.currentTimeMillis() - created > VALID_MS) return false
        if (given == _code.value) { refresh(); return true }
        if (++wrong >= 5) refresh()
        return false
    }

    /** This phone's address on Wi-Fi, if it has one. */
    fun address(): String? {
        val cm = AppGraph.context.getSystemService(android.net.ConnectivityManager::class.java) ?: return null
        @Suppress("DEPRECATION")
        for (n in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(n) ?: continue
            if (!caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) continue
            val lp = cm.getLinkProperties(n) ?: continue
            lp.linkAddresses.map { it.address }.firstOrNull { it is java.net.Inet4Address }?.let { return it.hostAddress }
        }
        return null
    }
}
