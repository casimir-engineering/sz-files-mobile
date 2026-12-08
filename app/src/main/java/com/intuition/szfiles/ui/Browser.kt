package com.intuition.szfiles.ui

import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.heightIn

import com.intuition.szfiles.core.ui.*

import android.os.SystemClock
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FolderOff
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.core.vfs.FolderSnapshots
import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath
import com.intuition.szfiles.core.vfs.VfsException
import com.intuition.szfiles.ui.preview.FileThumb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** The last few folders listed, so going back or returning to one paints without waiting for storage. */
private object ListingCache {
    private val map = object : LinkedHashMap<VPath, List<FileEntry>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<VPath, List<FileEntry>>?) = size > 24
    }
    @Synchronized fun get(path: VPath): List<FileEntry>? = map[path]
    @Synchronized fun put(path: VPath, entries: List<FileEntry>) { map[path] = entries }
}

/**
 * The index's rows for a folder about to open, read and sorted on a background thread as soon as navigation starts
 * (while the new screen composes), so a first visit paints from them at once.
 */
object FolderPrefetch {
    private class Pending(val path: VPath, val result: kotlinx.coroutines.Deferred<Pair<List<FileEntry>, List<FileEntry>>?>)
    @Volatile private var pending: Pending? = null

    fun start(path: VPath, app: AppState) {
        val src = FolderSnapshots.source ?: return
        if (ListingCache.get(path) != null) return
        val sorter = Sorter(app)
        pending = Pending(path, AppGraph.scope.async(Dispatchers.IO) {
            val raw = runCatching { src(path) }.getOrNull() ?: return@async null
            val r = raw to sorter.sort(raw)
            r
        })
    }

    /** The prefetched (entries, sorted) for [path], waiting for it if still running. */
    suspend fun take(path: VPath): Pair<List<FileEntry>, List<FileEntry>>? {
        val p = pending?.takeIf { it.path == path } ?: return null
        pending = null
        return p.result.await()
    }
}

/** Loads [path] into [pane] and keeps it fresh while shown. */
@Composable
fun FolderLoader(app: AppState, pane: PaneState, path: VPath) {
    LaunchedEffect(path, pane.reloadTick) {
        var first = pane.listing !is Listing.Ready
        // A folder seen recently shows at once from memory while it is read again; one seen only by the index
        // shows the index's rows. The real listing then replaces them in place (same keys, so rows don't jump).
        if (first) ListingCache.get(path)?.let { pane.listing = Listing.Ready(it, SystemClock.uptimeMillis()); first = false }
        if (first) {
            val snap = FolderPrefetch.take(path) ?: FolderSnapshots.source?.let { src ->
                withContext(Dispatchers.IO) { runCatching { src(path) }.getOrNull()?.let { it to Sorter(app).sort(it) } }
            }
            if (snap != null && pane.listing !is Listing.Ready) {
                val ready = Listing.Ready(snap.first, SystemClock.uptimeMillis())
                pane.shown = snap.second
                pane.sortedFor = ready to Sorter(app)
                pane.listing = ready
                first = false
                logPainted(app, pane, ready, "from the index")
            }
        }
        try {
            val provider = AppGraph.vfs.provider(path)
            val acc = ArrayList<FileEntry>()
            var lastEmit = 0L
            provider.list(path).collect { batch ->
                acc.addAll(batch)
                // Slow providers page in: show what's there, at most every 100 ms.
                val now = SystemClock.uptimeMillis()
                if (first && now - lastEmit > 100) { pane.listing = Listing.Ready(ArrayList(acc), now); lastEmit = now }
            }
            ListingCache.put(path, acc)
            pane.listing = Listing.Ready(acc, SystemClock.uptimeMillis())
        } catch (e: VfsException.NotFound) {
            pane.listing = Listing.Failed("This folder isn't there any more")
        } catch (e: VfsException.AccessDenied) {
            pane.listing = Listing.Failed("Android doesn't let apps open this folder")
        } catch (e: VfsException.NotSupported) {
            pane.listing = Listing.Failed("This place can't be opened yet")
        } catch (e: VfsException.AuthRequired) {
            pane.listing = Listing.Failed("Sign in to ${serverLabel(path)} to see this folder", Listing.Failed.Why.SIGN_IN)
        } catch (e: VfsException.Unavailable) {
            pane.listing = Listing.Failed(e.title ?: "Can't reach ${serverLabel(path)}", Listing.Failed.Why.UNREACHABLE,
                e.detail ?: "Check that this $deviceNoun is online and the server is on.")
        } catch (e: VfsException) {
            pane.listing = Listing.Failed("This folder couldn't be opened")
        }
    }
    LaunchedEffect(path) {
        runCatching {
            AppGraph.vfs.provider(path).changes(path).conflate().collect { delay(300); pane.reloadTick++ }
        }
    }
    val l = pane.listing
    LaunchedEffect(l, app.showHidden, app.sortBy, app.sortDesc, app.foldersFirst) {
        if (l !is Listing.Ready) return@LaunchedEffect
        // Already sorted with these settings (the index's rows, sorted while they were read).
        if (pane.sortedFor?.let { (sl, so) -> sl === l && so == Sorter(app) } == true) return@LaunchedEffect
        val sorted = withContext(Dispatchers.Default) { sortEntries(l.entries, app) }
        // Keep selected entries in step with fresh listings (sizes, removals).
        pane.shown = sorted
        if (pane.selection.isNotEmpty()) {
            val byPath = sorted.associateBy { it.path }
            for (k in pane.selection.keys.toList()) { val e = byPath[k]; if (e == null) pane.selection.remove(k) else pane.selection[k] = e }
        }
        logPainted(app, pane, l, "")
    }
}

/** The speed log: from navigation to the frame that first shows the folder's files. */
private suspend fun logPainted(app: AppState, pane: PaneState, l: Listing.Ready, how: String) {
    val start = pane.navStartedNs
    if (start == 0L) return
    pane.navStartedNs = 0L
    withFrameNanos { }
    app.log("listed ${l.entries.size} entries in ${(System.nanoTime() - start) / 1_000_000} ms (to first frame) $how".trimEnd())
}

fun sortEntries(entries: List<FileEntry>, app: AppState): List<FileEntry> = Sorter(app).sort(entries)

/** The pane's sort settings, captured so sorting can run on any thread. */
data class Sorter(val hidden: Boolean, val sortBy: String, val desc: Boolean, val foldersFirst: Boolean) {
    constructor(app: AppState) : this(app.showHidden, app.sortBy, app.sortDesc, app.foldersFirst)

    fun sort(entries: List<FileEntry>): List<FileEntry> = sortWith(entries, hidden, sortBy, desc, foldersFirst)
}

private fun sortWith(entries: List<FileEntry>, hidden: Boolean, sortBy: String, sortDesc: Boolean, foldersFirst: Boolean): List<FileEntry> {
    val collator = Collation.get()
    val byName: Comparator<FileEntry> = Comparator { a, b -> naturalCompare(a.name, b.name, collator) }
    var cmp: Comparator<FileEntry> = when (sortBy) {
        "size" -> compareBy<FileEntry> { it.size }.then(byName)
        "type" -> compareBy<FileEntry> { it.extension }.then(byName)
        "date" -> compareBy<FileEntry> { it.mtime }.then(byName)
        else -> byName
    }
    if (sortDesc) cmp = cmp.reversed()
    if (foldersFirst) cmp = compareBy<FileEntry> { !it.isDir }.then(cmp)
    val list = if (hidden) ArrayList(entries) else entries.filterTo(ArrayList(entries.size)) { !it.hidden }
    list.sortWith(cmp)
    return list
}

/** The locale's collator, loaded once (the first load costs tens of ms); [get] hands out a copy per sort. */
object Collation {
    private val base by lazy { java.text.Collator.getInstance().apply { strength = java.text.Collator.PRIMARY } }
    fun get(): java.text.Collator = base.clone() as java.text.Collator
    /** Loads it ahead of the first folder (called once the home is shown). */
    fun warm() { base }
}

/** The server or place a remote path belongs to, as the left pane names it ("NAS", "Dropbox"). */
fun serverLabel(path: VPath): String =
    AppGraph.vfs.locationOf(path)?.label ?: path.authority.substringAfter('@').ifEmpty { placeLabel(path) }

/** "file2" before "file10". */
private fun naturalCompare(a: String, b: String, collator: java.text.Collator): Int {
    var i = 0; var j = 0
    while (i < a.length && j < b.length) {
        val ca = a[i]; val cb = b[j]
        if (ca.isDigit() && cb.isDigit()) {
            var ei = i; while (ei < a.length && a[ei].isDigit()) ei++
            var ej = j; while (ej < b.length && b[ej].isDigit()) ej++
            val na = a.substring(i, ei).trimStart('0'); val nb = b.substring(j, ej).trimStart('0')
            if (na.length != nb.length) return na.length - nb.length
            val c = na.compareTo(nb); if (c != 0) return c
            i = ei; j = ej
        } else {
            if (ca != cb) {
                val c = if (ca.code < 128 && cb.code < 128) ca.lowercaseChar().compareTo(cb.lowercaseChar())
                else collator.compare(ca.toString(), cb.toString())
                if (c != 0) return c
            }
            i++; j++
        }
    }
    return (a.length - i) - (b.length - j)
}

/** The files of [pane]'s folder: list or grid, with selection, drag and drop and zoom. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FolderView(app: AppState, pane: PaneState, path: VPath, onActivate: () -> Unit) {
    FolderLoader(app, pane, path)
    val listing = pane.listing
    val shown = pane.shown
    when {
        listing is Listing.Failed -> when (listing.why) {
            Listing.Failed.Why.SIGN_IN -> {
                val signIn = com.intuition.szfiles.core.feature.SignIn.handler
                EmptyState(Icons.Rounded.Lock, listing.message, listing.detail,
                    action = if (signIn != null) "Sign in" else null, onAction = { signIn?.invoke(app, path) })
            }
            Listing.Failed.Why.UNREACHABLE -> EmptyState(Icons.Rounded.CloudOff, listing.message, listing.detail,
                action = "Try again", onAction = { pane.listing = Listing.Loading; pane.reloadTick++ })
            Listing.Failed.Why.OTHER -> EmptyState(Icons.Rounded.FolderOff, listing.message, listing.detail)
        }
        listing is Listing.Loading -> LoadingHint()
        shown.isEmpty() -> EmptyState(
            if (path.scheme == Schemes.TRASH) Icons.Rounded.Delete else if (path.scheme == Schemes.STARRED) Icons.Rounded.StarBorder else Icons.Rounded.FolderOff,
            when (path.scheme) {
                Schemes.TRASH -> "Trash is empty"
                Schemes.STARRED -> "Nothing starred yet"
                else -> "This folder is empty"
            },
            if (path.scheme == Schemes.STARRED) "Long-press a file or folder, then More › Star." else null,
            modifier = Modifier.dropTarget(app, path),
        )
        else -> FileList(app, pane, path, shown, onActivate)
    }
}

@Composable
private fun LoadingHint() {
    // Nothing for the first 400 ms: most folders are there before anyone could read a message.
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(400); show = true }
    if (show) Box(Modifier.fillMaxSize(), Alignment.Center) {
        androidx.compose.material3.CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.5.dp)
    }
}

@Composable
private fun FileList(app: AppState, pane: PaneState, path: VPath, shown: List<FileEntry>, onActivate: () -> Unit) {
    val grid = app.viewMode == "grid"
    val view = LocalView.current
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    var band by remember { mutableStateOf<Rect?>(null) }
    var menuFor by remember { mutableStateOf<Pair<FileEntry?, Offset>?>(null) }
    var autoScroll by remember { mutableStateOf(0f) }
    var dragTo by remember { mutableStateOf<Offset?>(null) }

    // Restore the scroll position when coming back to a folder.
    LaunchedEffect(path) {
        val (i, o) = pane.takeScroll()
        if (grid) pane.gridState.scrollToItem(i, o) else pane.listState.scrollToItem(i, o)
    }
    // Auto-scroll while drag-selecting near an edge.
    LaunchedEffect(autoScroll) {
        while (autoScroll != 0f && isActive) {
            if (grid) pane.gridState.scrollBy(autoScroll) else pane.listState.scrollBy(autoScroll)
            dragTo?.let { p -> hitTest(pane, grid, p)?.let { pane.selectRange(it, additive = false) } }
            delay(16)
        }
    }

    fun tap(e: FileEntry?, mods: PointerKeyboardModifiers) {
        onActivate()
        when {
            e == null -> if (!mods.isCtrlPressed && !mods.isShiftPressed) pane.selection.clear()
            app.pick != null -> app.openFile(e)
            mods.isShiftPressed -> pane.selectRange(e, additive = mods.isCtrlPressed)
            mods.isCtrlPressed || mods.isMetaPressed -> pane.toggle(e)
            pane.selecting -> { pane.toggle(e) }
            else -> { pane.anchor = e.path; app.openFile(e) }
        }
    }

    val edge = with(density) { 48.dp.toPx() }
    val gestures = Modifier.pointerInput(grid, shown) {
        val slop = viewConfiguration.touchSlop
        val longPress = viewConfiguration.longPressTimeoutMillis
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val firstEvent = currentEvent
            val mouse = down.type == PointerType.Mouse
            val target = hitTest(pane, grid, down.position)
            if (mouse && firstEvent.buttons.isSecondaryPressed && app.pick == null) {
                onActivate()
                if (target != null && target.path !in pane.selection) { pane.selection.clear(); pane.select(target); pane.anchor = target.path }
                menuFor = target to down.position
                down.consume()
                return@awaitEachGesture
            }
            if (mouse) {
                var dragging = false
                while (true) {
                    val ev = awaitPointerEvent()
                    val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                    if (!c.pressed) {
                        if (!dragging) tap(target, ev.keyboardModifiers)
                        break
                    }
                    if (!dragging && app.pick == null && (c.position - down.position).getDistance() > slop) {
                        dragging = true
                        if (target != null) {
                            onActivate()
                            if (target.path !in pane.selection) { pane.selection.clear(); pane.select(target) }
                            startFileDrag(view, app, pane.selection.values.toList())
                            break
                        }
                        if (!ev.keyboardModifiers.isCtrlPressed && !ev.keyboardModifiers.isShiftPressed) pane.selection.clear()
                    }
                    if (dragging) {
                        val r = Rect(down.position, c.position).let { Rect(minOf(it.left, it.right), minOf(it.top, it.bottom), maxOf(it.left, it.right), maxOf(it.top, it.bottom)) }
                        band = r
                        selectInRect(pane, grid, r)
                        c.consume()
                    }
                }
                band = null
                return@awaitEachGesture
            }
            // Touch: tap, long-press (select, then drag to extend), long-press on a selected item (drag out), pinch.
            val outcome = withTimeoutOrNull(longPress) {
                while (true) {
                    val ev = awaitPointerEvent()
                    if (ev.changes.count { it.pressed } >= 2) return@withTimeoutOrNull "pinch"
                    val c = ev.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull "cancel"
                    if (!c.pressed) return@withTimeoutOrNull if (c.isConsumed) "cancel" else "up"
                    if (c.isConsumed) return@withTimeoutOrNull "cancel"
                    if ((c.position - down.position).getDistance() > slop) return@withTimeoutOrNull "moved"
                }
                @Suppress("UNREACHABLE_CODE") "cancel"
            } ?: "long"
            when (outcome) {
                "up" -> tap(target, currentEvent.keyboardModifiers)
                "pinch" -> {
                    var base = -1f
                    while (true) {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        val pressed = ev.changes.filter { it.pressed }
                        if (pressed.size < 2) break
                        val d = (pressed[0].position - pressed[1].position).getDistance()
                        if (base < 0) base = d
                        if (d > base * 1.35f) { app.zoom(+1); base = d }
                        if (d < base / 1.35f) { app.zoom(-1); base = d }
                        ev.changes.forEach { it.consume() }
                    }
                }
                "long" -> {
                    if (target == null) return@awaitEachGesture
                    // Choosing files: a long press is just a tap (no drag-out, no range).
                    if (app.pick != null) { tap(target, currentEvent.keyboardModifiers); return@awaitEachGesture }
                    onActivate()
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    if (target.path in pane.selection) {
                        startFileDrag(view, app, pane.selection.values.toList())
                        return@awaitEachGesture
                    }
                    pane.select(target); pane.anchor = target.path
                    val before = pane.selection.keys.toSet()
                    while (true) {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!c.pressed) break
                        c.consume()
                        dragTo = c.position
                        hitTest(pane, grid, c.position)?.let { e ->
                            pane.selectRange(e, additive = false)
                            before.forEach { k -> pane.shown.firstOrNull { it.path == k }?.let { pane.select(it) } }
                        }
                        autoScroll = when {
                            c.position.y < edge -> -(edge - c.position.y) / 2
                            c.position.y > size.height - edge -> (c.position.y - (size.height - edge)) / 2
                            else -> 0f
                        }
                    }
                    autoScroll = 0f; dragTo = null
                }
            }
        }
    }
    val bandColor = MaterialTheme.colorScheme.primary
    val bandModifier = Modifier.drawWithContent {
        drawContent()
        band?.let {
            drawRect(bandColor.copy(alpha = 0.12f), it.topLeft, it.size)
            drawRect(bandColor, it.topLeft, it.size, style = Stroke(1.dp.toPx()))
        }
    }

    Box(Modifier.fillMaxSize().dropTarget(app, path)) {
        if (grid) {
            val cell = UiSettings.GRID_CELLS[app.gridZoom.coerceIn(0, 3)]
            LazyVerticalGrid(
                columns = GridCells.Adaptive(cell.dp),
                state = pane.gridState,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize().then(gestures).then(bandModifier),
            ) {
                item(key = "sortline", span = { GridItemSpan(maxLineSpan) }) { SortLine(app, shown.size, inGrid = true) }
                items(shown, key = { it.path.toString() }) { e ->
                    FileTile(app, e, e.path in pane.selection, showsCheck(app, pane, e), Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null))
                }
            }
        } else {
            val rowH = UiSettings.ROW_HEIGHTS[app.listZoom.coerceIn(0, 2)]
            LazyColumn(
                state = pane.listState,
                contentPadding = PaddingValues(bottom = 16.dp),
                modifier = Modifier.fillMaxSize().then(gestures).then(bandModifier),
            ) {
                item(key = "sortline") { SortLine(app, shown.size) }
                items(shown, key = { it.path.toString() }) { e ->
                    FileRow(app, e, e.path in pane.selection, showsCheck(app, pane, e), rowH)
                }
            }
        }
        menuFor?.let { (e, at) ->
            Box(Modifier.offset { IntOffset(at.x.toInt(), at.y.toInt()) }) {
                ItemMenu(app, pane, if (e == null) emptyList() else pane.selection.values.toList(), expanded = true, onDismiss = { menuFor = null })
            }
        }
    }
}

/** The tick circle: on every row while selecting; when choosing several files, on each file that can be chosen. */
private fun showsCheck(app: AppState, pane: PaneState, e: FileEntry): Boolean {
    val pick = app.pick ?: return pane.selecting
    return pick.multiple && pick.accepts(e)
}

/** Choosing files: the ones the other app can't take are faded. */
private fun Modifier.fadedFor(app: AppState, e: FileEntry): Modifier {
    val pick = app.pick ?: return this
    return if (e.isDir || pick.accepts(e)) this else this.then(Modifier.alpha(0.38f))
}

private fun hitTest(pane: PaneState, grid: Boolean, p: Offset): FileEntry? {
    val shown = pane.shown
    if (grid) {
        val li = pane.gridState.layoutInfo
        val y = p.y + li.viewportStartOffset
        val info = li.visibleItemsInfo.firstOrNull {
            it.key != "sortline" && p.x >= it.offset.x && p.x < it.offset.x + it.size.width && y >= it.offset.y && y < it.offset.y + it.size.height
        } ?: return null
        return shown.getOrNull(info.index - 1)
    }
    val li = pane.listState.layoutInfo
    val y = p.y + li.viewportStartOffset
    val info = li.visibleItemsInfo.firstOrNull { it.key != "sortline" && y >= it.offset && y < it.offset + it.size } ?: return null
    return shown.getOrNull(info.index - 1)
}

private fun selectInRect(pane: PaneState, grid: Boolean, r: Rect) {
    val shown = pane.shown
    val inside = if (grid) {
        val li = pane.gridState.layoutInfo
        li.visibleItemsInfo.filter { it.key != "sortline" }.filter {
            val ir = Rect(it.offset.x.toFloat(), (it.offset.y - li.viewportStartOffset).toFloat(),
                (it.offset.x + it.size.width).toFloat(), (it.offset.y + it.size.height - li.viewportStartOffset).toFloat())
            ir.overlaps(r)
        }.mapNotNull { shown.getOrNull(it.index - 1) }
    } else {
        val li = pane.listState.layoutInfo
        li.visibleItemsInfo.filter { it.key != "sortline" }.filter {
            val top = (it.offset - li.viewportStartOffset).toFloat()
            top < r.bottom && top + it.size > r.top
        }.mapNotNull { shown.getOrNull(it.index - 1) }
    }
    val keep = inside.map { it.path }.toSet()
    pane.selection.keys.filter { it !in keep }.forEach { pane.selection.remove(it) }
    inside.forEach { pane.select(it) }
}

/** The 36 dp line above the files: sort key and direction (a menu), and the count. */
@Composable
fun SortLine(app: AppState, count: Int, inGrid: Boolean = false) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(36.dp).padding(start = if (inGrid) 0.dp else 4.dp, end = if (inGrid) 0.dp else 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(if (inGrid) Modifier.offset(x = (-12).dp) else Modifier) {
            TextButton(onClick = { open = true }) {
                val label = sortLabels[app.sortBy] ?: "Name"
                Text("$label ${if (app.sortDesc) "↓" else "↑"}", style = MaterialTheme.typography.labelLarge)
            }
            SortMenu(app, open) { open = false }
        }
        Spacer(Modifier.weight(1f))
        Text(Fmt.count(count), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private val sortLabels = linkedMapOf("name" to "Name", "size" to "Size", "type" to "Type", "date" to "Modified")

@Composable
fun SortMenu(app: AppState, expanded: Boolean, onDismiss: () -> Unit) {
    SzMenu(expanded, onDismiss) {
        for ((k, label) in sortLabels) {
            DropdownMenuItem(
                text = { Text(label) },
                trailingIcon = { if (app.sortBy == k) Text(if (app.sortDesc) "↓" else "↑") },
                onClick = {
                    if (app.sortBy == k) app.set(com.intuition.szfiles.core.settings.CoreSettings.sortDescending, !app.sortDesc)
                    else {
                        app.set(com.intuition.szfiles.core.settings.CoreSettings.sortBy, k)
                        // Newest and biggest first is what people want when they pick those.
                        app.set(com.intuition.szfiles.core.settings.CoreSettings.sortDescending, k == "date" || k == "size")
                    }
                    onDismiss()
                },
            )
        }
        HorizontalDivider()
        DropdownMenuItem(
            text = { Text("Folders first") },
            trailingIcon = { if (app.foldersFirst) Icon(Icons.Rounded.Check, null) },
            onClick = { app.set(com.intuition.szfiles.core.settings.CoreSettings.foldersFirst, !app.foldersFirst); onDismiss() },
        )
    }
}

/** Second line of a row: "2.4 MB · 9:41", "12 items · Yesterday", or where a trashed item came from. */
@Composable
fun metaFor(e: FileEntry): String {
    if (e.path.scheme == Schemes.TRASH && e.path.segments.size == 2) {
        val from = e.extras["originalPath"]?.let { VPath.parse(it)?.parent }?.let { placeLabel(it) }
        return listOfNotNull("Deleted ${Fmt.date(e.mtime)}", from?.let { "from $it" }).joinToString(" · ")
    }
    if (e.isDir) {
        val n by produceState(e.childCount, e.path, e.mtime) {
            if (value < 0 && e.path.scheme == Schemes.FILE) value = withContext(Dispatchers.IO) { File(e.path.path).list()?.size ?: -1 }
        }
        return listOfNotNull(if (n >= 0) Fmt.count(n) else null, Fmt.date(e.mtime).ifEmpty { null }).joinToString(" · ")
    }
    return listOf(Fmt.size(e.size), Fmt.date(e.mtime)).filter { it.isNotEmpty() }.joinToString(" · ")
}

@Composable
private fun FileRow(app: AppState, e: FileEntry, selected: Boolean, selecting: Boolean, height: Int) {
    val thumb = if (height >= 76) 56.dp else 40.dp
    val cs = MaterialTheme.colorScheme
    val eink = LocalSz.current.eink
    val fg = if (selected) cs.onPrimaryContainer else cs.onSurface
    val meta = if (selected) cs.onPrimaryContainer.copy(alpha = if (eink) 1f else 0.8f) else cs.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth().heightIn(min = height.dp)
            .fadedFor(app, e)
            .background(if (selected) cs.primaryContainer else Color.Transparent)
            .then(if (eink) Modifier.drawBehind { drawLine(Color.Black, Offset(0f, size.height - 0.5f), Offset(size.width, size.height - 0.5f), 1.dp.toPx()) } else Modifier)
            .then(if (e.isDir) Modifier.dropTarget(app, e.path) else Modifier)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            FileThumb(e, thumb)
            if (selecting) CheckMark(selected, Modifier.align(Alignment.BottomEnd).offset(4.dp, 4.dp), 20)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(e.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, color = fg)
            val m = metaFor(e)
            if (m.isNotEmpty()) Text(m, style = SzType.meta, maxLines = 1, color = meta)
        }
        if (app.isStarred(e.path)) {
            Spacer(Modifier.width(8.dp))
            Icon(Icons.Rounded.Star, "Starred", Modifier.size(14.dp), tint = meta)
        }
    }
}

@Composable
private fun FileTile(app: AppState, e: FileEntry, selected: Boolean, selecting: Boolean, modifier: Modifier) {
    Column(
        modifier.fillMaxWidth().fadedFor(app, e).then(if (e.isDir) Modifier.dropTarget(app, e.path) else Modifier).padding(bottom = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
            val side = maxWidth
            val inset = if (selected) 6.dp else 0.dp
            Box(
                Modifier.size(side).then(
                    if (selected) Modifier.border(3.dp, if (LocalSz.current.eink) Color.Black else MaterialTheme.colorScheme.primary.copy(alpha = 0.35f), RoundedCornerShape(14.dp)) else Modifier,
                ),
                contentAlignment = Alignment.Center,
            ) {
                FileThumb(e, side - inset * 2, shape = RoundedCornerShape(12.dp))
            }
            if (selecting) CheckMark(selected, Modifier.align(Alignment.TopStart).padding(6.dp), 24)
            if (app.isStarred(e.path)) Box(
                Modifier.align(Alignment.TopEnd).padding(6.dp).size(20.dp)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f), CircleShape),
                Alignment.Center,
            ) { Icon(Icons.Rounded.Star, "Starred", Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Spacer(Modifier.height(6.dp))
        FileNameText(e.name, SzType.tileName, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            Modifier.fillMaxWidth().padding(horizontal = 2.dp))
    }
}

@Composable
fun CheckMark(on: Boolean, modifier: Modifier, size: Int) {
    val cs = MaterialTheme.colorScheme
    if (on) Box(
        modifier.size(size.dp).background(cs.primary, CircleShape).border(2.dp, cs.primaryContainer, CircleShape),
        Alignment.Center,
    ) { Icon(Icons.Rounded.Check, "Selected", Modifier.size((size * 0.7).dp), tint = cs.onPrimary) }
    else Box(modifier.size(size.dp).background(cs.surface.copy(alpha = 0.7f), CircleShape).border(1.5.dp, cs.outline, CircleShape))
}

fun AppState.zoom(step: Int) {
    if (viewMode == "grid") set(UiSettings.gridZoom, (gridZoom + step).coerceIn(0, 3))
    else set(UiSettings.listZoom, (listZoom + step).coerceIn(0, 2))
}
