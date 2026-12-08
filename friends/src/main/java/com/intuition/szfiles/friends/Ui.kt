package com.intuition.szfiles.friends

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import app.shenzhen.friends.plugin.FriendsPeopleSheet
import app.shenzhen.friends.plugin.FriendsSendSheet
import com.intuition.szfiles.core.feature.Navigator
import com.intuition.szfiles.core.friends.FriendsException
import com.intuition.szfiles.core.vfs.FileEntry
import kotlinx.coroutines.launch

/** Friends' jade (DESIGN.md: Friends keeps it in every SZ app), as the theme's tertiary colour. */
@Composable
internal fun jade() = MaterialTheme.colorScheme.tertiary

/** DESIGN.md § 21: "Send 3 items" — friends and the person's devices first, then Other apps. */
@Composable
internal fun SendSheet(items: List<FileEntry>, nav: Navigator, otherApps: () -> Unit, onDone: () -> Unit) {
    FriendsSendSheet(
        title = if (items.size == 1) "Send ${items[0].name}" else "Send ${items.size} items",
        theme = szFriendsTheme(),
        onDismiss = onDone,
        otherApps = otherApps,
        onPick = { p ->
            // Not the sheet's scope: closing the sheet would cancel the send.
            com.intuition.szfiles.core.AppGraph.scope.launch {
                try {
                    Friends.send(p.id, items.map { it.path })
                    nav.showMessage(
                        (if (p.you) "Sending to your devices" else "Sending to ${p.name}") +
                            if (p.reachable) "" else " when they're back online",
                        "Show",
                    ) { nav.openScreen("friends/panel", "open:${p.id}") }
                } catch (e: FriendsException) {
                    nav.showMessage(e.message ?: "Couldn't send")
                }
            }
        },
    )
}

/** DESIGN.md § 20: Share a folder (or Unified Download) with friends. [path] null = Unified Download. */
@Composable
internal fun ShareFolderSheet(title: String, path: String?, nav: Navigator, onDone: () -> Unit) {
    val before = remember { Shares.sharedWith(path) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun apply(to: Set<String>) {
        busy = true
        scope.launch {
            val friends = Friends.people.value.filter { !it.you && it.takesFiles }
            try {
                Shares.share(path, to, friends.map { it.id })
                onDone()
                val names = friends.filter { it.id in to }.map { it.name }
                nav.showMessage(when {
                    names.isEmpty() -> "Stopped sharing “$title”"
                    names.size == 1 -> "${names[0]} can now open “$title”"
                    else -> "${names.size} friends can now open “$title”"
                })
            } catch (e: FriendsException) {
                busy = false
                nav.showMessage(if (e.code == "not_ready") "Friends is still starting. Try again in a moment." else e.message ?: "Couldn't share")
            }
        }
    }
    FriendsPeopleSheet(
        title = "Share “$title” with friends",
        subtitle = path?.removePrefix("/storage/emulated/0"),
        theme = szFriendsTheme(),
        current = before,
        note = "They can look inside and copy what's there, including everything in its folders. " +
            "You can stop sharing in Settings › Shared with friends.",
        busy = busy,
        onConfirm = { apply(it) },
        onStop = { apply(emptySet()) },
        onDismiss = onDone,
    )
}
