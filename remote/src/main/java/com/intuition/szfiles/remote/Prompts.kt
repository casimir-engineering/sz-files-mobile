package com.intuition.szfiles.remote

import com.intuition.szfiles.core.ui.*

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.intuition.szfiles.core.feature.LocalNavigator
import com.intuition.szfiles.core.vfs.VPath
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/** Questions a connection asks the person (trust this server?) and the sign-in screen it needs. */
object Prompts {
    enum class Kind { SSH_KEY, CERTIFICATE }

    class Trust(val host: String, val fingerprint: String, val kind: Kind, val answer: CompletableDeferred<Boolean>)

    val trust = MutableStateFlow<Trust?>(null)
    /** Host whose key or certificate changed; shown until dismissed. */
    val changed = MutableStateFlow<String?>(null)

    /** Set while the connect screen itself is connecting, so it is not opened again on top of itself. */
    @Volatile var connectingKey: String? = null

    private val mutex = Mutex()

    suspend fun askTrust(host: String, fingerprint: String, kind: Kind): Boolean = mutex.withLock {
        val d = CompletableDeferred<Boolean>()
        trust.value = Trust(host, fingerprint, kind, d)
        try {
            withTimeoutOrNull(180_000) { d.await() } ?: false
        } finally {
            trust.value = null
        }
    }

    /** For library callbacks that run on a network thread. */
    fun askTrustBlocking(host: String, fingerprint: String, kind: Kind): Boolean =
        runBlocking { askTrust(host, fingerprint, kind) }

    fun warnChanged(host: String) {
        changed.value = host
    }

    /**
     * The connect screen's argument for signing in to [path]'s server again: its saved entry (to fix the user name
     * or password), else its address filled in. The folder view offers this as "Sign in" (core SignIn hook).
     */
    fun signInArg(path: VPath): String {
        val saved = ServerStore.find(path)
        return if (saved != null) "edit:${saved.id}" else Addresses.forPath(path)
    }
}

/** Drawn above every screen: the trust question, the changed-key warning, and the jump to sign-in. */
@Composable
internal fun PromptsOverlay() {
    val nav = LocalNavigator.current

    val t by Prompts.trust.collectAsState()
    t?.let { ask ->
        SzAlertDialog(
            onDismissRequest = { ask.answer.complete(false) },
            title = { Text("Is this ${ask.host}?") },
            text = {
                Column {
                    Text(
                        if (ask.kind == Prompts.Kind.SSH_KEY) {
                            "Check that this fingerprint matches the one your server shows. " +
                                "You'll only be asked again if it changes."
                        } else {
                            "This server's certificate isn't from a known authority. Check that this fingerprint " +
                                "matches the server's. You'll only be asked again if it changes."
                        },
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(ask.fingerprint, style = SzType.path, color = MaterialTheme.colorScheme.onSurface)
                }
            },
            confirmButton = { Button(onClick = { ask.answer.complete(true) }) { Text("Trust and connect") } },
            dismissButton = { TextButton(onClick = { ask.answer.complete(false) }) { Text("Cancel") } },
        )
    }

    val c by Prompts.changed.collectAsState()
    c?.let { host ->
        SzAlertDialog(
            onDismissRequest = { Prompts.changed.value = null },
            title = { Text("$host's key has changed", color = MaterialTheme.colorScheme.error) },
            text = {
                Text(
                    "This isn't the server you connected to before, or it was set up again. SZ Files didn't " +
                        "connect, so nothing was sent to it. If you set the server up again yourself, remove it " +
                        "in Settings › Servers and add it again.",
                )
            },
            confirmButton = { Button(onClick = { Prompts.changed.value = null }) { Text("OK") } },
        )
    }
}
