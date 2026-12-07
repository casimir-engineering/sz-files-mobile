package com.intuition.szfiles.agents

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.vfs.VPath
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Which connection kinds the person turned on. */
data class Kinds(val usb: Boolean = false, val wifi: Boolean = false, val remote: Boolean = false, val device: Boolean = false) {
    /** Whether the phone must stay reachable in the background (foreground service). */
    val needsService: Boolean get() = usb || wifi || (remote && Store.connectors.value.isNotEmpty())
}

/** Starts and stops the local server, the relay socket and the foreground service to match the settings. */
object AiAccess {
    private const val TAG = "AiAccess"
    private val _state = MutableStateFlow(Kinds())
    val state: StateFlow<Kinds> = _state

    /** Grants used in the last 90 seconds: "connected" for the notification. */
    private val _connected = MutableStateFlow<List<Grant>>(emptyList())
    val connected: StateFlow<List<Grant>> = _connected

    private var started = false
    private var server: LocalServer? = null
    private var wifiCallback: ConnectivityManager.NetworkCallback? = null

    @Synchronized
    fun start(context: Context) {
        if (started) return
        started = true
        Store.init(context)
        val s = AppGraph.settings
        AppGraph.scope.launch {
            combine(
                s.flow(AgentSettings.usb), s.flow(AgentSettings.wifi), s.flow(AgentSettings.remote),
                s.flow(AgentSettings.device), Store.connectors,
            ) { usb, wifi, remote, device, _ -> Kinds(usb, wifi, remote, device) }
                .collect { apply(it) }
        }
        AppGraph.scope.launch {
            while (isActive) {
                for (g in Store.dropExpired()) if (g.via == Via.REMOTE) Relay.revoke(g.id)
                val now = System.currentTimeMillis()
                val c = Store.grants.value.filter { now - it.lastUse < 90_000 }
                if (c.map { it.id to it.write } != _connected.value.map { it.id to it.write }) _connected.value = c
                delay(5_000)
            }
        }
    }

    @Synchronized
    private fun apply(k: Kinds) {
        val old = _state.value
        _state.value = k
        val ctx = AppGraph.context
        // Local server: loopback only, or every interface when Same Wi-Fi is on.
        val wantServer = k.usb || k.wifi
        if (!wantServer || server?.let { (k.wifi) != (old.wifi) } == true) {
            server?.stop(); server = null
        }
        if (wantServer && server == null) {
            server = LocalServer(allInterfaces = k.wifi).also {
                runCatching { it.start(30_000, true) }.onFailure { e -> Log.e(TAG, "server", e) }
            }
        }
        if (k.wifi) watchWifi(ctx) else unwatchWifi(ctx)
        if (k.wifi && !old.wifi) WifiPairing.refresh()
        if (k.remote && Store.connectors.value.isNotEmpty()) Relay.start() else Relay.stop()
        if (k.needsService) {
            runCatching { ctx.startForegroundService(Intent(ctx, AiAccessService::class.java)) }
                .onFailure { Log.w(TAG, "foreground service", it) }
        } else {
            ctx.stopService(Intent(ctx, AiAccessService::class.java))
        }
    }

    /** "Stop" in the notification: every connection kind off; approvals stay for next time. */
    fun turnAllOff() {
        AppGraph.scope.launch {
            AppGraph.settings.edit {
                it[AgentSettings.usb.key] = false; it[AgentSettings.wifi.key] = false
                it[AgentSettings.remote.key] = false; it[AgentSettings.device.key] = false
            }
        }
    }

    /** Removes an app's access at once: its token fails, its relay grant is deleted. */
    fun revoke(g: Grant) {
        Store.remove(g.id)
        if (g.via == Via.REMOTE) Relay.revoke(g.id)
    }

    fun announceAllowed(name: String, write: Boolean) {
        Approvals.messages.tryEmit("$name can now ${if (write) "see and change" else "see"} your files" to true)
    }

    // Same Wi-Fi turns itself off when the phone leaves that network.
    private fun watchWifi(ctx: Context) {
        if (wifiCallback != null) return
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                AppGraph.scope.launch { AppGraph.settings.set(AgentSettings.wifi, false) }
            }
        }
        wifiCallback = cb
        runCatching {
            cm.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), cb)
        }
    }

    private fun unwatchWifi(ctx: Context) {
        val cb = wifiCallback ?: return
        wifiCallback = null
        runCatching { ctx.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(cb) }
    }
}

/** Asks the app shell to show a path (open_on_screen). */
object UiBridge {
    val opens = MutableSharedFlow<VPath>(extraBufferCapacity = 4)

    fun open(p: VPath) {
        opens.tryEmit(p)
        val ctx = AppGraph.context
        ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.let {
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            runCatching { ctx.startActivity(it) }
        }
    }
}

object Notifications {
    const val SERVICE = "ai_access"
    const val REQUESTS = "ai_requests"
    const val SERVICE_ID = 4710

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(SERVICE, "AI access", NotificationManager.IMPORTANCE_LOW).apply {
            setShowBadge(false); setSound(null, null)
        })
        nm.createNotificationChannel(NotificationChannel(REQUESTS, "AI apps asking for access", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null) // no sound of any kind; the heads-up banner is enough
        })
    }

    fun service(ctx: Context, connected: List<Grant>): android.app.Notification {
        val open = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
        val openPi = open?.let { PendingIntent.getActivity(ctx, 2, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
        val stopPi = PendingIntent.getBroadcast(ctx, 3, Intent(ctx, StopReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)
        val title = when {
            connected.isEmpty() -> "AI apps can reach your files"
            else -> {
                val first = connected.first()
                val who = if (connected.size == 1) first.name else "${first.name} and ${connected.size - 1} more"
                val canChange = connected.any { it.write }
                "$who can ${if (canChange) "see and change" else "see"} your files"
            }
        }
        return NotificationCompat.Builder(ctx, SERVICE)
            .setSmallIcon(R.drawable.ic_ai_access)
            .setContentTitle(title)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openPi)
            .addAction(0, if (connected.isEmpty()) "Turn off" else "Stop", stopPi)
            .build()
    }
}

/** Keeps the process (server, relay socket) alive while a connection kind is on, with its notification. */
class AiAccessService : Service() {
    private var watch: Job? = null

    override fun onCreate() {
        super.onCreate()
        Notifications.ensureChannels(this)
        ServiceCompat.startForeground(this, Notifications.SERVICE_ID, Notifications.service(this, emptyList()),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
        AiAccess.start(this)
        watch = AppGraph.scope.launch {
            AiAccess.connected.collect { list ->
                val n = Notifications.service(this@AiAccessService, list)
                runCatching { getSystemService(NotificationManager::class.java).notify(Notifications.SERVICE_ID, n) }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!AiAccess.state.value.needsService && AiAccess.state.value != Kinds()) stopSelf()
        return START_STICKY
    }

    override fun onDestroy() {
        watch?.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

class StopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = AiAccess.turnAllOff()
}
