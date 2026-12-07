package com.intuition.szfiles.agents

import com.intuition.szfiles.core.ui.deviceNoun
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.webkit.MimeTypeMap
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.friends.FriendsApi
import com.intuition.szfiles.core.friends.FriendsException
import com.intuition.szfiles.core.feature.FileType
import com.intuition.szfiles.core.feature.SearchFilters
import com.intuition.szfiles.core.feature.SearchHit
import com.intuition.szfiles.core.feature.SearchQuery
import com.intuition.szfiles.core.ops.ConflictChoice
import com.intuition.szfiles.core.ops.JobProgress
import com.intuition.szfiles.core.ops.JobRequest
import com.intuition.szfiles.core.ops.JobState
import com.intuition.szfiles.core.settings.CoreSettings
import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath
import com.intuition.szfiles.core.vfs.VfsException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class ToolResult(val content: JSONArray, val isError: Boolean = false, val paths: List<String> = emptyList())

/** Thrown inside a tool to answer a tool error the agent can read. */
class ToolError(message: String) : Exception(message)

/** The tools agents get. Every file access goes through [AppGraph.vfs] / [AppGraph.fileOps], inside the grant's scope. */
object Tools {
    const val INSTRUCTIONS = "Files on an Android phone or tablet. Paths are absolute (/storage/emulated/0/Download/a.pdf), " +
        "~ or ~/Download means internal storage, or URIs for servers (sftp://host/dir). The person chose what this " +
        "app may see and change; a refusal names the limit."

    private const val TEXT_CAP = 256 * 1024
    private const val THUMB_PX = 1024
    private val TEXT_EXT = setOf("txt", "md", "markdown", "csv", "tsv", "json", "xml", "html", "htm", "css", "js", "ts",
        "kt", "kts", "java", "py", "c", "h", "cpp", "hpp", "rs", "go", "rb", "sh", "yml", "yaml", "toml", "ini", "cfg",
        "conf", "log", "srt", "tex", "sql", "gradle", "properties", "swift", "m", "php", "lua", "gitignore", "env")

    private val WRITE_TOOLS = setOf("write", "mkdir", "copy", "move", "rename", "trash", "send_to_friend")

    fun definitions(grant: Grant): JSONArray {
        val a = JSONArray()
        fun tool(name: String, desc: String, props: JSONObject, required: List<String> = emptyList(), readOnly: Boolean = true) {
            if (!readOnly && !grant.write) return // read-only apps do not see tools they cannot use
            a.put(JSONObject().put("name", name).put("description", desc)
                .put("inputSchema", JSONObject().put("type", "object").put("properties", props).put("required", JSONArray(required)))
                .put("annotations", JSONObject().put("readOnlyHint", readOnly).put("destructiveHint", name == "trash" || name == "write" || name == "move")))
        }
        fun s(desc: String) = JSONObject().put("type", "string").put("description", desc)
        fun n(desc: String) = JSONObject().put("type", "integer").put("description", desc)
        fun b(desc: String) = JSONObject().put("type", "boolean").put("description", desc)
        fun arr(desc: String) = JSONObject().put("type", "array").put("items", JSONObject().put("type", "string")).put("description", desc)
        val conflict = JSONObject().put("type", "string").put("enum", JSONArray(listOf("skip", "replace", "keep_both")))
            .put("description", "When a file with the same name exists in the destination. Default keep_both.")

        tool("list", "List a folder: names, kinds, sizes, modification times.", JSONObject()
            .put("path", s("Folder path. Default: internal storage (~)."))
            .put("show_hidden", b("Include dot-files. Default false."))
            .put("limit", n("Maximum entries, default 500.")))
        tool("stat", "Facts about one file or folder.", JSONObject().put("path", s("Path.")), listOf("path"))
        tool("search", "Search files by name (and content where the device's index has it), with filters.", JSONObject()
            .put("query", s("Words to find. May be empty when filters are given."))
            .put("types", JSONObject().put("type", "array").put("items", JSONObject().put("type", "string")
                .put("enum", JSONArray(FileType.entries.map { it.name.lowercase() }))).put("description", "Kinds of file."))
            .put("modified_after", s("ISO date or date-time, e.g. 2026-12-01."))
            .put("modified_before", s("ISO date or date-time."))
            .put("min_size", n("Bytes.")).put("max_size", n("Bytes."))
            .put("within", s("Search only under this folder."))
            .put("source_apps", arr("Package names of the apps that saved the files, e.g. com.tencent.mm."))
            .put("starred_only", b("Only files the person starred."))
            .put("limit", n("Maximum results, default 50.")))
        tool("read", "Read a file. Text comes back as text (up to 256 KB per call; use offset for more). Images come back " +
            "as a picture at most 1024 px. Other files: their facts only.", JSONObject()
            .put("path", s("File path.")).put("offset", n("Byte offset for text, default 0."))
            .put("max_bytes", n("At most this many bytes of text, default and maximum 262144.")), listOf("path"))
        tool("write", "Create or replace a file with text (or base64 bytes). The folder must exist.", JSONObject()
            .put("path", s("File path.")).put("content", s("The new content."))
            .put("base64", b("content is base64-encoded bytes. Default false."))
            .put("overwrite", b("Replace an existing file. Default false.")), listOf("path", "content"), readOnly = false)
        tool("mkdir", "Create a folder (its parent must exist).", JSONObject().put("path", s("Folder path.")), listOf("path"), readOnly = false)
        tool("copy", "Copy files or folders into a folder.", JSONObject()
            .put("sources", arr("Paths to copy.")).put("to", s("Destination folder.")).put("on_conflict", conflict),
            listOf("sources", "to"), readOnly = false)
        tool("move", "Move files or folders into a folder.", JSONObject()
            .put("sources", arr("Paths to move.")).put("to", s("Destination folder.")).put("on_conflict", conflict),
            listOf("sources", "to"), readOnly = false)
        tool("rename", "Rename a file or folder in place.", JSONObject()
            .put("path", s("Path.")).put("new_name", s("New name, without a folder.")), listOf("path", "new_name"), readOnly = false)
        tool("trash", "Move files or folders to the Trash (the person can restore them).", JSONObject()
            .put("paths", arr("Paths.")), listOf("paths"), readOnly = false)
        tool("unified_download", "The newest downloaded files from every app (browsers, WeChat, WhatsApp, Telegram...), newest first.",
            JSONObject().put("limit", n("Default 50.")))
        tool("recent", "Files opened or changed recently, newest first.", JSONObject().put("limit", n("Default 30.")))
        tool("favorites", "Files and folders the person starred.", JSONObject())
        tool("send_to_friend", "Send files to one of the person's friends in Shenzhen Friends (folders go as a .zip). " +
            "\"You\" sends to the person's own devices.", JSONObject()
            .put("paths", arr("Paths.")).put("friend", s("Friend's name, or \"You\".")), listOf("paths", "friend"), readOnly = false)
        tool("open_on_screen", "Show a folder or file to the person on the device's screen.", JSONObject()
            .put("path", s("Path.")), listOf("path"))
        return a
    }

    suspend fun call(name: String, args: JSONObject, grant: Grant): ToolResult {
        val touched = ArrayList<String>()
        return try {
            if (name in WRITE_TOOLS && !grant.write) throw ToolError(
                if (name == "send_to_friend") "This app can only read files, so it can't send them to friends." else "This app can only read files.")
            val out: Any = withContext(Dispatchers.IO) {
                when (name) {
                    "list" -> list(args, grant, touched)
                    "stat" -> entryJson(stat(inScope(path(args.getString("path")), grant, touched)))
                    "search" -> { touched += "\"" + args.optString("query") + "\""; search(args, grant) }
                    "read" -> return@withContext read(args, grant, touched)
                    "write" -> write(args, grant, touched)
                    "mkdir" -> mkdir(args, grant, touched)
                    "copy", "move" -> transfer(name == "move", args, grant, touched)
                    "rename" -> rename(args, grant, touched)
                    "trash" -> trash(args, grant, touched)
                    "unified_download" -> unifiedDownload(args, grant)
                    "recent" -> recent(args, grant)
                    "favorites" -> favorites(grant)
                    "send_to_friend" -> sendToFriend(args, grant, touched)
                    "open_on_screen" -> openOnScreen(args, grant, touched)
                    else -> throw ToolError("Unknown tool: $name")
                }
            }
            if (out is ToolResult) return ToolResult(out.content, out.isError, touched)
            ToolResult(JSONArray().put(text(if (out is JSONObject || out is JSONArray) out.toString() else out.toString())), paths = touched)
        } catch (e: ToolError) {
            ToolResult(JSONArray().put(text(e.message ?: "Failed")), isError = true, paths = touched)
        } catch (e: VfsException) {
            ToolResult(JSONArray().put(text(vfsMessage(e))), isError = true, paths = touched)
        } catch (e: org.json.JSONException) {
            ToolResult(JSONArray().put(text("Bad arguments: ${e.message}")), isError = true, paths = touched)
        }
    }

    // ---- Paths and scope --------------------------------------------------------------------------------------

    /** Reads a path as an agent wrote it. `/sdcard/...` is internal storage. */
    fun path(s: String?): VPath {
        val t = s?.trim().orEmpty()
        val vfs = AppGraph.vfs
        if (t.isEmpty() || t == "~") return vfs.home
        val p = vfs.parseUserInput(t) ?: vfs.home.resolve(t)
        if (p.scheme == Schemes.FILE) {
            for (alias in listOf("/sdcard", "/storage/self/primary", "/mnt/sdcard")) {
                if (p.path == alias || p.path.startsWith("$alias/")) return VPath.file(vfs.home.path + p.path.removePrefix(alias))
            }
        }
        return p
    }

    private fun inScope(p: VPath, grant: Grant, touched: MutableList<String>): VPath {
        touched += p.displayPath
        if (!allowed(p, grant)) throw ToolError(scopeMessage(grant))
        return p
    }

    fun allowed(p: VPath, grant: Grant): Boolean {
        // "All your files" means the person's storage volumes, never app-private or system folders (this app's own
        // approvals live in /data). Other schemes are the person's servers, friends' shares and virtual folders.
        if (p.scheme == Schemes.FILE) {
            if (!p.path.startsWith("/storage/")) return false
            val segs = p.segments
            val androidAt = segs.indexOf("Android")
            if (androidAt in 1..3 && segs.getOrNull(androidAt + 1).let { it == "data" || it == "obb" }) return false
        }
        return grant.folders.isEmpty() || grant.folders.any { f -> VPath.parse(f)?.contains(p) == true }
    }

    private fun scopeMessage(grant: Grant): String =
        if (grant.folders.isEmpty()) "Only the $deviceNoun's shared storage can be used (not app or system folders)."
        else "This app can only use these folders: " + grant.folders.joinToString(", ") { VPath.parse(it)?.displayPath ?: it } + "."

    private fun vfsMessage(e: VfsException): String {
        val p = e.path?.displayPath ?: ""
        return when (e) {
            is VfsException.NotFound -> "Not found: $p"
            is VfsException.AlreadyExists -> "Already exists: $p"
            is VfsException.AccessDenied -> "The $deviceNoun does not allow access to $p"
            is VfsException.NotEmpty -> "Folder not empty: $p"
            is VfsException.NotSupported -> e.message ?: "Not supported"
            is VfsException.AuthRequired -> "Sign-in needed for $p: open it in SZ Files first."
            is VfsException.Unavailable -> "Can't be reached right now: $p"
            is VfsException.NoSpace -> "No space left: $p"
            is VfsException.Io -> e.message ?: "Input/output error"
        }
    }

    // ---- Read tools --------------------------------------------------------------------------------------------

    private suspend fun stat(p: VPath): FileEntry = AppGraph.vfs.provider(p).stat(p)

    private suspend fun list(args: JSONObject, grant: Grant, touched: MutableList<String>): JSONObject {
        val dir = inScope(path(args.optString("path")), grant, touched)
        val hidden = args.optBoolean("show_hidden", false)
        val limit = args.optInt("limit", 500).coerceIn(1, 5000)
        val all = AppGraph.vfs.provider(dir).listAll(dir).filter { hidden || !it.hidden }
            .sortedWith(compareBy<FileEntry> { !it.isDir }.thenBy { it.name.lowercase() })
        return JSONObject().put("path", dir.displayPath).put("total", all.size)
            .put("entries", JSONArray(all.take(limit).map { entryJson(it) }))
            .apply { if (all.size > limit) put("truncated", true) }
    }

    private suspend fun search(args: JSONObject, grant: Grant): JSONObject {
        val text = args.optString("query")
        val limit = args.optInt("limit", 50).coerceIn(1, 500)
        val types = args.optJSONArray("types")?.let { a ->
            (0 until a.length()).mapNotNull { i -> FileType.entries.firstOrNull { it.name.equals(a.getString(i), true) } }.toSet()
        } ?: emptySet()
        val within = args.optString("within").takeIf { it.isNotBlank() }?.let { path(it) }
        if (within != null && !allowed(within, grant)) throw ToolError(scopeMessage(grant))
        val filters = SearchFilters(
            types = types,
            modifiedAfter = args.optString("modified_after").takeIf { it.isNotBlank() }?.let(::parseTime),
            modifiedBefore = args.optString("modified_before").takeIf { it.isNotBlank() }?.let(::parseTime),
            minSize = if (args.has("min_size")) args.getLong("min_size") else null,
            maxSize = if (args.has("max_size")) args.getLong("max_size") else null,
            sourceApps = args.optJSONArray("source_apps")?.let { a -> List(a.length()) { a.getString(it) }.toSet() } ?: emptySet(),
            starredOnly = args.optBoolean("starred_only", false),
        )
        val q = SearchQuery(text, filters, within, limit * 2)
        val sources = AppGraph.features.searchSources()
        if (sources.isEmpty()) throw ToolError("Search isn't available on this $deviceNoun.")
        val hits: List<SearchHit> = coroutineScope {
            sources.map { src ->
                async { withTimeoutOrNull(4000) { src.search(q).toList().lastOrNull() } ?: emptyList() }
            }.awaitAll().flatten()
        }.sortedByDescending { it.score }
        val inScope = hits.filter { allowed(it.entry.path, grant) }.distinctBy { it.entry.path }.take(limit)
        return JSONObject().put("results", JSONArray(inScope.map { h ->
            entryJson(h.entry).apply {
                h.snippet?.let { put("snippet", it) }
                // Found by meaning rather than by name or text: a looser match.
                if (h.sourceId == "index.related") put("related", true)
            }
        }))
    }

    private suspend fun read(args: JSONObject, grant: Grant, touched: MutableList<String>): ToolResult {
        val p = inScope(path(args.getString("path")), grant, touched)
        val prov = AppGraph.vfs.provider(p)
        val e = prov.stat(p)
        if (e.isDir) throw ToolError("${p.displayPath} is a folder: use list.")
        val mime = e.mime ?: mimeOf(p)
        if (mime?.startsWith("image/") == true && e.size in 1..(40L * 1024 * 1024)) {
            val bytes = prov.openRead(p).use { it.readBytes() }
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            var sample = 1
            while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= THUMB_PX) sample *= 2
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            if (bmp != null) {
                val scale = THUMB_PX.toFloat() / maxOf(bmp.width, bmp.height)
                val scaled = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true) else bmp
                val buf = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, 80, buf)
                return ToolResult(JSONArray()
                    .put(text("${e.name}: ${o.outWidth}×${o.outHeight}, ${e.size} bytes (shown at ${scaled.width}×${scaled.height})"))
                    .put(JSONObject().put("type", "image").put("mimeType", "image/jpeg")
                        .put("data", Base64.encodeToString(buf.toByteArray(), Base64.NO_WRAP))))
            }
        }
        val isText = mime?.startsWith("text/") == true || p.extension in TEXT_EXT || mime == "application/json" || mime == "application/xml"
        val offset = args.optLong("offset", 0).coerceAtLeast(0)
        val max = args.optInt("max_bytes", TEXT_CAP).coerceIn(1, TEXT_CAP)
        val head = prov.openRead(p, offset).use { s ->
            val buf = ByteArray(max); var n = 0
            while (n < max) { val r = s.read(buf, n, max - n); if (r < 0) break; n += r }
            buf.copyOf(n)
        }
        if (!isText && !looksLikeText(head)) {
            return ToolResult(JSONArray().put(text(entryJson(e).put("note", "Not text or an image: only its facts can be read.").toString())))
        }
        val str = String(head, Charsets.UTF_8)
        val more = e.size > 0 && offset + head.size < e.size
        val tail = if (more) "\n\n[${e.size - offset - head.size} more bytes: read again with offset ${offset + head.size}]" else ""
        return ToolResult(JSONArray().put(text(str + tail)))
    }

    private fun looksLikeText(b: ByteArray): Boolean {
        if (b.isEmpty()) return true
        val n = minOf(b.size, 4096)
        var bad = 0
        for (i in 0 until n) { val c = b[i].toInt() and 0xff; if (c == 0) return false; if (c < 9 || (c in 14..31)) bad++ }
        return bad * 20 < n
    }

    // ---- Write tools -------------------------------------------------------------------------------------------

    private suspend fun write(args: JSONObject, grant: Grant, touched: MutableList<String>): String {
        val p = inScope(path(args.getString("path")), grant, touched)
        val prov = AppGraph.vfs.provider(p)
        val exists = prov.exists(p)
        if (exists && !args.optBoolean("overwrite", false)) throw ToolError("${p.displayPath} already exists: pass overwrite true to replace it.")
        if (exists && prov.stat(p).isDir) throw ToolError("${p.displayPath} is a folder.")
        val content = args.getString("content")
        val bytes = if (args.optBoolean("base64", false)) Base64.decode(content, Base64.DEFAULT) else content.toByteArray()
        prov.openWrite(p).use { it.write(bytes) }
        return "Wrote ${bytes.size} bytes to ${p.displayPath}"
    }

    private suspend fun runJob(req: JobRequest): JobProgress {
        val job = AppGraph.fileOps.submit(req)
        val end = withTimeoutOrNull(10 * 60_000) {
            job.progress.first { it.state == JobState.DONE || it.state == JobState.FAILED || it.state == JobState.CANCELLED }
        } ?: throw ToolError("Still running after 10 minutes; it continues on the $deviceNoun.")
        if (end.state != JobState.DONE || end.errors.isNotEmpty()) {
            val why = end.errors.joinToString("; ") { (p, r) -> if (p.isRoot) r else "${p.displayPath}: $r" }
            throw ToolError(if (end.state == JobState.CANCELLED) "Cancelled on the $deviceNoun." else "Failed: $why")
        }
        return end
    }

    private suspend fun mkdir(args: JSONObject, grant: Grant, touched: MutableList<String>): String {
        val p = inScope(path(args.getString("path")), grant, touched)
        runJob(JobRequest.CreateFolder(p))
        return "Created ${p.displayPath}"
    }

    private suspend fun transfer(move: Boolean, args: JSONObject, grant: Grant, touched: MutableList<String>): JSONObject {
        val a = args.getJSONArray("sources")
        val sources = List(a.length()) { inScope(path(a.getString(it)), grant, touched) }
        val to = inScope(path(args.getString("to")), grant, touched)
        val c = when (args.optString("on_conflict")) {
            "skip" -> ConflictChoice.SKIP; "replace" -> ConflictChoice.REPLACE; else -> ConflictChoice.KEEP_BOTH
        }
        val r = runJob(if (move) JobRequest.Move(sources, to, c) else JobRequest.Copy(sources, to, c))
        return JSONObject().put("done", true).put("results", JSONArray(r.results.map { it.displayPath }))
    }

    private suspend fun rename(args: JSONObject, grant: Grant, touched: MutableList<String>): String {
        val p = inScope(path(args.getString("path")), grant, touched)
        val newName = args.getString("new_name")
        if ('/' in newName || newName.isBlank()) throw ToolError("new_name must be a name, without a folder.")
        val r = runJob(JobRequest.Rename(p, newName))
        return "Renamed to ${(r.results.firstOrNull() ?: p.withName(newName)).displayPath}"
    }

    private suspend fun trash(args: JSONObject, grant: Grant, touched: MutableList<String>): String {
        val a = args.getJSONArray("paths")
        val ps = List(a.length()) { inScope(path(a.getString(it)), grant, touched) }
        runJob(JobRequest.Trash(ps))
        return "Moved ${ps.size} item(s) to the Trash"
    }

    // ---- Collections -------------------------------------------------------------------------------------------

    private suspend fun unifiedDownload(args: JSONObject, grant: Grant): JSONObject {
        val limit = args.optInt("limit", 50).coerceIn(1, 500)
        val unified = VPath(Schemes.UNIFIED, "", "/")
        // The index's Unified Download: per-app folders first (skipped here), then every download, newest first.
        val provider = AppGraph.vfs.providerOrNull(unified) ?: throw ToolError("Unified Download isn't available on this $deviceNoun.")
        val entries = provider.listAll(unified).filter { !it.isDir }
        val files = entries.filter { !it.hidden && allowed(it.path, grant) }.sortedByDescending { it.mtime }.take(limit)
        return JSONObject().put("files", JSONArray(files.map { entryJson(it) }))
    }

    private suspend fun recent(args: JSONObject, grant: Grant): JSONObject {
        val limit = args.optInt("limit", 30).coerceIn(1, 200)
        val recent = VPath(Schemes.RECENT, "", "/")
        val provider = AppGraph.vfs.providerOrNull(recent) ?: throw ToolError("Recent files aren't available on this $deviceNoun.")
        // Already newest first by the later of opened and modified, as on the home screen.
        val files = provider.listAll(recent).filter { !it.isDir && allowed(it.path, grant) }.take(limit)
        return JSONObject().put("files", JSONArray(files.map { entryJson(it) }))
    }

    private suspend fun favorites(grant: Grant): JSONObject {
        val starred = AppGraph.settings.get(CoreSettings.starred).mapNotNull { VPath.parse(it) }.filter { allowed(it, grant) }
        val list = starred.mapNotNull { p -> runCatching { stat(p) }.getOrNull() }
        return JSONObject().put("favorites", JSONArray(list.map { entryJson(it) }))
    }

    private suspend fun sendToFriend(args: JSONObject, grant: Grant, touched: MutableList<String>): String {
        val api = FriendsApi.instance ?: throw ToolError("Shenzhen Friends isn't available on this $deviceNoun.")
        val a = args.getJSONArray("paths")
        val paths = List(a.length()) { inScope(path(a.getString(it)), grant, touched) }
        if (paths.any { it.scheme != Schemes.FILE }) throw ToolError("Only files on this $deviceNoun can be sent to friends.")
        for (p in paths) stat(p)
        val who = args.getString("friend").trim()
        val all = api.recipients.value
        val r = all.firstOrNull { it.name.equals(who, true) }
            ?: all.filter { it.name.contains(who, true) }.singleOrNull()
            ?: throw ToolError(
                if (all.isEmpty()) "No friends to send to yet."
                else "No single friend matches \"$who\". Friends: ${all.joinToString { it.name }}.",
            )
        try {
            api.send(r.id, paths)
        } catch (e: FriendsException) {
            throw ToolError("Shenzhen Friends refused: ${e.message}")
        }
        val to = if (r.ownDevices) "your own devices" else r.name
        return "Sending ${paths.size} item(s) to $to" + if (r.reachable) "." else " (they'll get it when they're back online)."
    }

    private suspend fun openOnScreen(args: JSONObject, grant: Grant, touched: MutableList<String>): String {
        val p = inScope(path(args.getString("path")), grant, touched)
        stat(p)
        UiBridge.open(p)
        return "Shown on the $deviceNoun: ${p.displayPath}"
    }

    // ---- Formatting --------------------------------------------------------------------------------------------

    private fun text(s: String) = JSONObject().put("type", "text").put("text", s)

    private val iso = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply { timeZone = TimeZone.getDefault() }
    }

    fun entryJson(e: FileEntry): JSONObject = JSONObject().apply {
        put("name", e.name); put("path", e.path.displayPath)
        put("kind", if (e.isDir) "folder" else typeOf(e).name.lowercase())
        if (!e.isDir && e.size >= 0) put("size", e.size)
        if (e.mtime > 0) put("modified", iso.get()!!.format(Date(e.mtime)))
        (e.mime ?: if (e.isDir) null else mimeOf(e.path))?.let { put("mime", it) }
        e.sourceApp?.let { put("source_app", it) }
        if (e.childCount >= 0) put("items", e.childCount)
    }

    private fun mimeOf(p: VPath): String? = MimeTypeMap.getSingleton().getMimeTypeFromExtension(p.extension)

    fun typeOf(e: FileEntry): FileType {
        if (e.isDir) return FileType.FOLDER
        val m = e.mime ?: mimeOf(e.path) ?: ""
        val x = e.extension
        return when {
            m.startsWith("image/") -> FileType.IMAGE
            m.startsWith("video/") -> FileType.VIDEO
            m.startsWith("audio/") -> FileType.AUDIO
            x == "apk" -> FileType.APK
            x in setOf("zip", "7z", "rar", "tar", "gz", "tgz", "bz2", "xz", "zst") -> FileType.ARCHIVE
            m.startsWith("text/") || x in setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "md", "rtf", "epub", "csv") -> FileType.DOCUMENT
            else -> FileType.OTHER
        }
    }

    private fun parseTime(s: String): Long {
        s.toLongOrNull()?.let { return it }
        for (f in listOf("yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mm:ss", "yyyy-MM-dd'T'HH:mm", "yyyy-MM-dd")) {
            runCatching { return SimpleDateFormat(f, Locale.US).parse(s)!!.time }
        }
        throw ToolError("Can't read the date \"$s\": use 2026-12-01 or 2026-12-01T09:30.")
    }
}
