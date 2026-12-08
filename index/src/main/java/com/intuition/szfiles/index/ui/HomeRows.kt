package com.intuition.szfiles.index.ui

import com.intuition.szfiles.core.ui.*

import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.text.format.DateUtils
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyHorizontalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import coil3.compose.AsyncImage
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.feature.LocalNavigator
import com.intuition.szfiles.core.settings.CoreSettings
import com.intuition.szfiles.core.usage.Usage
import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath
import com.intuition.szfiles.core.vfs.VfsException
import com.intuition.szfiles.index.Indexer
import com.intuition.szfiles.index.Kinds
import com.intuition.szfiles.index.Sources
import com.intuition.szfiles.index.Views
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

// The four home rows (DESIGN.md § 9). Each reloads when the index changes.

/** Whether each row has nothing to show, so the shell hides its header too. */
internal object RowsEmpty {
    val recent = kotlinx.coroutines.flow.MutableStateFlow(true)
    val mostUsed = kotlinx.coroutines.flow.MutableStateFlow(true)
    val favorites = kotlinx.coroutines.flow.MutableStateFlow(true)
}

/** Re-runs [load] off the main thread now and whenever the index changes. */
@Composable
private fun <T> indexed(initial: T, vararg keys: Any?, load: suspend () -> T): T {
    val v by produceState(initial, *keys) {
        Indexer.awaitReady()
        Indexer.changes.onStart { emit(Unit) }.conflate().collect {
            value = withContext(Dispatchers.Default) { load() }
        }
    }
    return v
}

/** Tile and card sizes: phone, or tablet (wider tiles; three rows of downloads when the pane is tall). */
private class HomeMetrics(val tile: Dp, val cardW: Dp, val cardH: Dp, val downloadRows: Int) {
    val tileH: Dp get() = tile + 6.dp + 18.dp + 16.dp
}

@Composable
private fun metrics(): HomeMetrics {
    val c = androidx.compose.ui.platform.LocalConfiguration.current
    return if (c.screenWidthDp >= 600) HomeMetrics(104.dp, 176.dp, 132.dp, if (c.screenHeightDp >= 900) 3 else 2)
    else HomeMetrics(88.dp, 148.dp, 112.dp, 2)
}

@Composable
internal fun DownloadsRow() {
    val nav = LocalNavigator.current
    val m = metrics()
    val items = indexed<List<FileEntry>?>(null) { Views.downloads(40) }
    val gridH = m.tileH * m.downloadRows + 8.dp * (m.downloadRows - 1)
    when {
        items == null -> Spacer(Modifier.height(gridH))
        items.isEmpty() -> Text(
            "Files you download from any app show up here.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        else -> LazyHorizontalGrid(
            rows = GridCells.Fixed(m.downloadRows),
            state = gridAtStart(items),
            modifier = Modifier.fillMaxWidth().height(gridH),
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(items, key = { it.path.toString() }) { e ->
                FileTile(e, m.tile, meta = shortTime(e.mtime)) { open(nav, e) }
            }
            item(key = "see-all") {
                SeeAllTile(m.tile) { nav.open(VPath(Schemes.UNIFIED)) }
            }
        }
    }
}

@Composable
internal fun RecentRow() {
    val nav = LocalNavigator.current
    val m = metrics()
    val items = indexed<List<Triple<FileEntry, Long, Boolean>>>(emptyList()) { Views.recent(10) }
    androidx.compose.runtime.SideEffect { RowsEmpty.recent.value = items.isEmpty() }
    if (items.isEmpty()) return
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        state = rowAtStart(items),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(items, key = { it.first.path.toString() }) { (e, time, opened) ->
            Column(Modifier.width(m.cardW).fadedIfNotChoosable(e).clickable { open(nav, e) }) {
                Preview(e, Modifier.size(m.cardW, m.cardH), badgeSize = 48.dp, showSource = true)
                Spacer(Modifier.height(6.dp))
                Text(e.name, style = SzType.tileName, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                val word = if (opened) "Opened" else "Edited"
                Text("$word ${shortTime(time).let { if (it == "Yesterday") "yesterday" else it }}",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}

@Composable
internal fun MostUsedRow() {
    val nav = LocalNavigator.current
    val items = indexed<List<FileEntry>>(emptyList()) { Views.mostUsedFolders(16) }
    androidx.compose.runtime.SideEffect { RowsEmpty.mostUsed.value = items.isEmpty() }
    if (items.isEmpty()) return
    LazyHorizontalGrid(
        rows = GridCells.Fixed(2),
        state = gridAtStart(items),
        modifier = Modifier.fillMaxWidth().height(120.dp),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(items, key = { it.path.toString() }) { e ->
            val eink = LocalSz.current.eink
            Surface(
                onClick = { open(nav, e) },
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = if (eink) androidx.compose.foundation.BorderStroke(1.dp, Color.Black) else null,
                modifier = Modifier.size(168.dp, 56.dp),
            ) {
                Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    TypeBadge(FileKind.FOLDER, 32.dp, shape = RoundedCornerShape(8.dp))
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(e.name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        e.path.parent?.let { p ->
                            Text("in ${folderLabel(p)}", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun FavoritesRow() {
    val nav = LocalNavigator.current
    val m = metrics()
    var items by remember { mutableStateOf<List<FileEntry>>(emptyList()) }
    LaunchedEffect(Unit) {
        AppGraph.settings.flow(CoreSettings.starred).collect { set ->
            items = withContext(Dispatchers.IO) {
                set.mapNotNull { s ->
                    val p = VPath.parse(s) ?: return@mapNotNull null
                    val provider = AppGraph.vfs.providerOrNull(p) ?: return@mapNotNull null
                    try { provider.stat(p) } catch (_: VfsException) { null } catch (_: Exception) { null }
                }.sortedByDescending { it.mtime }
            }
        }
    }
    androidx.compose.runtime.SideEffect { RowsEmpty.favorites.value = items.isEmpty() }
    if (items.isEmpty()) return
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(items, key = { it.path.toString() }) { e ->
            FileTile(e, m.tile, meta = if (e.isDir) null else shortTime(e.mtime), starred = true) { open(nav, e) }
        }
    }
}

/**
 * A row's scroll position that stays at the start while new items come in front (keyed lazy rows otherwise keep the
 * old first item in place, leaving the row opened on a cut tile); a row the person scrolled along stays where it is.
 */
@Composable
private fun rowAtStart(items: Any): androidx.compose.foundation.lazy.LazyListState {
    val state = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(items) { if (state.firstVisibleItemIndex <= 3) state.scrollToItem(0) }
    return state
}

@Composable
private fun gridAtStart(items: Any): androidx.compose.foundation.lazy.grid.LazyGridState {
    val state = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    LaunchedEffect(items) { if (state.firstVisibleItemIndex <= 6) state.scrollToItem(0) }
    return state
}

private fun open(nav: com.intuition.szfiles.core.feature.Navigator, e: FileEntry) {
    // The shell records the open (Usage) in open/openFile.
    if (e.isDir) nav.open(e.path) else nav.openFile(e)
}

// ---- tiles ------------------------------------------------------------------------------------------------------

/** While another app is choosing files: files it can't take are drawn faded. */
@Composable
private fun Modifier.fadedIfNotChoosable(e: FileEntry): Modifier {
    val ok = com.intuition.szfiles.core.feature.LocalChoosable.current ?: return this
    return if (e.isDir || ok(e)) this else this.then(Modifier.alpha(0.38f))
}

@Composable
private fun FileTile(e: FileEntry, size: Dp, meta: String?, starred: Boolean = false, onClick: () -> Unit) {
    Column(Modifier.width(size).fadedIfNotChoosable(e).clickable(onClick = onClick)) {
        Box {
            Preview(e, Modifier.size(size), badgeSize = 40.dp, showSource = true)
            if (starred) Box(
                Modifier.align(Alignment.TopEnd).padding(4.dp).size(20.dp).clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f)),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.Star, "Starred", Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Spacer(Modifier.height(6.dp))
        Text(e.name, style = SzType.tileName, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        if (meta != null) Text(meta, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

@Composable
private fun SeeAllTile(size: Dp, onClick: () -> Unit) {
    val eink = LocalSz.current.eink
    Column(Modifier.width(size)) {
        Surface(onClick = onClick, shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = if (eink) androidx.compose.foundation.BorderStroke(1.5.dp, Color.Black) else null,
            modifier = Modifier.size(size)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(4.dp))
                Text("See all", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
        }
    }
}

/** Thumbnail (through the app's image loader, which takes a [FileEntry]) over the type badge, plus the app mark. */
@Composable
private fun Preview(e: FileEntry, modifier: Modifier, badgeSize: Dp, showSource: Boolean) {
    val kind = FileKind.of(e)
    val sz = LocalSz.current
    val color = kind.color()
    val shape = RoundedCornerShape(12.dp)
    val thumb = !e.isDir && kind in thumbKinds
    Box(modifier) {
        Box(
            Modifier.fillMaxSize().clip(shape)
                .then(if (sz.eink) Modifier.border(1.5.dp, Color.Black, shape) else Modifier.background(color.copy(alpha = if (sz.dark) 0.22f else 0.14f))),
            contentAlignment = Alignment.Center,
        ) {
            Icon(kind.icon, null, Modifier.size(badgeSize * 0.55f), tint = color)
            if (thumb) AsyncImage(
                model = e, contentDescription = null,
                contentScale = if (kind == FileKind.APK) ContentScale.Fit else ContentScale.Crop,
                modifier = if (kind == FileKind.APK) Modifier.fillMaxSize(0.62f) else Modifier.fillMaxSize(),
            )
        }
        if (showSource) e.sourceApp?.let { pkg ->
            AppMark(pkg, Modifier.align(Alignment.BottomStart).offset((-4).dp, 4.dp))
        }
    }
}

private val thumbKinds = setOf(FileKind.IMAGE, FileKind.VIDEO, FileKind.AUDIO, FileKind.PDF, FileKind.APK)

/** The source app's icon; its initial on a small disc when the app is not installed (files from an old phone). */
@Composable
private fun AppMark(pkg: String, modifier: Modifier) {
    val ctx = LocalContext.current
    val bmp by produceState<ImageBitmap?>(appIcons[pkg], pkg) {
        if (value == null) value = withContext(Dispatchers.IO) { appIcon(ctx.packageManager, pkg) }
    }
    val ring = modifier.size(18.dp).clip(CircleShape).border(2.dp, MaterialTheme.colorScheme.background, CircleShape)
    val b = bmp
    if (b != null) {
        Image(b, null, ring)
        return
    }
    val label = Sources.bySourcePackage(pkg)?.label ?: return
    Box(ring.background(MaterialTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
        Text(label.take(1), fontSize = 9.sp, lineHeight = 9.sp, fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSecondaryContainer)
    }
}

private val appIcons = ConcurrentHashMap<String, ImageBitmap>()

private fun appIcon(pm: PackageManager, pkg: String): ImageBitmap? {
    appIcons[pkg]?.let { return it }
    val d: Drawable = try { pm.getApplicationIcon(pkg) } catch (_: PackageManager.NameNotFoundException) { return null }
    return d.toBitmap(54, 54).asImageBitmap().also { appIcons[pkg] = it }
}

// ---- words ------------------------------------------------------------------------------------------------------

/** "9:41", "Yesterday", "3 Dec". */
private fun shortTime(t: Long): String {
    if (t <= 0) return ""
    val ctx = AppGraph.context
    return when {
        DateUtils.isToday(t) -> DateUtils.formatDateTime(ctx, t, DateUtils.FORMAT_SHOW_TIME)
        DateUtils.isToday(t + DateUtils.DAY_IN_MILLIS) -> "Yesterday"
        else -> DateUtils.formatDateTime(ctx, t, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_NO_YEAR)
    }
}

/** "Pictures", "WeiXin", "Internal storage" for a volume root. */
private fun folderLabel(p: VPath): String =
    AppGraph.vfs.locationOf(p)?.takeIf { it.root == p }?.label ?: p.name.ifEmpty { "/" }
