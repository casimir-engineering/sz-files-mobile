package com.intuition.szfiles.ui

import android.webkit.MimeTypeMap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.intuition.szfiles.core.ui.LocalSz
import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath

/**
 * Another app is choosing files through SZ Files ([com.intuition.szfiles.PickActivity]): which types it takes and
 * how many. The shell then browses as usual, but a tap on a file chooses it and nothing changes files.
 */
class PickRequest(mimeTypes: List<String>, val multiple: Boolean, val onPicked: (List<FileEntry>) -> Unit, val onCancel: () -> Unit) {
    val mimes: List<String> = mimeTypes.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.ifEmpty { listOf("*/*") }
    private val any = mimes.any { it == "*/*" || it == "*" }

    fun accepts(e: FileEntry): Boolean {
        if (e.isDir) return false
        if (any) return true
        val m = (e.mime ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(e.extension.lowercase()))?.lowercase() ?: return false
        return mimes.any { want -> want == m || (want.endsWith("/*") && m.startsWith(want.dropLast(1))) }
    }

    /** "PDF", "image"… for one wanted type, or null when several kinds (or anything) can be chosen. */
    private val noun: Pair<String, String>? = run {
        val kinds = mimes.map { kindOf(it) }.distinct()
        kinds.singleOrNull()
    }

    /** "Choose a PDF", "Choose images", "Choose a file". */
    val title: String = run {
        val (one, many) = noun ?: ("file" to "files")
        if (multiple) "Choose $many" else "Choose ${article(one)} $one"
    }

    /** Said when someone taps a faded file. */
    val onlyThese: String = run {
        val kinds = mimes.map { kindOf(it).second }.distinct()
        if ("files" in kinds) "This file can't be chosen here"
        else "Only ${kinds.dropLast(1).joinToString(", ").let { if (it.isEmpty()) "" else "$it and " }}${kinds.last()} can be chosen here"
    }

    fun confirmLabel(n: Int): String {
        val (one, many) = noun ?: ("file" to "files")
        return "Choose ${if (n == 1) "1 $one" else "$n $many"}"
    }

    private companion object {
        fun kindOf(mime: String): Pair<String, String> = when {
            mime == "*/*" || mime == "*" -> "file" to "files"
            mime == "application/pdf" -> "PDF" to "PDFs"
            mime.startsWith("image/") -> "image" to "images"
            mime.startsWith("video/") -> "video" to "videos"
            mime.startsWith("audio/") -> "audio file" to "audio files"
            mime.startsWith("text/") -> "text file" to "text files"
            else -> "file" to "files"
        }

        fun article(word: String) = if (word.first().lowercaseChar() in "aeio") "an" else "a"
    }
}

/** Places that hold files on this device (the ones a choice can come from). */
fun pickable(p: VPath): Boolean = p.scheme in setOf(Schemes.FILE, Schemes.UNIFIED, Schemes.RECENT, Schemes.STARRED, Schemes.SEARCH)

/** The bar across the top while choosing: what is being chosen, and Cancel. */
@Composable
fun PickHeader(pick: PickRequest) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.background(cs.surface)) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(pick.title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f))
            TextButton(onClick = pick.onCancel) { Text("Cancel") }
        }
        HorizontalDivider(thickness = if (LocalSz.current.eink) 2.dp else 1.dp, color = if (LocalSz.current.eink) Color.Black else cs.outlineVariant)
    }
}

/** In place of the search band once files are ticked (multiple choice): one button that hands them over. */
@Composable
fun PickBar(app: AppState, pick: PickRequest, wide: Boolean) {
    // In the order they are shown.
    val order = app.pane.shown.withIndex().associate { (i, e) -> e.path to i }
    val chosen = app.pane.selection.values.filter { pick.accepts(it) }.sortedBy { order[it.path] ?: Int.MAX_VALUE }
    Column(Modifier.background(MaterialTheme.colorScheme.surface)) {
        HorizontalDivider()
        Box(Modifier.fillMaxWidth().height(72.dp).padding(horizontal = 16.dp), Alignment.Center) {
            Button(
                onClick = { pick.onPicked(chosen) },
                enabled = chosen.isNotEmpty(),
                modifier = Modifier.widthIn(max = if (wide) 480.dp else 10_000.dp).fillMaxWidth(),
            ) { Text(pick.confirmLabel(chosen.size)) }
        }
    }
}
