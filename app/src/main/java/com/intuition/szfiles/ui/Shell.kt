package com.intuition.szfiles.ui

import com.intuition.szfiles.core.ui.*

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Eject
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.feature.LocalNavigator
import com.intuition.szfiles.core.feature.PlaceItem
import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.ui.preview.QuickPreview
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Folder
import kotlinx.coroutines.launch
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.SideEffect

/** The app's window. With [pick], another app is choosing files: the same browser, but a tap chooses (see Pick.kt). */
@Composable
fun Shell(pick: PickRequest? = null) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val app = remember { AppState(context, scope, snackbar, pick) }

    BackHandler { if (!app.handleBack()) (context as? Activity)?.finish() }
    // Shortcuts belong to the main window; the picker must not take them over (or clear them when it closes).
    if (pick == null) androidx.compose.runtime.DisposableEffect(app) {
        KeyRouter.handler = { shortcut(app, androidx.compose.ui.input.key.KeyEvent(it)) }
        onDispose { KeyRouter.handler = null }
    }
    // "Locate" from another app (ShowFile).
    if (pick == null) LaunchedEffect(app) {
        ShowFile.pending.collect { path -> if (path != null) { ShowFile.pending.value = null; app.locate(path) } }
    }
    // Only files the other app takes can be ticked, and only when it takes several.
    if (pick != null) LaunchedEffect(app) {
        snapshotFlow { app.pane.selection.values.toList() }.collect { sel ->
            sel.filter { !pick.multiple || !pick.accepts(it) }.forEach { app.pane.selection.remove(it.path) }
        }
    }

    CompositionLocalProvider(LocalNavigator provides app, com.intuition.szfiles.core.feature.LocalChoosable provides pick?.let { p -> { e -> p.accepts(e) } }) {
        BoxWithConstraints(
            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface),
        ) {
            val wide = maxWidth >= 600.dp
            Column(Modifier.fillMaxSize().then(
                if (pick != null) Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)) else Modifier,
            )) {
            if (pick != null) PickHeader(pick)
            if (wide) {
                Row(Modifier.fillMaxSize()) {
                    val paneWidth = if (this@BoxWithConstraints.maxWidth >= 840.dp) 280.dp else 256.dp
                    if (!app.sidebarHidden) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.width(paneWidth).fillMaxHeight(),
                        ) { LeftPane(app, phone = false) }
                        // LCD: the tone difference is the edge; e-ink has no tones, so a line.
                        if (LocalSz.current.eink) Box(Modifier.width(2.dp).fillMaxHeight().background(Color.Black))
                    }
                    Main(app, wide = true)
                }
            } else {
                val drawer = rememberDrawerState(DrawerValue.Closed)
                LaunchedEffect(app.drawerOpen) { if (app.drawerOpen) drawer.open() else drawer.close() }
                LaunchedEffect(drawer) { snapshotFlow { drawer.currentValue }.collect { app.drawerOpen = it == DrawerValue.Open } }
                val w = (LocalConfiguration.current.screenWidthDp - 56).coerceAtMost(320)
                ModalNavigationDrawer(
                    drawerState = drawer,
                    gesturesEnabled = !app.searching,
                    drawerContent = {
                        ModalDrawerSheet(Modifier.width(w.dp), drawerContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                            drawerShape = RoundedCornerShape(topEnd = 16.dp, bottomEnd = 16.dp)) { LeftPane(app, phone = true) }
                    },
                ) { Main(app, wide = false) }
            }
            }
            app.pages.lastOrNull()?.let { PageHost(app, it) }
            Dialogs(app)
            app.preview?.let { p ->
                QuickPreview(p.entries, p.start, onDismiss = { app.preview = null }, onOpenWith = { app.launchFile(it, chooser = true) })
            }
            if (pick == null) for (o in remember { AppGraph.features.overlays() }) o.content()
        }
    }
}

@Composable
private fun Main(app: AppState, wide: Boolean) {
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
        if (app.tabs.size >= 2 && app.pick == null) TabStrip(app, wide)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val tab = app.tab
            key(tab) {
                if (tab.panes.size == 1) PaneView(app, tab, 0, wide, Modifier.fillMaxSize())
                else Split(app, tab, wide, sideBySide = maxWidth > maxHeight, total = if (maxWidth > maxHeight) maxWidth.value else maxHeight.value)
            }
        }
        val pane = app.pane
        Column(Modifier.windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime).only(WindowInsetsSides.Bottom))) {
            SnackbarHost(app.snackbar) { Snackbar(it, Modifier.padding(horizontal = 16.dp), shape = RoundedCornerShape(12.dp)) }
            val pick = app.pick
            if (pick == null) ProgressCapsule(app)
            if (pick == null && !pane.selecting && !app.searching) PasteBar(app, pane.folder)
            if (pick == null && !pane.selecting && !app.searching) IncomingBar(app, pane.folder)
            if (pick != null && pane.selecting) PickBar(app, pick, wide)
            else if (pane.selecting) ActionBar(app, pane, sideBySide = app.tab.panes.size > 1 && LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp })
            else Box(Modifier.fillMaxWidth(), Alignment.Center) { Box(Modifier.widthIn(max = if (wide) 640.dp else 10_000.dp)) { SearchBand(app) } }
        }
    }
}

@Composable
private fun Split(app: AppState, tab: TabState, wide: Boolean, sideBySide: Boolean, total: Float) {
    val density = LocalDensity.current
    val handle = @Composable { m: Modifier ->
        Box(
            m.background(MaterialTheme.colorScheme.surface).pointerInput(sideBySide) {
                detectDragGestures(onDragEnd = { if (kotlin.math.abs(tab.split - 0.5f) < 0.05f) tab.split = 0.5f }) { c, d ->
                    c.consume()
                    val delta = with(density) { (if (sideBySide) d.x else d.y).toDp().value } / total
                    tab.split = (tab.split + delta).coerceIn(0.2f, 0.8f)
                }
            }.pointerInput(Unit) { detectTapGestures(onDoubleTap = { tab.split = 0.5f }) },
            Alignment.Center,
        ) {
            val eink = LocalSz.current.eink
            val line = if (eink) 2.dp else 1.dp
            Box(Modifier.background(if (eink) Color.Black else MaterialTheme.colorScheme.outlineVariant).then(if (sideBySide) Modifier.width(line).fillMaxHeight() else Modifier.height(line).fillMaxWidth()))
            Box(Modifier.background(MaterialTheme.colorScheme.outline, CircleShape).then(if (sideBySide) Modifier.size(4.dp, 32.dp) else Modifier.size(32.dp, 4.dp)))
        }
    }
    if (sideBySide) Row(Modifier.fillMaxSize()) {
        PaneView(app, tab, 0, wide, Modifier.weight(tab.split).fillMaxHeight())
        handle(Modifier.width(24.dp).fillMaxHeight())
        PaneView(app, tab, 1, wide, Modifier.weight(1 - tab.split).fillMaxHeight())
    } else Column(Modifier.fillMaxSize()) {
        PaneView(app, tab, 0, wide, Modifier.weight(tab.split).fillMaxWidth())
        handle(Modifier.height(24.dp).fillMaxWidth())
        PaneView(app, tab, 1, wide, Modifier.weight(1 - tab.split).fillMaxWidth())
    }
}

@Composable
private fun PaneView(app: AppState, tab: TabState, index: Int, wide: Boolean, modifier: Modifier) {
    val pane = tab.panes.getOrNull(index) ?: return
    val active = tab.active == index
    val activate = { if (tab.active != index) tab.active = index }
    Column(modifier.pointerInput(index) {
        awaitPointerEventScope { while (true) { awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial); activate() } }
    }) {
        PaneTopBar(app, pane, first = index == 0, wide = wide, showActiveLine = tab.panes.size > 1, active = active)
        val loc = pane.loc
        val enter = folderEnter(loc)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (app.searching && active) SearchResults(app)
            else Box(Modifier.fillMaxSize().graphicsLayer {
                val f = enter.progress.value
                if (f < 1f) { alpha = f; translationX = (1f - f) * enter.direction * 24.dp.toPx(); clip = true }
            }) {
                when (loc) {
                    Loc.Home -> HomeView(app)
                    is Loc.Folder -> FolderView(app, pane, loc.path, onActivate = activate)
                }
            }
        }
    }
}

/** The new folder slides 24 dp in from the side it comes from and fades in, 180 ms (DESIGN.md § 24); none on e-ink. */
private class FolderEnter(val progress: Animatable<Float, *>, val direction: Float)

@Composable
private fun folderEnter(loc: Loc): FolderEnter {
    val last = remember { arrayOfNulls<Loc>(1) }
    val eink = LocalSz.current.eink
    // Created in the same composition as the new folder, so its first frame already starts the motion.
    val e = remember(loc) {
        val prev = last[0]
        val animate = prev != null && prev != loc && !eink
        val depth = { l: Loc? -> if (l is Loc.Folder) l.path.toString().trimEnd('/').count { it == '/' } else 0 }
        FolderEnter(Animatable(if (animate) 0f else 1f), if (depth(loc) >= depth(prev)) 1f else -1f)
    }
    SideEffect { last[0] = loc }
    LaunchedEffect(e) { if (e.progress.value < 1f) e.progress.animateTo(1f, tween(180, easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f))) }
    return e
}

// ---- Tabs ----------------------------------------------------------------------------------------------------

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TabStrip(app: AppState, wide: Boolean) {
    val cs = MaterialTheme.colorScheme
    val eink = LocalSz.current.eink
    Row(Modifier.fillMaxWidth().height(if (wide) 40.dp else 36.dp).background(cs.surfaceContainer)
        .then(if (eink) Modifier.drawBehind { drawLine(Color.Black, Offset(0f, size.height - 1f), Offset(size.width, size.height - 1f), 2f) } else Modifier),
        verticalAlignment = Alignment.Bottom) {
        LazyRow(Modifier.weight(1f)) {
            itemsIndexed(app.tabs, key = { _, t -> System.identityHashCode(t) }) { i, t ->
                val active = i == app.activeTab
                var menu by remember { mutableStateOf(false) }
                var dx by remember { mutableFloatStateOf(0f) }
                var w by remember { mutableFloatStateOf(1f) }
                val hover = remember { MutableInteractionSource() }
                val hovered by hover.collectIsHoveredAsState()
                val tabShape = RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp)
                Box(Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)) {
                    Row(
                        Modifier.padding(start = if (i == 0) 4.dp else 0.dp).height(if (wide) 36.dp else 32.dp).widthIn(min = 96.dp, max = if (wide) 220.dp else 160.dp)
                            .graphicsLayer { translationX = dx }
                            .onSizeChanged { w = it.width.toFloat() }
                            .background(if (active) cs.surface else Color.Transparent, tabShape)
                            .then(if (eink && active) Modifier.border(2.dp, Color.Black, tabShape) else Modifier)
                            .hoverable(hover)
                            .pointerInput(i, app.tabs.size) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = { dx = 0f },
                                    onDragEnd = { if (kotlin.math.abs(dx) < 8f) menu = true; dx = 0f },
                                    onDragCancel = { dx = 0f },
                                ) { c, d ->
                                    c.consume(); dx += d.x
                                    if (dx > w * 0.6f && i < app.tabs.size - 1) { app.moveTab(i, i + 1); dx -= w }
                                    if (dx < -w * 0.6f && i > 0) { app.moveTab(i, i - 1); dx += w }
                                }
                            }
                            .combinedClickable(onClick = { app.activeTab = i }, onLongClick = null)
                            .dropTarget(app, (t.pane.loc as? Loc.Folder)?.path ?: AppGraph.vfs.home)
                            .padding(start = 12.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val home = t.pane.loc is Loc.Home
                        Icon(if (home) Icons.Outlined.Home else Icons.Outlined.Folder, null, Modifier.size(16.dp), tint = if (active) cs.onSurface else cs.onSurfaceVariant)
                        Spacer(Modifier.width(8.dp))
                        Text(t.title, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = if (wide) MaterialTheme.typography.titleSmall else MaterialTheme.typography.labelMedium,
                            color = if (active) cs.onSurface else cs.onSurfaceVariant)
                        if (active || (wide && hovered)) IconButton(onClick = { app.closeTab(i) }, Modifier.size(32.dp)) {
                            Icon(Icons.Rounded.Close, "Close tab", Modifier.size(16.dp), tint = cs.onSurfaceVariant)
                        }
                        else Spacer(Modifier.width(if (wide) 32.dp else 8.dp))
                    }
                    SzMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text("Close") }, onClick = { menu = false; app.closeTab(i) })
                        DropdownMenuItem(text = { Text("Close other tabs") }, onClick = { menu = false; app.closeOtherTabs(i) })
                        DropdownMenuItem(text = { Text("Duplicate") }, onClick = { menu = false; app.duplicateTab(i) })
                    }
                }
            }
        }
        IconButton(onClick = { app.newTab() }, Modifier.size(if (wide) 40.dp else 36.dp)) { Icon(Icons.Rounded.Add, "New tab", Modifier.size(20.dp), tint = cs.onSurfaceVariant) }
    }
}

// ---- Left pane -----------------------------------------------------------------------------------------------

/** Places, devices and what features add (servers, friends); Settings pinned at the bottom (DESIGN.md § 14). */
@Composable
fun LeftPane(app: AppState, phone: Boolean) {
    val sections = remember { AppGraph.features.leftPaneSections() }
    val current = app.pane.folder
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxHeight().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start))) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 12.dp)) {
            if (phone) Box(Modifier.fillMaxWidth().height(56.dp).padding(start = 28.dp), Alignment.CenterStart) {
                Text("SZ Files", style = MaterialTheme.typography.titleMedium)
            }
            // The start view (Unified Download, Recent, Most used, Favorites), always first.
            PlaceRow(
                app,
                PlaceItem("start", "Home", Icons.Rounded.Home, onClick = { it.home() }),
                selected = app.pane.loc is Loc.Home && app.pages.isEmpty() && !app.searching,
            )
            for (section in sections) {
                val all by section.items.collectAsState(initial = emptyList())
                // Choosing files: only places on this device, without eject or bookmark editing.
                val items = if (app.pick == null) all
                else all.filter { it.target?.let(::pickable) == true }.map { it.copy(onEject = null, onRemove = null) }
                if (items.isEmpty()) continue
                section.title?.let {
                    Box(Modifier.fillMaxWidth().padding(top = 16.dp).height(36.dp).padding(start = 28.dp), Alignment.CenterStart) {
                        Text(it, style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
                    }
                }
                for (item in items) PlaceRow(app, item, selected = item.target != null && item.target == current)
            }
            Spacer(Modifier.height(12.dp))
        }
        if (app.pick == null) {
            HorizontalDivider(color = cs.outlineVariant)
            Spacer(Modifier.height(4.dp))
            PlaceRow(app, PlaceItem("settings", "Settings", Icons.Rounded.Settings, onClick = { it.openSettings() }), selected = app.pages.lastOrNull() is Page.Settings)
            Spacer(Modifier.height(8.dp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlaceRow(app: AppState, item: PlaceItem, selected: Boolean) {
    val cs = MaterialTheme.colorScheme
    val sz = LocalSz.current
    val scope = rememberCoroutineScope()
    var ejecting by remember { mutableStateOf(false) }
    var removeMenu by remember { mutableStateOf(false) }
    val tall = item.usage != null || item.subtitle != null
    // Friends rows speak in jade: they lead to people (DESIGN.md § 3).
    val friends = item.id.startsWith("friends")
    val selBg = if (friends) cs.tertiaryContainer else cs.primaryContainer
    val selFg = if (friends) cs.onTertiaryContainer else cs.onPrimaryContainer
    Row(
        Modifier.padding(horizontal = 12.dp).fillMaxWidth().heightIn(min = if (tall) 56.dp else 48.dp)
            .clip(CircleShape)
            .background(if (selected) selBg else Color.Transparent)
            .combinedClickable(
                onClick = { val t = item.target; if (t != null) app.open(t) else item.onClick?.invoke(app); app.drawerOpen = false },
                onLongClick = item.onRemove?.let { { removeMenu = true } },
            )
            .then(item.target?.takeIf { it.scheme != Schemes.RECENT && it.scheme != Schemes.STARRED }?.let { Modifier.dropTarget(app, it) } ?: Modifier)
            .padding(start = 16.dp, end = if (item.onEject != null) 0.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (selected) IconStyle.filled(item.icon) else IconStyle.line(item.icon), null, Modifier.size(20.dp),
            tint = when {
                selected -> selFg
                friends && !sz.eink -> cs.tertiary
                else -> cs.onSurfaceVariant
            },
        )
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f).padding(vertical = if (tall) 6.dp else 0.dp)) {
            Text(item.label, style = if (selected) MaterialTheme.typography.labelLarge else MaterialTheme.typography.bodyMedium,
                color = if (selected) selFg else cs.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            item.subtitle?.let {
                Text(it, style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    color = if (selected) selFg else cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            item.usage?.let {
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { it }, modifier = Modifier.fillMaxWidth(0.7f).height(2.dp).clip(CircleShape)
                        .then(if (sz.eink) Modifier.border(0.5.dp, Color.Black, CircleShape) else Modifier),
                    color = if (selected) selFg else cs.primary,
                    trackColor = sz.progressTrack, drawStopIndicator = {}, gapSize = 0.dp,
                )
            }
        }
        item.onRemove?.let { remove ->
            Box {
                SzMenu(removeMenu, { removeMenu = false }) {
                    androidx.compose.material3.DropdownMenuItem(text = { Text("Remove from bookmarks") }, onClick = {
                        removeMenu = false; scope.launch { remove() }
                    })
                }
            }
        }
        item.onEject?.let { eject ->
            if (ejecting) Box(Modifier.size(48.dp), Alignment.Center) {
                if (sz.eink) Text("…", style = MaterialTheme.typography.labelLarge)
                else CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            }
            else IconButton(onClick = {
                ejecting = true
                scope.launch {
                    runCatching { eject() }.onFailure { app.showMessage("Couldn't eject ${item.label}") }
                    ejecting = false
                }
            }) { Icon(Icons.Rounded.Eject, "Eject ${item.label}", Modifier.size(20.dp), tint = cs.onSurfaceVariant) }
        }
    }
}

// ---- Keyboard ------------------------------------------------------------------------------------------------

/** Tablet keyboard shortcuts, fed by the Activity so they work whatever has focus. */
object KeyRouter {
    var handler: ((android.view.KeyEvent) -> Boolean)? = null
}

private fun shortcut(app: AppState, e: androidx.compose.ui.input.key.KeyEvent): Boolean {
    if (e.type != KeyEventType.KeyDown) return false
    val pane = app.pane
    val sel = pane.selection.values.toList()
    val typing = app.searching || app.editingPath || app.dialog != null
    val ctrl = e.isCtrlPressed
    when {
        ctrl && e.key == Key.T -> app.newTab(pane.loc)
        ctrl && e.key == Key.W -> app.closeTab(app.activeTab)
        ctrl && e.key == Key.Tab -> app.activeTab = (app.activeTab + if (e.isShiftPressed) app.tabs.size - 1 else 1) % app.tabs.size
        ctrl && e.key == Key.L -> { if (pane.folder != null) app.editingPath = true else return false }
        ctrl && e.key == Key.F -> app.search(app.searchText)
        ctrl && e.key == Key.H -> app.set(com.intuition.szfiles.core.settings.CoreSettings.showHidden, !app.showHidden)
        ctrl && (e.key == Key.Equals || e.key == Key.Plus || e.key == Key.NumPadAdd) -> app.zoom(+1)
        ctrl && (e.key == Key.Minus || e.key == Key.NumPadSubtract) -> app.zoom(-1)
        e.key == Key.Escape && app.dialog == null && app.editingPath -> app.editingPath = false
        e.key == Key.Escape && app.dialog == null && app.searching -> app.closeSearch()
        typing -> return false
        ctrl && e.key == Key.A -> pane.selectAll()
        ctrl && e.key == Key.I -> pane.invert()
        ctrl && e.key == Key.C -> { if (sel.isEmpty()) return false; app.copy(sel, cut = false) }
        ctrl && e.key == Key.X -> { if (sel.isEmpty()) return false; app.copy(sel, cut = true) }
        ctrl && e.key == Key.V -> { pane.folder?.let { app.paste(it) } ?: return false }
        ctrl && e.key == Key.Z && e.isShiftPressed -> app.redo()
        ctrl && e.key == Key.Z -> app.undo()
        ctrl && e.key == Key.Y -> app.redo()
        ctrl && e.key == Key.N && e.isShiftPressed -> pane.folder?.let { app.dialog = DialogState.NewItem(it, true) } ?: return false
        e.key == Key.F2 -> { val one = sel.singleOrNull() ?: return false; app.dialog = DialogState.Rename(one) }
        e.key == Key.F3 -> app.toggleSplit()
        e.key == Key.F9 -> app.sidebarHidden = !app.sidebarHidden
        e.key == Key.Delete || e.key == Key.Backspace && ctrl -> {
            if (sel.isEmpty()) return false
            if (e.isShiftPressed) app.dialog = DialogState.DeleteForGood(sel) else app.delete(sel)
        }
        e.isAltPressed && e.key == Key.DirectionLeft -> pane.goBack()
        e.isAltPressed && e.key == Key.DirectionRight -> pane.goForward()
        e.isAltPressed && e.key == Key.DirectionUp -> pane.up()
        e.isAltPressed && e.key == Key.Home -> app.home()
        e.key == Key.Escape -> { if (pane.selecting) pane.selection.clear() else return false }
        e.key == Key.Enter && sel.size == 1 -> app.openFile(sel[0])
        e.key == Key.Spacebar && sel.size == 1 && !sel[0].isDir -> app.openFile(sel[0])
        else -> return false
    }
    return true
}

