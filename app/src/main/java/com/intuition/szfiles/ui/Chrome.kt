package com.intuition.szfiles.ui

import androidx.compose.foundation.border

import com.intuition.szfiles.core.ui.*

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.rounded.SdCard
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.outlined.ViewSidebar
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.runtime.collectAsState
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.foundation.BorderStroke
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.feature.ActionContext
import com.intuition.szfiles.core.ops.FileJob
import com.intuition.szfiles.core.ops.JobProgress
import com.intuition.szfiles.core.ops.JobRequest
import com.intuition.szfiles.core.ops.JobState
import com.intuition.szfiles.core.settings.CoreSettings
import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.core.vfs.Location
import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath
import kotlinx.coroutines.launch

/** The 56 dp bar on top of a pane: where you are (path bar), view toggle and menu; or the selection count. */
@Composable
fun PaneTopBar(app: AppState, pane: PaneState, first: Boolean, wide: Boolean, showActiveLine: Boolean, active: Boolean) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.background(cs.surface)) {
        Box(Modifier.fillMaxWidth().height(2.dp).background(if (showActiveLine && active) LocalSz.current.activePane else Color.Transparent))
        Row(Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (pane.selecting) {
                IconButton(onClick = { pane.selection.clear() }) { Icon(Icons.Rounded.Close, "Stop selecting") }
                Text("${pane.selection.size} selected", style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                    modifier = Modifier.weight(1f).padding(start = 4.dp))
                IconButton(onClick = { pane.selectAll() }) { Icon(Icons.Outlined.SelectAll, "Select all") }
                if (app.pick != null) return@Row
                var more by remember { mutableStateOf(false) }
                Box {
                    IconButton(onClick = { more = true }) { Icon(Icons.Rounded.MoreVert, "More options") }
                    SzMenu(more, { more = false }) {
                        DropdownMenuItem(text = { Text("Invert selection") }, onClick = { pane.invert(); more = false })
                        val kinds = pane.selection.values.map { FileKind.of(it) }.toSet()
                        if (kinds.size == 1) DropdownMenuItem(text = { Text("Select all of this type") }, onClick = {
                            val k = kinds.first(); pane.shown.filter { FileKind.of(it) == k }.forEach { pane.select(it) }; more = false
                        })
                    }
                }
                return@Row
            }
            if (first && !wide) IconButton(onClick = { app.drawerOpen = true }) { Icon(Icons.Rounded.Menu, "Places") }
            if (first && wide) IconButton(onClick = { app.sidebarHidden = !app.sidebarHidden }) { Icon(Icons.Outlined.ViewSidebar, "Show or hide places") }
            if (wide) {
                IconButton(onClick = { pane.goBack() }, enabled = pane.back.isNotEmpty()) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                IconButton(onClick = { pane.goForward() }, enabled = pane.forward.isNotEmpty()) { Icon(Icons.AutoMirrored.Rounded.ArrowForward, "Forward") }
            }
            when (val l = pane.loc) {
                Loc.Home -> Text("SZ Files", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).padding(start = 8.dp))
                is Loc.Folder -> PathBar(app, pane, l.path, Modifier.weight(1f))
            }
            if (first && app.pick == null) for (b in remember { AppGraph.features.toolbarButtons() }) {
                val n = b.badge?.collectAsState(0)?.value ?: 0
                IconButton(onClick = { b.onClick(app) }) {
                    BadgedBox(badge = { if (n > 0) Badge(containerColor = MaterialTheme.colorScheme.tertiary, contentColor = MaterialTheme.colorScheme.onTertiary) { Text(if (n > 99) "99+" else "$n") } }) { Icon(IconStyle.line(b.icon), b.label) }
                }
            }
            if (pane.loc is Loc.Folder) IconButton(onClick = {
                app.set(CoreSettings.viewMode, if (app.viewMode == "grid") "list" else "grid")
            }) {
                if (app.viewMode == "grid") Icon(Icons.AutoMirrored.Outlined.ViewList, "Show as list") else Icon(Icons.Outlined.GridView, "Show as grid")
            }
            var more by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { more = true }) { Icon(Icons.Rounded.MoreVert, "More options") }
                PaneMenu(app, pane, more) { more = false }
            }
        }
    }
}

/** The pane's overflow menu (also the current crumb's menu). */
@Composable
fun PaneMenu(app: AppState, pane: PaneState, expanded: Boolean, onDismiss: () -> Unit) {
    var sort by remember { mutableStateOf(false) }
    val folder = pane.folder
    val writable = folder != null && runCatching { AppGraph.vfs.provider(folder).capabilities(folder).write }.getOrDefault(false)
    val ctx = LocalContext.current
    SzMenu(expanded, onDismiss) {
        @Composable fun item(label: String, action: () -> Unit) = DropdownMenuItem(text = { Text(label) }, onClick = { onDismiss(); action() })
        // Choosing files: how the folder looks, nothing that changes files or opens other screens.
        if (app.pick != null) {
            if (folder != null) {
                if (app.pick.multiple) item("Select all") { pane.selectAll() }
                DropdownMenuItem(text = { Text("Sort by…") }, onClick = { onDismiss(); sort = true })
            }
            DropdownMenuItem(
                text = { Text("Show hidden files") },
                trailingIcon = { if (app.showHidden) Icon(Icons.Rounded.Check, null) },
                onClick = { app.set(CoreSettings.showHidden, !app.showHidden); onDismiss() },
            )
            return@SzMenu
        }
        if (folder != null && writable) {
            item("New folder") { app.dialog = DialogState.NewItem(folder, true) }
            item("New file") { app.dialog = DialogState.NewItem(folder, false) }
            if (app.clip != null) item("Paste") { app.paste(folder) }
        }
        if (folder != null) {
            item("Select all") { pane.selectAll() }
            DropdownMenuItem(text = { Text("Sort by…") }, onClick = { onDismiss(); sort = true })
        }
        DropdownMenuItem(
            text = { Text("Show hidden files") },
            trailingIcon = { if (app.showHidden) Icon(Icons.Rounded.Check, null) },
            onClick = { app.set(CoreSettings.showHidden, !app.showHidden); onDismiss() },
        )
        if (folder != null && folder.scheme != Schemes.TRASH) {
            if (app.isBookmarked(folder)) item("Remove from bookmarks") { app.bookmark(folder, false) }
            else item("Add to bookmarks") { app.bookmark(folder, true) }
        }
        if (pane.forward.isNotEmpty()) item("Forward") { pane.goForward() }
        item("New tab") { app.newTab(pane.loc) }
        item(if (app.tab.panes.size > 1) "Close split view" else "Split view") { app.toggleSplit() }
        if (folder?.scheme == Schemes.TRASH) item("Empty Trash") { app.dialog = DialogState.EmptyTrash }
        if (folder != null && folder.scheme == Schemes.FILE) item("Properties") {
            app.scope.launch { runCatching { AppGraph.vfs.provider(folder).stat(folder) }.onSuccess { app.dialog = DialogState.Properties(it) } }
        }
        for (a in remember { AppGraph.features.fileActions() }) {
            if (a.isAvailable(emptyList(), folder)) DropdownMenuItem(text = { Text(a.title) }, onClick = {
                onDismiss(); a.run(ActionContext(ctx, app, folder) { block -> app.scope.launch { block() } }, emptyList())
            })
        }
        item("Settings") { app.openSettings() }
    }
    if (sort) Box { SortMenu(app, true) { sort = false } }
}

/** Breadcrumbs in a pill; long-press (or Ctrl+L) edits the path as text. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PathBar(app: AppState, pane: PaneState, path: VPath, modifier: Modifier) {
    val cs = MaterialTheme.colorScheme
    val editing = app.editingPath && pane === app.pane
    Box(
        modifier.height(40.dp).background(cs.surfaceContainerHigh, CircleShape)
            .then(if (LocalSz.current.eink) Modifier.border(1.5.dp, Color.Black, CircleShape) else Modifier)
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (editing) {
            val focus = remember { FocusRequester() }
            val text = readablePath(path)
            var value by remember(path) { mutableStateOf(TextFieldValue(text, TextRange(0, text.length))) }
            LaunchedEffect(Unit) { focus.requestFocus() }
            fun go() {
                val t = value.text.trim()
                app.editingPath = false
                val p = parseTyped(t) ?: AppGraph.vfs.home.resolve(t)
                app.scope.launch {
                    val r = runCatching { AppGraph.vfs.provider(p).stat(p) }
                    val ok = r.getOrNull()
                    val err = r.exceptionOrNull()
                    when {
                        err is com.intuition.szfiles.core.vfs.VfsException.AuthRequired ||
                            err is com.intuition.szfiles.core.vfs.VfsException.Unavailable -> app.open(p)
                        ok == null -> app.showMessage("There's no folder at $t")
                        ok.isDir -> app.open(p)
                        else -> app.openFile(ok)
                    }
                }
            }
            BasicTextField(
                value, { value = it }, singleLine = true,
                textStyle = SzType.path.copy(color = cs.onSurface),
                cursorBrush = SolidColor(cs.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onGo = { go() }),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).focusRequester(focus)
                    .onFocusChanged { if (!it.isFocused && app.editingPath) { /* stays until Enter/Esc/back */ } }
                    .onPreviewKeyEvent {
                        when (it.key) {
                            Key.Escape -> { app.editingPath = false; true }
                            Key.Enter, Key.NumPadEnter -> { go(); true }
                            else -> false
                        }
                    },
            )
            return@Box
        }
        val scroll = rememberScrollState()
        val crumbs = remember(path) { crumbsFor(path) }
        // A deep folder: the bar starts at the first whole crumb whose tail fits, never at a cut piece or a lone "›".
        val starts = remember(path) { IntArray(crumbs.size + 1) }
        var viewport by remember { mutableIntStateOf(0) }
        var first by remember(path) { mutableIntStateOf(0) }
        var measured by remember(path) { mutableIntStateOf(0) }
        LaunchedEffect(measured, viewport) {
            if (measured == 0 || viewport == 0) return@LaunchedEffect
            val end = starts[crumbs.size]
            first = (0 until crumbs.size).firstOrNull { end - starts[it] <= viewport } ?: (crumbs.size - 1)
        }
        val gap = if (first > 0) (viewport - (starts[crumbs.size] - starts[first])).coerceAtLeast(0) else 0
        LaunchedEffect(first, gap, scroll.maxValue) { scroll.scrollTo(if (first > 0) starts[first] else 0) }
        Row(
            Modifier.fillMaxWidth().onSizeChanged { viewport = it.width }.fadeStart(scroll.value > 0)
                .horizontalScroll(scroll)
                .combinedClickable(onClick = {}, onLongClick = { app.editingPath = true }),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            crumbs.forEachIndexed { i, (label, target, icon) ->
                val last = i == crumbs.size - 1
                if (i > 0) Icon(Icons.Rounded.ChevronRight, null, Modifier.size(16.dp), tint = cs.onSurfaceVariant)
                var menu by remember { mutableStateOf(false) }
                Box(Modifier.onPlaced {
                    val x = it.positionInParent().x.toInt()
                    starts[i] = x
                    if (last && starts[crumbs.size] != x + it.size.width) { starts[crumbs.size] = x + it.size.width; measured++ }
                }) {
                    Row(
                        Modifier.heightIn(min = 36.dp).clip36()
                            .combinedClickable(
                                onClick = { if (last) menu = true else app.open(target) },
                                onLongClick = { app.editingPath = true },
                            )
                            .dropTarget(app, target)
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (icon != null) Icon(icon, label, Modifier.size(20.dp), tint = if (last) cs.onSurface else cs.onSurfaceVariant)
                        if (icon == null || last && crumbs.size == 1) {
                            if (icon != null) Spacer(Modifier.width(6.dp))
                            Text(label, maxLines = 1,
                                style = if (last) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
                                color = if (last) cs.onSurface else cs.onSurfaceVariant)
                        }
                    }
                    if (last) PaneMenu(app, pane, menu) { menu = false }
                }
            }
            if (gap > 0) Spacer(Modifier.width(with(LocalDensity.current) { gap.toDp() }))
        }
    }
}

/** Scrolled to a deep folder: the start fades a little, a hint that more of the path is to the left. */
private fun Modifier.fadeStart(on: Boolean) = if (!on) this else this
    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
    .drawWithContent {
        drawContent()
        val w = 16.dp.toPx().coerceAtMost(size.width / 3)
        drawRect(Brush.horizontalGradient(0f to Color.Transparent, 1f to Color.Black, startX = 0f, endX = w),
            size = Size(w, size.height), blendMode = BlendMode.DstIn)
    }

private fun Modifier.clip36() = this.then(Modifier.background(Color.Transparent, CircleShape))

/** Crumbs from the place's root: (label, path, icon for the root). */
private fun crumbsFor(path: VPath): List<Triple<String, VPath, ImageVector?>> {
    val loc = AppGraph.vfs.locationOf(path)
    val root = loc?.root ?: path.root
    val rootIcon: ImageVector? = when (loc?.kind) {
        Location.Kind.INTERNAL -> IconStyle.line(Icons.Rounded.PhoneAndroid)
        Location.Kind.SD_CARD -> IconStyle.line(Icons.Rounded.SdCard)
        Location.Kind.USB -> IconStyle.line(Icons.Rounded.Usb)
        else -> null
    }
    val out = ArrayList<Triple<String, VPath, ImageVector?>>()
    out += Triple(loc?.label ?: placeLabel(root), root, rootIcon)
    var cur = root
    val rel = if (root.isRoot) path.segments else path.path.removePrefix(root.path).trim('/').split('/').filter { it.isNotEmpty() }
    for (seg in rel) { cur = cur.resolve(seg); out += Triple(seg, cur, null) }
    return out
}

/** The More menu for selected items (and the right-click menu). Hidden, not greyed, when unavailable. */
@Composable
fun ItemMenu(app: AppState, pane: PaneState, sel: List<FileEntry>, expanded: Boolean, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val folder = pane.folder
    SzMenu(expanded, onDismiss) {
        @Composable fun item(label: String, action: () -> Unit) = DropdownMenuItem(text = { Text(label) }, onClick = { onDismiss(); action() })
        if (sel.isEmpty()) {
            if (folder != null) {
                item("New folder") { app.dialog = DialogState.NewItem(folder, true) }
                item("New file") { app.dialog = DialogState.NewItem(folder, false) }
                if (app.clip != null) item("Paste") { app.paste(folder) }
                item("Select all") { pane.selectAll() }
            }
            return@SzMenu
        }
        val one = sel.singleOrNull()
        val inTrash = sel.all { it.path.scheme == Schemes.TRASH }
        if (inTrash) {
            item("Restore") { app.restore(sel) }
            item("Delete for good") { app.dialog = DialogState.DeleteForGood(sel) }
            return@SzMenu
        }
        val local = sel.all { it.path.scheme == Schemes.FILE }
        if (one != null && one.path.parent != folder) item("Show in folder") { app.showInFolder(one) }
        if (one != null && local) item("Rename") { app.dialog = DialogState.Rename(one) }
        if (sel.size > 1 && local) item("Rename…") { app.dialog = DialogState.BatchRename(sel) }
        val allStarred = sel.all { app.isStarred(it.path) }
        item(if (allStarred) "Unstar" else "Star") { app.star(sel, !allStarred) }
        if (local && folder != null && folder.scheme == Schemes.FILE) item("Compress…") { app.dialog = DialogState.Compress(sel, folder) }
        if (one != null && app.canExtract(one)) item("Extract here") { app.extract(one, one.path.parent!!) }
        if (app.tab.other?.folder != null) {
            item("Copy to other pane") { app.toOtherPane(sel, move = false) }
            item("Move to other pane") { app.toOtherPane(sel, move = true) }
        }
        if (one != null && !one.isDir) item("Open with…") { app.launchFile(one, chooser = true) }
        if (one != null && !one.isDir && one.extension == "apk") item("Install") { app.launchFile(one, chooser = false) }
        if (one != null && one.isDir) item("Open in new tab") { app.openInNewTab(one.path) }
        if (sel.any { !it.isDir }) item("Share") { app.share(sel) }
        if (local) item("Delete for good") { app.dialog = DialogState.DeleteForGood(sel) }
        for (a in remember { AppGraph.features.fileActions() }) {
            if (a.isAvailable(sel, folder)) DropdownMenuItem(text = { Text(a.title) }, onClick = {
                onDismiss(); a.run(ActionContext(ctx, app, folder) { block -> app.scope.launch { block() } }, sel)
            })
        }
        if (one != null) item("Properties") { app.dialog = DialogState.Properties(one) }
    }
}

/** Replaces the search band while something is selected: five equal slots (DESIGN.md § 11). */
@Composable
fun ActionBar(app: AppState, pane: PaneState, sideBySide: Boolean) {
    val sel = pane.selection.values.toList()
    val other = app.tab.other?.folder
    val inTrash = pane.folder?.scheme == Schemes.TRASH
    var more by remember { mutableStateOf(false) }
    Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().height(72.dp), verticalAlignment = Alignment.CenterVertically) {
            @Composable fun slot(icon: ImageVector, label: String, onClick: () -> Unit) {
                Column(
                    Modifier.weight(1f).height(72.dp).clickable(onClick = onClick),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                ) {
                    Icon(icon, null, Modifier.size(24.dp))
                    Spacer(Modifier.height(4.dp))
                    Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
            }
            if (inTrash) {
                slot(Icons.Outlined.RestoreFromTrash, "Restore") { app.restore(sel) }
                slot(Icons.Outlined.DeleteForever, "Delete") { app.dialog = DialogState.DeleteForGood(sel) }
            } else {
                val arrowCopy = if (sideBySide) "Copy →" else if (app.tab.active == 0) "Copy ↓" else "Copy ↑"
                val arrowMove = if (sideBySide) "Move →" else if (app.tab.active == 0) "Move ↓" else "Move ↑"
                val toOther = other != null
                slot(Icons.Outlined.ContentCopy, if (toOther) arrowCopy.flipFor(app, sideBySide) else "Copy") {
                    if (toOther) app.toOtherPane(sel, move = false) else app.copy(sel, cut = false)
                }
                slot(Icons.AutoMirrored.Outlined.DriveFileMove, if (toOther) arrowMove.flipFor(app, sideBySide) else "Move") {
                    if (toOther) app.toOtherPane(sel, move = true) else app.copy(sel, cut = true)
                }
                slot(Icons.Outlined.Share, "Share") { app.share(sel) }
                slot(Icons.Outlined.Delete, "Delete") { app.delete(sel) }
            }
            Box(Modifier.weight(1f)) {
                slotBox(Icons.Rounded.MoreHoriz, "More") { more = true }
                ItemMenu(app, pane, sel, more) { more = false }
            }
        }
    }
}

private fun String.flipFor(app: AppState, sideBySide: Boolean): String =
    if (sideBySide && app.tab.active == 1) replace("→", "←") else this

@Composable
private fun slotBox(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().height(72.dp).clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, null, Modifier.size(24.dp))
        Spacer(Modifier.height(4.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

/** After Copy/Move: "3 items to copy" with Paste here, above the search band. */
@Composable
fun PasteBar(app: AppState, dir: VPath?) {
    val c = app.clip ?: return
    val canPaste = dir != null && runCatching { AppGraph.vfs.provider(dir).capabilities(dir).write }.getOrDefault(false)
    if (!canPaste) return
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Row(Modifier.height(56.dp).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${Fmt.count(c.entries.size)} to ${if (c.cut) "move" else "copy"}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { app.clip = null }) { Text("Cancel") }
            Button(onClick = { app.paste(dir!!) }) { Text("Paste here") }
        }
    }
}

/** While operations run: a capsule with the overall progress; tap opens the Operations sheet. */
@Composable
fun ProgressCapsule(app: AppState) {
    val jobs by AppGraph.fileOps.jobs.collectAsState()
    val live = jobs.filter { it.progress.value.state !in setOf(JobState.DONE, JobState.CANCELLED) }
    if (live.isEmpty()) return
    val progresses = live.map { it.progress.collectAsState().value }
    val waiting = progresses.any { it.state == JobState.WAITING_FOR_USER }
    val failed = progresses.any { it.state == JobState.FAILED }
    val frac = progresses.map { fraction(it) }.average().toFloat()
    val pct = (frac * 100).toInt()
    val text = when {
        failed -> "Couldn't finish ${live.first { it.progress.value.state == JobState.FAILED }.title.replaceFirstChar { it.lowercase() }}"
        waiting -> "${live.first().title.substringBefore(' ')} paused: a file is already there"
        live.size == 1 -> "${live[0].title} · $pct %"
        else -> "${live.size} operations · $pct %"
    }
    // E-ink: no spinning ring, and the number changes at most once a second (each change is a refresh).
    val sz = LocalSz.current
    val latest by rememberUpdatedState(text)
    var shown by remember { mutableStateOf(text) }
    if (sz.eink) LaunchedEffect(Unit) { while (true) { shown = latest; kotlinx.coroutines.delay(1000) } }
    Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), Alignment.Center) {
        Surface(
            onClick = { app.dialog = DialogState.Operations },
            color = if (failed) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = CircleShape,
            border = if (sz.eink) BorderStroke(2.dp, Color.Black) else null,
        ) {
            Row(Modifier.height(48.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                if (failed) Icon(Icons.Outlined.ErrorOutline, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onErrorContainer)
                else if (!sz.eink) CircularProgressIndicator(progress = { frac }, modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp, trackColor = sz.progressTrack)
                if (!sz.eink || failed) Spacer(Modifier.width(12.dp))
                Text(if (sz.eink) shown else text, style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

fun fraction(p: JobProgress): Float = when {
    p.state == JobState.DONE -> 1f
    p.bytesTotal > 0 -> (p.bytesDone.toFloat() / p.bytesTotal).coerceIn(0f, 1f)
    p.itemsTotal > 0 -> (p.itemsDone.toFloat() / p.itemsTotal).coerceIn(0f, 1f)
    else -> 0f
}

/** One job in the Operations sheet. */
@Composable
fun JobBlock(job: FileJob) {
    val p by job.progress.collectAsState()
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TypeBadge(jobKind(job.request))
            Spacer(Modifier.width(12.dp))
            Text(job.title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            when (p.state) {
                JobState.RUNNING, JobState.QUEUED, JobState.PAUSED -> {
                    IconButton(onClick = { if (p.state == JobState.PAUSED) job.resume() else job.pause() }) {
                        Icon(if (p.state == JobState.PAUSED) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, if (p.state == JobState.PAUSED) "Resume" else "Pause")
                    }
                    IconButton(onClick = { job.cancel() }) { Icon(Icons.Rounded.Close, "Cancel") }
                }
                JobState.DONE -> {
                    Icon(Icons.Rounded.CheckCircle, null, Modifier.padding(12.dp).size(24.dp), tint = LocalSz.current.success)
                }
                else -> IconButton(onClick = { AppGraph.fileOps.dismiss(job) }) { Icon(Icons.Rounded.Close, "Remove from the list") }
            }
        }
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(progress = { fraction(p) }, modifier = Modifier.fillMaxWidth().height(4.dp), gapSize = 0.dp, drawStopIndicator = {},
            trackColor = LocalSz.current.progressTrack, color = if (p.state == JobState.FAILED) cs.error else cs.primary)
        Spacer(Modifier.height(6.dp))
        val line = when (p.state) {
            JobState.DONE -> "Done"
            JobState.FAILED -> p.errors.take(3).joinToString("\n") { (path, why) -> "${path.name.ifEmpty { "?" }}: $why" }
            JobState.CANCELLED -> "Stopped"
            JobState.PAUSED -> "Paused"
            JobState.WAITING_FOR_USER -> "Waiting for your choice"
            else -> buildList {
                if (p.bytesTotal > 0) add("${Fmt.size(p.bytesDone)} of ${Fmt.size(p.bytesTotal)}")
                else if (p.itemsTotal > 0) add("${p.itemsDone} of ${Fmt.count(p.itemsTotal)}")
                add("${(fraction(p) * 100).toInt()} %")
            }.joinToString(" · ")
        }
        Text(line, style = SzType.meta.copy(fontFeatureSettings = "tnum"), color = if (p.state == JobState.FAILED) cs.error else cs.onSurfaceVariant)
        p.current?.let { if (p.state == JobState.RUNNING) Text(it.name, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1) }
    }
}

private fun jobKind(r: JobRequest): FileKind = when (r) {
    is JobRequest.Compress, is JobRequest.Extract -> FileKind.ARCHIVE
    else -> FileKind.FOLDER
}
