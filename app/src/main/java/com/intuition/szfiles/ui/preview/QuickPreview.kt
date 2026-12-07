package com.intuition.szfiles.ui.preview

import com.intuition.szfiles.core.ui.*

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AColor
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.text.format.Formatter
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.size.Scale
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.core.vfs.VPath
import com.intuition.szfiles.local.ArchiveItem
import com.intuition.szfiles.local.ArchivePasswordException
import com.intuition.szfiles.local.Archives
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

private const val TEXT_CAP = 512 * 1024
private const val COPY_CAP = 200L * 1024 * 1024
private val textAsWell = setOf("csv", "tsv", "md")

private enum class PreviewKind { IMAGE, VIDEO, AUDIO, TEXT, PDF, ARCHIVE }

private fun previewKind(e: FileEntry): PreviewKind? {
    if (e.isDir) return null
    if (e.extension in textAsWell) return PreviewKind.TEXT
    return when (FileKind.of(e)) {
        FileKind.IMAGE -> PreviewKind.IMAGE
        FileKind.VIDEO -> PreviewKind.VIDEO
        FileKind.AUDIO -> PreviewKind.AUDIO
        FileKind.TEXT, FileKind.CODE -> PreviewKind.TEXT
        FileKind.PDF -> PreviewKind.PDF
        FileKind.ARCHIVE -> PreviewKind.ARCHIVE
        else -> null
    }
}

/** True if [QuickPreview] can show [entry] itself (images, video, audio, text and code, PDF, archives). */
fun canPreview(entry: FileEntry): Boolean = previewKind(entry) != null

/**
 * Full-screen preview of [entries] (pass only those [canPreview] accepts), starting at [startIndex]; swipe sideways
 * between them. Video and audio start muted.
 */
@Composable
fun QuickPreview(entries: List<FileEntry>, startIndex: Int, onDismiss: () -> Unit, onOpenWith: (FileEntry) -> Unit) {
    if (entries.isEmpty()) return
    val ctx = LocalContext.current
    DisposableEffect(Unit) {
        onDispose { File(ctx.cacheDir, "preview").deleteRecursively() }
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        MaterialTheme(colorScheme = darkColorScheme()) {
            val pager = rememberPagerState(initialPage = startIndex.coerceIn(0, entries.lastIndex)) { entries.size }
            val zoomed = remember { mutableStateMapOf<Int, Boolean>() }
            val current = entries[pager.currentPage.coerceIn(0, entries.lastIndex)]
            Column(Modifier.fillMaxSize().background(Color.Black)) {
                Row(
                    Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).height(56.dp).padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Close", tint = Color.White) }
                    Text(
                        current.name, color = Color.White, style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.MiddleEllipsis, modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { onOpenWith(current) }) { Text("Open with") }
                }
                HorizontalPager(
                    state = pager,
                    userScrollEnabled = zoomed[pager.currentPage] != true,
                    key = { entries[it].path.toString() },
                    modifier = Modifier.weight(1f).fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars),
                ) { page ->
                    val e = entries[page]
                    val isCurrent = pager.settledPage == page
                    when (previewKind(e)) {
                        PreviewKind.IMAGE -> ImagePage(e, isCurrent, onOpenWith) { zoomed[page] = it }
                        PreviewKind.VIDEO -> MediaPage(e, isCurrent, audio = false, onOpenWith)
                        PreviewKind.AUDIO -> MediaPage(e, isCurrent, audio = true, onOpenWith)
                        PreviewKind.TEXT -> TextPage(e)
                        PreviewKind.PDF -> PdfPage(e, onOpenWith)
                        PreviewKind.ARCHIVE -> ArchivePage(e, onOpenWith)
                        null -> Message(e, "This file can't be shown here.", onOpenWith)
                    }
                }
            }
        }
    }
}

// ---- Shared ------------------------------------------------------------------------------------------------------

@Composable
private fun Message(e: FileEntry, text: String, onOpenWith: (FileEntry) -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        TypeBadge(FileKind.of(e), 72.dp)
        Spacer(Modifier.height(16.dp))
        Text(text, color = Color.White.copy(alpha = 0.8f))
        Spacer(Modifier.height(16.dp))
        FilledTonalButton(onClick = { onOpenWith(e) }) { Text("Open with") }
    }
}

@Composable
private fun Loading() = Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }

private sealed interface LocalFile {
    data object Loading : LocalFile
    data class Ready(val file: File) : LocalFile
    data object TooLarge : LocalFile
    data object Failed : LocalFile
}

/** The entry as a local file: itself for `file:` paths, else a copy in cacheDir/preview (up to 200 MB). */
@Composable
private fun rememberLocalFile(e: FileEntry): LocalFile {
    val ctx = LocalContext.current
    val state by produceState<LocalFile>(LocalFile.Loading, e.cacheKey) { value = localCopy(ctx, e) }
    return state
}

private suspend fun localCopy(ctx: Context, e: FileEntry): LocalFile = withContext(Dispatchers.IO) {
    e.path.localPath?.let { return@withContext LocalFile.Ready(File(it)) }
    if (e.size > COPY_CAP) return@withContext LocalFile.TooLarge
    try {
        val dir = File(ctx.cacheDir, "preview").apply { mkdirs() }
        val hash = MessageDigest.getInstance("SHA-1").digest(e.cacheKey.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val f = File(dir, "$hash.${e.extension.ifEmpty { "bin" }}")
        if (f.exists() && (e.size < 0 || f.length() == e.size)) return@withContext LocalFile.Ready(f)
        val tmp = File(dir, "$hash.part")
        var total = 0L
        AppGraph.vfs.provider(e.path).openRead(e.path).use { input ->
            tmp.outputStream().use { out ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > COPY_CAP) { out.close(); tmp.delete(); return@withContext LocalFile.TooLarge }
                    out.write(buf, 0, n)
                }
            }
        }
        if (!tmp.renameTo(f)) return@withContext LocalFile.Failed
        LocalFile.Ready(f)
    } catch (_: Exception) {
        LocalFile.Failed
    }
}

@Composable
private fun WithLocalFile(e: FileEntry, onOpenWith: (FileEntry) -> Unit, content: @Composable (File) -> Unit) {
    when (val f = rememberLocalFile(e)) {
        LocalFile.Loading -> Loading()
        LocalFile.TooLarge -> Message(e, "This file is too large to preview.", onOpenWith)
        LocalFile.Failed -> Message(e, "This file couldn't be opened.", onOpenWith)
        is LocalFile.Ready -> content(f.file)
    }
}

// ---- Images ------------------------------------------------------------------------------------------------------

@Composable
private fun ImagePage(e: FileEntry, isCurrent: Boolean, onOpenWith: (FileEntry) -> Unit, onZoomed: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var box by remember { mutableStateOf(IntSize.Zero) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(isCurrent) { if (!isCurrent) { scale = 1f; offset = Offset.Zero } }
    LaunchedEffect(scale > 1f) { onZoomed(scale > 1f) }

    fun clamp(o: Offset, s: Float): Offset {
        val mx = box.width * (s - 1) / 2
        val my = box.height * (s - 1) / 2
        return Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
    }

    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds().onSizeChanged { box = it }, contentAlignment = Alignment.Center) {
        val density = LocalDensity.current
        val wPx = with(density) { maxWidth.roundToPx() }
        val hPx = with(density) { maxHeight.roundToPx() }
        val request = remember(e.cacheKey, wPx, hPx) {
            ImageRequest.Builder(ctx).data(e).size(wPx * 2, hPx * 2).scale(Scale.FIT).build()
        }
        if (failed) {
            Message(e, "This picture couldn't be shown.", onOpenWith)
            return@BoxWithConstraints
        }
        AsyncImage(
            model = request, contentDescription = e.name, contentScale = ContentScale.Fit,
            onError = { failed = true },
            modifier = Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = { tap ->
                        if (scale > 1f) { scale = 1f; offset = Offset.Zero } else {
                            val s = 2.5f
                            val center = Offset(box.width / 2f, box.height / 2f)
                            scale = s
                            offset = clamp((center - tap) * (s - 1), s)
                        }
                    })
                }
                .pointerInput(Unit) {
                    // Pinch zooms; one finger pans only when zoomed in, so at 1x the pager gets the swipe.
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        do {
                            val ev = awaitPointerEvent()
                            val multi = ev.changes.count { it.pressed } > 1
                            if (multi || scale > 1f) {
                                val z = ev.calculateZoom()
                                val s = (scale * z).coerceIn(1f, 6f)
                                offset = clamp(offset + ev.calculatePan(), s)
                                scale = s
                                if (s == 1f) offset = Offset.Zero
                                ev.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        } while (ev.changes.any { it.pressed })
                    }
                }
                .graphicsLayer {
                    scaleX = scale; scaleY = scale
                    translationX = offset.x; translationY = offset.y
                },
        )
    }
}

// ---- Video and audio ---------------------------------------------------------------------------------------------

@OptIn(UnstableApi::class)
@Composable
private fun MediaPage(e: FileEntry, isCurrent: Boolean, audio: Boolean, onOpenWith: (FileEntry) -> Unit) {
    WithLocalFile(e, onOpenWith) { file ->
        val ctx = LocalContext.current
        var muted by remember { mutableStateOf(true) }
        var player by remember { mutableStateOf<ExoPlayer?>(null) }
        DisposableEffect(isCurrent, file) {
            if (!isCurrent) return@DisposableEffect onDispose { }
            val p = ExoPlayer.Builder(ctx).build().apply {
                volume = 0f
                setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
                prepare()
                playWhenReady = true
            }
            player = p
            onDispose {
                player = null
                p.release()
            }
        }
        LaunchedEffect(muted, player) { player?.volume = if (muted) 0f else 1f }

        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                if (audio) {
                    Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
                        FileThumb(e, 240.dp)
                    }
                }
                AndroidView(
                    factory = { c ->
                        PlayerView(c).apply {
                            setShowNextButton(false)
                            setShowPreviousButton(false)
                            if (audio) {
                                artworkDisplayMode = PlayerView.ARTWORK_DISPLAY_MODE_OFF
                                controllerShowTimeoutMs = 0
                                controllerHideOnTouch = false
                            }
                        }
                    },
                    update = { v -> v.player = player; if (audio) v.showController() },
                    onRelease = { v -> v.player = null },
                    modifier = if (audio) Modifier.fillMaxWidth().height(140.dp) else Modifier.fillMaxSize(),
                )
            }
            FilledTonalIconButton(
                onClick = { muted = !muted },
                modifier = Modifier.align(Alignment.TopEnd).padding(12.dp),
            ) {
                Icon(
                    if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                    if (muted) "Turn sound on" else "Turn sound off",
                )
            }
        }
    }
}

// ---- Text --------------------------------------------------------------------------------------------------------

@Composable
private fun TextPage(e: FileEntry) {
    val text by produceState<String?>(null, e.cacheKey) {
        value = withContext(Dispatchers.IO) {
            try {
                AppGraph.vfs.provider(e.path).openRead(e.path).use { input ->
                    val buf = ByteArray(TEXT_CAP)
                    var n = 0
                    while (n < TEXT_CAP) {
                        val r = input.read(buf, n, TEXT_CAP - n)
                        if (r < 0) break
                        n += r
                    }
                    String(buf, 0, n, Charsets.UTF_8)
                }
            } catch (_: Exception) {
                ""
            }
        }
    }
    val t = text ?: return Loading()
    val chunks = remember(t) { t.lines().chunked(80).map { it.joinToString("\n") } }
    SelectionContainer {
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            items(chunks.size) { i ->
                Text(
                    chunks[i], color = Color(0xFFE6E6E6), fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp, lineHeight = 18.sp,
                )
            }
        }
    }
}

// ---- PDF ---------------------------------------------------------------------------------------------------------

@kotlin.OptIn(ExperimentalCoroutinesApi::class)
private val pdfDispatcher = Dispatchers.IO.limitedParallelism(1)

private class PdfDoc(file: File) {
    private val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = PdfRenderer(pfd)
    @Volatile private var closed = false
    val pageCount = renderer.pageCount
    val firstAspect: Float = if (pageCount == 0) 0.707f else renderer.openPage(0).use { it.width.toFloat() / it.height }

    /** Runs on [pdfDispatcher] only (one thread), so the renderer is never used concurrently. */
    fun render(index: Int, widthPx: Int): Bitmap? {
        if (closed) return null
        return renderer.openPage(index).use { page ->
            val h = (widthPx.toFloat() * page.height / page.width).toInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(widthPx, h, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(AColor.WHITE)
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            bmp
        }
    }

    fun close() {
        closed = true
        runCatching { renderer.close() }
        runCatching { pfd.close() }
    }
}

@Composable
private fun PdfPage(e: FileEntry, onOpenWith: (FileEntry) -> Unit) {
    WithLocalFile(e, onOpenWith) { file ->
        val doc by produceState<Result<PdfDoc>?>(null, file) {
            value = withContext(pdfDispatcher) { runCatching { PdfDoc(file) } }
        }
        DisposableEffect(doc) {
            val d = doc?.getOrNull()
            onDispose { if (d != null) AppGraph.scope.launch(pdfDispatcher) { d.close() } }
        }
        val r = doc ?: return@WithLocalFile Loading()
        val d = r.getOrNull() ?: return@WithLocalFile Message(e, "This PDF couldn't be opened.", onOpenWith)
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val wPx = with(LocalDensity.current) { maxWidth.roundToPx() }
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(d.pageCount) { i ->
                    val bmp by produceState<Bitmap?>(null, i, wPx) {
                        value = withContext(pdfDispatcher) { runCatching { d.render(i, wPx) }.getOrNull() }
                    }
                    val b = bmp
                    if (b == null) {
                        Box(Modifier.fillMaxWidth().aspectRatio(d.firstAspect).background(Color(0xFF2A2A2A)))
                    } else {
                        Image(
                            b.asImageBitmap(), contentDescription = "Page ${i + 1}",
                            contentScale = ContentScale.FillWidth, modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

// ---- Archives ----------------------------------------------------------------------------------------------------

@Composable
private fun ArchivePage(e: FileEntry, onOpenWith: (FileEntry) -> Unit) {
    WithLocalFile(e, onOpenWith) { file ->
        val items by produceState<Result<List<ArchiveItem>>?>(null, file) {
            value = withContext(Dispatchers.IO) {
                try {
                    Result.success(
                        Archives.list(VPath.file(file), 5000)
                            .sortedWith(compareBy<ArchiveItem> { !it.isDir }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.path }),
                    )
                } catch (t: Throwable) {
                    if (t is kotlinx.coroutines.CancellationException) throw t
                    Result.failure(t)
                }
            }
        }
        val r = items ?: return@WithLocalFile Loading()
        val list = r.getOrElse {
            return@WithLocalFile Message(
                e,
                if (it is ArchivePasswordException) "This archive needs a password." else "This archive can't be shown here.",
                onOpenWith,
            )
        }
        if (list.isEmpty()) return@WithLocalFile Message(e, "This archive is empty.", onOpenWith)
        val ctx = LocalContext.current
        LazyColumn(Modifier.fillMaxSize()) {
            items(list, key = { it.path }) { item ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TypeBadge(if (item.isDir) FileKind.FOLDER else FileKind.of(item.path), 32.dp)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        item.path.trimEnd('/'), color = Color.White, maxLines = 1,
                        overflow = TextOverflow.MiddleEllipsis, modifier = Modifier.weight(1f),
                    )
                    if (!item.isDir && item.size >= 0) {
                        Spacer(Modifier.width(12.dp))
                        Text(Formatter.formatShortFileSize(ctx, item.size), color = Color.White.copy(alpha = 0.6f))
                    }
                }
            }
        }
    }
}
