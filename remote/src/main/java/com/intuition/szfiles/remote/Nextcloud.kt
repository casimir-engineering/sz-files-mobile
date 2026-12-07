package com.intuition.szfiles.remote

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.intuition.szfiles.core.AppGraph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Nextcloud Login Flow v2: ask the server for a login page, open it in the browser, poll until the person has
 * granted access, then keep the app password it returns and use WebDAV at `remote.php/dav/files/<user>`.
 */
object NextcloudLogin {
    sealed interface State {
        data object Idle : State
        data object Starting : State
        /** The browser shows Nextcloud's page; waiting for the person to grant access. */
        data object Waiting : State
        data class Done(val server: Server) : State
        data class Failed(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state
    private var job: Job? = null

    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    }

    fun reset() {
        job?.cancel(); job = null
        _state.value = State.Idle
    }

    /** [address] is what the person typed, e.g. `cloud.example.com` or `http://10.0.0.5:8080/nextcloud`. */
    fun start(context: Context, address: String, name: String) {
        job?.cancel()
        _state.value = State.Starting
        job = AppGraph.scope.launch {
            try {
                val base = normalize(address)
                val (loginUrl, endpoint, token) = withContext(Dispatchers.IO) {
                    val req = Request.Builder().url("$base/index.php/login/v2")
                        .post(ByteArray(0).toRequestBody(null))
                        .header("User-Agent", "SZ Files")
                        .build()
                    http.newCall(req).execute().use { r ->
                        if (!r.isSuccessful) throw IllegalStateException("not nextcloud: ${r.code}")
                        val o = JSONObject(r.body!!.string())
                        val poll = o.getJSONObject("poll")
                        Triple(o.getString("login"), poll.getString("endpoint"), poll.getString("token"))
                    }
                }
                withContext(Dispatchers.Main) {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse(loginUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
                _state.value = State.Waiting
                val deadline = System.currentTimeMillis() + 20 * 60_000
                while (System.currentTimeMillis() < deadline) {
                    delay(2000)
                    val result = withContext(Dispatchers.IO) {
                        val req = Request.Builder().url(endpoint).post(FormBody.Builder().add("token", token).build()).build()
                        runCatching {
                            http.newCall(req).execute().use { r -> if (r.code == 200) JSONObject(r.body!!.string()) else null }
                        }.getOrNull()
                    } ?: continue
                    val server = serverFrom(result, name)
                    ServerStore.put(server)
                    _state.value = State.Done(server)
                    return@launch
                }
                _state.value = State.Failed("Signing in took too long. Try again.")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: java.net.UnknownHostException) {
                _state.value = State.Failed("Can't reach ${hostOf(address)}")
            } catch (e: java.io.IOException) {
                _state.value = State.Failed("Can't reach ${hostOf(address)}")
            } catch (e: Exception) {
                _state.value = State.Failed("${hostOf(address)} doesn't look like a Nextcloud server")
            }
        }
    }

    private fun normalize(address: String): String {
        var a = address.trim().trimEnd('/')
        a = a.replaceFirst(Regex("^(davs|nextcloud)://", RegexOption.IGNORE_CASE), "https://")
            .replaceFirst(Regex("^(webdav|dav)://", RegexOption.IGNORE_CASE), "http://")
        if (!a.contains("://")) a = "https://$a"
        return a.substringBefore("/remote.php").substringBefore("/index.php")
    }

    private fun hostOf(address: String) = Addresses.parse(address, ServerType.NEXTCLOUD)?.host ?: address

    private fun serverFrom(o: JSONObject, name: String): Server {
        val url = Uri.parse(o.getString("server"))
        val user = o.getString("loginName")
        val prefix = (url.path ?: "").trimEnd('/')
        return Server(
            id = UUID.randomUUID().toString(), type = ServerType.NEXTCLOUD, host = url.host!!,
            port = if (url.port > 0) url.port else 0, user = user,
            path = "$prefix/remote.php/dav/files/$user",
            name = name, secure = url.scheme.equals("https", true), password = o.getString("appPassword"),
        )
    }
}
