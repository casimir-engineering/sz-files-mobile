package com.intuition.szfiles.index

import android.content.Context
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import java.io.File

/** One file or folder as the index stores it. [path] is a local absolute path. */
internal data class Row(
    val id: Long = 0,
    val path: String,
    val name: String,
    val parent: String,
    val isDir: Boolean,
    val size: Long,
    val mtime: Long,
    val type: Int,
    val mime: String?,
    val source: String?,
    val owner: String?,
    val download: Boolean,
    val hidden: Boolean,
    val mediaId: Long = 0,
    val taken: Long = 0,
)

/**
 * The index database: SQLite bundled with the app (androidx.sqlite's BundledSQLiteDriver, with FTS5 and the
 * trigram tokenizer, which the platform SQLite of Android 10–13 lacks), in WAL mode.
 * - `files`: every file and folder on local volumes.
 * - `fts`: FTS5 trigram (works for Chinese) over document text and photo places; contentless with delete support,
 *   so text is not stored twice. Names are matched in memory ([NameIndex]), which ranks every match per keystroke.
 * - `vec`: int8 embeddings. `usage`: opens the app reported (frecency). `meta`: key/values.
 *
 * Two connections: the writer for the indexer thread (all writes, and reads that must see them), the reader for
 * searches and home rows on any thread (serialised; WAL lets it read while the writer writes).
 */
internal class IndexDb(context: Context) {
    val file: File = context.getDatabasePath("index.db")
    private val driver = BundledSQLiteDriver()
    private val wConn: SQLiteConnection
    private val rConn: SQLiteConnection
    private val wLock = Any()
    private val rLock = Any()
    private val cache = HashMap<String, SQLiteStatement>()

    init {
        file.parentFile?.mkdirs()
        wConn = driver.open(file.path)
        wConn.prepare("PRAGMA journal_mode=WAL").use { it.step() }
        wConn.execSQL("PRAGMA synchronous=NORMAL")
        wConn.prepare("PRAGMA journal_size_limit=4194304").use { it.step() }
        wConn.execSQL("PRAGMA temp_store=MEMORY")
        val version = wConn.prepare("PRAGMA user_version").use { it.step(); it.getLong(0) }
        if (version < VERSION) create()
        rConn = driver.open(file.path)
        rConn.execSQL("PRAGMA query_only=1")
    }

    private fun create() {
        for (t in listOf("files", "fts", "vec", "usage", "meta")) wConn.execSQL("DROP TABLE IF EXISTS $t")
        wConn.execSQL(
            """CREATE TABLE files(
                id INTEGER PRIMARY KEY,
                path TEXT NOT NULL UNIQUE,
                name TEXT NOT NULL,
                parent TEXT NOT NULL,
                is_dir INTEGER NOT NULL,
                size INTEGER NOT NULL,
                mtime INTEGER NOT NULL,
                type INTEGER NOT NULL,
                mime TEXT,
                source TEXT,
                owner TEXT,
                download INTEGER NOT NULL,
                hidden INTEGER NOT NULL,
                media_id INTEGER NOT NULL DEFAULT 0,
                taken INTEGER NOT NULL DEFAULT 0,
                lat REAL, lon REAL, place TEXT,
                text_mtime INTEGER NOT NULL DEFAULT 0,
                vec_mtime INTEGER NOT NULL DEFAULT 0,
                snippet TEXT,
                seen INTEGER NOT NULL DEFAULT 0)""",
        )
        wConn.execSQL("CREATE INDEX files_parent ON files(parent)")
        wConn.execSQL("CREATE INDEX files_media ON files(media_id) WHERE media_id > 0")
        wConn.execSQL("CREATE VIRTUAL TABLE fts USING fts5(body, tokenize='trigram', content='', contentless_delete=1)")
        wConn.execSQL("CREATE TABLE vec(id INTEGER PRIMARY KEY, v BLOB NOT NULL)")
        wConn.execSQL("CREATE TABLE usage(path TEXT PRIMARY KEY, is_dir INTEGER NOT NULL, score REAL NOT NULL, last INTEGER NOT NULL, opens INTEGER NOT NULL)")
        wConn.execSQL("CREATE TABLE meta(k TEXT PRIMARY KEY, v TEXT)")
        wConn.execSQL("PRAGMA user_version=$VERSION")
    }

    // ---- small helpers ------------------------------------------------------------------------------------------

    private fun SQLiteStatement.bindAll(args: Array<out Any?>) {
        for ((k, a) in args.withIndex()) {
            val i = k + 1
            when (a) {
                null -> bindNull(i)
                is String -> bindText(i, a)
                is Long -> bindLong(i, a)
                is Int -> bindLong(i, a.toLong())
                is Boolean -> bindLong(i, if (a) 1 else 0)
                is Double -> bindDouble(i, a)
                is Float -> bindDouble(i, a.toDouble())
                is ByteArray -> bindBlob(i, a)
                else -> bindText(i, a.toString())
            }
        }
    }

    /** A cached statement on the writer, reset and bound. */
    private fun st(sql: String, args: Array<out Any?>): SQLiteStatement {
        val s = cache.getOrPut(sql) { wConn.prepare(sql) }
        s.reset(); s.clearBindings(); s.bindAll(args)
        return s
    }

    /** Runs a write (or a writer-side read) statement to completion. */
    fun exec(sql: String, vararg args: Any?) {
        synchronized(wLock) { val s = st(sql, args); while (s.step()) Unit; s.reset() }
    }

    /** Rows of a query on the writer connection (indexer thread). */
    fun <T> wQuery(sql: String, vararg args: Any?, row: (SQLiteStatement) -> T): List<T> = synchronized(wLock) {
        val s = st(sql, args)
        val out = ArrayList<T>()
        while (s.step()) out += row(s)
        s.reset()
        out
    }

    /** Rows of a query on the reader connection (any thread). */
    fun <T> query(sql: String, vararg args: Any?, row: (SQLiteStatement) -> T): List<T> = synchronized(rLock) {
        rConn.prepare(sql).use { s ->
            s.bindAll(args)
            val out = ArrayList<T>()
            while (s.step()) out += row(s)
            out
        }
    }

    /** Streams every row of a writer-side query without building a list (start-up load). */
    fun forEach(sql: String, row: (SQLiteStatement) -> Unit) = synchronized(wLock) {
        wConn.prepare(sql).use { s -> while (s.step()) row(s) }
    }

    fun <T> tx(block: () -> T): T = synchronized(wLock) {
        wConn.execSQL("BEGIN IMMEDIATE")
        try {
            val r = block()
            wConn.execSQL("COMMIT")
            r
        } catch (t: Throwable) {
            runCatching { wConn.execSQL("ROLLBACK") }
            throw t
        }
    }

    // ---- meta ---------------------------------------------------------------------------------------------------

    fun meta(k: String): String? = wQuery("SELECT v FROM meta WHERE k=?", k) { it.textOrNull(0) }.firstOrNull()

    fun setMeta(k: String, v: String) = exec("INSERT OR REPLACE INTO meta(k,v) VALUES(?,?)", k, v)

    // ---- files ------------------------------------------------------------------------------------------------

    /** What the index already knows about a path, merged into a new pass's facts. */
    data class Existing(
        val id: Long, val mtime: Long, val size: Long, val owner: String?, val mediaId: Long, val taken: Long,
        val source: String?, val download: Boolean,
    )

    fun existing(path: String): Existing? =
        wQuery("SELECT id, mtime, size, owner, media_id, taken, source, download FROM files WHERE path=?", path) {
            Existing(it.getLong(0), it.getLong(1), it.getLong(2), it.textOrNull(3), it.getLong(4), it.getLong(5),
                it.textOrNull(6), it.getLong(7) != 0L)
        }.firstOrNull()

    /** Writes [r] (insert when [r].id is 0, else update) and returns its id. Call inside [tx] for speed. */
    fun write(r: Row, seen: Int): Long = synchronized(wLock) {
        if (r.id == 0L) {
            exec(
                "INSERT INTO files(path,name,parent,is_dir,size,mtime,type,mime,source,owner,download,hidden,media_id,taken,seen) " +
                    "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                r.path, r.name, r.parent, r.isDir, r.size, r.mtime, r.type, r.mime, r.source, r.owner, r.download, r.hidden,
                r.mediaId, r.taken, seen,
            )
            wQuery("SELECT last_insert_rowid()") { it.getLong(0) }.first()
        } else {
            exec(
                "UPDATE files SET path=?, name=?, parent=?, is_dir=?, size=?, mtime=?, type=?, mime=?, source=?, owner=?, " +
                    "download=?, hidden=?, media_id=?, taken=?, seen=? WHERE id=?",
                r.path, r.name, r.parent, r.isDir, r.size, r.mtime, r.type, r.mime, r.source, r.owner, r.download, r.hidden,
                r.mediaId, r.taken, seen, r.id,
            )
            r.id
        }
    }

    fun markSeen(id: Long, seen: Int) = exec("UPDATE files SET seen=? WHERE id=?", seen, id)

    /** Ids and paths of rows under [root] not seen by the walk numbered [seen] (they were deleted). */
    fun unseenUnder(root: String, seen: Int): List<Pair<Long, String>> =
        wQuery("SELECT id, path FROM files WHERE seen<>? AND (path=? OR path LIKE ? ESCAPE '\\')", seen, root, likePrefix(root)) {
            it.getLong(0) to it.getText(1)
        }

    /** Ids under folder [path] (and the folder itself). */
    fun idsUnder(path: String): List<Long> =
        wQuery("SELECT id FROM files WHERE path=? OR path LIKE ? ESCAPE '\\'", path, likePrefix(path)) { it.getLong(0) }

    /** Writer side (indexer thread). */
    fun idByPathW(path: String): Long? = wQuery("SELECT id FROM files WHERE path=?", path) { it.getLong(0) }.firstOrNull()

    /** Reader side (any thread). */
    fun idByPath(path: String): Long? = query("SELECT id FROM files WHERE path=?", path) { it.getLong(0) }.firstOrNull()

    fun idByMediaId(mediaId: Long): Pair<Long, String>? =
        wQuery("SELECT id, path FROM files WHERE media_id=?", mediaId) { it.getLong(0) to it.getText(1) }.firstOrNull()

    fun delete(ids: Collection<Long>) {
        for (chunk in ids.chunked(500)) {
            val list = chunk.joinToString(",")
            synchronized(wLock) {
                wConn.execSQL("DELETE FROM files WHERE id IN ($list)")
                wConn.execSQL("DELETE FROM fts WHERE rowid IN ($list)")
                wConn.execSQL("DELETE FROM vec WHERE id IN ($list)")
            }
        }
    }

    private fun likePrefix(p: String) =
        p.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "/%"

    // ---- text and photos ---------------------------------------------------------------------------------------

    /** Stores the text of a document (searchable) and a short [snippet] (shown, embedded). */
    fun setText(id: Long, mtime: Long, body: String, snippet: String?) {
        exec("DELETE FROM fts WHERE rowid=?", id)
        if (body.isNotBlank()) exec("INSERT INTO fts(rowid, body) VALUES(?,?)", id, body)
        exec("UPDATE files SET text_mtime=?, snippet=? WHERE id=?", mtime, snippet, id)
    }

    fun setPhoto(id: Long, mtime: Long, taken: Long, lat: Double?, lon: Double?, place: String?) {
        exec(
            "UPDATE files SET text_mtime=?, taken=CASE WHEN ? > 0 THEN ? ELSE taken END, lat=?, lon=?, place=?, snippet=? WHERE id=?",
            mtime, taken, taken, lat, lon, place, place, id,
        )
        exec("DELETE FROM fts WHERE rowid=?", id)
        if (!place.isNullOrBlank()) exec("INSERT INTO fts(rowid, body) VALUES(?,?)", id, place)
    }

    /** Rowids whose text or place contains [query] (≥ 3 characters, trigram index). Reader side. */
    fun textMatches(query: String, limit: Int): List<Long> {
        if (query.codePointCount(0, query.length) < 3) {
            // Trigrams need three characters; two Chinese characters are a whole word ("合同"), so look in the
            // first words of each document instead.
            val like = "%" + query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
            return query("SELECT id FROM files WHERE snippet LIKE ? ESCAPE '\\' LIMIT $limit", like) { it.getLong(0) }
        }
        val q = "\"" + query.replace("\"", "\"\"") + "\""
        return query("SELECT rowid FROM fts WHERE fts MATCH ? LIMIT $limit", q) { it.getLong(0) }
    }

    // ---- vectors ------------------------------------------------------------------------------------------------

    fun setVector(id: Long, mtime: Long, v: ByteArray) {
        exec("INSERT OR REPLACE INTO vec(id, v) VALUES(?,?)", id, v)
        exec("UPDATE files SET vec_mtime=? WHERE id=?", mtime, id)
    }

    // ---- usage --------------------------------------------------------------------------------------------------

    fun recordOpen(path: String, isDir: Boolean, now: Long, halfLifeMs: Double, weight: Double) {
        val old = wQuery("SELECT score, last FROM usage WHERE path=?", path) { it.getDouble(0) to it.getLong(1) }.firstOrNull()
        val decayed = old?.let { (s, last) -> s * Math.pow(0.5, (now - last) / halfLifeMs) } ?: 0.0
        exec(
            "INSERT INTO usage(path,is_dir,score,last,opens) VALUES(?,?,?,?,1) ON CONFLICT(path) DO UPDATE SET " +
                "score=excluded.score, last=excluded.last, opens=usage.opens+1",
            path, isDir, decayed + weight, now,
        )
    }

    data class Use(val path: String, val isDir: Boolean, val score: Double, val last: Long)

    fun usage(): List<Use> = wQuery("SELECT path, is_dir, score, last FROM usage") {
        Use(it.getText(0), it.getLong(1) != 0L, it.getDouble(2), it.getLong(3))
    }

    companion object {
        const val VERSION = 1
    }
}

internal fun SQLiteStatement.textOrNull(i: Int): String? = if (isNull(i)) null else getText(i)
