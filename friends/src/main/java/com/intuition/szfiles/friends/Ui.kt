package com.intuition.szfiles.friends

import com.intuition.szfiles.core.ui.*
import androidx.compose.foundation.selection.toggleable

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.svg.SvgDecoder
import com.intuition.szfiles.core.feature.Navigator
import com.intuition.szfiles.core.friends.FriendsException
import com.intuition.szfiles.core.vfs.FileEntry
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

/** Friends' jade (DESIGN.md: Friends keeps it in every SZ app), as the theme's tertiary colour. */
@Composable
internal fun jade() = MaterialTheme.colorScheme.tertiary

/** A friend's avatar as the list draws it: their animal, their photo, or initials on their colour. */
@Composable
internal fun Avatar(avatar: JSONObject?, size: Dp, ring: Boolean = false) {
    val context = LocalContext.current
    val color = runCatching { Color(android.graphics.Color.parseColor(avatar?.optString("color"))) }.getOrDefault(Color(0xFF7A8C92))
    val ringMod = if (ring) Modifier.border(1.5.dp, jade(), CircleShape).padding(3.dp) else Modifier
    Box(ringMod.size(size)) {
        Box(Modifier.size(if (ring) size - 6.dp else size).clip(CircleShape).background(color.copy(alpha = 0.25f)), contentAlignment = Alignment.Center) {
            val kind = avatar?.optString("kind")
            val svg = remember(avatar?.toString()) {
                if (kind == "animal") Animals.svg(avatar!!.optInt("set"), avatar.optInt("index"))?.toByteArray() else null
            }
            when {
                svg != null -> AsyncImage(
                    model = ImageRequest.Builder(context).data(svg).decoderFactory(SvgDecoder.Factory()).build(),
                    contentDescription = null, modifier = Modifier.size(size * 0.8f),
                )
                kind == "image" && File(avatar!!.optString("path")).isFile -> AsyncImage(
                    model = File(avatar.optString("path")), contentDescription = null,
                    modifier = Modifier.size(size).clip(CircleShape),
                )
                else -> Text(avatar?.optString("initials").orEmpty(), style = MaterialTheme.typography.labelLarge, color = color)
            }
        }
    }
}

/** DESIGN.md § 21: "Send 3 items" — friends and the person's devices first, then Other apps. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SendSheet(items: List<FileEntry>, nav: Navigator, otherApps: () -> Unit, onDone: () -> Unit) {
    val people by Friends.people.collectAsState()
    val ready by FriendsHost.ready.collectAsState()
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val who = people.filter { it.takesFiles }
    SzSheet(onDismissRequest = onDone, sheetState = state) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 8.dp)) {
            Text(
                if (items.size == 1) "Send ${items[0].name}" else "Send ${items.size} items",
                style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            Text("Friends and your devices", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 24.dp, top = 8.dp, bottom = 8.dp))
            if (who.isEmpty()) {
                Text(
                    if (ready) "Add friends in Friends to send them files." else "Starting Friends…",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                )
            } else LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(who, key = { it.id }) { p ->
                    Column(
                        Modifier.width(80.dp).clip(MaterialTheme.shapes.medium).clickable {
                            onDone()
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
                        }.padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Avatar(p.avatar, 64.dp, ring = p.reachable)
                        Spacer(Modifier.height(4.dp))
                        Text(if (p.you) "Your devices" else p.name, style = MaterialTheme.typography.labelMedium,
                            maxLines = 2, textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            ListItem(
                headlineContent = { Text("Other apps") },
                leadingContent = { Icon(Icons.Rounded.Share, null) },
                modifier = Modifier.clickable { onDone(); otherApps() },
            )
        }
    }
}

/** DESIGN.md § 20: Share a folder (or Unified Download) with friends. [path] null = Unified Download. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShareFolderSheet(title: String, path: String?, nav: Navigator, onDone: () -> Unit) {
    val people by Friends.people.collectAsState()
    val friends = people.filter { !it.you && it.takesFiles }
    val before = remember { Shares.sharedWith(path) }
    var chosen by remember { mutableStateOf(before) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun apply(to: Set<String>) {
        busy = true
        scope.launch {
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
    SzSheet(onDismissRequest = onDone, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 24.dp).padding(bottom = 16.dp)) {
            Text("Share “$title” with friends", style = MaterialTheme.typography.titleLarge)
            if (path != null) Text(path.removePrefix("/storage/emulated/0"), style = SzType.path,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(16.dp))
            Text("Who can open it", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 4.dp))
            if (friends.isEmpty()) Text("Add friends in Friends first.", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp))
            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                items(friends, key = { it.id }) { p ->
                    val on = p.id in chosen
                    // One row: avatar, name, and its checkbox at the end of the same line (the whole row toggles).
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(MaterialTheme.shapes.medium)
                            .toggleable(on, role = androidx.compose.ui.semantics.Role.Checkbox) { chosen = if (it) chosen + p.id else chosen - p.id }
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Avatar(p.avatar, 40.dp, ring = p.id in before)
                        Spacer(Modifier.width(16.dp))
                        Column(Modifier.weight(1f)) {
                            Text(p.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (p.id in before) Text("Can open it now", style = MaterialTheme.typography.bodySmall, color = jade())
                        }
                        Checkbox(on, onCheckedChange = null,
                            colors = CheckboxDefaults.colors(checkedColor = jade(), checkmarkColor = MaterialTheme.colorScheme.onTertiary))
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text("They can look inside and copy what's there, including everything in its folders. " +
                "You can stop sharing in Settings › Shared with friends.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (before.isNotEmpty()) TextButton(onClick = { apply(emptySet()) }, enabled = !busy) {
                    Text("Stop sharing", color = MaterialTheme.colorScheme.error)
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDone) { Text("Cancel") }
                Button(
                    onClick = { apply(chosen) }, enabled = !busy && chosen != before && (chosen.isNotEmpty() || before.isNotEmpty()),
                    colors = ButtonDefaults.buttonColors(containerColor = jade(), contentColor = MaterialTheme.colorScheme.onTertiary),
                ) { Text("Share") }
            }
        }
    }
}
