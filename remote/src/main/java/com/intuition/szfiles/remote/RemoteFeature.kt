package com.intuition.szfiles.remote

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.intuition.szfiles.core.ui.*
import androidx.compose.material3.ListItemDefaults
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.feature.SignIn
import com.intuition.szfiles.core.feature.Feature
import com.intuition.szfiles.core.feature.FeatureScreen
import com.intuition.szfiles.core.feature.LeftPaneOrder
import com.intuition.szfiles.core.feature.LeftPaneSection
import com.intuition.szfiles.core.feature.LocalNavigator
import com.intuition.szfiles.core.feature.Overlay
import com.intuition.szfiles.core.feature.PlaceItem
import com.intuition.szfiles.core.feature.SettingsPage
import com.intuition.szfiles.core.vfs.Location
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Remote storage: SFTP, FTP/FTPS, WebDAV, Nextcloud, SMB, and cloud apps through Android's document providers. */
object RemoteFeature : Feature {
    override val id = "remote"
    const val CONNECT_ROUTE = "remote/connect"
    private const val SETTINGS_ID = "remote.servers"

    lateinit var saf: SafProvider
        private set

    override fun onStart(app: AppGraph) {
        saf = SafProvider(app.context)
        SignIn.handler = { nav, path -> nav.openScreen(CONNECT_ROUTE, Prompts.signInArg(path)) }
        for (p in Remote.all) app.vfs.register(p)
        app.vfs.register(saf)
        app.scope.launch(Dispatchers.IO) {
            ServerStore.load()
            saf.refresh()
        }
        app.scope.launch {
            combine(ServerStore.servers, Remote.connected, saf.trees, saf.pickedCount) { servers, connected, trees, picked ->
                servers.map { s ->
                    Location("server:${s.id}", s.label, s.root, Location.Kind.NETWORK, removable = s.key in connected)
                } + trees.map { t -> Location("cloud:${t.uri}", t.label, t.root, Location.Kind.CLOUD) } +
                    (if (picked > 0) listOf(Location("cloud:picked", "Files from other apps", SafProvider.PICKED_ROOT, Location.Kind.CLOUD)) else emptyList())
            }.collect { app.vfs.publishLocations(id, it) }
        }
    }

    override fun leftPaneSections(): List<LeftPaneSection> {
        val items = combine(ServerStore.servers, Remote.connected, saf.trees, saf.pickedCount) { servers, connected, trees, picked ->
            servers.map { s ->
                // Two servers with the same name (e.g. SFTP and SMB on one NAS) say which is which.
                val twin = servers.any { it !== s && it.label.equals(s.label, ignoreCase = true) }
                PlaceItem(
                    id = "server:${s.id}", label = s.label, icon = Icons.Outlined.Dns, target = s.start,
                    onEject = if (s.key in connected) ({ Remote.disconnect(s) }) else null,
                    subtitle = if (twin) s.type.label else null,
                )
            } + trees.map { t ->
                PlaceItem(id = "cloud:${t.uri}", label = t.label, icon = Icons.Outlined.Cloud, target = t.root)
            } + (if (picked > 0) listOf(
                PlaceItem("cloud:picked", "Files from other apps", Icons.Outlined.FileOpen, SafProvider.PICKED_ROOT),
            ) else emptyList()) +
                PlaceItem("remote:connect", "Connect to server…", Icons.Outlined.Add, onClick = { it.openScreen(CONNECT_ROUTE) })
        }
        return listOf(LeftPaneSection("servers", "Servers", LeftPaneOrder.SERVERS, items))
    }

    override fun screens() = listOf(FeatureScreen(CONNECT_ROUTE) { arg -> ConnectScreen(arg) })

    override fun overlays() = listOf(Overlay("remote.prompts") { PromptsOverlay() })

    override fun settingsPages() = listOf(
        SettingsPage(SETTINGS_ID, "Servers", order = 300, icon = Icons.Outlined.Dns) { ServersSettings() },
    )
}

/** Settings › Servers: saved servers (edit, remove) and folders and files added from other apps (remove). */
@Composable
private fun ServersSettings() {
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val servers by ServerStore.servers.collectAsState()
    val trees by RemoteFeature.saf.trees.collectAsState()
    val picked by RemoteFeature.saf.pickedCount.collectAsState()
    LaunchedEffect(Unit) { RemoteFeature.saf.refresh() }

    if (servers.isEmpty() && trees.isEmpty() && picked == 0) {
        EmptyState(
            Icons.Outlined.Dns, "No servers yet", "Servers and other apps' folders you add show up here.",
            action = "Connect to server", onAction = { nav.openScreen(RemoteFeature.CONNECT_ROUTE) },
        )
        return
    }
    LazyColumn {
        items(servers, key = { it.id }) { s ->
            ListItem(
                colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                modifier = Modifier.clickable { nav.openScreen(RemoteFeature.CONNECT_ROUTE, "edit:${s.id}") },
                leadingContent = { Icon(Icons.Outlined.Dns, null) },
                headlineContent = { Text(s.label) },
                supportingContent = {
                    Text(s.address + if (s.remember) "" else "\nUntil the app closes", style = SzType.path)
                },
                trailingContent = {
                    Row {
                        IconButton(onClick = { nav.openScreen(RemoteFeature.CONNECT_ROUTE, "edit:${s.id}") }) {
                            Icon(Icons.Outlined.Edit, "Edit ${s.label}")
                        }
                        IconButton(onClick = {
                            scope.launch {
                                Remote.disconnect(s)
                                ServerStore.remove(s.id)
                                KnownHosts.forget(s.host, s.effectivePort)
                                nav.showMessage("Removed ${s.label}")
                            }
                        }) { Icon(Icons.Outlined.Delete, "Remove ${s.label}") }
                    }
                },
            )
        }
        items(trees, key = { it.uri.toString() }) { t ->
            ListItem(
                colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                leadingContent = { Icon(Icons.Outlined.Cloud, null) },
                headlineContent = { Text(t.label) },
                trailingContent = {
                    IconButton(onClick = { scope.launch { RemoteFeature.saf.removeGrant(t.uri) } }) {
                        Icon(Icons.Outlined.Delete, "Remove ${t.label}")
                    }
                },
            )
        }
        if (picked > 0) item {
            ListItem(
                colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                leadingContent = { Icon(Icons.Outlined.FileOpen, null) },
                headlineContent = { Text("Files from other apps") },
                supportingContent = { Text(if (picked == 1) "1 file" else "$picked files") },
                trailingContent = {
                    IconButton(onClick = { scope.launch { RemoteFeature.saf.removeAllPicked() } }) {
                        Icon(Icons.Outlined.Delete, "Remove files from other apps")
                    }
                },
            )
        }
        item {
            ListItem(
                colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                modifier = Modifier.clickable { nav.openScreen(RemoteFeature.CONNECT_ROUTE) }.padding(vertical = 4.dp),
                leadingContent = { Icon(Icons.Outlined.Add, null) },
                headlineContent = { Text("Connect to server…") },
            )
        }
    }
}
