package com.intuition.szfiles.index.semantic

import android.content.Context
import android.net.ConnectivityManager
import android.util.Log
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.settings.Setting
import com.intuition.szfiles.index.Indexer
import com.intuition.szfiles.index.textOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Semantic search: the model (downloaded once, SHA-256 checked), embeddings of every file's name, folder and
 * first words of text (computed in the indexer's background pass, most used and newest first), and the
 * in-memory nearest-neighbour search.
 */
internal object Semantic {
    private const val TAG = "SzIndex"

    /** On by default; off stops downloading and embedding. */
    val enabled = Setting.bool("index.semantic", true)

    /**
     * Release assets the lead uploads (docs/INDEX.md § Semantic model). Model: ibm-granite/granite-embedding-107m-
     * multilingual exported to ONNX with CLS pooling + L2 norm, dynamically quantised to int8.
     */
    private const val BASE = "https://github.com/casimir-engineering/sz-files-mobile/releases/download/model-granite107m-v1/"
    private val FILES = listOf(
        ModelFile("vocab.bin", 4_081_365, "1b8bdceeb83ed70e569aa8045dbe446e0b60344682ad710f3380de07c0256ba8"),
        ModelFile("embed.onnx", 107_232_985, "b05e4842a0d9137f1003bb76195770b44b3607841a971da5d1bc4e887d167dce"),
    )

    private class ModelFile(val name: String, val size: Long, val sha256: String)

    sealed interface State {
        data object Off : State
        data object WaitingForWifi : State
        data class Downloading(val fraction: Float) : State
        data object Ready : State
        data class Failed(val message: String) : State
    }

    val state = MutableStateFlow<State>(State.Off)
    private val vectors = Vectors()
    @Volatile private var embedder: Embedder? = null
    private val loadMutex = Mutex()

    val count get() = vectors.count
    val ready get() = embedder != null

    private fun dir(context: Context) = File(context.filesDir, "models").apply { mkdirs() }

    /** Called once the index is in memory: loads stored vectors, then the model (downloading it if needed). */
    fun load() {
        // Folders are found by name; their short names would crowd out files here.
        Indexer.db.forEach("SELECT v.id, v.v FROM vec v JOIN files f ON f.id = v.id WHERE f.is_dir = 0") { c -> vectors.put(c.getLong(0), c.getBlob(1)) }
        AppGraph.scope.launch(Dispatchers.IO) {
            AppGraph.settings.flow(enabled).collect { on ->
                if (on) loadModel() else { state.value = State.Off }
            }
        }
    }

    private suspend fun loadModel() = loadMutex.withLock {
        if (embedder != null) { state.value = State.Ready; return@withLock }
        val ctx = AppGraph.context
        val dir = dir(ctx)
        try {
            for (f in FILES) {
                val file = File(dir, f.name)
                if (file.length() == f.size) continue
                while (isMetered(ctx)) { state.value = State.WaitingForWifi; kotlinx.coroutines.delay(30_000) }
                download(f, file)
            }
            embedder = Embedder(File(dir, "embed.onnx"), File(dir, "vocab.bin"), threads = 2)
            state.value = State.Ready
            Log.i(TAG, "semantic model ready, ${vectors.count} vectors")
            Indexer.scope.launch { Indexer.afterChanges() }
        } catch (t: Throwable) {
            Log.w(TAG, "semantic model unavailable", t)
            state.value = State.Failed(t.message ?: t.toString())
        }
    }

    private fun isMetered(ctx: Context) =
        ctx.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered ?: true

    private fun download(f: ModelFile, dest: File) {
        val part = File(dest.path + ".part")
        part.delete()
        var url = URL(BASE + f.name)
        var conn: HttpURLConnection
        var hops = 0
        while (true) {
            conn = url.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 20_000; conn.readTimeout = 60_000
            val code = conn.responseCode
            if (code in 300..399 && hops++ < 5) { url = URL(url, conn.getHeaderField("Location")); conn.disconnect(); continue }
            if (code != 200) throw java.io.IOException("HTTP $code for ${f.name}")
            break
        }
        val md = MessageDigest.getInstance("SHA-256")
        var done = 0L
        conn.inputStream.use { inp ->
            part.outputStream().use { out ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n); md.update(buf, 0, n); done += n
                    state.value = State.Downloading(done.toFloat() / f.size)
                }
            }
        }
        val hex = md.digest().joinToString("") { "%02x".format(it) }
        if (hex != f.sha256) { part.delete(); throw java.io.IOException("checksum mismatch for ${f.name}") }
        if (!part.renameTo(dest)) throw java.io.IOException("could not save ${f.name}")
    }

    // ---- indexing ----------------------------------------------------------------------------------------------

    /** Embeds every file (not folder) without a current vector, most used first, then newest. Runs on the indexer thread. */
    suspend fun embedPending() {
        val e = embedder ?: return
        if (!AppGraph.settings.flow(enabled).first()) return
        val db = Indexer.db
        while (true) {
            val todo = db.wQuery(
                "SELECT f.id, f.name, f.parent, f.mtime, f.snippet, f.path FROM files f LEFT JOIN usage u ON u.path = f.path " +
                    "WHERE f.hidden = 0 AND f.is_dir = 0 AND f.vec_mtime <> f.mtime ORDER BY (u.score IS NULL), u.score DESC, f.mtime DESC LIMIT 512",
            ) { c -> Todo(c.getLong(0), c.getText(1), c.getText(2), c.getLong(3), c.textOrNull(4), c.getText(5)) }
            if (todo.isEmpty()) return
            Indexer.updateStatus(Indexer.Phase.EMBEDDING)
            for (batch in todo.chunked(16)) {
                val texts = batch.map { textFor(it.name, it.parent, it.snippet) }
                val vecs = try { e.embed(texts, if (batch.any { it.snippet != null }) 128 else 64) } catch (t: Throwable) {
                    Log.w(TAG, "embedding failed", t); return
                }
                db.tx {
                    for ((k, t) in batch.withIndex()) {
                        val blob = Vectors.blob(vecs[k])
                        db.setVector(t.id, t.mtime, blob)
                        vectors.put(t.id, blob)
                    }
                }
                Indexer.breathe()
            }
        }
    }

    private class Todo(val id: Long, val name: String, val parent: String, val mtime: Long, val snippet: String?, val path: String)

    /** "合同_2024 最终版.pdf Download/WeiXin …first words" (folder relative to its volume). */
    private fun textFor(name: String, parent: String, snippet: String?): String {
        val root = Indexer.rootOf(parent)
        val folder = if (root != null && parent.length > root.length) parent.substring(root.length + 1) else ""
        val base = if (folder.isEmpty()) name else "$name $folder"
        return if (snippet.isNullOrBlank()) base else "$base ${snippet.take(200)}"
    }

    fun forget(id: Long) = vectors.remove(id)

    // ---- search ------------------------------------------------------------------------------------------------

    /** Files closest in meaning to [query], best first, with cosines; empty when the model is not ready. */
    suspend fun search(query: String, k: Int, accept: (Int) -> Boolean): List<Pair<Long, Float>> {
        val e = embedder ?: return emptyList()
        if (vectors.count == 0) return emptyList()
        val q = withContext(Dispatchers.Default) { e.embed(listOf(query), 64)[0] }
        return vectors.nearest(q, k, accept)
    }
}
