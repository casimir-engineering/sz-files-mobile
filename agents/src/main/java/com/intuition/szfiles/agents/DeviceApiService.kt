package com.intuition.szfiles.agents

import com.intuition.szfiles.core.ui.deviceNoun
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import com.intuition.szfiles.core.AppGraph
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * Apps on this phone: bind with action `com.intuition.szfiles.AI_ACCESS`, send a [Message] with `what = 1` and
 * `data.getString("request")` = one MCP JSON-RPC message (or batch), `replyTo` set; the answer comes back with
 * `what = 2` and `data.getString("response")` (absent for notifications). The caller is identified by its uid's
 * package and signing certificate; an unknown app raises the approval sheet first.
 */
class DeviceApiService : Service() {
    private lateinit var thread: HandlerThread
    private lateinit var messenger: Messenger
    private val locks = ConcurrentHashMap<String, Mutex>()

    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        AiAccess.start(this)
        thread = HandlerThread("ai-access-device").apply { start() }
        messenger = Messenger(object : Handler(thread.looper) {
            override fun handleMessage(msg: Message) {
                if (msg.what != 1) return
                val uid = msg.sendingUid
                val reply = msg.replyTo ?: return
                val request = msg.data?.getString("request") ?: return
                AppGraph.scope.launch { answer(uid, reply, request) }
            }
        })
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        thread.quitSafely()
        super.onDestroy()
    }

    private suspend fun answer(uid: Int, reply: Messenger, request: String) {
        fun send(response: String?) {
            val m = Message.obtain(null, 2)
            m.data = Bundle().apply { response?.let { putString("response", it) } }
            runCatching { reply.send(m) }
        }
        if (!AppGraph.settings.flow(AgentSettings.device).first()) {
            send(Mcp.rpcError(null, -32001, "SZ Files does not take requests from apps on this $deviceNoun right now.").toString())
            return
        }
        val pm = packageManager
        val pkg = pm.getPackagesForUid(uid)?.firstOrNull() ?: return send(Mcp.rpcError(null, -32001, "Unknown app").toString())
        val cert = certOf(pkg) ?: return send(Mcp.rpcError(null, -32001, "Unknown app").toString())
        val grant = locks.getOrPut(pkg) { Mutex() }.withLock {
            Store.grants.value.firstOrNull { it.via == Via.DEVICE && it.packageName == pkg && it.certSha256 == cert && !it.expired }
                ?: run {
                    val label = appLabel(pkg)
                    val d = Approvals.ask(ApprovalRequest(
                        id = b64url(randomBytes(9)), name = label, nameChecked = true,
                        how = "From an app on this $deviceNoun: $label ($pkg)", packageName = pkg,
                    )) ?: return@withLock null
                    Grant(id = b64url(randomBytes(16)), via = Via.DEVICE, name = label, packageName = pkg, certSha256 = cert,
                        write = d.write, folders = d.folders, expires = Approvals.expiryFor(d)).also {
                        Store.add(it); AiAccess.announceAllowed(label, d.write)
                    }
                }
        } ?: return send(Mcp.rpcError(null, -32001, "Not allowed on the $deviceNoun.").toString())
        val out = runCatching { Mcp.handleText(request, grant.id) }.getOrElse { Mcp.rpcError(null, -32700, "Parse error") }
        send(out?.toString())
    }

    private fun certOf(pkg: String): String? = runCatching {
        val info = packageManager.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
        val si = info.signingInfo!!
        // Several signers: the first; otherwise the current certificate (last in the rotation history).
        val cert = if (si.hasMultipleSigners()) si.apkContentsSigners.first() else si.signingCertificateHistory.last()
        sha256Hex(cert.toByteArray())
    }.getOrNull()
}
