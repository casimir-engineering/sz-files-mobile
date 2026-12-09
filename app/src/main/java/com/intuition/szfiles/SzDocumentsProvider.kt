package com.intuition.szfiles

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Point
import android.media.ThumbnailUtils
import android.os.Build
import android.os.CancellationSignal
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.util.Size
import android.webkit.MimeTypeMap
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.feature.SearchQuery
import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.core.vfs.Location
import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileNotFoundException

/**
 * SZ Files inside Android's own file picker (the one most apps open, which no other app can replace): one root,
 * "SZ Files", holding Unified Download, Recent, Starred and every storage volume, searchable with SZ Files' index.
 * Only files on this device; the system picker grants the asking app access to what the person chooses.
 *
 * Document ids are [VPath] strings, except [ROOT_DOC]. No tree access (no FLAG_SUPPORTS_IS_CHILD): folder access for
 * other apps stays with Android's own storage provider and its limits. Without all-files access there is no root.
 */
class SzDocumentsProvider : DocumentsProvider() {

    override fun onCreate(): Boolean = true

    private val ctx: Context get() = context!!

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val c = MatrixCursor(projection ?: ROOT_COLUMNS)
        if (!allFilesAccess()) return c
        c.newRow()
            .add(Root.COLUMN_ROOT_ID, ROOT_ID)
            .add(Root.COLUMN_DOCUMENT_ID, ROOT_DOC)
            .add(Root.COLUMN_TITLE, ctx.applicationInfo.loadLabel(ctx.packageManager).toString())
            .add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
            .add(Root.COLUMN_FLAGS, Root.FLAG_LOCAL_ONLY or Root.FLAG_SUPPORTS_SEARCH)
        return c
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val c = MatrixCursor(projection ?: DOCUMENT_COLUMNS)
        if (documentId == ROOT_DOC) {
            c.newRow().add(Document.COLUMN_DOCUMENT_ID, ROOT_DOC)
                .add(Document.COLUMN_DISPLAY_NAME, ctx.applicationInfo.loadLabel(ctx.packageManager).toString())
                .add(Document.COLUMN_MIME_TYPE, Document.MIME_TYPE_DIR)
                .add(Document.COLUMN_FLAGS, 0)
            return c
        }
        val path = pathOf(documentId)
        place(path)?.let { (name, _) -> addPlace(c, path, name); return c }
        val entry = runBlocking { runCatching { AppGraph.vfs.provider(path).stat(path) }.getOrNull() }
            ?: throw FileNotFoundException(documentId)
        addEntry(c, entry)
        return c
    }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
        val c = MatrixCursor(projection ?: DOCUMENT_COLUMNS)
        if (parentDocumentId == ROOT_DOC) {
            for ((path, name) in places()) addPlace(c, path, name)
            return c
        }
        val dir = pathOf(parentDocumentId)
        val entries = runBlocking {
            runCatching { AppGraph.vfs.provider(dir).listAll(dir) }.getOrDefault(emptyList())
        }
        for (e in entries) if (!e.hidden && usable(e)) addEntry(c, e)
        return c
    }

    override fun querySearchDocuments(rootId: String, query: String, projection: Array<out String>?): Cursor {
        val c = MatrixCursor(projection ?: DOCUMENT_COLUMNS)
        val text = query.trim()
        if (text.isEmpty()) return c
        val found = LinkedHashMap<VPath, FileEntry>()
        // The system may have started this process for its picker alone: the searches need their services (the
        // index loads its names), which otherwise start with SZ Files' first window.
        for (f in AppGraph.features.all) if (f.searchSources().isNotEmpty()) {
            for (s in f.services()) if (!s.running.value) runCatching { s.start(AppGraph) }
        }
        runBlocking {
            for (source in AppGraph.features.searchSources()) {
                var last: List<FileEntry> = emptyList()
                // Instant name matches come first; slower ones may follow. Take what has come within a moment.
                withTimeoutOrNull(3000) {
                    source.search(SearchQuery(text, limit = 100)).collect { hits -> last = hits.map { it.entry } }
                }
                for (e in last) if (!e.hidden && usable(e)) found.putIfAbsent(e.path, e)
            }
        }
        for (e in found.values.take(100)) addEntry(c, e)
        return c
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val file = fileOf(documentId)
        if (!file.isFile) throw FileNotFoundException(documentId)
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
    }

    override fun openDocumentThumbnail(documentId: String, sizeHint: Point, signal: CancellationSignal?): AssetFileDescriptor {
        val file = fileOf(documentId)
        val size = Size(sizeHint.x.coerceAtLeast(64), sizeHint.y.coerceAtLeast(64))
        val mime = mimeOf(file.name)
        val bitmap = when {
            mime.startsWith("image/") -> ThumbnailUtils.createImageThumbnail(file, size, signal)
            mime.startsWith("video/") -> ThumbnailUtils.createVideoThumbnail(file, size, signal)
            else -> throw FileNotFoundException(documentId)
        }
        val out = File(ctx.cacheDir, "picker-thumbs").apply { mkdirs() }.let { File(it, "${documentId.hashCode()}.jpg") }
        out.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        bitmap.recycle()
        val pfd = ParcelFileDescriptor.open(out, ParcelFileDescriptor.MODE_READ_ONLY)
        return AssetFileDescriptor(pfd, 0, AssetFileDescriptor.UNKNOWN_LENGTH)
    }

    /** What the root shows: SZ Files' own places first, then each storage volume, as in its side pane. */
    private fun places(): List<Pair<VPath, String>> {
        val virtual = listOf(
            VPath(Schemes.UNIFIED) to "Unified Download",
            VPath(Schemes.RECENT) to "Recent",
            VPath(Schemes.STARRED) to "Starred",
        ).filter { AppGraph.vfs.providerOrNull(it.first) != null }
        val volumes = AppGraph.vfs.locations.value
            .filter { it.kind == Location.Kind.INTERNAL || it.kind == Location.Kind.SD_CARD || it.kind == Location.Kind.USB }
            .map { it.root to it.label }
            .ifEmpty { listOf(VPath.file(Environment.getExternalStorageDirectory()) to "Internal storage") }
        return virtual + volumes
    }

    private fun place(path: VPath): Pair<String, VPath>? = places().firstOrNull { it.first == path }?.let { it.second to it.first }

    private fun addPlace(c: MatrixCursor, path: VPath, name: String) {
        c.newRow().add(Document.COLUMN_DOCUMENT_ID, path.toString())
            .add(Document.COLUMN_DISPLAY_NAME, name)
            .add(Document.COLUMN_MIME_TYPE, Document.MIME_TYPE_DIR)
            .add(Document.COLUMN_FLAGS, 0)
    }

    private fun addEntry(c: MatrixCursor, e: FileEntry) {
        val local = e.path.localPath?.let { File(it) }
        var flags = 0
        val mime = if (e.isDir) Document.MIME_TYPE_DIR else (e.mime ?: mimeOf(e.name))
        if (!e.isDir && local?.canWrite() == true) flags = flags or Document.FLAG_SUPPORTS_WRITE
        if (mime.startsWith("image/") || mime.startsWith("video/")) flags = flags or Document.FLAG_SUPPORTS_THUMBNAIL
        c.newRow().add(Document.COLUMN_DOCUMENT_ID, e.path.toString())
            .add(Document.COLUMN_DISPLAY_NAME, e.name)
            .add(Document.COLUMN_MIME_TYPE, mime)
            .add(Document.COLUMN_SIZE, if (e.isDir || e.size < 0) null else e.size)
            .add(Document.COLUMN_LAST_MODIFIED, if (e.mtime > 0) e.mtime else null)
            .add(Document.COLUMN_FLAGS, flags)
    }

    /** Files on this device, and folders that list through a provider here (not servers or friends' folders). */
    private fun usable(e: FileEntry): Boolean =
        if (e.isDir) e.path.scheme !in Schemes.REMOTE && AppGraph.vfs.providerOrNull(e.path) != null
        else e.path.localPath != null

    private fun pathOf(documentId: String): VPath = VPath.parse(documentId) ?: throw FileNotFoundException(documentId)

    private fun fileOf(documentId: String): File =
        pathOf(documentId).localPath?.let { File(it) } ?: throw FileNotFoundException(documentId)

    private fun mimeOf(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    private fun allFilesAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ctx.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED

    companion object {
        private const val ROOT_ID = "szfiles"
        private const val ROOT_DOC = "root"

        private val ROOT_COLUMNS = arrayOf(
            Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_ICON, Root.COLUMN_FLAGS,
        )
        private val DOCUMENT_COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS,
        )

        /** Tells the system picker that the root came or went (all-files access turned on or off). */
        fun accessChanged(context: Context) {
            context.contentResolver.notifyChange(DocumentsContract.buildRootsUri("${context.packageName}.documents"), null)
        }
    }
}
