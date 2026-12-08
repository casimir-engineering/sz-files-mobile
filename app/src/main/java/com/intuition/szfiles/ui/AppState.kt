package com.intuition.szfiles.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.feature.Navigator
import com.intuition.szfiles.core.ops.ArchiveFormat
import com.intuition.szfiles.core.ops.Conflict
import com.intuition.szfiles.core.ops.ConflictChoice
import com.intuition.szfiles.core.ops.ConflictResolution
import com.intuition.szfiles.core.ops.FileJob
import com.intuition.szfiles.core.ops.JobRequest
import com.intuition.szfiles.core.ops.JobState
import com.intuition.szfiles.core.settings.CoreSettings
import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath
import com.intuition.szfiles.local.Archives
import com.intuition.szfiles.local.Trash
import com.intuition.szfiles.ui.preview.canPreview
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File

/** What a pane shows. */
sealed interface Loc {
    data object Home : Loc
    data class Folder(val path: VPath) : Loc
}

sealed interface Listing {
    data object Loading : Listing
    data class Ready(val entries: List<FileEntry>, val loadedAt: Long) : Listing
    /** [why] picks what the folder view offers: sign in again, or try again. */
    data class Failed(val message: String, val why: Why = Why.OTHER, val detail: String? = null) : Listing {
        enum class Why { OTHER, SIGN_IN, UNREACHABLE }
    }
}

/** One pane: its history, listing, selection. Lives as long as its tab, so switching tabs keeps everything. */
class PaneState(initial: Loc) {
    var loc by mutableStateOf(initial)
        private set
    val back = mutableStateListOf<Loc>()
    val forward = mutableStateListOf<Loc>()

    var listing by mutableStateOf<Listing>(Listing.Loading)
    /** The listing after hidden-file filter and sort, as drawn. */
    var shown by mutableStateOf<List<FileEntry>>(emptyList())
    /** Which listing and settings [shown] was sorted for, when sorted ahead (see FolderPrefetch). */
    var sortedFor: Pair<Listing.Ready, Sorter>? = null
    var reloadTick by mutableIntStateOf(0)
    /** When navigation started, for the speed log. */
    var navStartedNs = 0L

    /** Selected entries by path. */
    val selection = mutableStateMapOf<VPath, FileEntry>()
    var anchor: VPath? = null

    val listState = LazyListState()
    val gridState = LazyGridState()
    private val scrollMemory = HashMap<Loc, Pair<Int, Int>>()

    val folder: VPath? get() = (loc as? Loc.Folder)?.path
    val selecting: Boolean get() = selection.isNotEmpty()

    fun go(to: Loc, remember: Boolean = true) {
        if (to == loc) { reloadTick++; return }
        saveScroll()
        if (remember) { back.add(loc); forward.clear() }
        moveTo(to)
    }

    fun goBack(): Boolean {
        if (back.isEmpty()) return false
        saveScroll(); forward.add(loc); moveTo(back.removeAt(back.size - 1)); return true
    }

    fun goForward(): Boolean {
        if (forward.isEmpty()) return false
        saveScroll(); back.add(loc); moveTo(forward.removeAt(forward.size - 1)); return true
    }

    fun up(): Boolean {
        val p = folder?.parent ?: return false
        go(Loc.Folder(p)); return true
    }

    private fun moveTo(l: Loc) {
        navStartedNs = System.nanoTime()
        loc = l
        selection.clear(); anchor = null
        listing = Listing.Loading
        shown = emptyList()
    }

    private fun saveScroll() {
        scrollMemory[loc] = listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
    }

    /** Where to scroll after [loc]'s listing appears (restores the place when going back). */
    fun takeScroll(): Pair<Int, Int> = scrollMemory.remove(loc) ?: (0 to 0)

    fun select(e: FileEntry, on: Boolean = true) { if (on) selection[e.path] = e else selection.remove(e.path) }
    fun toggle(e: FileEntry) { if (e.path in selection) selection.remove(e.path) else selection[e.path] = e; anchor = e.path }
    fun selectAll() { shown.forEach { selection[it.path] = it } }
    fun invert() {
        val now = selection.keys.toSet()
        selection.clear()
        shown.forEach { if (it.path !in now) selection[it.path] = it }
    }

    fun selectRange(to: FileEntry, additive: Boolean = false) {
        val list = shown
        val a = list.indexOfFirst { it.path == anchor }.takeIf { it >= 0 } ?: list.indexOf(to)
        val b = list.indexOf(to)
        if (b < 0) return
        if (!additive) selection.clear()
        for (i in minOf(a, b)..maxOf(a, b)) selection[list[i].path] = list[i]
    }
}

class TabState(first: Loc) {
    val panes = mutableStateListOf(PaneState(first))
    var active by mutableIntStateOf(0)
    var split by mutableFloatStateOf(0.5f)
    val pane: PaneState get() = panes[active.coerceIn(0, panes.size - 1)]
    val other: PaneState? get() = if (panes.size > 1) panes[1 - active.coerceIn(0, 1)] else null

    val title: String get() = when (val l = pane.loc) {
        Loc.Home -> "Home"
        is Loc.Folder -> placeLabel(l.path)
    }
}

/** Full-screen pages over the panes. */
sealed interface Page {
    data class Settings(val pageId: String?) : Page
    data class Screen(val route: String, val arg: String) : Page
}

data class Clip(val entries: List<FileEntry>, val cut: Boolean)

/** A conflict waiting for the person's answer. */
class PendingConflict(val conflict: Conflict, val answer: CompletableDeferred<ConflictResolution>)

/** Dialogs and sheets the shell can show (one at a time). */
sealed interface DialogState {
    data class Rename(val entry: FileEntry) : DialogState
    data class BatchRename(val entries: List<FileEntry>) : DialogState
    data class NewItem(val dir: VPath, val folder: Boolean) : DialogState
    data class Compress(val entries: List<FileEntry>, val dir: VPath) : DialogState
    data class DeleteForGood(val entries: List<FileEntry>) : DialogState
    data object EmptyTrash : DialogState
    data class Properties(val entry: FileEntry) : DialogState
    data class Password(val archive: FileEntry, val dir: VPath) : DialogState
    data object Operations : DialogState
}

data class PreviewState(val entries: List<FileEntry>, val start: Int)

/** Everything the shell shows. One instance, made by [Shell]. Implements [Navigator] for features. */
class AppState(
    val context: Context,
    val scope: CoroutineScope,
    val snackbar: SnackbarHostState,
    /** Set when another app is choosing files through SZ Files (PickActivity): taps choose, nothing changes files. */
    val pick: PickRequest? = null,
) : Navigator {
    val tabs = mutableStateListOf(TabState(Loc.Home))
    var activeTab by mutableIntStateOf(0)
    val tab: TabState get() = tabs[activeTab.coerceIn(0, tabs.size - 1)]
    val pane: PaneState get() = tab.pane

    val pages = mutableStateListOf<Page>()
    var drawerOpen by mutableStateOf(false)
    var sidebarHidden by mutableStateOf(false)
    var clip by mutableStateOf<Clip?>(null)
    var dialog by mutableStateOf<DialogState?>(null)
    var preview by mutableStateOf<PreviewState?>(null)
    var conflict by mutableStateOf<PendingConflict?>(null)
    var editingPath by mutableStateOf(false)
    var searchText by mutableStateOf("")
    var searchFocusRequest by mutableIntStateOf(0)
    var searching by mutableStateOf(false)
    var filters by mutableStateOf(com.intuition.szfiles.core.feature.SearchFilters())
    /** Search only in the active pane's folder (the "In Pictures" chip). */
    var searchScoped by mutableStateOf(true)

    // Settings mirrored as state (written through AppGraph.settings).
    var showHidden by mutableStateOf(false)
    var sortBy by mutableStateOf("name")
    var sortDesc by mutableStateOf(false)
    var foldersFirst by mutableStateOf(true)
    var viewMode by mutableStateOf("list")
    var listZoom by mutableIntStateOf(1)
    var gridZoom by mutableIntStateOf(1)
    var starred by mutableStateOf<Set<String>>(emptySet())
    var bookmarks by mutableStateOf<List<String>>(emptyList())

    private val redo = mutableStateListOf<JobRequest>()

    init {
        val s = AppGraph.settings
        scope.launch { s.flow(CoreSettings.showHidden).collect { showHidden = it } }
        scope.launch { s.flow(CoreSettings.sortBy).collect { sortBy = it } }
        scope.launch { s.flow(CoreSettings.sortDescending).collect { sortDesc = it } }
        scope.launch { s.flow(CoreSettings.foldersFirst).collect { foldersFirst = it } }
        scope.launch { s.flow(CoreSettings.viewMode).collect { viewMode = it } }
        scope.launch { s.flow(UiSettings.listZoom).collect { listZoom = it } }
        scope.launch { s.flow(UiSettings.gridZoom).collect { gridZoom = it } }
        scope.launch { s.flow(CoreSettings.starred).collect { starred = it } }
        scope.launch { s.flow(CoreSettings.bookmarks).collect { b -> bookmarks = b.split('\n').filter { it.isNotBlank() } } }
        // The picker runs nothing that can conflict, and must not take questions away from the main window.
        if (pick == null) AppGraph.fileOps.conflictHandler = com.intuition.szfiles.core.ops.ConflictHandler { c ->
            val d = CompletableDeferred<ConflictResolution>()
            conflict = PendingConflict(c, d)
            try { d.await() } finally { conflict = null }
        }
    }

    fun <T> set(setting: com.intuition.szfiles.core.settings.Setting<T>, v: T) { scope.launch { AppGraph.settings.set(setting, v) } }

    // ---- Navigator ----------------------------------------------------------------------------------------

    override fun open(path: VPath) {
        if (pick != null && !pickable(path)) return showMessage("Only files on this device can be chosen here")
        pages.clear(); drawerOpen = false; if (searching) closeSearch()
        com.intuition.szfiles.core.usage.Usage.opened(path, true)
        if (pane.loc != Loc.Folder(path)) FolderPrefetch.start(path, this)
        pane.go(Loc.Folder(path))
    }

    override fun openFile(entry: FileEntry) {
        if (entry.isDir) return open(entry.path)
        pick?.let { return choose(it, entry) }
        com.intuition.szfiles.core.usage.Usage.opened(entry.path, false)
        val siblings = pane.shown.filter { !it.isDir && canPreview(it) }
        if (canPreview(entry)) {
            val list = if (entry in siblings) siblings else listOf(entry)
            preview = PreviewState(list, list.indexOf(entry).coerceAtLeast(0))
            return
        }
        launchFile(entry, chooser = false)
    }

    /** Pick mode: a tap on a file chooses it, or ticks it when several can be chosen. */
    private fun choose(p: PickRequest, entry: FileEntry) {
        if (!p.accepts(entry)) return showMessage(p.onlyThese)
        if (entry.path.localPath == null) return showMessage("Only files on this device can be chosen here")
        if (p.multiple) pane.toggle(entry) else p.onPicked(listOf(entry))
    }

    /** Hands the file to another app (ACTION_VIEW; [chooser] = "Open with"). APKs go to the installer. */
    fun launchFile(entry: FileEntry, chooser: Boolean) {
        if (chooser) com.intuition.szfiles.core.usage.Usage.opened(entry.path, false)
        val uri = contentUri(entry.path) ?: return showMessage("Only files on this device can be opened in other apps for now.")
        val mime = if (entry.extension == "apk") "application/vnd.android.package-archive"
        else entry.mime ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(entry.extension) ?: "*/*"
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(if (chooser) Intent.createChooser(intent, "Open with").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) else intent)
        } catch (_: ActivityNotFoundException) {
            showMessage("No app on this device opens ${entry.name}")
        }
    }

    /** Share: a feature's sheet when one takes it (friends and your devices, then other apps), else Android's. */
    fun share(entries: List<FileEntry>) {
        val h = AppGraph.features.shareHandlers().firstOrNull { it.canShare(entries) }
        if (h != null) {
            pane.selection.clear()
            h.share(com.intuition.szfiles.core.feature.ActionContext(context, this, pane.folder) { b -> scope.launch { b() } }, entries)
            return
        }
        shareWithApps(entries)
    }

    /** Android's share sheet with the files (folders can't go this way). */
    fun shareWithApps(entries: List<FileEntry>) {
        val uris = entries.filter { !it.isDir }.mapNotNull { contentUri(it.path) }
        if (uris.isEmpty()) return showMessage("Folders can't be shared this way; compress them first")
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0]).setType(entries.first { !it.isDir }.mime ?: "*/*")
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris)).setType("*/*")
        }
        intent.clipData = ClipData.newRawUri("", uris[0]).also { c -> uris.drop(1).forEach { c.addItem(ClipData.Item(it)) } }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun contentUri(p: VPath): Uri? {
        val local = p.localPath ?: return null
        return runCatching { FileProvider.getUriForFile(context, context.packageName + ".files", File(local)) }.getOrNull()
    }

    override fun search(query: String) {
        pages.clear(); searchText = query; searching = true; searchFocusRequest++
    }

    fun closeSearch() {
        searching = false; searchText = ""; filters = com.intuition.szfiles.core.feature.SearchFilters(); searchScoped = true
    }

    override fun openScreen(route: String, arg: String) { drawerOpen = false; pages.add(Page.Screen(route, arg)) }
    override fun openSettings(pageId: String?) { drawerOpen = false; pages.add(Page.Settings(pageId)) }

    override fun home() {
        pages.clear(); drawerOpen = false; if (searching) closeSearch()
        pane.go(Loc.Home)
    }

    override fun back() { handleBack() }

    /** Back button / gesture. Returns false when there is nothing to go back to (the app then closes). */
    fun handleBack(): Boolean {
        when {
            preview != null -> preview = null
            dialog != null -> dialog = null
            drawerOpen -> drawerOpen = false
            pages.isNotEmpty() -> pages.removeAt(pages.size - 1)
            editingPath -> editingPath = false
            searching -> closeSearch()
            pane.selecting -> pane.selection.clear()
            pane.goBack() -> {}
            tab.panes.size > 1 && tab.active == 1 -> closePane(1)
            else -> return false
        }
        return true
    }

    override fun showMessage(text: String, actionLabel: String?, action: (() -> Unit)?) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val r = snackbar.showSnackbar(text, actionLabel, duration = if (actionLabel != null) SnackbarDuration.Long else SnackbarDuration.Short)
            if (r == SnackbarResult.ActionPerformed) action?.invoke()
        }
    }

    // ---- Tabs and panes ---------------------------------------------------------------------------------

    fun newTab(loc: Loc = Loc.Home) {
        tabs.add(activeTab + 1, TabState(loc)); activeTab += 1
    }

    fun closeTab(i: Int) {
        if (tabs.size == 1) { tabs[0] = TabState(Loc.Home); activeTab = 0; return }
        tabs.removeAt(i)
        if (activeTab >= i && activeTab > 0) activeTab--
    }

    fun closeOtherTabs(i: Int) { val keep = tabs[i]; tabs.clear(); tabs.add(keep); activeTab = 0 }
    fun duplicateTab(i: Int) { tabs.add(i + 1, TabState(tabs[i].pane.loc)); activeTab = i + 1 }

    fun moveTab(from: Int, to: Int) {
        if (from == to || to !in tabs.indices) return
        val activeObj = tab
        tabs.add(to, tabs.removeAt(from))
        activeTab = tabs.indexOf(activeObj)
    }

    fun toggleSplit() {
        val t = tab
        if (t.panes.size > 1) closePane(1) else { t.panes.add(PaneState(t.pane.loc)); t.active = 1 }
    }

    fun closePane(i: Int) {
        val t = tab
        if (t.panes.size < 2) return
        t.panes.removeAt(i); t.active = 0
    }

    // ---- File actions -----------------------------------------------------------------------------------

    private val ops get() = AppGraph.fileOps

    /** Queues [req]; when it finishes, says [done] (with Undo when possible) or what went wrong. */
    fun run(req: JobRequest, clearRedo: Boolean = true, done: ((FileJob) -> String?)? = null): FileJob {
        if (clearRedo) redo.clear()
        val job = ops.submit(req)
        scope.launch {
            val p = job.progress.first { it.state in setOf(JobState.DONE, JobState.FAILED, JobState.CANCELLED) }
            // Folder watching misses some changes (moves out of a folder on shared storage): reload what's shown.
            tabs.forEach { t -> t.panes.forEach { it.reloadTick++ } }
            when (p.state) {
                JobState.DONE -> {
                    val msg = done?.invoke(job)
                    val canUndo = ops.undoable.value.contains(job)
                    if (msg != null) showMessage(msg, if (canUndo) "Undo" else null) { undoJob(job) }
                    launch { kotlinx.coroutines.delay(10_000); if (job.progress.value.state == JobState.DONE) ops.dismiss(job) }
                }
                JobState.FAILED -> {
                    val n = p.errors.size
                    val why = p.errors.firstOrNull()?.second
                    showMessage(if (n <= 1) "Couldn't finish: ${friendly(why)}" else "Couldn't finish $n items", "Show") { dialog = DialogState.Operations }
                }
                else -> ops.dismiss(job)
            }
        }
        return job
    }

    private fun friendly(why: String?): String = when {
        why == null -> "something went wrong"
        why.contains("space", true) -> "not enough space"
        why.contains("denied", true) || why.contains("EACCES") || why.contains("EPERM") -> "Android doesn't allow changes there"
        why.contains("exists", true) -> "that name is already taken"
        why.contains("not found", true) -> "the file is gone"
        else -> why.substringAfterLast(": ").take(80)
    }

    private fun undoJob(job: FileJob) {
        val reverse = runCatching { ops.undo(job) }.getOrNull() ?: return showMessage("This can't be undone")
        scope.launch {
            val p = reverse.progress.first { it.state in setOf(JobState.DONE, JobState.FAILED, JobState.CANCELLED) }
            tabs.forEach { t -> t.panes.forEach { it.reloadTick++ } }
            if (p.state == JobState.DONE) redo.add(job.request)
        }
    }

    fun undo() {
        val job = ops.undoable.value.firstOrNull() ?: return showMessage("Nothing to undo")
        undoJob(job)
        showMessage("Undone: ${job.title.replaceFirstChar { it.lowercase() }}")
    }

    fun redo() {
        val r = redo.removeLastOrNull() ?: return showMessage("Nothing to redo")
        run(r, clearRedo = false) { "Done again" }
    }

    fun copy(entries: List<FileEntry>, cut: Boolean) {
        clip = Clip(entries, cut)
        pane.selection.clear()
    }

    fun paste(into: VPath) {
        val c = clip ?: return
        val sources = c.entries.map { it.path }
        if (c.cut) {
            clip = null
            run(JobRequest.Move(sources, into)) { "Moved ${Fmt.count(sources.size)} to ${placeLabel(into)}" }
        } else {
            run(JobRequest.Copy(sources, into)) { "Copied ${Fmt.count(sources.size)} to ${placeLabel(into)}" }
        }
    }

    /** Copy or move straight into the other pane's folder. */
    fun toOtherPane(entries: List<FileEntry>, move: Boolean) {
        val target = tab.other?.folder ?: return showMessage("The other pane isn't showing a folder")
        pane.selection.clear()
        transfer(entries.map { it.path }, target, move)
    }

    fun transfer(sources: List<VPath>, target: VPath, move: Boolean) {
        if (sources.isEmpty() || sources.all { it.parent == target && move }) return
        if (sources.any { it.contains(target) }) return showMessage("A folder can't go inside itself")
        if (move) run(JobRequest.Move(sources, target)) { "Moved ${Fmt.count(sources.size)} to ${placeLabel(target)}" }
        else run(JobRequest.Copy(sources, target)) { "Copied ${Fmt.count(sources.size)} to ${placeLabel(target)}" }
    }

    /** Delete key / Delete button: to the Trash where there is one, else asks before deleting for good. */
    fun delete(entries: List<FileEntry>) {
        if (entries.isEmpty()) return
        val inTrash = entries.all { it.path.scheme == Schemes.TRASH }
        if (inTrash || !entries.all { Trash.supports(it.path) }) { dialog = DialogState.DeleteForGood(entries); return }
        pane.selection.clear()
        run(JobRequest.Trash(entries.map { it.path })) { "Moved ${Fmt.count(entries.size)} to Trash" }
    }

    fun deleteForGood(entries: List<FileEntry>) {
        pane.selection.clear()
        run(JobRequest.Delete(entries.map { it.path })) { "Deleted ${Fmt.count(entries.size)}" }
    }

    fun restore(entries: List<FileEntry>) {
        pane.selection.clear()
        run(JobRequest.Restore(entries.map { it.path })) { "Restored ${Fmt.count(entries.size)}" }
    }

    fun emptyTrash() {
        scope.launch {
            runCatching { Trash.empty() }.onSuccess { showMessage("Trash is empty"); pane.reloadTick++ }
                .onFailure { showMessage("Some items couldn't be deleted") }
        }
    }

    fun rename(entry: FileEntry, newName: String) {
        if (newName == entry.name || newName.isBlank()) return
        pane.selection.clear()
        run(JobRequest.Rename(entry.path, newName.trim())) { null }
    }

    fun batchRename(renames: List<Pair<VPath, String>>) {
        pane.selection.clear()
        val r = renames.filter { it.first.name != it.second }
        if (r.isEmpty()) return
        run(JobRequest.BatchRename(r)) { "Renamed ${Fmt.count(r.size)}" }
    }

    fun create(dir: VPath, name: String, folder: Boolean) {
        val path = dir.resolve(name.trim())
        if (folder) {
            run(JobRequest.CreateFolder(path)) { null }
        } else scope.launch {
            runCatching {
                val p = AppGraph.vfs.provider(path)
                if (p.exists(path)) error("exists")
                p.openWrite(path).close()
            }.onFailure { showMessage(if (it.message == "exists") "$name already exists" else "Couldn't create $name") }
        }
    }

    fun compress(entries: List<FileEntry>, dir: VPath, name: String, format: ArchiveFormat) {
        pane.selection.clear()
        val archive = dir.resolve("$name.${format.extension}")
        run(JobRequest.Compress(entries.map { it.path }, archive, format)) { "Made ${archive.name}" }
    }

    fun extract(entry: FileEntry, dir: VPath, password: CharArray? = null) {
        pane.selection.clear()
        val job = run(JobRequest.Extract(entry.path, dir, password)) { "Extracted ${entry.name}" }
        scope.launch {
            val p = job.progress.first { it.state in setOf(JobState.DONE, JobState.FAILED, JobState.CANCELLED) }
            if (p.state == JobState.FAILED && p.errors.any { it.second.contains("password", true) }) {
                ops.dismiss(job)
                snackbar.currentSnackbarData?.dismiss()
                dialog = DialogState.Password(entry, dir)
            }
        }
    }

    fun isStarred(p: VPath) = p.toString() in starred

    fun isBookmarked(p: VPath) = p.toString() in bookmarks

    /** Adds [p] to the bookmarks under Places in the left pane, or takes it out. */
    fun bookmark(p: VPath, on: Boolean) {
        val k = p.toString()
        val now = if (on) (bookmarks - k) + k else bookmarks - k
        set(CoreSettings.bookmarks, now.joinToString("\n"))
        showMessage(if (on) "${placeLabel(p)} is in your bookmarks" else "Removed ${placeLabel(p)} from bookmarks")
    }

    fun star(entries: List<FileEntry>, on: Boolean) {
        val keys = entries.map { it.path.toString() }
        set(CoreSettings.starred, if (on) starred + keys else starred - keys.toSet())
        pane.selection.clear()
    }

    fun openInNewTab(path: VPath) { com.intuition.szfiles.core.usage.Usage.opened(path, true); newTab(Loc.Folder(path)) }

    fun showInFolder(e: FileEntry) {
        val parent = e.path.parent ?: return
        open(parent)
        scope.launch {
            // Select it once the listing is there.
            kotlinx.coroutines.delay(250)
            pane.shown.firstOrNull { it.path == e.path }?.let { pane.select(it); pane.anchor = it.path }
        }
    }

    fun canExtract(e: FileEntry) = !e.isDir && e.path.localPath != null && Archives.canExtract(e.name)

    fun log(msg: String) = Log.i("SZF", msg)
}

/**
 * A path as people read it. Places named in the left pane whose address means nothing to people (folders from
 * other apps, `saf:` with an encoded document URI) show as "<place name>/<folders>"; everything else as [VPath.displayPath].
 */
fun readablePath(p: VPath): String {
    if (p.scheme != Schemes.SAF) return p.displayPath
    val loc = AppGraph.vfs.locationOf(p)
    val rootLabel = loc?.label ?: safRootName(p)
    val root = loc?.root ?: p.root
    val rel = p.path.removePrefix(root.path).trim('/')
    return if (rel.isEmpty()) rootLabel else "$rootLabel/$rel"
}

/** The folder name inside a document tree URI (`…/tree/primary%3ADocuments` → "Documents"). */
private fun safRootName(p: VPath): String = runCatching {
    val tree = Uri.parse(Uri.decode(p.authority))
    android.provider.DocumentsContract.getTreeDocumentId(tree).substringAfterLast(':').substringAfterLast('/').ifEmpty { null }
}.getOrNull() ?: "Folder"

/** A short name for a place: a volume label ("Internal storage"), or the folder name. */
fun placeLabel(p: VPath): String {
    val loc = AppGraph.vfs.locationOf(p)
    if (p == AppGraph.vfs.home) return loc?.takeIf { it.root == p }?.label ?: "Internal storage"
    if (loc != null && loc.root == p) return loc.label
    return when (p.scheme) {
        Schemes.TRASH -> if (p.isRoot) "Trash" else p.name
        Schemes.STARRED -> "Starred"
        Schemes.RECENT -> "Recent"
        Schemes.UNIFIED -> if (p.isRoot) "Unified Download" else p.name
        Schemes.SAF -> if (p.isRoot) safRootName(p) else p.name
        else -> p.name.ifEmpty { p.authority.ifEmpty { "/" } }
    }
}

object UiSettings {
    /** 0 compact, 1 comfortable, 2 large. */
    val listZoom = com.intuition.szfiles.core.settings.Setting.int("listZoom", 1)
    /** Index into [GRID_CELLS]. */
    val gridZoom = com.intuition.szfiles.core.settings.Setting.int("gridZoom", 1)
    val recentSearches = com.intuition.szfiles.core.settings.Setting.string("recentSearches", "")
    val GRID_CELLS = listOf(88, 104, 144, 200)
    val ROW_HEIGHTS = listOf(56, 64, 76)
}

/**
 * [com.intuition.szfiles.core.vfs.Vfs.parseUserInput], with the shared-storage aliases people type (`/sdcard`,
 * `/storage/self/primary`) mapped to the real volume path, so breadcrumbs, Places and Trash recognise them.
 */
fun parseTyped(text: String): VPath? {
    val vfs = AppGraph.vfs
    // "Dropbox/Work/2026": a place from another app, by the name the left pane shows (see readablePath).
    val t = text.trim()
    for (loc in vfs.locations.value) {
        if (loc.root.scheme != Schemes.SAF) continue
        if (t == loc.label) return loc.root
        if (t.startsWith(loc.label + "/")) return t.removePrefix(loc.label + "/").trim('/').split('/')
            .filter { it.isNotEmpty() }.fold(loc.root) { acc, seg -> acc.resolve(seg) }
    }
    val p = vfs.parseUserInput(text) ?: return null
    if (p.scheme != Schemes.FILE) return p
    val home = vfs.home.path.trimEnd('/')
    for (alias in listOf("/sdcard", "/mnt/sdcard", "/storage/self/primary")) {
        if (p.path == alias || p.path.startsWith("$alias/")) return VPath.file(home + p.path.removePrefix(alias))
    }
    return p
}
