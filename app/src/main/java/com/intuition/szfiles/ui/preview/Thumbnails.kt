package com.intuition.szfiles.ui.preview

import com.intuition.szfiles.core.ui.*

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AColor
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.asImage
import coil3.compose.AsyncImage
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.disk.DiskCache
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.fetch.SourceFetchResult
import coil3.key.Keyer
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.crossfade
import coil3.size.Scale
import coil3.size.pxOrElse
import coil3.video.VideoFrameDecoder
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.core.vfs.Schemes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Thumbnails and preview images for [FileEntry] through one Coil [ImageLoader] (DESIGN.md § 7).
 * Local images are decoded by Coil at the requested size; video frames, PDF first pages, APK icons, audio covers and
 * images from other locations are made here at the requested size and kept in the disk cache (cacheDir/thumbs).
 */
object Thumbnails {
    private const val REMOTE_IMAGE_CAP = 40L * 1024 * 1024

    fun install(context: Context) {
        val app = context.applicationContext
        SingletonImageLoader.setSafe { ctx ->
            ImageLoader.Builder(ctx)
                .memoryCache { MemoryCache.Builder().maxSizePercent(ctx, 0.20).build() }
                .diskCache {
                    DiskCache.Builder()
                        .directory(File(app.cacheDir, "thumbs").toOkioPath())
                        .maxSizeBytes(100L * 1024 * 1024)
                        .build()
                }
                .components {
                    add(EntryKeyer(), FileEntry::class)
                    add(EntryFetcher.Factory(app), FileEntry::class)
                    add(VideoFrameDecoder.Factory())
                }
                .build()
        }
    }

    /** True if [entry] gets a real thumbnail (otherwise its type badge is all there is). */
    fun hasThumbnail(entry: FileEntry): Boolean {
        if (entry.isDir) return false
        val kind = FileKind.of(entry)
        if (entry.path.scheme != Schemes.FILE) return kind == FileKind.IMAGE && entry.extension != "svg"
        return when (kind) {
            FileKind.IMAGE -> entry.extension != "svg"
            FileKind.VIDEO, FileKind.PDF, FileKind.AUDIO -> true
            FileKind.APK -> entry.extension == "apk"
            else -> false
        }
    }

    private class EntryKeyer : Keyer<FileEntry> {
        override fun key(data: FileEntry, options: Options): String =
            "${data.cacheKey}@${options.size.width.pxOrElse { 0 }}x${options.size.height.pxOrElse { 0 }}:${options.scale}"
    }

    private class EntryFetcher(
        private val app: Context,
        private val entry: FileEntry,
        private val options: Options,
        private val loader: ImageLoader,
    ) : Fetcher {
        class Factory(private val app: Context) : Fetcher.Factory<FileEntry> {
            override fun create(data: FileEntry, options: Options, imageLoader: ImageLoader): Fetcher? =
                if (hasThumbnail(data)) EntryFetcher(app, data, options, imageLoader) else null
        }

        private val w get() = options.size.width.pxOrElse { 256 }
        private val h get() = options.size.height.pxOrElse { 256 }
        private val fill get() = options.scale == Scale.FILL

        override suspend fun fetch(): FetchResult = withContext(Dispatchers.IO) {
            val kind = FileKind.of(entry)
            val local = entry.path.localPath?.let(::File)
            if (local != null && kind == FileKind.IMAGE) {
                return@withContext SourceFetchResult(
                    ImageSource(local.toOkioPath(), FileSystem.SYSTEM), entry.mime, DataSource.DISK,
                )
            }
            // ":2": PDF pages are drawn differently since; older cached ones were mostly blank margin.
            val key = "${entry.cacheKey}@${w}x$h:${options.scale}:2"
            val cache = loader.diskCache
            cache?.openSnapshot(key)?.let { snap ->
                return@withContext SourceFetchResult(
                    ImageSource(snap.data, cache.fileSystem, key, snap), "image/webp", DataSource.DISK,
                )
            }
            val bmp = when {
                local == null -> remoteImage()
                kind == FileKind.VIDEO -> videoFrame(local)
                kind == FileKind.PDF -> pdfPage(local)
                kind == FileKind.APK -> apkIcon(local)
                kind == FileKind.AUDIO -> audioCover(local)
                else -> null
            } ?: throw IOException("no thumbnail for ${entry.path}")
            cache?.openEditor(key)?.let { ed ->
                try {
                    cache.fileSystem.write(ed.data) {
                        @Suppress("DEPRECATION")
                        val fmt = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
                        bmp.compress(fmt, 85, outputStream())
                    }
                    ed.commit()
                } catch (_: Exception) {
                    ed.abort()
                }
            }
            ImageFetchResult(bmp.asImage(), isSampled = true, dataSource = DataSource.DISK)
        }

        /** Size that covers (FILL) or fits in (FIT) the requested box, never larger than the source. */
        private fun target(srcW: Int, srcH: Int): Pair<Int, Int> {
            if (srcW <= 0 || srcH <= 0) return w to h
            val sx = w.toFloat() / srcW
            val sy = h.toFloat() / srcH
            val s = min(1f, if (fill) max(sx, sy) else min(sx, sy))
            return max(1, (srcW * s).roundToInt()) to max(1, (srcH * s).roundToInt())
        }

        private fun decodeBytes(bytes: ByteArray): Bitmap? = runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { dec, info, _ ->
                val (tw, th) = target(info.size.width, info.size.height)
                dec.setTargetSize(tw, th)
                dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }.getOrNull()

        private suspend fun remoteImage(): Bitmap? {
            if (entry.size > REMOTE_IMAGE_CAP) return null
            val bytes = AppGraph.vfs.provider(entry.path).openRead(entry.path).use { it.readCapped(REMOTE_IMAGE_CAP) }
                ?: return null
            return decodeBytes(bytes)
        }

        private fun videoFrame(f: File): Bitmap? {
            val r = MediaMetadataRetriever()
            return try {
                r.setDataSource(f.absolutePath)
                val vw = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                val vh = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                val (sw, sh) = if (rot % 180 != 0) vh to vw else vw to vh
                val (tw, th) = target(sw, sh)
                val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
                val at = if (dur in 1..1999) dur * 500 else 1_000_000L
                r.getScaledFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, tw, th)
                    ?: r.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, tw, th)
            } catch (_: Exception) {
                null
            } finally {
                r.release()
            }
        }

        /**
         * The top of the first page, covering the requested box: a centred crop of a page is mostly margin and
         * looked blank. White paper drawn first (PdfRenderer draws only the ink; the bitmap must be ARGB_8888),
         * with a hairline edge so the page shows on a white background too.
         */
        private fun pdfPage(f: File): Bitmap? = try {
            ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { pdf ->
                    if (pdf.pageCount == 0) return null
                    pdf.openPage(0).use { page ->
                        val bw = w.coerceIn(16, 1024); val bh = h.coerceIn(16, 1024)
                        val pw = page.width.toFloat().coerceAtLeast(1f); val ph = page.height.toFloat().coerceAtLeast(1f)
                        val scale = max(bw / pw, bh / ph)
                        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(AColor.WHITE)
                        val m = android.graphics.Matrix().apply {
                            postScale(scale, scale)
                            postTranslate((bw - pw * scale) / 2f, 0f)
                        }
                        page.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val edge = android.graphics.Paint().apply {
                            style = android.graphics.Paint.Style.STROKE; strokeWidth = 2f; color = 0x24000000
                        }
                        android.graphics.Canvas(bmp).drawRect(1f, 1f, bw - 1f, bh - 1f, edge)
                        bmp
                    }
                }
            }
        } catch (_: Exception) {
            null
        }

        /** Like [target] but may scale up (PDF pages are vectors measured in points). */
        private fun targetAllowUp(srcW: Int, srcH: Int): Pair<Int, Int> {
            val sx = w.toFloat() / srcW
            val sy = h.toFloat() / srcH
            val s = if (fill) max(sx, sy) else min(sx, sy)
            return max(1, (srcW * s).roundToInt()) to max(1, (srcH * s).roundToInt())
        }

        private fun apkIcon(f: File): Bitmap? = try {
            val pm = app.packageManager
            val info = pm.getPackageArchiveInfo(f.absolutePath, 0)
            val ai = info?.applicationInfo ?: return null
            ai.sourceDir = f.absolutePath
            ai.publicSourceDir = f.absolutePath
            val d = ai.loadIcon(pm)
            val s = min(w, h).coerceAtLeast(1)
            d.toBitmap(s, s, Bitmap.Config.ARGB_8888)
        } catch (_: Exception) {
            null
        }

        private fun audioCover(f: File): Bitmap? {
            val r = MediaMetadataRetriever()
            return try {
                r.setDataSource(f.absolutePath)
                r.embeddedPicture?.let(::decodeBytes)
            } catch (_: Exception) {
                null
            } finally {
                r.release()
            }
        }
    }
}

/** Reads the whole stream, or null if it is longer than [cap]. */
internal fun InputStream.readCapped(cap: Long): ByteArray? {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val n = read(buf)
        if (n < 0) break
        total += n
        if (total > cap) return null
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

fun hasThumbnail(entry: FileEntry): Boolean = Thumbnails.hasThumbnail(entry)

/**
 * The file's thumbnail in exactly a [size] box: its type badge while loading, on failure and for kinds without one;
 * then the picture cropped to the box (APK icons fitted on the badge fill).
 */
@Composable
fun FileThumb(entry: FileEntry, size: Dp, modifier: Modifier = Modifier, shape: Shape = RoundedCornerShape(8.dp)) {
    val kind = FileKind.of(entry)
    if (!Thumbnails.hasThumbnail(entry)) {
        TypeBadge(kind, size, modifier, shape)
        return
    }
    val px = with(LocalDensity.current) { size.roundToPx() }
    val ctx = LocalContext.current
    val request = remember(entry.cacheKey, px) {
        ImageRequest.Builder(ctx).data(entry).size(px, px).scale(Scale.FILL).crossfade(120).build()
    }
    val c = kind.color()
    val fillColor = c.copy(alpha = LocalSz.current.badgeAlpha)
    val glyph = rememberVectorPainter(kind.icon)
    if (kind == FileKind.APK) {
        val badge = remember(glyph, c) { BadgePainter(glyph, c, Color.Transparent, 0.55f / 0.84f) }
        Box(modifier.size(size).clip(shape).background(fillColor)) {
            AsyncImage(
                model = request, contentDescription = null,
                placeholder = badge, error = badge, fallback = badge,
                contentScale = ContentScale.Fit,
                modifier = Modifier.size(size).padding(size * 0.08f),
            )
        }
    } else {
        val badge = remember(glyph, c, fillColor) { BadgePainter(glyph, c, fillColor) }
        AsyncImage(
            model = request, contentDescription = null,
            placeholder = badge, error = badge, fallback = badge,
            contentScale = ContentScale.Crop,
            modifier = modifier.size(size).clip(shape),
        )
    }
}

/** Draws the type badge (fill + centred glyph at 55 %) as a Painter, so Coil can use it as placeholder and error. */
private class BadgePainter(
    private val glyph: Painter,
    private val tint: Color,
    private val fill: Color,
    private val glyphFraction: Float = 0.55f,
) : Painter() {
    override val intrinsicSize: Size get() = Size.Unspecified
    private val filter = ColorFilter.tint(tint)
    override fun DrawScope.onDraw() {
        drawRect(fill)
        val g = min(size.width, size.height) * glyphFraction
        translate((size.width - g) / 2, (size.height - g) / 2) {
            with(glyph) { draw(Size(g, g), colorFilter = filter) }
        }
    }
}
