package com.intuition.szfiles.remote

import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath

/** Server addresses as people type them: `sftp://mei@nas.local:2222/home`, `https://cloud.example.com`, `\\pc\share`. */
object Addresses {
    data class Parsed(
        val type: ServerType?,
        val secure: Boolean,
        val user: String,
        val host: String,
        val port: Int,
        val path: String,
    )

    /** Reads [text]; [hint] is the type chosen on screen, used when the text has no prefix or for http(s). */
    fun parse(text: String, hint: ServerType?): Parsed? {
        var t = text.trim()
        if (t.isEmpty()) return null
        if (t.startsWith("\\\\")) t = "smb://" + t.substring(2).replace('\\', '/')
        var type = hint
        var secure = hint?.let { true } ?: true
        val sep = t.indexOf("://")
        if (sep > 0) {
            when (t.substring(0, sep).lowercase()) {
                "sftp", "ssh" -> type = ServerType.SFTP
                "ftp" -> type = ServerType.FTP
                "ftps" -> type = ServerType.FTPS
                "smb", "cifs" -> type = ServerType.SMB
                "http", "webdav", "dav" -> { secure = false; if (type != ServerType.NEXTCLOUD) type = ServerType.WEBDAV }
                "https", "davs" -> { secure = true; if (type != ServerType.NEXTCLOUD) type = ServerType.WEBDAV }
                else -> return null
            }
            t = t.substring(sep + 3)
        }
        val slash = t.indexOf('/')
        val auth = Authority.parse(if (slash < 0) t else t.substring(0, slash))
        if (auth.host.isBlank() || auth.host.any { it.isWhitespace() }) return null
        val path = VPath.normalize(if (slash < 0) "/" else java.net.URLDecoder.decode(t.substring(slash).replace("+", "%2B"), "UTF-8"))
        return Parsed(type, secure, auth.user, auth.host, auth.port, path)
    }

    /** The scheme prefix a type chip writes into the address field. */
    fun prefix(type: ServerType, secure: Boolean = true): String = when (type) {
        ServerType.SFTP -> "sftp://"
        ServerType.SMB -> "smb://"
        ServerType.FTP -> "ftp://"
        ServerType.FTPS -> "ftps://"
        ServerType.WEBDAV, ServerType.NEXTCLOUD -> if (secure) "https://" else "http://"
    }

    /** What to put in the address field for [path] on a server SZ Files doesn't know yet. */
    fun forPath(path: VPath): String {
        val rest = path.authority + (if (path.isRoot) "" else path.path)
        return when (path.scheme) {
            Schemes.DAVS -> "https://$rest"
            Schemes.WEBDAV -> "http://$rest"
            else -> "${path.scheme}://$rest"
        }
    }
}
