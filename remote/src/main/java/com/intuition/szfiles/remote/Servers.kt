package com.intuition.szfiles.remote

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class ServerType(val label: String) {
    SFTP("SFTP"), SMB("SMB"), WEBDAV("WebDAV"), FTP("FTP"), FTPS("FTPS"), NEXTCLOUD("Nextcloud");

    val isDav: Boolean get() = this == WEBDAV || this == NEXTCLOUD
}

/**
 * A server people connect to. [path] is the folder opened first (SFTP, FTP, SMB: `/share/...`); for WebDAV and
 * Nextcloud it is the server folder that is the top of the location (e.g. `/remote.php/dav/files/mei`), and paths
 * under the location are relative to it.
 */
data class Server(
    val id: String,
    val type: ServerType,
    val host: String,
    /** 0 = the protocol's default. */
    val port: Int = 0,
    val user: String = "",
    val path: String = "/",
    val name: String = "",
    /** WebDAV/Nextcloud: https. */
    val secure: Boolean = true,
    val password: String? = null,
    /** SFTP private key (file content); [password] is then its passphrase. */
    val privateKey: String? = null,
    val keyName: String? = null,
    /** Saved across restarts; false = for this session only. */
    val remember: Boolean = true,
) {
    val scheme: String
        get() = when (type) {
            ServerType.SFTP -> Schemes.SFTP
            ServerType.FTP -> Schemes.FTP
            ServerType.FTPS -> Schemes.FTPS
            ServerType.SMB -> Schemes.SMB
            ServerType.WEBDAV, ServerType.NEXTCLOUD -> if (secure) Schemes.DAVS else Schemes.WEBDAV
        }

    val defaultPort: Int
        get() = when (type) {
            ServerType.SFTP -> 22
            ServerType.FTP, ServerType.FTPS -> 21
            ServerType.SMB -> 445
            ServerType.WEBDAV, ServerType.NEXTCLOUD -> if (secure) 443 else 80
        }

    val effectivePort: Int get() = if (port > 0) port else defaultPort

    val authority: String
        get() = buildString {
            if (user.isNotEmpty()) append(user).append('@')
            append(host)
            if (port > 0 && port != defaultPort) append(':').append(port)
        }

    val root: VPath get() = VPath(scheme, authority, "/")

    /** Where opening the server goes. */
    val start: VPath get() = if (type.isDav) root else VPath(scheme, authority, VPath.normalize(path))

    val label: String get() = name.ifBlank { host }

    /** `sftp://mei@nas.local/home/mei`, as people would type it (never with a password). */
    val address: String
        get() = when {
            type == ServerType.NEXTCLOUD -> (if (secure) "https://" else "http://") + authority + path.substringBefore("/remote.php")
            type.isDav -> (if (secure) "https://" else "http://") + authority + (if (path == "/") "" else path)
            else -> "$scheme://$authority" + (if (path == "/") "" else path)
        }

    /** Key for connection pools: one per scheme and authority. */
    val key: String get() = "$scheme://$authority"

    val davBase: String get() = if (type.isDav) VPath.normalize(path) else "/"
}

/** Splits `user@host:port` (the user may itself contain `@`, e.g. a Nextcloud e-mail login). */
data class Authority(val user: String, val host: String, val port: Int) {
    companion object {
        fun parse(a: String): Authority {
            val at = a.lastIndexOf('@')
            val user = if (at >= 0) a.substring(0, at) else ""
            val hp = if (at >= 0) a.substring(at + 1) else a
            val colon = hp.lastIndexOf(':')
            return if (colon > 0 && hp.substring(colon + 1).all { it.isDigit() } && colon < hp.length - 1) {
                Authority(user, hp.substring(0, colon), hp.substring(colon + 1).toInt())
            } else Authority(user, hp, 0)
        }
    }
}

/** Saved servers. Secrets (passwords, keys) are encrypted with a key kept in the Android Keystore. */
object ServerStore {
    private val _servers = MutableStateFlow<List<Server>>(emptyList())
    val servers: StateFlow<List<Server>> = _servers
    private val loaded = CompletableDeferred<Unit>()
    private val file: File get() = File(AppGraph.context.filesDir, "remote/servers.json")

    fun load() {
        try {
            val f = file
            if (f.exists()) {
                val arr = JSONArray(f.readText())
                _servers.value = (0 until arr.length()).mapNotNull { runCatching { fromJson(arr.getJSONObject(it)) }.getOrNull() }
            }
        } catch (_: Throwable) {
        } finally {
            loaded.complete(Unit)
        }
    }

    suspend fun awaitLoaded() = loaded.await()

    fun get(id: String): Server? = _servers.value.firstOrNull { it.id == id }

    /** Adds or replaces [s] (by id); saved to disk when [Server.remember] and [save]. */
    fun put(s: Server, save: Boolean = true) {
        _servers.update { list -> if (list.any { it.id == s.id }) list.map { if (it.id == s.id) s else it } else list + s }
        if (save) persist()
    }

    fun remove(id: String) {
        _servers.update { list -> list.filterNot { it.id == id } }
        persist()
    }

    /** The server serving [path]: same scheme, host, port and user (or the only one for that host if none given). */
    fun find(path: VPath): Server? {
        val a = Authority.parse(path.authority)
        val same = _servers.value.filter {
            it.scheme == path.scheme && it.host.equals(a.host, ignoreCase = true) &&
                it.effectivePort == (if (a.port > 0) a.port else it.defaultPort)
        }
        return same.firstOrNull { it.user == a.user && it.authority == path.authority }
            ?: same.firstOrNull { it.user == a.user }
            ?: if (a.user.isEmpty()) same.singleOrNull() else null
    }

    @Synchronized
    private fun persist() {
        val arr = JSONArray()
        for (s in _servers.value) if (s.remember) arr.put(toJson(s))
        val f = file
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(f)
    }

    private fun toJson(s: Server) = JSONObject().apply {
        put("id", s.id); put("type", s.type.name); put("host", s.host); put("port", s.port); put("user", s.user)
        put("path", s.path); put("name", s.name); put("secure", s.secure); s.keyName?.let { put("keyName", it) }
        val secret = JSONObject()
        s.password?.let { secret.put("password", it) }
        s.privateKey?.let { secret.put("privateKey", it) }
        if (secret.length() > 0) put("secret", Secrets.encrypt(secret.toString()))
    }

    private fun fromJson(o: JSONObject): Server {
        val secret = o.optString("secret").takeIf { it.isNotEmpty() }?.let { runCatching { JSONObject(Secrets.decrypt(it)) }.getOrNull() }
        return Server(
            id = o.getString("id"), type = ServerType.valueOf(o.getString("type")), host = o.getString("host"),
            port = o.optInt("port"), user = o.optString("user"), path = o.optString("path", "/"),
            name = o.optString("name"), secure = o.optBoolean("secure", true),
            password = secret?.optString("password")?.takeIf { secret.has("password") },
            privateKey = secret?.optString("privateKey")?.takeIf { secret.has("privateKey") },
            keyName = o.optString("keyName").takeIf { it.isNotEmpty() }, remember = true,
        )
    }
}

/** AES-GCM with a key that never leaves the Android Keystore. */
object Secrets {
    private const val ALIAS = "szfiles.remote.secrets"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val ct = c.doFinal(plain.toByteArray())
        return b64(c.iv) + ":" + b64(ct)
    }

    fun decrypt(s: String): String {
        val (iv, ct) = s.split(':').let { unb64(it[0]) to unb64(it[1]) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
        return String(c.doFinal(ct))
    }

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String) = Base64.decode(s, Base64.NO_WRAP)
}

/** Fingerprints of SSH host keys and TLS certificates people trusted, by `ssh:host:port` / `tls:host:port`. */
object KnownHosts {
    private val file: File get() = File(AppGraph.context.filesDir, "remote/known_hosts.json")
    private var map: MutableMap<String, String>? = null

    @Synchronized
    private fun all(): MutableMap<String, String> = map ?: run {
        val m = HashMap<String, String>()
        runCatching { val o = JSONObject(file.readText()); for (k in o.keys()) m[k] = o.getString(k) }
        m.also { map = it }
    }

    @Synchronized
    fun get(id: String): String? = all()[id]

    @Synchronized
    fun put(id: String, fingerprint: String) {
        all()[id] = fingerprint; save()
    }

    /** Forgets every key and certificate of [host]:[port]. */
    @Synchronized
    fun forget(host: String, port: Int) {
        all().keys.removeAll { it.endsWith(":${host.lowercase()}:$port") }; save()
    }

    private fun save() {
        file.parentFile?.mkdirs()
        file.writeText(JSONObject(all() as Map<*, *>).toString())
    }

    fun id(kind: String, host: String, port: Int) = "$kind:${host.lowercase()}:$port"
}
