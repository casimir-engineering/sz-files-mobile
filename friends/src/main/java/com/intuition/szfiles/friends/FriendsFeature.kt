package com.intuition.szfiles.friends

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FolderShared
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Share
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.feature.ActionContext
import com.intuition.szfiles.core.feature.BackgroundService
import com.intuition.szfiles.core.feature.Feature
import com.intuition.szfiles.core.feature.FeatureScreen
import com.intuition.szfiles.core.feature.FileAction
import com.intuition.szfiles.core.feature.LeftPaneOrder
import com.intuition.szfiles.core.feature.LeftPaneSection
import com.intuition.szfiles.core.feature.LocalNavigator
import com.intuition.szfiles.core.feature.Overlay
import com.intuition.szfiles.core.feature.PlaceItem
import com.intuition.szfiles.core.feature.SettingsPage
import com.intuition.szfiles.core.feature.ShareHandler
import com.intuition.szfiles.core.feature.ToolbarButton
import kotlinx.coroutines.flow.map
import com.intuition.szfiles.core.friends.FriendsApi
import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import java.io.File
import app.shenzhen.friends.plugin.FriendsConfig
import app.shenzhen.friends.plugin.FriendsHost

/** Shenzhen Friends in SZ Files: the embedded core, its panel, sending, folder sharing and friends' shared folders. */
object FriendsFeature : Feature {
    override val id = "friends"

    /** What the overlay shows next: the Send sheet or the Share-a-folder sheet. */
    private val sheet = MutableStateFlow<Sheet?>(null)

    private sealed interface Sheet {
        class Send(val items: List<FileEntry>) : Sheet
        class ShareFolder(val title: String, val path: String?) : Sheet
    }

    override fun onStart(app: AppGraph) {
        FriendsHost.install(app.context as Application, FriendsConfig(appName = "SZ Files", linkScheme = "szfiles", logTag = "SZFiles.Friends"))
        // Show in folder on a received file: its folder here, in SZ Files.
        com.shenzhen.friends.FriendsPlugin.locate = ::locate
        // Files Friends received, so the index knows them as Friends' (ReceivedLog).
        FriendsHost.keep("received", requires = "received.folder") { ReceivedLog.take(it) }
        app.vfs.register(FriendsProvider)
        FriendsApi.instance = Friends
        Shares.start()
    }

    override fun services(): List<BackgroundService> = listOf(object : BackgroundService {
        private val _running = MutableStateFlow(false)
        override val id = "friends"
        override val running: StateFlow<Boolean> = _running
        override fun start(app: AppGraph) {
            FriendsHost.start()
            _running.value = true
        }
        override fun stop() {}
    })

    override fun leftPaneSections() = listOf(
        LeftPaneSection(
            id = "friends",
            title = "Friends",
            order = LeftPaneOrder.FRIENDS,
            items = combine(FriendsHost.badge, Shares.sharers) { badge, sharers ->
                val waiting = badge?.optInt("count") ?: 0
                listOf(
                    PlaceItem(
                        id = "friends",
                        label = "Friends",
                        icon = Icons.Rounded.People,
                        onClick = { it.openScreen("friends/panel") },
                        subtitle = if (waiting > 0) "$waiting waiting for you" else null,
                    ),
                ) + sharers.map {
                    PlaceItem(
                        id = "friends:${it.conversationId}",
                        label = Shares.sharedFoldersLabel(it.name),
                        icon = Icons.Rounded.FolderShared,
                        target = VPath(Schemes.FRIENDS, it.conversationId),
                    )
                }
            },
        ),
    )

    override fun screens() = listOf(
        FeatureScreen("friends/panel") { arg -> FriendsScreen(arg) },
    )

    override fun settingsPages() = listOf(
        SettingsPage("friends", "Friends", order = 400, icon = Icons.Rounded.People,
            summary = "Notifications, received files, your devices") { FriendsSettingsScreen() },
        SettingsPage("friends.shared", "Shared with friends", order = 410, icon = Icons.Rounded.FolderShared,
            summary = "Folders your friends can open") { SharedWithFriendsPage() },
    )

    override fun fileActions(): List<FileAction> = listOf(
        object : FileAction {
            override val id = "friends.send"
            override val title = "Send to a friend…"
            override val icon = Icons.Rounded.Send
            override val order = 300
            override fun isAvailable(selection: List<FileEntry>, folder: VPath?) =
                selection.isNotEmpty() && selection.all { it.path.scheme == Schemes.FILE }
            override fun run(context: ActionContext, selection: List<FileEntry>) {
                sheet.value = Sheet.Send(selection)
            }
        },
        object : FileAction {
            override val id = "friends.share_folder"
            override val title = "Share with a friend…"
            override val icon = Icons.Rounded.FolderShared
            override val order = 310
            override fun isAvailable(selection: List<FileEntry>, folder: VPath?) =
                (selection.size == 1 && selection[0].isDir && selection[0].path.scheme == Schemes.FILE) ||
                    (selection.isEmpty() && folder?.scheme == Schemes.UNIFIED)
            override fun run(context: ActionContext, selection: List<FileEntry>) {
                val one = selection.firstOrNull()
                sheet.value = if (one == null) Sheet.ShareFolder(Shares.UNIFIED_NAME, null)
                else Sheet.ShareFolder(one.name, one.path.localPath)
            }
        },
    )

    override fun overlays() = listOf(Overlay("friends") { FriendsOverlay() })

    /** The Friends panel from the top bar, with how many conversations wait for the person. */
    override fun toolbarButtons() = listOf(
        ToolbarButton(
            id = "friends", label = "Friends", icon = Icons.Rounded.People, order = 100,
            badge = FriendsHost.badge.map { it?.optInt("count") ?: 0 },
        ) { it.openScreen("friends/panel") },
    )

    /** Share from the action bar: friends and your devices first, then "Other apps" (DESIGN.md § 21). */
    override fun shareHandler() = object : ShareHandler {
        override fun canShare(selection: List<FileEntry>) =
            selection.isNotEmpty() && selection.all { it.path.scheme == Schemes.FILE }
        override fun share(context: ActionContext, selection: List<FileEntry>) {
            sheet.value = Sheet.Send(selection)
        }
    }

    @Composable
    private fun FriendsOverlay() {
        val nav = LocalNavigator.current
        val activity = LocalContext.current as Activity
        val open by FriendsHost.pendingOpen.collectAsState()
        LaunchedEffect(open) {
            val o = open ?: return@LaunchedEffect
            FriendsHost.pendingOpen.value = null
            nav.openScreen("friends/panel", if (o.shared) "shared" else "open:${o.conversationId.orEmpty()}")
        }
        when (val s = sheet.collectAsState().value) {
            is Sheet.Send -> SendSheet(s.items, nav, otherApps = { shareWithApps(activity, s.items) }) { sheet.value = null }
            is Sheet.ShareFolder -> ShareFolderSheet(s.title, s.path, nav) { sheet.value = null }
            null -> {}
        }
    }

    /** Locate on a received file: its folder in a new tab, the file selected and in view (the app's SHOW_FILE). */
    private fun locate(path: String): Boolean {
        if (!File(path).isAbsolute) return false
        val context = AppGraph.context
        val intent = Intent(com.shenzhen.friends.FriendsPlugin.ACTION_SHOW_FILE).setPackage(context.packageName)
            .putExtra(com.shenzhen.friends.FriendsPlugin.EXTRA_PATH, path)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent) }.onFailure { android.util.Log.w("SZFiles.Friends", "locate", it) }.isSuccess
    }

    /** "Other apps": Android's share sheet with the files (folders can't go this way). */
    private fun shareWithApps(context: Context, items: List<FileEntry>) {
        val uris = items.filter { !it.isDir }.mapNotNull { e ->
            e.path.localPath?.let { runCatching { FileProvider.getUriForFile(context, context.packageName + ".files", File(it)) }.getOrNull() }
        }
        if (uris.isEmpty()) return
        val intent = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
            .setType(items.first { !it.isDir }.mime ?: "*/*")
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris)).setType("*/*")
        intent.clipData = ClipData.newRawUri("", uris[0]).also { c -> uris.drop(1).forEach { c.addItem(ClipData.Item(it)) } }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(intent, null))
    }
}
