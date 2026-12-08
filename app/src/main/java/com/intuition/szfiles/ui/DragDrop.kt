package com.intuition.szfiles.ui

import android.content.ClipData
import android.content.ClipDescription
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.graphics.RectF
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath

/** What an in-app drag carries (the platform drag also carries content URIs for other apps). */
class DragPayload(val entries: List<FileEntry>)

/** Starts a platform drag of [entries]: other panes, tabs and places accept it, and so do other apps. */
fun startFileDrag(view: View, app: AppState, entries: List<FileEntry>) {
    if (entries.isEmpty()) return
    val uris = entries.filter { !it.isDir }.mapNotNull { app.contentUri(it.path) }
    val desc = ClipDescription(entries.first().name, arrayOf(if (uris.isEmpty()) ClipDescription.MIMETYPE_TEXT_PLAIN else "*/*"))
    val clip = if (uris.isEmpty()) ClipData(desc, ClipData.Item(entries.joinToString("\n") { it.path.displayPath }))
    else ClipData(desc, ClipData.Item(uris[0])).also { c -> uris.drop(1).forEach { c.addItem(ClipData.Item(it)) } }
    val label = if (entries.size == 1) entries[0].name else "${entries.size} items"
    view.startDragAndDrop(clip, CountShadow(view, label), DragPayload(entries),
        View.DRAG_FLAG_GLOBAL or View.DRAG_FLAG_GLOBAL_URI_READ)
}

/** The drag shadow: a pill with the name or count. */
private class CountShadow(view: View, private val label: String) : View.DragShadowBuilder(view) {
    private val density = view.resources.displayMetrics.density
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 14 * density; color = 0xFFFFFFFF.toInt() }
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE01C71D8.toInt() }
    private val w = (text.measureText(label.take(40)) + 32 * density).toInt()
    private val h = (40 * density).toInt()
    override fun onProvideShadowMetrics(size: Point, touch: Point) { size.set(w, h); touch.set(w / 2, h + (8 * density).toInt()) }
    override fun onDrawShadow(canvas: Canvas) {
        canvas.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), h / 2f, h / 2f, bg)
        canvas.drawText(label.take(40), 16 * density, h / 2f + text.textSize / 3, text)
    }
}

/** Same disk: move; across disks: copy (as Nautilus does). */
fun sameDisk(a: VPath, b: VPath): Boolean {
    if (a.scheme != b.scheme || a.authority != b.authority) return false
    if (a.scheme != Schemes.FILE) return true
    return AppGraph.vfs.locationOf(a)?.id == AppGraph.vfs.locationOf(b)?.id
}

/** Accepts files dragged from this app and drops them into [target] (highlighted while hovering). */
fun Modifier.dropTarget(app: AppState, target: VPath): Modifier = if (app.pick != null) this else composed {
    var over by remember { mutableStateOf(false) }
    val t = remember(target) {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) { over = true }
            override fun onExited(event: DragAndDropEvent) { over = false }
            override fun onEnded(event: DragAndDropEvent) { over = false }
            override fun onDrop(event: DragAndDropEvent): Boolean {
                over = false
                val drag = event.toAndroidDragEvent()
                val p = drag.localState as? DragPayload
                if (p == null) {
                    // From another app: copy what it offers into the folder.
                    val activity = app.context as? android.app.Activity ?: return false
                    val items = Incoming.fromDrop(activity, drag)
                    if (items.isEmpty()) return false
                    app.saveIncoming(items, target)
                    return true
                }
                val sources = p.entries.map { it.path }.filter { it != target && it.parent != target }
                if (sources.isEmpty()) return false
                app.transfer(sources, target, move = sameDisk(sources.first(), target))
                return true
            }
        }
    }
    val hl = MaterialTheme.colorScheme.primaryContainer
    this.dragAndDropTarget(
        shouldStartDragAndDrop = { e ->
            val d = e.toAndroidDragEvent()
            target.scheme != Schemes.TRASH && (d.localState is DragPayload ||
                // Another app's files or text, into a folder that takes new files.
                d.localState == null && runCatching { AppGraph.vfs.provider(target).capabilities(target).write }.getOrDefault(false))
        },
        target = t,
    ).background(if (over) hl else Color.Transparent)
}
