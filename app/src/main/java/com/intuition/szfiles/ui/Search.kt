package com.intuition.szfiles.ui

import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.foundation.shape.RoundedCornerShape

import androidx.compose.foundation.border
import androidx.compose.ui.graphics.Color

import com.intuition.szfiles.core.ui.*

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.feature.FileType
import com.intuition.szfiles.core.feature.SearchFilters
import com.intuition.szfiles.core.feature.SearchHit
import com.intuition.szfiles.core.feature.SearchQuery
import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.core.vfs.Location
import com.intuition.szfiles.ui.preview.FileThumb
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import java.util.Calendar
import androidx.compose.runtime.produceState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import com.intuition.szfiles.core.search.FilterSpan
import com.intuition.szfiles.core.search.QueryInterpreters
import com.intuition.szfiles.core.search.SourceApps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The bottom bar: search, or a path (`/sdcard/DCIM`, `~/Download`, `sftp://host/dir`). Swipe it to switch tabs. */
@Composable
fun SearchBand(app: AppState) {
    val cs = MaterialTheme.colorScheme
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(app.searchFocusRequest) { if (app.searchFocusRequest > 0) runCatching { focus.requestFocus() } }
    LaunchedEffect(app.searching) { if (!app.searching) focusManager.clearFocus() }
    val folder = app.pane.folder
    val placeholder = if (folder != null) "Search in ${placeLabel(folder)}" else "Search or type a path"

    fun submit() {
        val t = app.searchText.trim()
        if (t.isEmpty()) return
        rememberSearch(t)
        val vfs = AppGraph.vfs
        val path = parseTyped(t) ?: vfs.home.resolve(t).takeIf { '/' !in t }
        if (path == null) { keyboard?.hide(); return }
        app.scope.launch {
            val r = runCatching { vfs.provider(path).stat(path) }
            val e = r.getOrNull()
            val err = r.exceptionOrNull()
            when {
                // A server that wants a sign-in or can't be reached: open it, the folder says what to do.
                err is com.intuition.szfiles.core.vfs.VfsException.AuthRequired ||
                    err is com.intuition.szfiles.core.vfs.VfsException.Unavailable -> { app.closeSearch(); app.open(path) }
                e == null -> keyboard?.hide()
                e.isDir -> { app.closeSearch(); app.open(path) }
                else -> { app.closeSearch(); app.openFile(e) }
            }
        }
    }

    Column(Modifier.background(cs.surface)) {
        if (app.searching) FilterChips(app)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).height(56.dp)
                .background(cs.surfaceContainerHigh, CircleShape)
                .then(if (LocalSz.current.eink) Modifier.border(1.5.dp, Color.Black, CircleShape) else Modifier)
                .pointerInput(app.tabs.size) {
                    if (app.tabs.size < 2) return@pointerInput
                    var dx = 0f
                    detectHorizontalDragGestures(onDragStart = { dx = 0f }, onDragEnd = {
                        if (dx < -120) app.activeTab = (app.activeTab + 1).coerceAtMost(app.tabs.size - 1)
                        if (dx > 120) app.activeTab = (app.activeTab - 1).coerceAtLeast(0)
                    }) { _, d -> dx += d }
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (app.searching) IconButton(onClick = { app.closeSearch() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Close search", tint = cs.onSurfaceVariant) }
            else Box(Modifier.size(48.dp), Alignment.Center) { Icon(Icons.Rounded.Search, null, tint = cs.onSurfaceVariant) }
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (app.searchText.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyLarge, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val accent = cs.primary
                BasicTextField(
                    value = app.searchText,
                    visualTransformation = remember(accent) { FilterWordsHighlight(accent) },
                    onValueChange = { app.searchText = it; app.searching = true },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = cs.onSurface),
                    cursorBrush = SolidColor(cs.primary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
                    keyboardActions = KeyboardActions(onSearch = { submit() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).onFocusChanged { if (it.isFocused) app.searching = true },
                )
            }
            if (app.searchText.isNotEmpty()) IconButton(onClick = { app.searchText = "" }) { Icon(Icons.Rounded.Close, "Clear", tint = cs.onSurfaceVariant) }
            else Spacer(Modifier.width(16.dp))
        }
    }
}

/** Draws the words that became filters ("pdf", "last week", "微信") in the accent colour. */
private class FilterWordsHighlight(private val color: androidx.compose.ui.graphics.Color) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val spans = QueryInterpreters.current?.interpret(text.text)?.spans.orEmpty()
        if (spans.isEmpty()) return TransformedText(text, OffsetMapping.Identity)
        val out = buildAnnotatedString {
            append(text)
            for (sp in spans) {
                val a = sp.start.coerceIn(0, text.length); val b = sp.end.coerceIn(a, text.length)
                if (b > a) addStyle(SpanStyle(color = color, fontWeight = FontWeight.Medium), a, b)
            }
        }
        return TransformedText(out, OffsetMapping.Identity)
    }
}

private fun rememberSearch(q: String) {
    AppGraph.scope.launch {
        val old = AppGraph.settings.get(UiSettings.recentSearches).split('\n').filter { it.isNotBlank() && it != q }
        AppGraph.settings.set(UiSettings.recentSearches, (listOf(q) + old).take(6).joinToString("\n"))
    }
}

/** Results in the active pane while searching: best match nearest the thumb. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SearchResults(app: AppState) {
    val sources = remember { AppGraph.features.searchSources() }
    val text = app.searchText.trim()
    val within = if (app.searchScoped) app.pane.folder else null
    val history by remember { AppGraph.settings.flow(UiSettings.recentSearches) }.collectAsState("")
    if (text.isEmpty()) {
        val items = history.split('\n').filter { it.isNotBlank() }
        LazyColumn(Modifier.fillMaxSize(), reverseLayout = true) {
            items(items, key = { it }) { q ->
                Row(
                    Modifier.fillMaxWidth().height(48.dp).combinedClickable(
                        onClick = { app.searchText = q },
                        onLongClick = { AppGraph.scope.launch { AppGraph.settings.set(UiSettings.recentSearches, (items - q).joinToString("\n")) } },
                    ).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.History, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(16.dp))
                    Text(q, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                }
            }
        }
        return
    }
    var hits by remember { mutableStateOf<List<SearchHit>>(emptyList()) }
    var related by remember { mutableStateOf<List<SearchHit>>(emptyList()) }
    var pathRow by remember { mutableStateOf<FileEntry?>(null) }
    LaunchedEffect(text, app.filters, within) {
        val vfs = AppGraph.vfs
        pathRow = parseTyped(text)?.let { p -> runCatching { vfs.provider(p).stat(p) }.getOrNull() }
        if (sources.isEmpty()) { hits = emptyList(); related = emptyList(); return@LaunchedEffect }
        val q = SearchQuery(text, app.filters, within)
        // Rows already on screen keep their place: later, slower results (text inside files, other sources) are
        // added after them, and files related by meaning go in their own group after everything else.
        var shownMain: List<SearchHit> = emptyList()
        var shownRelated: List<SearchHit> = emptyList()
        var firstEmission = true
        // The last query's rows stay until this one has something, so typing doesn't flash an empty list; but once
        // every source has answered (or after a moment), a query with no matches says so instead of keeping them.
        val answered = BooleanArray(sources.size)
        launch {
            delay(250)
            if (firstEmission) { firstEmission = false; hits = emptyList(); related = emptyList() }
        }
        combine(sources.mapIndexed { i, s -> s.search(q).onEach { answered[i] = true }.onStart { emit(emptyList()) } }) { lists ->
            lists.toList().flatten().distinctBy { it.entry.path }
        }.collect { all ->
            val (rel, main) = all.partition { it.sourceId == RELATED }
            fun stable(prev: List<SearchHit>, now: List<SearchHit>): List<SearchHit> {
                val byPath = now.associateBy { it.entry.path }
                val kept = prev.mapNotNull { byPath[it.entry.path] }
                val keptPaths = kept.mapTo(HashSet()) { it.entry.path }
                return kept + now.filter { it.entry.path !in keptPaths }.sortedByDescending { it.score }
            }
            if (firstEmission && main.isEmpty() && rel.isEmpty() && !answered.all { it }) return@collect
            firstEmission = false
            shownMain = stable(shownMain, main)
            val mainPaths = shownMain.mapTo(HashSet()) { it.entry.path }
            shownRelated = stable(shownRelated, rel.filter { it.entry.path !in mainPaths })
            hits = shownMain; related = shownRelated
        }
    }
    val rows = remember(hits, pathRow) {
        val p = pathRow
        if (p == null) hits else listOf(SearchHit(p, 2f, "path")) + hits.filter { it.entry.path != p.path }
    }
    if (rows.isEmpty() && related.isEmpty()) {
        EmptyState(
            Icons.Rounded.SearchOff,
            if (sources.isEmpty()) "Search is still getting ready" else "No files match “$text”",
            action = if (within != null && sources.isNotEmpty()) "Search everywhere" else null,
            onAction = { app.searchScoped = false },
        )
        return
    }
    val pane = app.pane
    LazyColumn(Modifier.fillMaxSize(), reverseLayout = true) {
        items(rows, key = { it.sourceId + "|" + it.entry.path }) { hit -> HitRow(app, pane, hit, text) }
        if (related.isNotEmpty()) {
            // Reversed list: the divider sits between the best matches (below) and the related group (above).
            if (rows.isNotEmpty()) item(key = "related-divider") {
                androidx.compose.material3.HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)
            }
            items(related, key = { "related|" + it.entry.path }) { hit -> HitRow(app, pane, hit, text) }
            item(key = "related-header") {
                Box(Modifier.fillMaxWidth().height(40.dp).padding(horizontal = 16.dp), Alignment.CenterStart) {
                    Text("Related", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

private const val RELATED = "index.related"

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HitRow(app: AppState, pane: PaneState, hit: SearchHit, text: String) {
    val e = hit.entry
    val selected = e.path in pane.selection
    Row(
        Modifier.fillMaxWidth().height(64.dp)
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else androidx.compose.ui.graphics.Color.Transparent)
            .combinedClickable(
                onClick = {
                    when {
                        pane.selecting -> pane.toggle(e)
                        e.isDir -> { app.closeSearch(); app.open(e.path) }
                        else -> { rememberSearch(text); app.preview = null; app.openFile(e) }
                    }
                },
                onLongClick = { pane.toggle(e) },
            ).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            FileThumb(e, 40.dp)
            if (pane.selecting) CheckMark(selected, Modifier.align(Alignment.BottomEnd), 20)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            val name = if (hit.sourceId == "path") readablePath(e.path) else e.name
            Text(highlight(name, text), style = if (hit.sourceId == "path") SzType.path else MaterialTheme.typography.bodyLarge,
                maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            val meta = hit.snippet ?: listOfNotNull(
                e.path.parent?.let { placeLabelLong(it) }, if (!e.isDir) Fmt.size(e.size) else null, Fmt.date(e.mtime).ifEmpty { null },
            ).joinToString(" · ")
            Text(meta, style = SzType.meta, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** "Pictures/WeiXin" rather than the full path, relative to home when inside it. */
private fun placeLabelLong(p: com.intuition.szfiles.core.vfs.VPath): String {
    val home = AppGraph.vfs.home
    if (home.contains(p)) return if (p == home) "Internal storage" else p.path.removePrefix(home.path).trim('/')
    return readablePath(p)
}

/** Matched characters in bold. */
private fun highlight(name: String, q: String): androidx.compose.ui.text.AnnotatedString {
    val i = if (q.isEmpty()) -1 else name.indexOf(q, ignoreCase = true)
    return androidx.compose.ui.text.buildAnnotatedString {
        append(name)
        if (i >= 0) addStyle(androidx.compose.ui.text.SpanStyle(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold), i, i + q.length)
    }
}

private val typeOptions = listOf(
    FileType.FOLDER to "Folders", FileType.IMAGE to "Images", FileType.VIDEO to "Videos", FileType.AUDIO to "Audio",
    FileType.DOCUMENT to "Documents", FileType.ARCHIVE to "Archives", FileType.APK to "APKs",
)

/** Filter chips above the search pill (DESIGN.md § 12). Words in the query that became filters turn their chip on. */
@Composable
private fun FilterChips(app: AppState) {
    val f = app.filters
    val iq = remember(app.searchText) { QueryInterpreters.current?.interpret(app.searchText) }
    val spans = iq?.spans.orEmpty()
    /** The chip as the words set it, with a × that takes the words out of the query. */
    @Composable
    fun wordChip(kind: FilterSpan.Chip): Boolean {
        val mine = spans.filter { it.chip == kind }
        if (mine.isEmpty()) return false
        Chip(mine.joinToString { it.label }, true, trailingClose = true, closeLabel = "Remove from search") {
            app.searchText = removeSpans(app.searchText, mine)
        }
        return true
    }
    val apps by produceState(emptyList<Pair<String, String>>()) {
        value = withContext(Dispatchers.Default) { runCatching { SourceApps.known?.invoke() }.getOrNull().orEmpty() }
    }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp).height(48.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        val folder = app.pane.folder
        if (folder != null && app.searchScoped) Chip("In ${placeLabel(folder)}", true, trailingClose = true) { app.searchScoped = false }

        if (f.types.isNotEmpty() || !wordChip(FilterSpan.Chip.TYPE)) MenuChip(
            label = if (f.types.isEmpty()) "Type" else f.types.joinToString { t -> typeOptions.first { it.first == t }.second },
            selected = f.types.isNotEmpty(),
        ) { close ->
            for ((t, label) in typeOptions) DropdownMenuItem(
                text = { Text(label) }, trailingIcon = { if (t in f.types) Icon(Icons.Rounded.Check, null) },
                onClick = { app.filters = f.copy(types = if (t in f.types) f.types - t else f.types + t); close() },
            )
        }
        val dates = listOf("Today" to 0, "Last 7 days" to 7, "Last 30 days" to 30, "This year" to 365)
        if (f.modifiedAfter != null || !wordChip(FilterSpan.Chip.DATE)) {
            val dateLabel = f.modifiedAfter?.let { after -> dates.minByOrNull { (_, d) -> kotlin.math.abs(since(d) - after) }?.first } ?: "Date"
            MenuChip(dateLabel, f.modifiedAfter != null) { close ->
                for ((label, d) in dates) DropdownMenuItem(text = { Text(label) }, onClick = { app.filters = f.copy(modifiedAfter = since(d)); close() })
                if (f.modifiedAfter != null) DropdownMenuItem(text = { Text("Any time") }, onClick = { app.filters = f.copy(modifiedAfter = null, modifiedBefore = null); close() })
            }
        }
        val mb = 1L shl 20
        val sizes = listOf(Triple("Under 1 MB", null, mb), Triple("1–100 MB", mb, 100 * mb), Triple("Over 100 MB", 100 * mb, null), Triple("Over 1 GB", 1024 * mb, null))
        if (f.minSize != null || f.maxSize != null || !wordChip(FilterSpan.Chip.SIZE)) {
            val sizeLabel = sizes.firstOrNull { it.second == f.minSize && it.third == f.maxSize && (f.minSize != null || f.maxSize != null) }?.first ?: "Size"
            MenuChip(sizeLabel, f.minSize != null || f.maxSize != null) { close ->
                for ((label, min, max) in sizes) DropdownMenuItem(text = { Text(label) }, onClick = { app.filters = f.copy(minSize = min, maxSize = max); close() })
                if (f.minSize != null || f.maxSize != null) DropdownMenuItem(text = { Text("Any size") }, onClick = { app.filters = f.copy(minSize = null, maxSize = null); close() })
            }
        }
        val kinds = listOf(Location.Kind.INTERNAL to "This device", Location.Kind.SD_CARD to "SD card", Location.Kind.USB to "USB",
            Location.Kind.NETWORK to "Servers", Location.Kind.FRIEND to "Friends")
        if (f.locationKinds.isNotEmpty() || !wordChip(FilterSpan.Chip.LOCATION)) {
            MenuChip(if (f.locationKinds.isEmpty()) "Location" else f.locationKinds.joinToString { k -> kinds.first { it.first == k }.second }, f.locationKinds.isNotEmpty()) { close ->
                for ((k, label) in kinds) DropdownMenuItem(
                    text = { Text(label) }, trailingIcon = { if (k in f.locationKinds) Icon(Icons.Rounded.Check, null) },
                    onClick = { app.filters = f.copy(locationKinds = if (k in f.locationKinds) f.locationKinds - k else f.locationKinds + k); close() },
                )
            }
        }
        // The apps the index has files from (WeChat, Chrome, Telegram...), most files first.
        val appChoices = apps + f.sourceApps.filter { p -> apps.none { it.first == p } }.map { it to it }
        if (f.sourceApps.isNotEmpty() || !wordChip(FilterSpan.Chip.APP)) if (appChoices.isNotEmpty()) {
            MenuChip(if (f.sourceApps.isEmpty()) "App" else f.sourceApps.joinToString { p -> appChoices.firstOrNull { it.first == p }?.second ?: p }, f.sourceApps.isNotEmpty()) { close ->
                for ((pkg, label) in appChoices) DropdownMenuItem(
                    text = { Text(label) }, trailingIcon = { if (pkg in f.sourceApps) Icon(Icons.Rounded.Check, null) },
                    onClick = { app.filters = f.copy(sourceApps = if (pkg in f.sourceApps) f.sourceApps - pkg else f.sourceApps + pkg); close() },
                )
            }
        }
        if (f.starredOnly || !wordChip(FilterSpan.Chip.STARRED)) Chip("Starred", f.starredOnly) { app.filters = f.copy(starredOnly = !f.starredOnly) }
    }
}

/** The query without the words of [spans] ("pdf from wechat report" less "from wechat" → "pdf report"). */
private fun removeSpans(text: String, spans: List<FilterSpan>): String {
    val sb = StringBuilder(text)
    for (sp in spans.sortedByDescending { it.start }) {
        val a = sp.start.coerceIn(0, sb.length); val b = sp.end.coerceIn(a, sb.length)
        sb.delete(a, b)
    }
    return sb.toString().replace(Regex("\\s{2,}"), " ").trim()
}

private fun since(days: Int): Long = Calendar.getInstance().apply {
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    if (days == 365) set(Calendar.DAY_OF_YEAR, 1) else add(Calendar.DAY_OF_YEAR, -days)
}.timeInMillis

@Composable
private fun Chip(label: String, selected: Boolean, trailingClose: Boolean = false, closeLabel: String = "Search everywhere",
                 dropDown: Boolean = false, onClick: () -> Unit) {
    val eink = LocalSz.current.eink
    FilterChip(
        selected = selected, onClick = onClick, label = { Text(label, maxLines = 1) },
        shape = RoundedCornerShape(8.dp),
        leadingIcon = if (selected && !trailingClose) { { Icon(Icons.Rounded.Check, null, Modifier.size(18.dp)) } } else null,
        trailingIcon = when {
            trailingClose -> { { Icon(Icons.Rounded.Close, closeLabel, Modifier.size(18.dp)) } }
            dropDown && !selected -> { { Icon(Icons.Rounded.ArrowDropDown, null, Modifier.size(18.dp)) } }
            else -> null
        },
        border = if (eink && !selected) androidx.compose.foundation.BorderStroke(1.5.dp, Color.Black) else null,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
            iconColor = MaterialTheme.colorScheme.onSurfaceVariant,
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
            selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
            selectedTrailingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    )
}

@Composable
private fun MenuChip(label: String, selected: Boolean, items: @Composable (close: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Chip(label, selected, dropDown = true) { open = true }
        SzMenu(open, { open = false }) { items { open = false } }
    }
}
