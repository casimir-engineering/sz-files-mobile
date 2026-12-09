package com.intuition.szfiles.friends

import app.shenzhen.friends.plugin.FriendsHost
import com.intuition.szfiles.core.ui.*

import android.os.Environment
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.intuition.szfiles.core.feature.LocalNavigator
import com.intuition.szfiles.core.friends.FriendsException
import kotlinx.coroutines.launch
import java.io.File

/** Settings › Shared with friends: what each friend can open here, add a folder, stop sharing one. */
@Composable
internal fun SharedWithFriendsPage() {
    val nav = LocalNavigator.current
    val grants by Shares.grants.collectAsState()
    val ready by FriendsHost.ready.collectAsState()
    val scope = rememberCoroutineScope()
    var picking by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf<Pair<String, String?>?>(null) }
    LaunchedEffect(ready) { if (ready) runCatching { Shares.refreshGrants() } }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f)) {
            if (grants.isEmpty()) item {
                Text(
                    if (ready) "You aren't sharing any folders. Friends you share a folder with can look inside it and copy what's there."
                    else "Starting Friends…",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(24.dp),
                )
            }
            for (friend in grants) {
                item(key = friend.conversationId) {
                    Text(friend.name, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp))
                }
                items(friend.folders, key = { friend.conversationId + it.folderId }) { g ->
                    ListItem(
                        headlineContent = { Text(if (g.unified) Shares.UNIFIED_NAME else g.name) },
                        supportingContent = g.path?.let { { Text(it.removePrefix("/storage/emulated/0"), maxLines = 1, overflow = TextOverflow.Ellipsis) } },
                        leadingContent = { Icon(if (g.unified) Icons.Rounded.Downloading else Icons.Rounded.Folder, null) },
                        trailingContent = {
                            TextButton(onClick = {
                                scope.launch {
                                    try {
                                        Shares.revoke(friend.conversationId, g)
                                        nav.showMessage("${friend.name} can no longer open “${if (g.unified) Shares.UNIFIED_NAME else g.name}”")
                                    } catch (e: FriendsException) {
                                        nav.showMessage(e.message ?: "Couldn't stop sharing")
                                    }
                                }
                            }) { Text("Stop sharing", color = MaterialTheme.colorScheme.error) }
                        },
                    )
                }
            }
        }
        HorizontalDivider()
        ListItem(
            headlineContent = { Text("Share a folder…") },
            leadingContent = { Icon(Icons.Rounded.Add, null, tint = MaterialTheme.colorScheme.primary) },
            modifier = Modifier.clickable(enabled = ready) { picking = true },
        )
    }
    if (picking) FolderPicker(onPick = { path -> picking = false; sharing = (path?.let { File(it).name } ?: Shares.UNIFIED_NAME) to path }, onCancel = { picking = false })
    sharing?.let { (title, path) -> ShareFolderSheet(title, path, nav) { sharing = null } }
}

/** Chooses a folder to share: Unified Download, or any folder of this device's storage. */
@Composable
private fun FolderPicker(onPick: (String?) -> Unit, onCancel: () -> Unit) {
    @Suppress("DEPRECATION")
    val top = remember { Environment.getExternalStorageDirectory() }
    var dir by remember { mutableStateOf(top) }
    val children = remember(dir) {
        dir.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }?.sortedBy { it.name.lowercase() } ?: emptyList()
    }
    SzAlertDialog(
        onDismissRequest = onCancel,
        title = { Text(if (dir == top) "Choose a folder" else dir.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                if (dir == top) item {
                    ListItem(
                        headlineContent = { Text(Shares.UNIFIED_NAME) },
                        supportingContent = { Text("The newest downloads from every app") },
                        leadingContent = { Icon(Icons.Rounded.Downloading, null) },
                        modifier = Modifier.clickable { onPick(null) },
                    )
                    HorizontalDivider()
                } else item {
                    ListItem(
                        headlineContent = { Text("Up") },
                        leadingContent = { Icon(Icons.Rounded.ArrowUpward, null) },
                        modifier = Modifier.clickable { dir = dir.parentFile ?: top },
                    )
                }
                items(children, key = { it.absolutePath }) { f ->
                    ListItem(
                        headlineContent = { Text(f.name) },
                        leadingContent = { Icon(Icons.Rounded.Folder, null) },
                        modifier = Modifier.clickable { dir = f },
                    )
                }
                if (children.isEmpty()) item { Spacer(Modifier.height(8.dp)) }
            }
        },
        confirmButton = {
            if (dir != top) TextButton(onClick = { onPick(dir.absolutePath) }) { Text("Share this folder") }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}
