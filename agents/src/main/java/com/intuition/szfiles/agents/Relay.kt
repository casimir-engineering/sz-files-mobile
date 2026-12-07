package com.intuition.szfiles.agents

import android.net.ConnectivityManager
import android.net.Network
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import com.intuition.szfiles.core.AppGraph
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * The phone's side of the relay (docs/AI-ACCESS.md § 5): one WebSocket, a Keystore P-256 device key, approvals
 * relayed to the sheet, MCP requests fed to [Mcp] with the grant as the caller.
 */
object Relay {
    private const val TAG = "Relay"
    const val BASE = "https://files-ai.meerkat.orgabots.com"
    private const val WS = "wss://files-ai.meerkat.orgabots.com/v1/phone"
    private const val ALIAS = "szfiles-relay-device"
    private const val CHUNK = 1024 * 1024
    private val BACKOFF = longArrayOf(1_000, 2_000, 5_000, 10_000, 30_000)

    private val client = OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).build()
    private var ws: WebSocket? = null
    private var wanted = false
    private var attempt = 0
    private var retry: Job? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    private val _online = MutableStateFlow(false)
    val online: StateFlow<Boolean> = _online

    private val inflight = ConcurrentHashMap<String, Job>()
    /** Approvals being shown, and answers already given (re-sent after a reconnect). */
    private val asking = ConcurrentHashMap<String, Boolean>()
    private val answered = ConcurrentHashMap<String, JSONObject>()

    // ---- Device key ------------------------------------------------------------------------------------------

    private val keyStore by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }

    private fun ensureKey() {
        if (keyStore.containsAlias(ALIAS)) return
        val g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
        g.initialize(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .build())
        g.generateKeyPair()
    }

    private val spki: ByteArray by lazy { ensureKey(); keyStore.getCertificate(ALIAS).publicKey.encoded }

    /** This phone's id at the relay; part of every connector URL. */
    val deviceId: String by lazy { base32(sha256(spki)).take(20) }

    fun connectorUrl(connectorId: String) = "$BASE/$deviceId/$connectorId"

    /** A new connector id: 16 characters a-z2-7 (80 random bits). */
    fun newConnectorId(): String = base32(randomBytes(10)).take(16)

    // ---- Socket ----------------------------------------------------------------------------------------------

    @Synchronized
    fun start() {
        if (wanted) return
        wanted = true
        attempt = 0
        connect()
        val cm = AppGraph.context.getSystemService(ConnectivityManager::class.java)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { reconnectNow() }
        }
        netCallback = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }
    }

    @Synchronized
    fun stop() {
        if (!wanted) return
        wanted = false
        retry?.cancel()
        ws?.close(1000, "off"); ws = null
        _online.value = false
        netCallback?.let { cb -> runCatching { AppGraph.context.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(cb) } }
        netCallback = null
        inflight.values.forEach { it.cancel() }; inflight.clear()
    }

    @Synchronized
    private fun reconnectNow() {
        if (!wanted || _online.value) return
        retry?.cancel(); attempt = 0
        ws?.cancel(); ws = null
        connect()
    }

    @Synchronized
    private fun connect() {
        if (!wanted || ws != null) return
        ws = client.newWebSocket(Request.Builder().url(WS).build(), Listener())
    }

    @Synchronized
    private fun scheduleRetry(socket: WebSocket) {
        if (ws !== socket) return
        ws = null
        _online.value = false
        inflight.values.forEach { it.cancel() }; inflight.clear()
        if (!wanted) return
        val base = BACKOFF[minOf(attempt, BACKOFF.size - 1)]
        attempt++
        retry?.cancel()
        retry = AppGraph.scope.launch {
            delay(base + (Math.random() * base * 0.2).toLong())
            connect()
        }
    }

    private fun send(o: JSONObject): Boolean = ws?.send(o.toString()) ?: false

    fun revoke(grantId: String) {
        send(JSONObject().put("t", "revoke").put("grant", grantId))
    }

    private fun remoteGrantIds() = JSONArray(Store.grants.value.filter { it.via == Via.REMOTE && !it.expired }.map { it.id })

    private class Listener : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            if (webSocket !== ws) return
            val m = runCatching { JSONObject(text) }.getOrNull() ?: return
            when (m.optString("t")) {
                "challenge" -> {
                    val sig = Signature.getInstance("SHA256withECDSA").run {
                        initSign(keyStore.getKey(ALIAS, null) as PrivateKey)
                        update(("szfiles-relay-hello-v1\n" + m.getString("nonce")).toByteArray())
                        sign()
                    }
                    webSocket.send(JSONObject().put("t", "hello").put("key", b64url(spki)).put("sig", b64url(sig))
                        .put("app", "SZ Files").put("grants", remoteGrantIds()).toString())
                }
                "welcome" -> {
                    if (m.optString("device") != deviceId) { webSocket.close(1000, "wrong device"); return }
                    attempt = 0
                    _online.value = true
                }
                "approve" -> onApprove(m)
                "approve.cancel" -> Approvals.cancel(m.optString("id"))
                "req" -> onRequest(m)
                "cancel" -> inflight.remove(m.optString("id"))?.cancel()
                "grant.active" -> Store.grant(m.optString("grant"))?.let { Store.logUse(it.id, null, emptyList()) }
                "grant.revoked" -> Store.remove(m.optString("grant"))
                else -> {}
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = scheduleRetry(webSocket)
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            Log.i(TAG, "socket: ${t.message}")
            scheduleRetry(webSocket)
        }
    }

    private fun onApprove(m: JSONObject) {
        val pid = m.optString("id")
        answered[pid]?.let { send(it); return }
        if (asking.putIfAbsent(pid, true) != null) return
        val cid = m.optString("connector")
        val connector = Store.connectors.value.firstOrNull { it.id == cid }
        if (connector == null) { answer(pid, JSONObject().put("t", "approve.answer").put("id", pid).put("allow", false)); return }
        val c = m.optJSONObject("client") ?: JSONObject()
        val name = c.optString("name").takeIf { !c.isNull("name") && it.isNotBlank() }?.filter { !it.isISOControl() }?.take(60)
        val host = c.optString("metadataHost").takeIf { !c.isNull("metadataHost") && it.isNotBlank() }
        val redirectHost = c.optString("redirectHost")
        val local = c.optBoolean("redirectIsLocal", false)
        val shown = name ?: "An AI app"
        val how = buildString {
            append(if (host != null) "From the internet, through $host" else "From the internet")
            if (connector.label != "Other" && !shown.contains(connector.label, ignoreCase = true)) {
                append(", using the link you made for ${connector.label}")
            }
            if (!local && redirectHost.isNotEmpty() && host != null && !redirectHost.endsWith(host)) append(", then returns to $redirectHost")
        }
        val req = ApprovalRequest(
            id = pid, name = shown, nameChecked = host != null, how = how,
            warning = if (local) "Allow only if you started this on your computer just now." else null,
            askedWrite = true, initialWrite = false,
        )
        AppGraph.scope.launch {
            val d = Approvals.ask(req)
            val out = JSONObject().put("t", "approve.answer").put("id", pid)
            if (d == null) out.put("allow", false)
            else {
                val g = Grant(id = b64url(randomBytes(16)), via = Via.REMOTE, name = shown, verifiedHost = host,
                    connectorId = cid, write = d.write, folders = d.folders, expires = Approvals.expiryFor(d))
                Store.add(g) // saved before answering Allow
                AiAccess.announceAllowed(shown, d.write)
                out.put("allow", true).put("grant", g.id)
            }
            answer(pid, out)
        }
    }

    private fun answer(pid: String, out: JSONObject) {
        answered[pid] = out
        asking.remove(pid)
        send(out)
        AppGraph.scope.launch { delay(10 * 60_000); answered.remove(pid) }
    }

    private fun onRequest(m: JSONObject) {
        val id = m.optString("id")
        val grantId = m.optString("grant")
        val g = Store.grant(grantId)
        if (g == null || g.via != Via.REMOTE || g.connectorId != m.optString("connector")) {
            send(JSONObject().put("t", "res").put("id", id).put("status", 403).put("headers", JSONObject()).put("body", ""))
            revoke(grantId)
            return
        }
        val headers = HashMap<String, String>()
        m.optJSONObject("headers")?.let { h -> h.keys().forEach { k -> headers[k.lowercase()] = h.optString(k) } }
        val body = m.optString("body").takeIf { it.isNotEmpty() }?.let { Base64.decode(it, Base64.DEFAULT) }
        inflight[id] = AppGraph.scope.launch {
            try {
                val a = Mcp.http(m.optString("method", "POST"), headers, body, g.id)
                val h = JSONObject()
                a.contentType?.let { h.put("content-type", it) }
                if (a.body.size <= CHUNK) {
                    send(JSONObject().put("t", "res").put("id", id).put("status", a.status).put("headers", h)
                        .put("body", Base64.encodeToString(a.body, Base64.NO_WRAP)))
                } else {
                    send(JSONObject().put("t", "res").put("id", id).put("status", a.status).put("headers", h))
                    var off = 0
                    while (off < a.body.size) {
                        val n = minOf(CHUNK, a.body.size - off)
                        send(JSONObject().put("t", "data").put("id", id).put("data", Base64.encodeToString(a.body, off, n, Base64.NO_WRAP)))
                        off += n
                    }
                    send(JSONObject().put("t", "end").put("id", id))
                }
            } finally {
                inflight.remove(id)
            }
        }
    }
}
