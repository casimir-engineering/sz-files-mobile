package com.intuition.szfiles.remote

import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath
import com.intuition.szfiles.core.vfs.VfsException
import com.intuition.szfiles.core.vfs.VfsProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** A provider for network servers: it keeps connections open per server until [disconnect]. */
interface NetworkProvider : VfsProvider {
    /** Closes every connection to the server with this [Server.key]. */
    fun disconnect(key: String)
}

/** The network providers, which servers are connected, and how a path finds its server. */
object Remote {
    val sftp = SftpProvider()
    val ftp = FtpProvider()
    val dav = WebDavProvider()
    val smb = SmbProvider()
    val all: List<NetworkProvider> = listOf(sftp, ftp, dav, smb)

    private val _connected = MutableStateFlow<Set<String>>(emptySet())
    /** [Server.key]s with an open connection. */
    val connected: StateFlow<Set<String>> = _connected

    internal fun setConnected(key: String, on: Boolean) =
        _connected.update { if (on) it + key else it - key }

    fun providerFor(type: ServerType): NetworkProvider = when (type) {
        ServerType.SFTP -> sftp
        ServerType.FTP, ServerType.FTPS -> ftp
        ServerType.WEBDAV, ServerType.NEXTCLOUD -> dav
        ServerType.SMB -> smb
    }

    /**
     * The server for [path]. A server nobody saved works without signing in only for anonymous FTP and public
     * WebDAV; otherwise the connect screen opens and this throws [VfsException.AuthRequired].
     */
    suspend fun serverFor(path: VPath): Server {
        ServerStore.awaitLoaded()
        ServerStore.find(path)?.let { return it }
        val a = Authority.parse(path.authority)
        val anonymousType = when (path.scheme) {
            Schemes.FTP -> ServerType.FTP
            Schemes.FTPS -> ServerType.FTPS
            Schemes.WEBDAV, Schemes.DAVS -> ServerType.WEBDAV
            else -> null
        }
        if (a.user.isEmpty() && anonymousType != null) {
            return Server(
                id = "anon:${path.scheme}://${path.authority}", type = anonymousType, host = a.host, port = a.port,
                secure = path.scheme == Schemes.DAVS, remember = false,
            )
        }
        throw VfsException.AuthRequired(path)
    }

    suspend fun disconnect(server: Server) = withContext(Dispatchers.IO) {
        providerFor(server.type).disconnect(server.key)
        setConnected(server.key, false)
    }
}
