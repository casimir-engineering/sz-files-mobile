package com.intuition.szfiles.ui

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.view.DragEvent
import android.webkit.MimeTypeMap
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.vfs.VPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Something another app handed over ("Save to SZ Files", or dropped on a folder): a content URI or plain text. */
class IncomingItem(val uri: Uri?, val text: String?, val name: String)

/** Files shared to "Save to SZ Files", waiting for the person to choose a folder. */
object Incoming {
    val pending = MutableStateFlow<List<IncomingItem>?>(null)

    /** Reads ACTION_SEND / ACTION_SEND_MULTIPLE; true if it was one. */
    fun take(activity: Activity, intent: Intent?): Boolean {
        intent ?: return false
        if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return false
        val uris = ArrayList<Uri>()
        @Suppress("DEPRECATION")
        if (intent.action == Intent.ACTION_SEND) (intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.let { uris += it }
        else intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris += it }
        if (uris.isEmpty()) intent.clipData?.let { c -> for (i in 0 until c.itemCount) c.getItemAt(i).uri?.let { uris += it } }
        val items = uris.map { IncomingItem(it, null, nameOf(activity, it, intent.type)) }.toMutableList()
        if (items.isEmpty()) intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }?.let { t ->
            val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.takeIf { it.isNotBlank() }
            items += IncomingItem(null, t, safeName(subject ?: "Shared text") + ".txt")
        }
        if (items.isEmpty()) return false
        pending.value = items
        // Handled: don't let a later recreation take it again.
        intent.action = Intent.ACTION_MAIN
        return true
    }

    /** The items of a drop from another app (content URIs; the drop's permissions are asked here). */
    fun fromDrop(activity: Activity, event: DragEvent): List<IncomingItem> {
        val clip: ClipData = event.clipData ?: return emptyList()
        activity.requestDragAndDropPermissions(event)
        return (0 until clip.itemCount).mapNotNull { i ->
            val item = clip.getItemAt(i)
            when {
                item.uri != null -> IncomingItem(item.uri, null, nameOf(activity, item.uri, clip.description.getMimeType(0)))
                !item.text.isNullOrBlank() -> IncomingItem(null, item.text.toString(), "Dropped text.txt")
                else -> null
            }
        }
    }

    private fun nameOf(activity: Activity, uri: Uri, type: String?): String {
        val shown = runCatching {
            activity.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
        val name = safeName(shown ?: "Shared file")
        if ('.' in name) return name
        val mime = runCatching { activity.contentResolver.getType(uri) }.getOrNull() ?: type
        val ext = mime?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
        return if (ext != null) "$name.$ext" else name
    }

    private fun safeName(s: String) = s.replace(Regex("[/\\\\:*?\"<>|\\u0000]"), "_").trim().take(120).ifEmpty { "Shared file" }
}

/** Copies [items] into [dir] (a free name for each: "photo (2).jpg"), then says where they went. */
fun AppState.saveIncoming(items: List<IncomingItem>, dir: VPath) {
    scope.launch {
        val provider = AppGraph.vfs.provider(dir)
        var saved = 0
        val failed = ArrayList<String>()
        withContext(Dispatchers.IO) {
            for (item in items) {
                runCatching {
                    val target = freeName(dir, item.name)
                    provider.openWrite(target).use { out ->
                        if (item.uri != null) context.contentResolver.openInputStream(item.uri)!!.use { inp -> inp.copyTo(out) }
                        else out.write(item.text!!.toByteArray())
                    }
                }.onSuccess { saved++ }.onFailure { failed += item.name }
            }
        }
        tabs.forEach { t -> t.panes.forEach { it.reloadTick++ } }
        showMessage(when {
            failed.isEmpty() -> "Saved ${Fmt.count(saved)} to ${placeLabel(dir)}"
            saved == 0 -> "Couldn't save ${if (failed.size == 1) failed[0] else Fmt.count(failed.size)}"
            else -> "Saved ${Fmt.count(saved)}; couldn't save ${failed.joinToString()}"
        })
    }
}

private suspend fun freeName(dir: VPath, name: String): VPath {
    val provider = AppGraph.vfs.provider(dir)
    var p = dir.resolve(name)
    if (!provider.exists(p)) return p
    val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
    val base = name.substring(0, dot); val ext = name.substring(dot)
    var n = 2
    while (provider.exists(p)) p = dir.resolve("$base ($n)$ext").also { n++ }
    return p
}

/** "Save 3 files here": shown while shared files wait, in place of the search bar. */
@Composable
fun IncomingBar(app: AppState, dir: VPath?) {
    val items by Incoming.pending.collectAsState()
    val list = items ?: return
    val canSave = dir != null && runCatching { AppGraph.vfs.provider(dir).capabilities(dir).write }.getOrDefault(false)
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Row(Modifier.height(56.dp).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            val what = if (list.size == 1) list[0].name else Fmt.count(list.size)
            Text(if (canSave) "Save $what here?" else "Open a folder to save $what",
                style = MaterialTheme.typography.bodyMedium, maxLines = 2, modifier = Modifier.weight(1f))
            TextButton(onClick = { Incoming.pending.value = null }) { Text("Cancel") }
            if (canSave) Button(onClick = { Incoming.pending.value = null; app.saveIncoming(list, dir!!) }) { Text("Save here") }
        }
    }
}
