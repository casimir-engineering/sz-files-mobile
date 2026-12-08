package com.intuition.szfiles.friends

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.activity.ComponentActivity
import app.shenzhen.friends.embed.SZFriends
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.friends.FriendsException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The one connection SZ Files has to the embedded Friends core (friends-core, `SZFriends`), shared by the panel's
 * WebViews and the app's own screens: it says hello, routes each reply to whoever sent the intent and each snapshot
 * to whoever owns the subscription, as the Tauri plugin's host and router do (tauri/src/host.rs, router.rs).
 *
 * Owners: [HOST] (this app's Kotlin: the badge, the list for Send to a friend, shared folders) or a WebView's label.
 */
object FriendsHost : SZFriends.Listener {
    const val HOST = "host"
    private const val TAG = "SZFiles.Friends"
    const val LINK_SCHEME = "szfiles"

    /** What the panel implements (PROTOCOL.md § Capabilities), as Shenzhen 3D's Android build says it, plus `files.share`. */
    private val CAPABILITIES = listOf(
        "send.files", "mentions", "list.menu", "nearby.found", "files.again", "transfers.boost",
        "transfers.progress", "notifications.focus", "background.reachable", "files.share",
    )

    /**
     * This connection's capabilities: Locate on received files (`files.locate`, SZ Files shows them itself), and in a
     * guest (another app holds Friends here) `friends.guest` without Stay reachable, which is that app's.
     */
    private fun capabilities(): List<String> {
        val guest = runCatching { SZFriends.role() == "guest" }.getOrDefault(false)
        val locate = runCatching { com.shenzhen.friends.FriendsPlugin.showsFiles(AppGraph.context) }.getOrDefault(false)
        return CAPABILITIES.filter { !(guest && it == "background.reachable") } +
            listOfNotNull("files.locate".takeIf { locate }, "friends.guest".takeIf { guest })
    }

    /** Every received file offers Open: the app that opens it on this phone (Friends' openFile says when none does). */
    private val OPEN_FORMATS = listOf("*")

    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()

    private var attached = false
    private var started = false
    private var unavailable = false
    private var linkState = "idle"
    private var nextId = 2L
    private val pending = HashMap<String, Pending>()
    private val owners = HashMap<String, String>()
    private val held = ArrayDeque<Pair<String, JSONObject>>()
    private val windows = HashMap<String, (JSONObject) -> Unit>()
    private var welcome: JSONObject? = null
    private var badgeData: JSONObject? = null
    private var listSubscription: String? = null
    private var receivedSubscription: String? = null
    /** Received files the core offered to open: Open and Share… take only these. */
    private val offered = LinkedHashSet<String>()

    private val _ready = MutableStateFlow(false)
    /** The core answered hello and the app may send intents. */
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    private val _badge = MutableStateFlow<JSONObject?>(null)
    val badge: StateFlow<JSONObject?> = _badge.asStateFlow()

    private val _list = MutableStateFlow<JSONObject?>(null)
    /** The `list` view's data (PROTOCOL.md § Views, list), for Send to a friend and the left pane. */
    val list: StateFlow<JSONObject?> = _list.asStateFlow()

    /** Where a notification's tap or a share from another app asks to go: the panel (null = its list). */
    val pendingOpen = MutableStateFlow<OpenRequest?>(null)

    class OpenRequest(val conversationId: String?, val shared: Boolean = false)

    private class Pending(val owner: String, val kind: String, val fields: JSONObject, val done: CompletableDeferred<Routed>)
    class Routed(val reply: JSONObject, val snapshot: JSONObject?)

    // --- Start -------------------------------------------------------------------------------------------------

    /** From FriendsFeature.onStart: every SZ Files activity reaches Friends from its onCreate (SZFriends.attach). */
    fun install(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                if (activity !is ComponentActivity || !isLauncher(activity)) return
                runCatching { SZFriends.attach(activity) }.onFailure { Log.e(TAG, "attach", it) }
                attached = true
                // Show in folder on a received file: its folder here, in SZ Files.
                com.shenzhen.friends.FriendsPlugin.locate = ::locate
                takeIntent(activity.intent)
                activity.addOnNewIntentListener { takeIntent(it) }
            }
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    /** The app's navigator while a Friends page is on screen (FriendsPageView). */
    @Volatile var navigator: com.intuition.szfiles.core.feature.Navigator? = null

    /** Locate on a received file: its folder in a new tab, the file selected and in view (the app's SHOW_FILE). */
    private fun locate(path: String): Boolean {
        if (!File(path).isAbsolute) return false
        val context = AppGraph.context
        val intent = Intent(com.shenzhen.friends.FriendsPlugin.ACTION_SHOW_FILE).setPackage(context.packageName)
            .putExtra(com.shenzhen.friends.FriendsPlugin.EXTRA_PATH, path)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent) }.onFailure { Log.w(TAG, "locate", it) }.isSuccess
    }

    private fun isLauncher(activity: Activity): Boolean {
        val launch = activity.packageManager.getLaunchIntentForPackage(activity.packageName)?.component?.className
        return launch == null || launch == activity.javaClass.name
    }

    /** A notification's tap (`szfiles://friends[/conversation/<id>]`) or files shared with "Send to a friend". */
    private fun takeIntent(intent: Intent?) {
        intent ?: return
        val data = intent.data
        if (intent.action == Intent.ACTION_VIEW && data?.scheme == LINK_SCHEME && data.host == "friends") {
            val path = data.path.orEmpty()
            val id = path.removePrefix("/conversation/").takeIf { path.startsWith("/conversation/") && it.isNotEmpty() }
            pendingOpen.value = OpenRequest(id)
        } else if (intent.action?.endsWith(".SHARED") == true || intent.action?.contains("szfriends", true) == true) {
            pendingOpen.value = OpenRequest(null, shared = true)
        }
    }

    /** After the first frame (FriendsService): loads the library and starts the core; hello follows in onConnected. */
    fun start() {
        if (started) return
        if (!attached) {
            Log.w(TAG, "no activity attached: Friends waits")
            return
        }
        started = true
        val ok = runCatching {
            SZFriends.start(SZFriends.Config(appName = "SZ Files", linkScheme = LINK_SCHEME), this)
        }.onFailure { Log.e(TAG, "start", it) }.getOrDefault(false)
        if (!ok) onUnavailable()
        synchronized(lock) { if (linkState == "idle") linkState = "connecting" }
        announce()
    }

    // --- The connection ----------------------------------------------------------------------------------------

    override fun onConnected() {
        // Where Friends keeps its pictures and animals: the home app's folder when Friends lives in another app.
        runCatching { friendsDir = SZFriends.homeDir() }
        synchronized(lock) {
            connectionLost()
            linkState = "handshaking"
        }
        announce()
        val client = JSONObject()
            .put("app_id", AppGraph.context.packageName)
            .put("app_name", "SZ Files")
            .put("app_version", appVersion())
            .put("toolkit", "android")
            .put("reveal_in", "SZ Files")
            .put("pid", android.os.Process.myPid())
            .put("url_scheme", LINK_SCHEME)
        val hello = JSONObject()
            .put("type", "hello").put("id", "1")
            .put("protocol", JSONObject().put("major", 1).put("minor", 0).put("min_major", 1))
            .put("client", client)
            .put("embedded_helper", JSONObject.NULL)
            .put("capabilities", JSONArray(capabilities()))
            .put("open_formats", JSONArray(OPEN_FORMATS))
            .put("locale", "en")
        SZFriends.send(hello.toString())
    }

    override fun onUnavailable() {
        synchronized(lock) {
            unavailable = true
            linkState = "unavailable"
        }
        announce()
    }

    override fun onFrame(frame: String) {
        val json = runCatching { JSONObject(frame) }.getOrNull() ?: return
        when (json.optString("type")) {
            "welcome" -> {
                synchronized(lock) {
                    welcome = json
                    linkState = "ready"
                }
                _ready.value = true
                announce()
                hostSubscribe()
            }
            "reply" -> reply(json)
            "snapshot" -> snapshot(json)
            "goodbye" -> {
                synchronized(lock) { connectionLost(); linkState = "connecting" }
                announce()
            }
        }
    }

    /** The connection closed or a new one opened: subscriptions are void and waiting intents answer as lost. */
    private fun connectionLost() {
        _ready.value = false
        owners.clear()
        held.clear()
        welcome = null
        listSubscription = null
        receivedSubscription = null
        val lost = pending.toMap()
        pending.clear()
        for ((id, p) in lost) p.done.complete(Routed(error(id, "connection_lost", true), null))
        if (badgeData != null) {
            badgeData = null
            _badge.value = null
            deliverAll(JSONObject().put("kind", "badge").put("data", JSONObject.NULL))
        }
    }

    private fun hostSubscribe() {
        AppGraph.scope.launchIo {
            runCatching { request(HOST, "subscribe", JSONObject().put("view", "badge")) }
            runCatching {
                val routed = request(HOST, "subscribe", JSONObject().put("view", "list"))
                val sub = routed.reply.optJSONObject("result")?.optString("subscription")
                synchronized(lock) { listSubscription = sub }
                routed.snapshot?.let { _list.value = it.optJSONObject("data") }
            }
            // Files Friends received, so the index knows them as Friends' (ReceivedLog).
            if ("received.folder" in helperCapabilities()) runCatching {
                val routed = request(HOST, "subscribe", JSONObject().put("view", "received"))
                val sub = routed.reply.optJSONObject("result")?.optString("subscription")
                synchronized(lock) { receivedSubscription = sub }
                routed.snapshot?.let { ReceivedLog.take(it.optJSONObject("data")) }
            }
        }
    }

    // --- Intents -----------------------------------------------------------------------------------------------

    /** Sends one intent for [owner]; resolves with its reply (and, for a subscription, its first snapshot). */
    suspend fun request(owner: String, kind: String, fields: JSONObject = JSONObject()): Routed {
        val done = CompletableDeferred<Routed>()
        val id: String
        // Files go to Friends as paths it can read: when Friends lives in another app, they are handed to it first.
        val sending = if (kind == "send_files") prepared(fields) ?: return Routed(error(null, "file_unreadable", false), null)
        else fields
        synchronized(lock) {
            if (linkState != "ready") return Routed(error(null, "not_ready", true), null)
            id = (nextId++).toString()
            val frame = JSONObject(sending.toString()).put("type", kind).put("id", id)
            pending[id] = Pending(owner, kind, fields, done)
            if (!SZFriends.send(frame.toString())) {
                pending.remove(id)
                return Routed(error(null, "not_ready", true), null)
            }
        }
        return done.await()
    }

    /** `fields` with each file's path one Friends can read (SZFriends.prepareFiles); null when one cannot be handed over. */
    private suspend fun prepared(fields: JSONObject): JSONObject? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val copy = JSONObject(fields.toString())
        val files = copy.optJSONArray("files") ?: return@withContext copy
        val paths = (0 until files.length()).map { files.optJSONObject(it)?.optString("path").orEmpty() }
        val ready = runCatching { SZFriends.prepareFiles(paths) }.onFailure { Log.w(TAG, "files not handed to Friends", it) }
            .getOrNull() ?: return@withContext null
        ready.forEachIndexed { i, path -> files.optJSONObject(i)?.put("path", path) }
        copy
    }

    /** An intent from this app's Kotlin: its `result`, or [FriendsException] with the error's code. */
    suspend fun call(kind: String, fields: JSONObject = JSONObject(), timeoutMs: Long = 30_000): JSONObject {
        val routed = withTimeout(timeoutMs) { request(HOST, kind, fields) }
        val reply = routed.reply
        if (!reply.optBoolean("ok")) {
            val error = reply.optJSONObject("error")
            throw FriendsException(error?.optString("code") ?: "failed", error?.optString("message")?.takeIf { it.isNotEmpty() && it != "null" })
        }
        return reply.optJSONObject("result") ?: JSONObject()
    }

    private fun reply(frame: JSONObject) {
        val id = frame.optString("re").ifEmpty { return }
        val deliveries = ArrayList<() -> Unit>()
        val entry: Pending
        var snapshot: JSONObject? = null
        synchronized(lock) {
            entry = pending.remove(id) ?: return
            val subscription = frame.optJSONObject("result")?.optString("subscription")?.ifEmpty { null }
            if (frame.optBoolean("ok") && subscription != null && createsSubscription(entry.kind)) {
                owners[subscription] = entry.owner
                snapshot = takeHeld(subscription)
                if (entry.owner == HOST && snapshot?.optString("view") == "badge") {
                    val s = snapshot!!
                    deliveries += { badgeSnapshot(s) }
                    snapshot = null
                }
            }
            if (entry.kind == "unsubscribe") {
                val sub = entry.fields.optString("subscription")
                if (owners[sub] == entry.owner) owners.remove(sub)
            }
        }
        deliveries.forEach { it() }
        entry.done.complete(Routed(frame, snapshot))
    }

    private fun snapshot(frame: JSONObject) {
        offer(frame)
        val subscription = frame.optString("subscription").ifEmpty { return }
        val owner: String?
        synchronized(lock) {
            owner = owners[subscription]
            if (owner == null) {
                held.removeAll { it.first == subscription }
                if (held.size >= 64) held.removeFirst()
                held.addLast(subscription to frame)
                return
            }
        }
        when {
            owner == HOST && frame.optString("view") == "badge" -> badgeSnapshot(frame)
            owner == HOST -> when (subscription) {
                listSubscription -> _list.value = frame.optJSONObject("data")
                receivedSubscription -> ReceivedLog.take(frame.optJSONObject("data"))
            }
            else -> deliverTo(owner!!, JSONObject().put("kind", "snapshot").put("frame", frame))
        }
    }

    private fun takeHeld(subscription: String): JSONObject? {
        val i = held.indexOfFirst { it.first == subscription }
        return if (i < 0) null else held.removeAt(i).second
    }

    private fun badgeSnapshot(frame: JSONObject) {
        val data = frame.optJSONObject("data")
        synchronized(lock) { badgeData = data }
        _badge.value = data
        deliverAll(JSONObject().put("kind", "badge").put("data", data ?: JSONObject.NULL))
    }

    private fun createsSubscription(kind: String) = kind == "subscribe" || kind == "open_conversation"

    /** Paths of received files a snapshot offers (`open`, `show`), so Open and Share… act only on those. */
    private fun offer(frame: JSONObject) {
        fun walk(value: Any?, depth: Int) {
            if (depth > 12) return
            when (value) {
                is JSONObject -> {
                    val path = value.opt("path")
                    if (path is String && (path.startsWith("/") || path.startsWith("content://"))) {
                        synchronized(lock) {
                            offered.remove(path); offered.add(path)
                            if (offered.size > 4096) offered.remove(offered.first())
                        }
                    }
                    for (key in value.keys()) walk(value.opt(key), depth + 1)
                }
                is JSONArray -> for (i in 0 until value.length()) walk(value.opt(i), depth + 1)
            }
        }
        walk(frame.opt("data"), 0)
    }

    fun wasOffered(path: String) = synchronized(lock) { path in offered }

    // --- Windows (the panel's WebViews) -------------------------------------------------------------------------

    fun join(label: String, deliver: (JSONObject) -> Unit): JSONObject {
        synchronized(lock) { windows[label] = deliver }
        return status()
    }

    /** A WebView went away or reloaded: its subscriptions end and its waiting intents answer as lost. */
    fun forget(label: String) {
        val subscriptions: List<String>
        synchronized(lock) {
            if (windows.remove(label) == null) return
            subscriptions = owners.filterValues { it == label }.keys.toList()
            subscriptions.forEach { owners.remove(it) }
            val lost = pending.filterValues { it.owner == label }
            for ((id, p) in lost) {
                pending.remove(id)
                p.done.complete(Routed(error(id, "connection_lost", true), null))
            }
        }
        AppGraph.scope.launchIo {
            for (s in subscriptions) runCatching { request(HOST, "unsubscribe", JSONObject().put("subscription", s)) }
        }
    }

    fun status(): JSONObject = synchronized(lock) {
        val w = welcome
        JSONObject()
            .put("available", !unavailable)
            .put("enabled", true)
            .put("attached", started)
            .put("state", linkState)
            .put("text", when (linkState) {
                "connecting", "handshaking" -> "Starting Friends…"
                "unavailable" -> "Friends can't run on this device."
                else -> ""
            })
            .put("strings", w?.opt("strings") ?: JSONObject.NULL)
            .put("capabilities", w?.optJSONArray("capabilities") ?: JSONArray())
            .put("limits", w?.opt("limits") ?: JSONObject.NULL)
            .put("badge", badgeData ?: JSONObject.NULL)
    }

    fun helperCapabilities(): Set<String> = synchronized(lock) {
        val a = welcome?.optJSONArray("capabilities") ?: return emptySet()
        (0 until a.length()).map { a.optString(it) }.toSet()
    }

    private fun announce() = deliverAll(JSONObject().put("kind", "status").put("status", status()))

    private fun deliverAll(event: JSONObject) {
        val targets = synchronized(lock) { windows.values.toList() }
        main.post { targets.forEach { it(event) } }
    }

    private fun deliverTo(label: String, event: JSONObject) {
        val target = synchronized(lock) { windows[label] } ?: return
        main.post { target(event) }
    }

    private fun error(id: String?, code: String, retryable: Boolean) = JSONObject()
        .put("type", "reply").put("re", id ?: JSONObject.NULL).put("ok", false)
        .put("error", JSONObject().put("code", code).put("message", JSONObject.NULL)
            .put("retryable", retryable).put("details", JSONObject()))

    private fun appVersion(): String = runCatching {
        val ctx = AppGraph.context
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "0"
    }.getOrDefault("0")

    // --- Places ------------------------------------------------------------------------------------------------

    @Volatile private var friendsDir: String? = null

    /**
     * Friends' folder (the store, thumbnails, pictures, the animal set): this app's noBackupFilesDir, or the home
     * app's when Friends lives in another app on this phone (read through SZFriends.read then).
     */
    val home: File get() = File(friendsDir ?: AppGraph.context.noBackupFilesDir.absolutePath)

    /** Where files picked or staged for sending go, each in a new private folder of this app (as the plugin stages them). */
    fun newOutgoingFolder(): File {
        val bytes = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
        val dir = File(AppGraph.context.noBackupFilesDir, "Friends/Outgoing/" + bytes.joinToString("") { "%02x".format(it) })
        dir.mkdirs()
        return dir
    }
}

internal fun kotlinx.coroutines.CoroutineScope.launchIo(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) =
    launch(kotlinx.coroutines.Dispatchers.IO, block = block)
