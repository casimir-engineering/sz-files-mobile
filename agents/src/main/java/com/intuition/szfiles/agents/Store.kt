package com.intuition.szfiles.agents

import android.content.Context
import android.util.Base64
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.settings.Setting
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom

/** Settings of this module (not secrets). Every connection kind is off until the person turns it on. */
object AgentSettings {
    val usb = Setting.bool("agents.usb", false)
    val wifi = Setting.bool("agents.wifi", false)
    val device = Setting.bool("agents.device", false)
    val remote = Setting.bool("agents.remote", false)
}

/** How an agent reaches the phone. */
enum class Via { USB, WIFI, REMOTE, DEVICE }

data class LogEntry(val time: Long, val tool: String, val paths: List<String>, val ok: Boolean = true)

/**
 * One approved AI app. Only the SHA-256 of a bearer token is kept. [folders] are VPath strings; empty = all files.
 * [expires] 0 = until the person removes it.
 */
data class Grant(
    val id: String,
    val via: Via,
    val name: String,
    val verifiedHost: String? = null,
    val connectorId: String? = null,
    val tokenHash: String? = null,
    val packageName: String? = null,
    val certSha256: String? = null,
    val write: Boolean = false,
    val folders: List<String> = emptyList(),
    val expires: Long = 0,
    val created: Long = System.currentTimeMillis(),
    val lastUse: Long = 0,
    val log: List<LogEntry> = emptyList(),
) {
    val expired: Boolean get() = expires != 0L && System.currentTimeMillis() > expires

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("via", via.name); put("name", name)
        verifiedHost?.let { put("verifiedHost", it) }
        connectorId?.let { put("connectorId", it) }
        tokenHash?.let { put("tokenHash", it) }
        packageName?.let { put("packageName", it) }
        certSha256?.let { put("certSha256", it) }
        put("write", write); put("folders", JSONArray(folders)); put("expires", expires)
        put("created", created); put("lastUse", lastUse)
        put("log", JSONArray(log.map { e -> JSONObject().put("t", e.time).put("tool", e.tool).put("paths", JSONArray(e.paths)).put("ok", e.ok) }))
    }

    companion object {
        fun fromJson(o: JSONObject) = Grant(
            id = o.getString("id"), via = Via.valueOf(o.getString("via")), name = o.getString("name"),
            verifiedHost = o.optString("verifiedHost").ifEmpty { null },
            connectorId = o.optString("connectorId").ifEmpty { null },
            tokenHash = o.optString("tokenHash").ifEmpty { null },
            packageName = o.optString("packageName").ifEmpty { null },
            certSha256 = o.optString("certSha256").ifEmpty { null },
            write = o.optBoolean("write"),
            folders = o.optJSONArray("folders")?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList(),
            expires = o.optLong("expires"), created = o.optLong("created"), lastUse = o.optLong("lastUse"),
            log = o.optJSONArray("log")?.let { a ->
                List(a.length()) { i ->
                    val e = a.getJSONObject(i)
                    LogEntry(e.getLong("t"), e.getString("tool"),
                        e.optJSONArray("paths")?.let { p -> List(p.length()) { p.getString(it) } } ?: emptyList(), e.optBoolean("ok", true))
                }
            } ?: emptyList(),
        )
    }
}

/** A link made on this phone for a remote AI app ("Claude", "ChatGPT", "Other"). */
data class Connector(val id: String, val label: String, val created: Long)

/** Grants and connectors, in one JSON file outside backups. */
object Store {
    private const val LOG_MAX = 200
    private lateinit var file: File
    private val _grants = MutableStateFlow<List<Grant>>(emptyList())
    val grants: StateFlow<List<Grant>> = _grants
    private val _connectors = MutableStateFlow<List<Connector>>(emptyList())
    val connectors: StateFlow<List<Connector>> = _connectors
    private var saveJob: Job? = null
    private val lock = Any()

    fun init(context: Context) {
        if (::file.isInitialized) return
        file = File(context.noBackupFilesDir, "agents/state.json")
        runCatching {
            val o = JSONObject(file.readText())
            val g = o.optJSONArray("grants") ?: JSONArray()
            _grants.value = List(g.length()) { Grant.fromJson(g.getJSONObject(it)) }.filter { !it.expired }
            val c = o.optJSONArray("connectors") ?: JSONArray()
            _connectors.value = List(c.length()) {
                val x = c.getJSONObject(it); Connector(x.getString("id"), x.getString("label"), x.getLong("created"))
            }
        }
    }

    fun grant(id: String): Grant? = _grants.value.firstOrNull { it.id == id }?.takeUnless { it.expired }
    fun byToken(token: String): Grant? {
        val h = sha256Hex(token.toByteArray())
        return _grants.value.firstOrNull { it.tokenHash == h }?.takeUnless { it.expired }
    }

    fun add(g: Grant) { update { it + g }; saveNow() }
    fun remove(id: String) { update { l -> l.filterNot { it.id == id } }; saveNow() }
    fun edit(id: String, f: (Grant) -> Grant) { update { l -> l.map { if (it.id == id) f(it) else it } }; saveNow() }

    /** Records one tool call; saved a little later so busy agents do not write the file on every call. */
    fun logUse(id: String, tool: String?, paths: List<String>, ok: Boolean = true) {
        val now = System.currentTimeMillis()
        update { l ->
            l.map { g ->
                if (g.id != id) g
                else g.copy(lastUse = now, log = if (tool == null) g.log else (listOf(LogEntry(now, tool, paths, ok)) + g.log).take(LOG_MAX))
            }
        }
        saveSoon()
    }

    fun addConnector(c: Connector) { synchronized(lock) { _connectors.value = _connectors.value + c }; saveNow() }
    fun removeConnector(id: String) { synchronized(lock) { _connectors.value = _connectors.value.filterNot { it.id == id } }; saveNow() }

    /** Drops grants whose time ran out ("This time"). Returns the ones dropped. */
    fun dropExpired(): List<Grant> {
        val gone = _grants.value.filter { it.expired }
        if (gone.isNotEmpty()) { update { l -> l.filterNot { it.expired } }; saveNow() }
        return gone
    }

    private fun update(f: (List<Grant>) -> List<Grant>) = synchronized(lock) { _grants.value = f(_grants.value) }

    private fun saveSoon() {
        if (saveJob?.isActive == true) return
        saveJob = AppGraph.scope.launch { delay(3000); saveNow() }
    }

    private fun saveNow() = synchronized(lock) {
        val o = JSONObject()
            .put("grants", JSONArray(_grants.value.map { it.toJson() }))
            .put("connectors", JSONArray(_connectors.value.map { JSONObject().put("id", it.id).put("label", it.label).put("created", it.created) }))
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "state.json.tmp")
        tmp.writeText(o.toString())
        tmp.renameTo(file)
    }
}

private val random = SecureRandom()

fun randomBytes(n: Int) = ByteArray(n).also { random.nextBytes(it) }
fun b64url(b: ByteArray): String = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)
fun sha256Hex(b: ByteArray): String = sha256(b).joinToString("") { "%02x".format(it) }

/** Lower-case RFC 4648 base32 without padding. */
fun base32(b: ByteArray): String {
    val alphabet = "abcdefghijklmnopqrstuvwxyz234567"
    val sb = StringBuilder()
    var buffer = 0; var bits = 0
    for (x in b) {
        buffer = (buffer shl 8) or (x.toInt() and 0xff); bits += 8
        while (bits >= 5) { sb.append(alphabet[(buffer shr (bits - 5)) and 31]); bits -= 5 }
    }
    if (bits > 0) sb.append(alphabet[(buffer shl (5 - bits)) and 31])
    return sb.toString()
}
