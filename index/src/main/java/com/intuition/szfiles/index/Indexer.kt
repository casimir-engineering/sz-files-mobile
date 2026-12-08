package com.intuition.szfiles.index

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.Cursor
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.feature.FileType
import com.intuition.szfiles.core.ops.FileJob
import com.intuition.szfiles.core.ops.JobRequest
import com.intuition.szfiles.core.vfs.Location
import com.intuition.szfiles.index.semantic.Semantic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The indexer. Everything that writes runs on one background-priority thread ([dispatcher]):
 * 1. load the database into memory ([names]) so search works at once;
 * 2. first run: bootstrap from MediaStore's Files table (seconds);
 * 3. a full walk (java.nio) for what MediaStore misses, which also finds deletions;
 * 4. text of documents and EXIF of photos; 5. embeddings for semantic search (newest and most used first).
 * Then incremental: MediaStore observer + FileObserver on watched folders ([Watchers]) and a rescan while charging
 * ([RescanWorker]). Pauses on battery saver; yields between small batches so the UI never waits.
 */
internal object Indexer {
    private const val TAG = "SzIndex"

    lateinit var db: IndexDb
        private set
    val names = NameIndex()

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread({ Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "szf-indexer")
    }
    val dispatcher = executor.asCoroutineDispatcher()
    val scope = CoroutineScope(SupervisorJob() + dispatcher)

    /** True once [names] holds the database (search can answer). */
    val ready = MutableStateFlow(false)
    private val started = AtomicBoolean(false)

    /** Emits (at most a few times a second) when indexed files changed: home rows and virtual folders refresh. */
    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val changes = _changes.asSharedFlow()

    data class Status(
        val phase: Phase = Phase.STARTING,
        val files: Int = 0,
        val withVectors: Int = 0,
        val walkedAt: Long = 0,
        val lastWalkMs: Long = 0,
    )

    enum class Phase { STARTING, WAITING_FOR_ACCESS, READING_MEDIA, WALKING, READING_TEXT, EMBEDDING, IDLE, PAUSED }

    val status = MutableStateFlow(Status())

    @Volatile
    private var powerSave = false
    private val pendingPaths = ConcurrentLinkedQueue<String>()
    private val passMutex = Mutex()
    private var lastChangeEmit = 0L

    lateinit var context: Context
        private set

    /** The database once it is open (before [ready]: the rows are there, the memory index not yet). */
    fun dbOrNull(): IndexDb? = if (::db.isInitialized) db else null

    /** Volume roots to index (`/storage/emulated/0`, SD cards, USB drives) with their kind. */
    @Volatile
    var roots: List<Pair<String, Location.Kind>> = emptyList()
        private set

    fun start(app: AppGraph) {
        if (!started.compareAndSet(false, true)) return
        context = app.context
        watchPower()
        scope.launch {
            try {
                db = IndexDb(context)
                load()
                waitForAccess()
                refreshRoots()
                FriendsReceived.start(context)
                Watchers.start(context)
                scope.launch { app.fileOps.finished.collect(::jobFinished) }
                RescanWorker.schedule(context)
                val first = db.meta("bootstrapped") == null
                if (first) bootstrapFromMediaStore()
                walkAll()
                afterChanges()
            } catch (t: Throwable) {
                Log.e(TAG, "indexer failed", t)
            }
        }
    }

    // ---- 1. load -------------------------------------------------------------------------------------------------

    private fun load() {
        val t0 = SystemClock.elapsedRealtime()
        refreshRoots()
        db.forEach("SELECT id, path, name, parent, is_dir, size, mtime, type, source, download, hidden, taken FROM files") { c ->
            names.put(
                Row(
                    id = c.getLong(0), path = c.getText(1), name = c.getText(2), parent = c.getText(3),
                    isDir = c.getLong(4) != 0L, size = c.getLong(5), mtime = c.getLong(6), type = c.getLong(7).toInt(),
                    mime = null, source = c.textOrNull(8), owner = null, download = c.getLong(9) != 0L,
                    hidden = c.getLong(10) != 0L, taken = c.getLong(11),
                ),
            )
        }
        UsageStore.load()
        // Compile the scan loop before the first keystroke needs it.
        repeat(3) { names.search(listOf("a"), "a", NameIndex.Criteria(), 20, System.currentTimeMillis()) }
        ready.value = true
        Log.i(TAG, "loaded ${names.size} entries in ${SystemClock.elapsedRealtime() - t0} ms")
        updateStatus(Phase.STARTING)
        Semantic.load()
        changed(force = true)
    }

    private suspend fun waitForAccess() {
        while (!hasAccess()) {
            updateStatus(Phase.WAITING_FOR_ACCESS)
            delay(3000)
        }
    }

    private fun hasAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_EXTERNAL_STORAGE) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    fun refreshRoots() {
        val locs = AppGraph.vfs.locations.value.filter {
            it.kind == Location.Kind.INTERNAL || it.kind == Location.Kind.SD_CARD || it.kind == Location.Kind.USB
        }
        @Suppress("DEPRECATION")
        val list = locs.mapNotNull { l -> l.root.localPath?.let { it to l.kind } }
            .ifEmpty { listOf(Environment.getExternalStorageDirectory().absolutePath to Location.Kind.INTERNAL) }
        roots = list
        names.volumes = list.map { (p, k) -> p to k.ordinal }
    }

    fun rootOf(path: String): String? = roots.firstOrNull { (r, _) -> path == r || path.startsWith("$r/") }?.first

    // ---- facts → rows ------------------------------------------------------------------------------------------

    /** Builds a row for a path from what a pass knows; [owner]/[mediaId]/[taken] 0/null when unknown. */
    private fun rowFor(path: String, isDir: Boolean, size: Long, mtime: Long, owner: String?, mediaId: Long, taken: Long): Row? {
        val root = rootOf(path) ?: return null
        val rel = if (path.length > root.length) path.substring(root.length + 1) else ""
        val slash = path.lastIndexOf('/')
        val name = path.substring(slash + 1)
        val parent = if (slash <= 0) "/" else path.substring(0, slash)
        val hidden = rel.split('/').any { it.startsWith(".") }
        val ext = if (isDir) "" else Kinds.ext(name)
        val type = Kinds.typeOf(ext, isDir)
        val v = Sources.classify(rel, owner, isDir, hidden, received = path in FriendsReceived)
        return Row(
            path = path, name = name, parent = parent, isDir = isDir, size = if (isDir) -1 else size, mtime = mtime,
            type = type.ordinal, mime = if (isDir) null else Kinds.mimeOf(ext), source = v.source, owner = owner,
            download = v.download, hidden = hidden, mediaId = mediaId, taken = taken,
        )
    }

    /** Writes [r] if new or changed (merging what earlier passes knew); returns true if it changed. */
    private fun store(r: Row, seen: Int): Boolean {
        val ex = db.existing(r.path)
        var row = r
        if (ex != null) {
            val owner = r.owner ?: ex.owner
            row = (if (owner != r.owner) rowFor(r.path, r.isDir, r.size, r.mtime, owner, r.mediaId, r.taken) ?: r else r).copy(
                id = ex.id,
                mediaId = if (r.mediaId > 0) r.mediaId else ex.mediaId,
                taken = if (r.taken > 0) r.taken else ex.taken,
            )
            // Unchanged, and still classified the same (Friends received it since, or an older index tagged it).
            if (ex.mtime == r.mtime && ex.size == r.size && (r.owner == null || r.owner == ex.owner) &&
                (r.mediaId == 0L || r.mediaId == ex.mediaId) && row.source == ex.source && row.download == ex.download
            ) {
                db.markSeen(ex.id, seen)
                return false
            }
        }
        val id = db.write(row, seen)
        names.put(row.copy(id = id))
        return true
    }

    private fun generation(): Int {
        val g = (db.meta("gen")?.toIntOrNull() ?: 0) + 1
        db.setMeta("gen", g.toString())
        return g
    }

    // ---- 2. MediaStore -----------------------------------------------------------------------------------------

    private suspend fun bootstrapFromMediaStore() {
        updateStatus(Phase.READING_MEDIA)
        val t0 = SystemClock.elapsedRealtime()
        val gen = db.meta("gen")?.toIntOrNull() ?: generation()
        var n = 0
        for (volume in MediaStore.getExternalVolumeNames(context)) {
            queryMedia(volume, null)?.use { c -> n += consumeMedia(c, gen) }
            if (Build.VERSION.SDK_INT >= 30) db.setMeta("mgen:$volume", MediaStore.getGeneration(context, volume).toString())
        }
        db.setMeta("bootstrapped", System.currentTimeMillis().toString())
        db.setMeta("msync", (System.currentTimeMillis() / 1000).toString())
        Log.i(TAG, "MediaStore bootstrap: $n rows in ${SystemClock.elapsedRealtime() - t0} ms")
        changed(force = true)
    }

    private val mediaProjection = arrayOf(
        MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DATA, MediaStore.Files.FileColumns.SIZE,
        MediaStore.Files.FileColumns.DATE_MODIFIED, MediaStore.Files.FileColumns.MIME_TYPE,
        MediaStore.Files.FileColumns.OWNER_PACKAGE_NAME, MediaStore.MediaColumns.DATE_TAKEN, "format",
    )

    private fun queryMedia(volume: String, since: Pair<String, Long>?): Cursor? = try {
        val sel = since?.let { "${it.first} > ?" }
        val args = since?.let { arrayOf(it.second.toString()) }
        context.contentResolver.query(MediaStore.Files.getContentUri(volume), mediaProjection, sel, args, null)
    } catch (t: Throwable) {
        Log.w(TAG, "MediaStore query failed for $volume", t); null
    }

    private suspend fun consumeMedia(c: Cursor, gen: Int): Int {
        var n = 0
        var changedAny = false
        while (true) {
            val more = db.tx {
                var k = 0
                while (k < 500 && c.moveToNext()) {
                    val path = c.getString(1) ?: continue
                    val isDir = c.getInt(7) == 0x3001
                    var size = c.getLong(2)
                    var mtime = c.getLong(3) * 1000
                    // MediaStore adds a row as a file is created and fills in its size only once it scans it:
                    // read a 0 from the file itself, or a copy still being written stays "0 B".
                    if (!isDir && size == 0L) File(path).let { f -> if (f.isFile) { size = f.length(); mtime = f.lastModified() } }
                    // A row MediaStore has not scanned yet has no date: the file's own, or it never counts as recent.
                    if (!isDir && mtime == 0L) File(path).let { f -> if (f.isFile) mtime = f.lastModified() }
                    val r = rowFor(path, isDir, size, mtime, c.getString(5), c.getLong(0),
                        if (c.isNull(6)) 0 else c.getLong(6)) ?: continue
                    if (store(r, gen)) changedAny = true
                    k++; n++
                }
                k == 500
            }
            if (changedAny) changed()
            if (!more) break
            breathe()
        }
        return n
    }

    /** Picks up what MediaStore saw since the last sync (called by [Watchers], debounced). */
    fun syncMediaStore() = scope.launch {
        if (!::db.isInitialized || !hasAccess()) return@launch
        val gen = db.meta("gen")?.toIntOrNull() ?: 1
        for (volume in MediaStore.getExternalVolumeNames(context)) {
            if (Build.VERSION.SDK_INT >= 30) {
                val last = db.meta("mgen:$volume")?.toLongOrNull() ?: 0
                val now = MediaStore.getGeneration(context, volume)
                if (now == last) continue
                queryMedia(volume, MediaStore.MediaColumns.GENERATION_MODIFIED to last)?.use { consumeMedia(it, gen) }
                db.setMeta("mgen:$volume", now.toString())
            } else {
                val last = db.meta("msync")?.toLongOrNull() ?: 0
                queryMedia(volume, MediaStore.MediaColumns.DATE_MODIFIED to last - 2)?.use { consumeMedia(it, gen) }
            }
        }
        db.setMeta("msync", (System.currentTimeMillis() / 1000).toString())
        afterChanges()
    }

    /** MediaStore said item [mediaId] was deleted. */
    fun mediaDeleted(mediaId: Long) = scope.launch {
        if (!::db.isInitialized) return@launch
        val (id, path) = db.idByMediaId(mediaId) ?: return@launch
        if (!File(path).exists()) { db.tx { db.delete(listOf(id)) }; dropped(id); changed() }
    }

    // ---- 3. the walk -------------------------------------------------------------------------------------------

    /** Walks every volume; unchanged files cost one lookup. Rows not seen afterwards are deleted. */
    suspend fun walkAll() = passMutex.withLock {
        updateStatus(Phase.WALKING)
        val t0 = SystemClock.elapsedRealtime()
        refreshRoots()
        val gen = generation()
        for ((root, _) in roots) {
            if (!walk(root, gen)) continue
            val gone = db.unseenUnder(root, gen)
            if (gone.isNotEmpty()) {
                db.tx { db.delete(gone.map { it.first }) }
                for ((id, _) in gone) dropped(id)
                changed()
            }
        }
        val ms = SystemClock.elapsedRealtime() - t0
        db.setMeta("walked", System.currentTimeMillis().toString())
        db.setMeta("walkMs", ms.toString())
        Log.i(TAG, "walk: ${names.size} entries in $ms ms")
        changed(force = true)
    }

    /** Walks [root]; false if it could not be read at all. */
    private suspend fun walk(root: String, gen: Int): Boolean {
        val start: Path = Paths.get(root)
        if (!Files.isDirectory(start)) return false
        val skip = setOf("$root/Android/data", "$root/Android/obb", "$root/.Trash", "$root/.thumbnails")
        val batch = ArrayList<Row>(500)
        var changedAny = false
        fun flush() {
            if (batch.isEmpty()) return
            db.tx { for (r in batch) if (store(r, gen)) changedAny = true }
            batch.clear()
            if (changedAny) { changed(); changedAny = false }
        }
        try {
            Files.walkFileTree(start, object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    val p = dir.toString()
                    if (p in skip) return FileVisitResult.SKIP_SUBTREE
                    if (p != root) rowFor(p, true, -1, attrs.lastModifiedTime().toMillis(), null, 0, 0)?.let(batch::add)
                    if (batch.size >= 500) { flush(); breatheBlocking() }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (attrs.isRegularFile) {
                        rowFor(file.toString(), false, attrs.size(), attrs.lastModifiedTime().toMillis(), null, 0, 0)?.let(batch::add)
                    }
                    if (batch.size >= 500) { flush(); breatheBlocking() }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE
            })
        } catch (t: Throwable) {
            Log.w(TAG, "walk of $root stopped", t)
            flush()
            return false
        }
        flush()
        return true
    }

    private fun dropped(id: Long) {
        names.remove(id)
        Semantic.forget(id)
    }

    // ---- incremental: single paths -----------------------------------------------------------------------------

    /** A watched folder reported a change at [path] (created, written, moved, deleted). */
    fun pathChanged(path: String) {
        pendingPaths.add(path)
        scope.launch { drainPaths() }
    }

    /**
     * A file job of ours stopped: re-read everything it made or removed (whole trees, so a copied folder's files
     * are found before the next walk), since watchers see only some folders and may report a file before it is
     * complete.
     */
    private fun jobFinished(job: FileJob) {
        val r = job.request
        val gone = when (r) {
            is JobRequest.Move -> r.sources
            is JobRequest.Rename -> listOf(r.path)
            is JobRequest.BatchRename -> r.renames.map { it.first }
            is JobRequest.Trash -> r.paths
            is JobRequest.Delete -> r.paths
            else -> emptyList()
        }
        for (p in gone + job.progress.value.results) {
            val local = p.localPath ?: continue
            val f = File(local)
            if (f.isDirectory) f.walkTopDown().onEnter { !it.name.startsWith(".") || it == f }.take(50_000).forEach { pendingPaths.add(it.path) }
            else pendingPaths.add(local)
        }
        scope.launch { drainPaths() }
    }

    private fun drainPaths() {
        if (!::db.isInitialized) return
        val seen = HashSet<String>()
        var any = false
        val gen = db.meta("gen")?.toIntOrNull() ?: 1
        db.tx {
            while (true) {
                val p = pendingPaths.poll() ?: break
                if (!seen.add(p)) continue
                val f = File(p)
                if (f.exists()) {
                    val r = rowFor(p, f.isDirectory, f.length(), f.lastModified(), null, 0, 0) ?: continue
                    if (store(r, gen)) any = true
                    if (f.isDirectory) f.listFiles()?.take(2000)?.forEach { c ->
                        rowFor(c.path, c.isDirectory, c.length(), c.lastModified(), null, 0, 0)?.let { if (store(it, gen)) any = true }
                    }
                } else {
                    val ids = db.idsUnder(p)
                    if (ids.isNotEmpty()) { db.delete(ids); ids.forEach(::dropped); any = true }
                }
            }
        }
        if (any) { changed(); afterChangesSoon() }
    }

    // ---- 4/5. text, photos, embeddings ------------------------------------------------------------------------

    private var followUp: kotlinx.coroutines.Job? = null

    private fun afterChangesSoon() {
        if (followUp?.isActive == true) return
        followUp = scope.launch { delay(2000); afterChanges() }
    }

    /** Text and photo facts, then embeddings, for everything new or changed. */
    suspend fun afterChanges() = passMutex.withLock {
        Content.run()
        Semantic.embedPending()
        updateStatus(Phase.IDLE)
    }

    // ---- pacing --------------------------------------------------------------------------------------------------

    /** Between batches: apply single-path changes first, wait out battery saver, and let other threads run. */
    suspend fun breathe() {
        if (pendingPaths.isNotEmpty()) drainPaths()
        while (powerSave) { updateStatus(Phase.PAUSED); delay(5000) }
        delay(2)
    }

    private fun breatheBlocking() {
        if (pendingPaths.isNotEmpty()) drainPaths()
        while (powerSave) { updateStatus(Phase.PAUSED); Thread.sleep(5000) }
        Thread.sleep(2)
    }

    val isPowerSave get() = powerSave

    private fun watchPower() {
        val pm = context.getSystemService(PowerManager::class.java)
        powerSave = pm.isPowerSaveMode
        ContextCompat.registerReceiver(context, object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { powerSave = pm.isPowerSaveMode }
        }, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /** Tells views the index changed: at most every [CHANGE_GAP_MS], and a change inside that gap is told at its end. */
    @Synchronized
    fun changed(force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        val wait = CHANGE_GAP_MS - (now - lastChangeEmit)
        if (force || wait <= 0) {
            lastChangeEmit = now
            _changes.tryEmit(Unit)
        } else if (trailingChange?.isActive != true) {
            trailingChange = scope.launch { delay(wait); changed(force = true) }
        }
    }

    private var trailingChange: kotlinx.coroutines.Job? = null
    private const val CHANGE_GAP_MS = 200L

    fun updateStatus(phase: Phase) {
        if (!::db.isInitialized) { status.value = status.value.copy(phase = phase); return }
        status.value = Status(
            phase = phase,
            files = names.size,
            withVectors = Semantic.count,
            walkedAt = db.meta("walked")?.toLongOrNull() ?: 0,
            lastWalkMs = db.meta("walkMs")?.toLongOrNull() ?: 0,
        )
    }

    suspend fun awaitReady() { ready.first { it } }

    fun isType(slotType: Byte, t: FileType) = slotType.toInt() == t.ordinal
}
