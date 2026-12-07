package com.intuition.szfiles.remote

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import com.intuition.szfiles.core.vfs.Capabilities
import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.core.vfs.ListOptions
import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath
import com.intuition.szfiles.core.vfs.VfsException
import com.intuition.szfiles.core.vfs.VfsProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap

/** A folder another app (Dropbox, OneDrive, Nextcloud…) shared through Android's folder picker. */
data class SafTree(val uri: Uri, val label: String) {
    val root: VPath get() = VPath(Schemes.SAF, Uri.encode(uri.toString()), "/")
}

/**
 * Cloud apps through Android's document providers (`saf:`). The authority is the tree URI of a folder grant;
 * [PICKED] is the virtual folder of single files picked from apps that don't share folders (Google Drive).
 */
class SafProvider(private val ctx: Context) : VfsProvider {
    override val schemes = setOf(Schemes.SAF)

    private val cr: ContentResolver get() = ctx.contentResolver
    /** "authority|/path" -> document id. */
    private val ids = ConcurrentHashMap<String, String>()
    /** Picked files by name in the virtual folder. */
    private val picked = ConcurrentHashMap<String, Uri>()

    private val _trees = MutableStateFlow<List<SafTree>>(emptyList())
    val trees: StateFlow<List<SafTree>> = _trees
    private val _pickedCount = MutableStateFlow(0)
    val pickedCount: StateFlow<Int> = _pickedCount

    override fun capabilities(path: VPath): Capabilities =
        if (path.authority == PICKED) Capabilities(delete = true, seek = false, remote = true)
        else Capabilities(write = true, rename = true, delete = true, moveWithin = true, copyWithin = true, seek = true, remote = true)

    /** Re-reads the grants this app holds (call after adding or removing one). */
    suspend fun refresh() = withContext(Dispatchers.IO) {
        val perms = cr.persistedUriPermissions
        _trees.value = perms.filter { DocumentsContract.isTreeUri(it.uri) }.map { p ->
            SafTree(p.uri, treeLabel(p.uri))
        }
        _pickedCount.value = perms.count { !DocumentsContract.isTreeUri(it.uri) }
    }

    private fun treeLabel(tree: Uri): String {
        val name = runCatching {
            val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            cr.query(doc, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: "Folder"
        val app = runCatching {
            val info = ctx.packageManager.resolveContentProvider(tree.authority!!, 0)!!
            info.applicationInfo.loadLabel(ctx.packageManager).toString()
        }.getOrNull()
        return if (app != null && app != name) "$name · $app" else name
    }

    /** Keeps access to [uri] (a folder from the folder picker, or a file from the file picker) after restarts. */
    suspend fun addGrant(uri: Uri, write: Boolean) {
        withContext(Dispatchers.IO) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or (if (write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
            runCatching { cr.takePersistableUriPermission(uri, flags) }
                .recoverCatching { cr.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        refresh()
    }

    suspend fun removeGrant(uri: Uri) {
        withContext(Dispatchers.IO) {
            val p = cr.persistedUriPermissions.firstOrNull { it.uri == uri } ?: return@withContext
            val flags = (if (p.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                (if (p.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
            runCatching { cr.releasePersistableUriPermission(uri, flags) }
        }
        refresh()
    }

    suspend fun removeAllPicked() {
        for (p in cr.persistedUriPermissions) if (!DocumentsContract.isTreeUri(p.uri)) removeGrant(p.uri)
    }

    // ---- paths -----------------------------------------------------------------------------------------------

    private fun tree(path: VPath): Uri = Uri.parse(Uri.decode(path.authority))
    private fun key(path: VPath) = path.authority + "|" + path.path
    private fun docUri(path: VPath, id: String) = DocumentsContract.buildDocumentUriUsingTree(tree(path), id)

    private fun docId(path: VPath): String {
        if (path.isRoot) return DocumentsContract.getTreeDocumentId(tree(path))
        ids[key(path)]?.let { return it }
        val parent = path.parent!!
        children(parent, docId(parent))
        return ids[key(path)] ?: throw VfsException.NotFound(path)
    }

    private fun children(dir: VPath, id: String): List<FileEntry> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree(dir), id)
        val out = ArrayList<FileEntry>()
        cr.query(uri, PROJECTION, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                val p = dir.resolve(name.replace('/', '_'))
                ids[key(p)] = c.getString(0)
                out += row(p, c.getString(2), c.getLongOrNull(3), c.getLongOrNull(4))
            }
        } ?: throw VfsException.AccessDenied(dir)
        return out
    }

    private fun android.database.Cursor.getLongOrNull(i: Int) = if (isNull(i)) null else getLong(i)

    private fun row(p: VPath, mime: String?, size: Long?, mtime: Long?): FileEntry {
        val dir = mime == Document.MIME_TYPE_DIR
        return FileEntry(
            path = p, isDir = dir, size = if (dir) -1 else (size ?: -1), mtime = mtime ?: 0,
            mime = if (dir) null else mime?.takeIf { it != "application/octet-stream" } ?: mimeOf(p.name),
        )
    }

    private fun stat(path: VPath, id: String): FileEntry =
        cr.query(docUri(path, id), PROJECTION, null, null, null)?.use { c ->
            if (!c.moveToFirst()) throw VfsException.NotFound(path)
            row(path, c.getString(2), c.getLongOrNull(3), c.getLongOrNull(4))
        } ?: throw VfsException.NotFound(path)

    private suspend fun <T> io(path: VPath, block: () -> T): T = remoteIo(path, block)

    // ---- picked files ------------------------------------------------------------------------------------------

    private fun listPicked(dir: VPath): List<FileEntry> {
        picked.clear()
        val out = ArrayList<FileEntry>()
        for (perm in cr.persistedUriPermissions) {
            if (DocumentsContract.isTreeUri(perm.uri)) continue
            val info = runCatching {
                cr.query(perm.uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE, Document.COLUMN_LAST_MODIFIED), null, null, null)
                    ?.use { c -> if (c.moveToFirst()) Triple(c.getString(0), c.getLongOrNull(1), runCatching { c.getLongOrNull(2) }.getOrNull()) else null }
            }.getOrNull() ?: continue
            var name = (info.first ?: "File").replace('/', '_')
            var n = 2
            while (picked.containsKey(name)) {
                val dot = name.lastIndexOf('.')
                name = if (dot > 0) "${name.substring(0, dot)} ($n)${name.substring(dot)}" else "$name ($n)"
                n++
            }
            picked[name] = perm.uri
            val p = dir.resolve(name)
            out += FileEntry(p, isDir = false, size = info.second ?: -1, mtime = info.third ?: 0,
                mime = cr.getType(perm.uri) ?: mimeOf(name))
        }
        return out
    }

    private fun pickedUri(path: VPath): Uri {
        picked[path.name]?.let { return it }
        listPicked(path.root)
        return picked[path.name] ?: throw VfsException.NotFound(path)
    }

    // ---- VfsProvider -----------------------------------------------------------------------------------------

    override fun list(dir: VPath, options: ListOptions): Flow<List<FileEntry>> = flow {
        emit(io(dir) { if (dir.authority == PICKED) listPicked(dir) else children(dir, docId(dir)) })
    }

    override suspend fun stat(path: VPath): FileEntry = io(path) {
        when {
            path.authority == PICKED && path.isRoot -> FileEntry(path, isDir = true, name = "Files from other apps")
            path.authority == PICKED -> listPicked(path.root).firstOrNull { it.path == path } ?: throw VfsException.NotFound(path)
            else -> stat(path, docId(path))
        }
    }

    override suspend fun openRead(path: VPath, offset: Long): InputStream = io(path) {
        val uri = if (path.authority == PICKED) pickedUri(path) else docUri(path, docId(path))
        val pfd = cr.openFileDescriptor(uri, "r") ?: throw VfsException.NotFound(path)
        val ins = ParcelFileDescriptor.AutoCloseInputStream(pfd)
        if (offset > 0) {
            val seeked = runCatching { (ins as FileInputStream).channel.position(offset) }.isSuccess
            if (!seeked) {
                var left = offset
                while (left > 0) { val n = ins.skip(left); if (n <= 0) break; left -= n }
            }
        }
        ins
    }

    override suspend fun openWrite(path: VPath, append: Boolean): OutputStream = io(path) {
        if (path.authority == PICKED) {
            return@io cr.openOutputStream(pickedUri(path), if (append) "wa" else "wt") ?: throw VfsException.AccessDenied(path)
        }
        val existing = runCatching { docId(path) }.getOrNull()
        val uri = existing?.let { docUri(path, it) } ?: run {
            val parent = path.parent ?: throw VfsException.NotSupported(path, "write root")
            val created = DocumentsContract.createDocument(
                cr, docUri(parent, docId(parent)), mimeOf(path.name) ?: "application/octet-stream", path.name,
            ) ?: throw VfsException.AccessDenied(path)
            ids[key(path)] = DocumentsContract.getDocumentId(created)
            created
        }
        cr.openOutputStream(uri, if (append) "wa" else "wt") ?: throw VfsException.AccessDenied(path)
    }

    override suspend fun mkdir(path: VPath): FileEntry = io(path) {
        if (runCatching { docId(path) }.isSuccess) throw VfsException.AlreadyExists(path)
        val parent = path.parent ?: throw VfsException.AlreadyExists(path)
        val created = DocumentsContract.createDocument(cr, docUri(parent, docId(parent)), Document.MIME_TYPE_DIR, path.name)
            ?: throw VfsException.AccessDenied(path)
        ids[key(path)] = DocumentsContract.getDocumentId(created)
        FileEntry(path, isDir = true)
    }

    override suspend fun delete(path: VPath, recursive: Boolean) {
        if (path.authority == PICKED) {
            removeGrant(withContext(Dispatchers.IO) { pickedUri(path) }); return
        }
        if (!recursive) {
            val e = stat(path)
            if (e.isDir && listAll(path).isNotEmpty()) throw VfsException.NotEmpty(path)
        }
        io(path) {
            if (!DocumentsContract.deleteDocument(cr, docUri(path, docId(path)))) throw VfsException.AccessDenied(path)
            ids.keys.removeAll { it == key(path) || it.startsWith(key(path) + "/") }
        }
    }

    override suspend fun rename(path: VPath, newName: String): VPath = io(path) {
        val to = path.withName(newName)
        if (runCatching { docId(to) }.isSuccess) throw VfsException.AlreadyExists(to)
        val renamed = DocumentsContract.renameDocument(cr, docUri(path, docId(path)), newName)
        ids.keys.removeAll { it == key(path) || it.startsWith(key(path) + "/") }
        if (renamed != null) ids[key(to)] = DocumentsContract.getDocumentId(renamed)
        to
    }

    override suspend fun move(from: VPath, to: VPath): VPath = io(from) {
        if (runCatching { docId(to) }.isSuccess) throw VfsException.AlreadyExists(to)
        val src = docUri(from, docId(from))
        val srcParent = docUri(from.parent!!, docId(from.parent!!))
        val dstParent = docUri(to.parent!!, docId(to.parent!!))
        val moved = runCatching { DocumentsContract.moveDocument(cr, src, srcParent, dstParent) }.getOrNull()
            ?: throw VfsException.NotSupported(from, "move")
        ids.keys.removeAll { it == key(from) || it.startsWith(key(from) + "/") }
        val at = to.parent!!.resolve(from.name)
        ids[key(at)] = DocumentsContract.getDocumentId(moved)
        if (to.name != from.name) DocumentsContract.renameDocument(cr, moved, to.name)?.let {
            ids.remove(key(at)); ids[key(to)] = DocumentsContract.getDocumentId(it)
        }
        to
    }

    override suspend fun copy(from: VPath, to: VPath, progress: (bytesDone: Long) -> Unit): VPath {
        val copied = io(from) {
            if (runCatching { docId(to) }.isSuccess) throw VfsException.AlreadyExists(to)
            runCatching {
                DocumentsContract.copyDocument(cr, docUri(from, docId(from)), docUri(to.parent!!, docId(to.parent!!)))
            }.getOrNull()
        }
        if (copied == null) return streamCopy(from, to, progress)
        io(to) {
            val at = to.parent!!.resolve(from.name)
            if (to.name != from.name) DocumentsContract.renameDocument(cr, copied, to.name)
            ids.remove(key(at))
        }
        return to
    }

    companion object {
        const val PICKED = "picked"
        val PICKED_ROOT = VPath(Schemes.SAF, PICKED, "/")
        private val PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED,
        )
    }
}
