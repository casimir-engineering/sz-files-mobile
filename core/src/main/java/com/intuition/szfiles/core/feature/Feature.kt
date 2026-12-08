package com.intuition.szfiles.core.feature

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.core.vfs.Location
import com.intuition.szfiles.core.vfs.VPath
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * A workstream's entry point (`:local`, `:index`, `:remote`, `:friends`, `:agents`). `:app` never names a feature
 * in code: it finds them in the merged manifest and renders whatever they contribute.
 *
 * To register, a module declares in its own `AndroidManifest.xml`:
 * ```
 * <application>
 *   <meta-data android:name="com.intuition.szfiles.index.IndexFeature" android:value="szfiles.feature" />
 * </application>
 * ```
 * where the name is a Kotlin `object` (or a class with a no-argument constructor) implementing this interface.
 *
 * Start-up order: every feature's [onStart] runs on the main thread in `Application.onCreate` (keep it to
 * registering providers and launching coroutines in [AppGraph.scope]: cold start budget is 400 ms in total);
 * [services] start after the first frame.
 */
interface Feature {
    /** Short stable id, also the prefix of the module's settings: "local", "index", "remote", "friends", "agents". */
    val id: String

    /** Register providers ([AppGraph.vfs]), publish locations, launch work in [AppGraph.scope]. */
    fun onStart(app: AppGraph) {}

    fun homeSections(): List<HomeSection> = emptyList()
    fun leftPaneSections(): List<LeftPaneSection> = emptyList()
    fun settingsPages(): List<SettingsPage> = emptyList()
    fun searchSources(): List<SearchSource> = emptyList()
    fun fileActions(): List<FileAction> = emptyList()
    fun services(): List<BackgroundService> = emptyList()

    /** Full screens other parts of the app can open with [Navigator.openScreen] (e.g. "remote/connect"). */
    fun screens(): List<FeatureScreen> = emptyList()

    /** Composables drawn above every screen, e.g. the agent approval sheet; draw nothing when idle. */
    fun overlays(): List<Overlay> = emptyList()

    /** Buttons in the top bar (e.g. Friends). */
    fun toolbarButtons(): List<ToolbarButton> = emptyList()

    /** Takes over the action bar's Share (e.g. friends and own devices first, then other apps); null leaves Android's. */
    fun shareHandler(): ShareHandler? = null
}

/** A top bar button. [badge] is a count drawn on the icon when above 0. */
class ToolbarButton(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val order: Int = 1000,
    val badge: Flow<Int>? = null,
    val onClick: (Navigator) -> Unit,
)

/** What Share does for a selection; [canShare] false falls back to the next handler, then Android's share sheet. */
interface ShareHandler {
    fun canShare(selection: List<FileEntry>): Boolean
    fun share(context: ActionContext, selection: List<FileEntry>)
}

/**
 * Signing in again to a place that answered [com.intuition.szfiles.core.vfs.VfsException.AuthRequired] (a server
 * whose password changed...). Set by the feature that owns those places; the folder view offers "Sign in" when set.
 */
object SignIn {
    @Volatile
    var handler: ((Navigator, VPath) -> Unit)? = null
}

/** What `:app` gives features to move around. Implemented by the app shell; obtain it from [LocalNavigator]. */
interface Navigator {
    /** Opens a folder in the current tab (any scheme). For a file, opens it (preview or another app). */
    fun open(path: VPath)
    /** Opens a file: built-in preview where there is one, otherwise "open with". */
    fun openFile(entry: FileEntry)
    /** Shows search results for [query] (the search bar's text). */
    fun search(query: String)
    /** Opens a [FeatureScreen] by route, with an optional argument string. */
    fun openScreen(route: String, arg: String = "")
    /** Opens a [SettingsPage] by id, or the settings list if null. */
    fun openSettings(pageId: String? = null)
    fun home()
    fun back()
    /** A short message at the bottom of the screen, with an optional action. */
    fun showMessage(text: String, actionLabel: String? = null, action: (() -> Unit)? = null)
}

val LocalNavigator = androidx.compose.runtime.staticCompositionLocalOf<Navigator> {
    error("No Navigator: compose inside the app shell")
}

/**
 * While another app is choosing files through SZ Files: which files it can take. Rows that draw files fade the
 * others (alpha 0.38). Null in normal use.
 */
val LocalChoosable = androidx.compose.runtime.staticCompositionLocalOf<((FileEntry) -> Boolean)?> { null }

/**
 * A row on the home screen. Well-known ids in [HomeSlots] fill the four standard slots; others appear after them
 * by [order]. [content] draws the row itself (the shell draws [title] and the "See all" header above it).
 */
class HomeSection(
    val id: String,
    val title: String,
    val order: Int,
    /** "See all" opens this path (e.g. `unified:///`); null hides "See all". */
    val seeAll: VPath? = null,
    /** True while the row has nothing to show: the shell then hides the header too. Null: always shown. */
    val empty: StateFlow<Boolean>? = null,
    val content: @Composable () -> Unit,
)

/** Ids and order of the four standard home rows (spec § Home screen). */
object HomeSlots {
    const val UNIFIED_DOWNLOAD = "unified_download"; const val UNIFIED_DOWNLOAD_ORDER = 100
    const val RECENT = "recent"; const val RECENT_ORDER = 200
    const val MOST_USED = "most_used"; const val MOST_USED_ORDER = 300
    const val FAVORITES = "favorites"; const val FAVORITES_ORDER = 400
    val ALL = listOf(UNIFIED_DOWNLOAD, RECENT, MOST_USED, FAVORITES)
}

/** A group in the left pane (Places, Devices, Servers, Friends...). Sections are sorted by [order]. */
class LeftPaneSection(
    val id: String,
    /** Group heading; null for the first group, which has none. */
    val title: String?,
    val order: Int,
    val items: Flow<List<PlaceItem>>,
)

/** One row of the left pane. Tapping opens [target], or runs [onClick] when there is no target. */
data class PlaceItem(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val target: VPath? = null,
    val onClick: ((Navigator) -> Unit)? = null,
    /** Shows an Eject/Disconnect button when not null. */
    val onEject: (suspend () -> Unit)? = null,
    /** Small text under the label, e.g. free space. */
    val subtitle: String? = null,
    /** Fraction used (0..1) for a storage bar under the label, e.g. a disk; null shows no bar. */
    val usage: Float? = null,
    /** Offers "Remove" on long-press when not null (e.g. a bookmark). */
    val onRemove: (suspend () -> Unit)? = null,
)

/** Standard order values for left pane groups. */
object LeftPaneOrder {
    const val PLACES = 100
    const val DEVICES = 200
    const val SERVERS = 300
    const val FRIENDS = 400
}

/** A page under Settings. The shell lists [title]/[summary]; tapping shows [content] full screen with a back arrow. */
class SettingsPage(
    val id: String,
    val title: String,
    val order: Int,
    val icon: ImageVector? = null,
    val summary: String? = null,
    val content: @Composable () -> Unit,
)

/** A full screen a feature owns, opened with [Navigator.openScreen] (route = "<featureId>/<name>"). */
class FeatureScreen(val route: String, val content: @Composable (arg: String) -> Unit)

/** Drawn above everything; show something only when needed. */
class Overlay(val id: String, val content: @Composable () -> Unit)

/** A source of search results (the index, a remote server, friends' shares...). Results from all are merged. */
interface SearchSource {
    val id: String
    /**
     * Emits growing result lists for [query] (each emission replaces the previous one from this source).
     * Cancelled when the query changes, so keep it cancellable. Instant name matches first, slower ones later.
     */
    fun search(query: SearchQuery): Flow<List<SearchHit>>
}

data class SearchQuery(
    val text: String,
    val filters: SearchFilters = SearchFilters(),
    /** Search only under this folder, or everywhere if null. */
    val within: VPath? = null,
    val limit: Int = 200,
)

data class SearchFilters(
    val types: Set<FileType> = emptySet(),
    /** Epoch ms bounds on mtime; null = open. */
    val modifiedAfter: Long? = null,
    val modifiedBefore: Long? = null,
    val minSize: Long? = null,
    val maxSize: Long? = null,
    val locationKinds: Set<Location.Kind> = emptySet(),
    /** Package names, e.g. "com.tencent.mm". */
    val sourceApps: Set<String> = emptySet(),
    val starredOnly: Boolean = false,
)

enum class FileType { FOLDER, IMAGE, VIDEO, AUDIO, DOCUMENT, ARCHIVE, APK, OTHER }

data class SearchHit(
    val entry: FileEntry,
    /** Higher is better; sources use 0..1 so results merge sensibly. */
    val score: Float,
    val sourceId: String,
    /** Matching text to show under the name (content matches), if any. */
    val snippet: String? = null,
)

/** An action on selected files (menu item / toolbar button), e.g. "Send to friend". */
interface FileAction {
    val id: String
    val title: String
    val icon: ImageVector?
    /** Lower comes first in menus. */
    val order: Int get() = 1000
    /** Whether to offer it for [selection] (may be empty: an action on the current folder). */
    fun isAvailable(selection: List<FileEntry>, folder: VPath?): Boolean
    /** Runs on the main thread; launch long work in [ActionContext.scopeLaunch] or via [AppGraph.fileOps]. */
    fun run(context: ActionContext, selection: List<FileEntry>)
}

/** What a [FileAction] gets when it runs. */
class ActionContext(
    /** The current Activity (for dialogs, intents). */
    val activity: Context,
    val navigator: Navigator,
    /** The folder shown when the action was chosen. */
    val folder: VPath?,
    val scopeLaunch: (suspend () -> Unit) -> Unit,
)

/** Long-running background work (indexer, MCP server, Friends core). Started after the first frame. */
interface BackgroundService {
    val id: String
    /** Whether it is running, for Settings rows. */
    val running: StateFlow<Boolean>
    fun start(app: AppGraph)
    fun stop()
}

/** All registered features and their contributions, sorted. Filled at start-up by the app. */
class FeatureRegistry {
    @Volatile
    var all: List<Feature> = emptyList()
        private set

    fun register(feature: Feature) {
        if (all.none { it.id == feature.id }) all = all + feature
    }

    fun homeSections() = all.flatMap { it.homeSections() }.sortedBy { it.order }
    fun leftPaneSections() = all.flatMap { it.leftPaneSections() }.sortedBy { it.order }
    fun settingsPages() = all.flatMap { it.settingsPages() }.sortedBy { it.order }
    fun searchSources() = all.flatMap { it.searchSources() }
    fun fileActions() = all.flatMap { it.fileActions() }.sortedBy { it.order }
    fun services() = all.flatMap { it.services() }
    fun screens() = all.flatMap { it.screens() }
    fun overlays() = all.flatMap { it.overlays() }
    fun toolbarButtons() = all.flatMap { it.toolbarButtons() }.sortedBy { it.order }
    fun shareHandlers() = all.mapNotNull { it.shareHandler() }

    companion object {
        /** The meta-data value that marks a feature class name in a manifest. */
        const val MANIFEST_VALUE = "szfiles.feature"
    }
}
