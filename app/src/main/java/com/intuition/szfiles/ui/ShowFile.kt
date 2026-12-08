package com.intuition.szfiles.ui

import android.content.Intent
import androidx.compose.runtime.snapshotFlow
import com.intuition.szfiles.core.vfs.VPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/**
 * "Locate" from other apps (ShenzhenPDF, Friends): `com.intuition.szfiles.action.SHOW_FILE` with the absolute path in
 * [EXTRA_PATH], sent to MainActivity with setPackage. Opens the file's folder in a new tab with the file selected and
 * in view (a folder path opens that folder). The person's other tabs stay as they are.
 */
object ShowFile {
    const val ACTION = "com.intuition.szfiles.action.SHOW_FILE"
    const val EXTRA_PATH = "com.intuition.szfiles.extra.PATH"

    /** A path waiting for the shell. */
    val pending = MutableStateFlow<String?>(null)

    /** Reads a SHOW_FILE intent; true if it was one. */
    fun take(intent: Intent?): Boolean {
        if (intent?.action != ACTION) return false
        val path = intent.getStringExtra(EXTRA_PATH)?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        pending.value = path
        // Handled: don't let a later recreation take it again.
        intent.action = Intent.ACTION_MAIN
        return true
    }
}

/** Opens [raw]'s folder in a new tab and selects it there (see [ShowFile]). */
fun AppState.locate(raw: String) {
    scope.launch {
        val asked = parseTyped(raw)?.localPath?.let { File(it) } ?: File(raw)
        // What exists: the path itself, else its nearest parent that does.
        val (folder, file, missing) = withContext(Dispatchers.IO) {
            when {
                asked.isDirectory -> Triple(asked, null, false)
                asked.isFile -> Triple(asked.parentFile ?: asked, asked, false)
                else -> {
                    var p = asked.parentFile
                    while (p != null && !p.isDirectory) p = p.parentFile
                    Triple(p ?: File(com.intuition.szfiles.core.AppGraph.vfs.home.path), null, true)
                }
            }
        }
        preview = null; dialog = null; drawerOpen = false; pages.clear(); editingPath = false
        if (searching) closeSearch()
        val dir = VPath.file(folder.path)
        val fresh = tabs.size == 1 && pane.loc == Loc.Home && pane.back.isEmpty()
        // A window that only shows the home: go there in place, rather than leave an empty Home tab behind.
        if (fresh) pane.go(Loc.Folder(dir)) else newTab(Loc.Folder(dir))
        if (missing) showMessage("${asked.name} isn't there anymore")
        if (file == null) return@launch
        val target = VPath.file(file.path)
        val p = pane
        val entry = withTimeoutOrNull(5_000) {
            snapshotFlow { p.shown.firstOrNull { it.path == target } }.first { it != null }
        } ?: return@launch
        p.selection.clear(); p.select(entry); p.anchor = entry.path
        // After the folder's first frame (which restores its scroll position), bring the file into view.
        delay(120)
        val i = p.shown.indexOfFirst { it.path == target }.coerceAtLeast(0) + 1 // +1: the sort line
        if (viewMode == "grid") p.gridState.scrollToItem(i) else p.listState.scrollToItem((i - 2).coerceAtLeast(0))
    }
}
