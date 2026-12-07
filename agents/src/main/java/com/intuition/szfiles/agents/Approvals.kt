package com.intuition.szfiles.agents

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.intuition.szfiles.core.AppGraph
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What the person chose on the sheet. [folders] empty = all files; [untilRemoved] false = this time (1 hour). */
data class Decision(val write: Boolean, val folders: List<String>, val untilRemoved: Boolean)

/** One question for the approval sheet. */
class ApprovalRequest(
    val id: String,
    /** The name the app gives (or its label for apps on this phone). */
    val name: String,
    /** True when something vouches for the name (a domain's document, or the app's signature on this phone). */
    val nameChecked: Boolean,
    /** "From a computer connected by USB", "From the internet, through claude.ai"... */
    val how: String,
    /** Extra line under [how] when there is something the person must know (e.g. "Allow only if you started..."). */
    val warning: String? = null,
    /** Package of an app on this phone, for its icon. */
    val packageName: String? = null,
    /** Whether the app asked to change files (shows the See only / See and change choice). */
    val askedWrite: Boolean = true,
    /** Initial choice of the See only / See and change control. */
    val initialWrite: Boolean = false,
) {
    internal val answer = CompletableDeferred<Decision?>()
}

/**
 * Every path's approvals go through here and appear as the same sheet ([ApprovalSheet]). Unanswered after 2 minutes
 * = denied.
 */
object Approvals {
    const val TIMEOUT_MS = 2 * 60_000L
    private const val NOTIFY_ID = 4711

    private val _pending = MutableStateFlow<List<ApprovalRequest>>(emptyList())
    val pending: StateFlow<List<ApprovalRequest>> = _pending

    /** Messages for the snackbar, e.g. "Claude Code wasn't allowed". */
    val messages = MutableSharedFlow<Pair<String, Boolean>>(extraBufferCapacity = 4)

    /** Shows the sheet and waits for the answer; null = denied (or timed out, or cancelled). */
    suspend fun ask(req: ApprovalRequest): Decision? {
        _pending.value = _pending.value + req
        notifyIfInBackground(req)
        val d = withTimeoutOrNull(TIMEOUT_MS) { req.answer.await() }
        if (!req.answer.isCompleted) {
            req.answer.complete(null)
            messages.tryEmit("${req.name} wasn't allowed" to false)
        }
        _pending.value = _pending.value - req
        if (_pending.value.isEmpty()) cancelNotification()
        return d
    }

    fun answer(req: ApprovalRequest, d: Decision?) {
        req.answer.complete(d)
        _pending.value = _pending.value - req
        if (_pending.value.isEmpty()) cancelNotification()
    }

    /** The other side gave up (relay's approve.cancel): close the sheet. */
    fun cancel(id: String) {
        _pending.value.filter { it.id == id }.forEach { answer(it, null) }
    }

    private fun inForeground() =
        ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    private fun notifyIfInBackground(req: ApprovalRequest) {
        AppGraph.scope.launch {
            val fg = withContext(Dispatchers.Main) { inForeground() }
            if (fg) return@launch
            val ctx = AppGraph.context
            Notifications.ensureChannels(ctx)
            val open = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName) ?: return@launch
            val pi = PendingIntent.getActivity(ctx, 1, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = NotificationCompat.Builder(ctx, Notifications.REQUESTS)
                .setSmallIcon(R.drawable.ic_ai_access)
                .setContentTitle("${req.name} wants to use your files")
                .setContentText(req.how)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .setTimeoutAfter(TIMEOUT_MS)
                .build()
            runCatching { ctx.getSystemService(NotificationManager::class.java).notify(NOTIFY_ID, n) }
        }
    }

    private fun cancelNotification() {
        runCatching { AppGraph.context.getSystemService(NotificationManager::class.java).cancel(NOTIFY_ID) }
    }

    /** Turns a decision into a stored grant's fields. */
    fun expiryFor(d: Decision): Long = if (d.untilRemoved) 0 else System.currentTimeMillis() + 3_600_000
}

internal fun Context.appLabel(pkg: String): String =
    runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
