package com.intuition.szfiles.ops

import com.intuition.szfiles.core.ops.ConflictChoice
import com.intuition.szfiles.core.ops.ConflictHandler
import com.intuition.szfiles.core.ops.ConflictResolution
import com.intuition.szfiles.core.ops.Conflict
import com.intuition.szfiles.core.ops.FileJob
import com.intuition.szfiles.core.ops.FileOps
import com.intuition.szfiles.core.ops.JobProgress
import com.intuition.szfiles.core.ops.JobRequest
import com.intuition.szfiles.core.ops.JobState
import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.core.vfs.VPath
import com.intuition.szfiles.core.vfs.Vfs
import com.intuition.szfiles.core.vfs.VfsException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.intuition.szfiles.local.ArchivePasswordException
import com.intuition.szfiles.local.Archives
import com.intuition.szfiles.local.Trash
import java.util.concurrent.atomic.AtomicLong

/**
 * The [FileOps] queue: one job at a time; copy/move/rename/batch rename/new folder/trash/restore/delete/compress/extract
 * across any providers, conflicts, pause/cancel, undo. Trash and archives are local only (`:local`).
 */
class SimpleFileOps(private val vfs: Vfs, scope: CoroutineScope) : FileOps {
    private val ids = AtomicLong()
    private val queue = Channel<JobImpl>(Channel.UNLIMITED)
    private val _jobs = MutableStateFlow<List<FileJob>>(emptyList())
    private val _undoable = MutableStateFlow<List<FileJob>>(emptyList())
    override val jobs: StateFlow<List<FileJob>> = _jobs
    override val undoable: StateFlow<List<FileJob>> = _undoable
    private val _finished = MutableSharedFlow<FileJob>(extraBufferCapacity = 256)
    override val finished: SharedFlow<FileJob> = _finished

    /** Until the UI sets one: never overwrite. */
    override var conflictHandler: ConflictHandler = ConflictHandler { ConflictResolution(ConflictChoice.SKIP) }

    init {
        scope.launch { for (job in queue) job.execute() }
    }

    override fun submit(request: JobRequest): FileJob {
        val job = JobImpl(ids.incrementAndGet(), request)
        _jobs.update { it + job }
        queue.trySend(job)
        return job
    }

    override fun undo(job: FileJob): FileJob {
        val p = job.progress.value
        val r = job.request
        val reverse: JobRequest = when (r) {
            is JobRequest.Copy -> trashOrDelete(p.results)
            is JobRequest.CreateFolder -> JobRequest.Delete(listOf(r.path))
            is JobRequest.Rename -> JobRequest.Rename(p.results.single(), r.path.name)
            is JobRequest.BatchRename -> JobRequest.BatchRename(p.results.zip(r.renames).map { (now, old) -> now to old.first.name })
            is JobRequest.Trash -> JobRequest.Restore(p.results)
            is JobRequest.Restore -> JobRequest.Trash(p.results)
            is JobRequest.Compress -> trashOrDelete(p.results)
            is JobRequest.Extract -> trashOrDelete(p.results)
            is JobRequest.Move -> {
                // Move each result back to where it came from (sources share one folder in practice).
                val from = r.sources.firstOrNull()?.parent ?: error("nothing to undo")
                JobRequest.Move(p.results, from)
            }
            else -> error("cannot undo ${r::class.simpleName}")
        }
        _undoable.update { it - job }
        return submit(reverse)
    }

    private fun trashOrDelete(paths: List<VPath>): JobRequest =
        if (paths.all { Trash.supports(it) }) JobRequest.Trash(paths) else JobRequest.Delete(paths)

    override fun dismiss(job: FileJob) {
        _jobs.update { it - job }
    }

    private inner class JobImpl(override val id: Long, override val request: JobRequest) : FileJob {
        private val _progress = MutableStateFlow(JobProgress())
        override val progress: StateFlow<JobProgress> = _progress
        private val paused = MutableStateFlow(false)
        private var worker: Job? = null
        @Volatile private var cancelled = false
        private var applyToAll: ConflictChoice? = request.onConflict
        private val results = ArrayList<VPath>()
        private val errors = ArrayList<Pair<VPath, String>>()

        override val title: String = when (request) {
            is JobRequest.Copy -> "Copying ${count(request.sources.size)} to ${request.targetDir.name.ifEmpty { "/" }}"
            is JobRequest.Move -> "Moving ${count(request.sources.size)} to ${request.targetDir.name.ifEmpty { "/" }}"
            is JobRequest.Rename -> "Renaming ${request.path.name}"
            is JobRequest.BatchRename -> "Renaming ${count(request.renames.size)}"
            is JobRequest.CreateFolder -> "Creating ${request.path.name}"
            is JobRequest.Delete -> "Deleting ${count(request.paths.size)}"
            is JobRequest.Trash -> "Moving ${count(request.paths.size)} to the Trash"
            is JobRequest.Restore -> "Restoring ${count(request.trashed.size)}"
            is JobRequest.Compress -> "Compressing into ${request.archive.name}"
            is JobRequest.Extract -> "Extracting ${request.archive.name}"
        }

        override fun pause() { paused.value = true; set { copy(state = JobState.PAUSED) } }
        override fun resume() { paused.value = false; set { copy(state = JobState.RUNNING) } }
        override fun cancel() {
            cancelled = true; paused.value = false; worker?.cancel()
            if (_progress.value.state == JobState.QUEUED) set { copy(state = JobState.CANCELLED) }
        }

        private fun set(f: JobProgress.() -> JobProgress) = _progress.update(f)

        suspend fun execute() {
            if (cancelled) return
            set { copy(state = JobState.RUNNING) }
            // Its own child coroutine, so cancelling this job never stops the queue.
            kotlinx.coroutines.coroutineScope { launch { run() }.also { worker = it }.join() }
            _finished.tryEmit(this)
        }

        private suspend fun run() {
            try {
                when (val r = request) {
                    is JobRequest.Copy -> transfer(r.sources, r.targetDir, move = false)
                    is JobRequest.Move -> transfer(r.sources, r.targetDir, move = true)
                    is JobRequest.Rename -> results += vfs.provider(r.path).rename(r.path, r.newName)
                    is JobRequest.BatchRename -> for ((p, n) in r.renames) step(p) { results += vfs.provider(p).rename(p, n) }
                    is JobRequest.CreateFolder -> { vfs.provider(r.path).mkdir(r.path); results += r.path }
                    is JobRequest.Delete -> { set { copy(itemsTotal = r.paths.size) }; for (p in r.paths) step(p) { vfs.provider(p).delete(p, recursive = true) } }
                    is JobRequest.Trash -> { set { copy(itemsTotal = r.paths.size) }; for (p in r.paths) step(p) { results += Trash.trash(p) } }
                    is JobRequest.Restore -> { set { copy(itemsTotal = r.trashed.size) }; for (p in r.trashed) step(p) { results += Trash.restore(p) } }
                    is JobRequest.Compress -> {
                        if (vfs.provider(r.archive).exists(r.archive)) throw VfsException.AlreadyExists(r.archive)
                        results += Archives.compress(r.sources, r.archive, r.format, r.password) { done, total, cur ->
                            if (cancelled) throw CancellationException()
                            set { copy(bytesDone = done, bytesTotal = total, current = cur) }
                        }
                    }
                    is JobRequest.Extract -> {
                        try {
                            results += Archives.extract(r.archive, r.targetDir, r.password) { done, total, _ ->
                                if (cancelled) throw CancellationException()
                                set { copy(bytesDone = done, bytesTotal = total, current = r.archive) }
                            }
                        } catch (e: ArchivePasswordException) {
                            errors += r.archive to "password needed"
                        }
                    }
                }
                set { copy(state = if (errors.isEmpty()) JobState.DONE else JobState.FAILED, errors = this@JobImpl.errors.toList(), results = this@JobImpl.results.toList(), current = null) }
                if (errors.isEmpty() && !merged && request !is JobRequest.Delete) _undoable.update { listOf<FileJob>(this) + it }
            } catch (e: CancellationException) {
                set { copy(state = JobState.CANCELLED, results = this@JobImpl.results.toList()) }
            } catch (e: Exception) {
                set { copy(state = JobState.FAILED, errors = this@JobImpl.errors + (VPath.file("/") to (e.message ?: "failed")), results = this@JobImpl.results.toList()) }
            }
        }

        private suspend fun step(p: VPath, block: suspend () -> Unit) {
            paused.first { !it }
            if (cancelled) throw CancellationException()
            set { copy(current = p) }
            try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { errors += p to (e.message ?: "failed") }
            set { copy(itemsDone = itemsDone + 1) }
        }

        /** True once a folder was merged into an existing one: undo would then remove more than this job made. */
        private var merged = false

        private suspend fun transfer(sources: List<VPath>, targetDir: VPath, move: Boolean) {
            set { copy(itemsTotal = sources.size) }
            if (sources.all { it.localPath != null }) {
                val total = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { sources.sumOf { java.io.File(it.path).walkTopDown().filter { f -> f.isFile }.sumOf { f -> f.length() } } }
                set { copy(bytesTotal = total) }
            }
            for (src in sources) step(src) {
                val entry = vfs.provider(src).stat(src)
                val dest = destination(entry, targetDir.resolve(src.name)) ?: return@step
                results += if (move) moveOne(entry, dest) else copyOne(entry, dest)
            }
        }

        /** Where to put [entry], after asking about a conflict; null = skip. */
        private suspend fun destination(entry: FileEntry, dest: VPath): VPath? {
            val dp = vfs.provider(dest)
            if (!dp.exists(dest)) return dest
            if (dest == entry.path) return keepBoth(dest)
            val choice = applyToAll ?: run {
                set { copy(state = JobState.WAITING_FOR_USER) }
                val res = conflictHandler.resolve(Conflict(this, entry, dp.stat(dest)))
                set { copy(state = JobState.RUNNING) }
                if (res.applyToAll) applyToAll = res.choice
                res.choice
            }
            return when (choice) {
                ConflictChoice.SKIP -> null
                ConflictChoice.CANCEL -> throw CancellationException()
                ConflictChoice.KEEP_BOTH -> keepBoth(dest)
                ConflictChoice.REPLACE -> {
                    // Folder onto folder merges (Nautilus); anything else replaces.
                    if (entry.isDir && dp.stat(dest).isDir) { merged = true; dest } else { dp.delete(dest, recursive = true); dest }
                }
            }
        }

        private suspend fun keepBoth(dest: VPath): VPath {
            val p = vfs.provider(dest)
            val n = dest.name
            val dot = n.lastIndexOf('.').takeIf { it > 0 } ?: n.length
            var i = 2
            while (true) {
                val c = dest.withName(n.substring(0, dot) + " ($i)" + n.substring(dot))
                if (!p.exists(c)) return c
                i++
            }
        }

        private suspend fun moveOne(entry: FileEntry, dest: VPath): VPath {
            val sp = vfs.provider(entry.path)
            if (entry.isDir && vfs.provider(dest).exists(dest)) {
                for (child in sp.listAll(entry.path)) {
                    if (cancelled) throw CancellationException()
                    val d = destination(child, dest.resolve(child.name)) ?: continue
                    moveOne(child, d)
                }
                runCatching { sp.delete(entry.path, recursive = false) }
                return dest
            }
            if (entry.path.sameVolume(dest)) {
                try { return sp.move(entry.path, dest) } catch (_: VfsException.NotSupported) {}
            }
            val out = copyOne(entry, dest)
            sp.delete(entry.path, recursive = true)
            return out
        }

        private suspend fun copyOne(entry: FileEntry, dest: VPath): VPath {
            val sp = vfs.provider(entry.path)
            val dp = vfs.provider(dest)
            if (entry.isDir) {
                if (!dp.exists(dest)) dp.mkdir(dest)
                for (child in sp.listAll(entry.path)) {
                    paused.first { !it }
                    if (cancelled) throw CancellationException()
                    val d = destination(child, dest.resolve(child.name)) ?: continue
                    copyOne(child, d)
                }
                return dest
            }
            set { copy(current = entry.path) }
            if (entry.path.sameVolume(dest)) {
                try {
                    val base = _progress.value.bytesDone
                    return sp.copy(entry.path, dest) { done -> set { copy(bytesDone = base + done) } }
                } catch (_: VfsException.NotSupported) {}
            }
            sp.openRead(entry.path).use { input ->
                dp.openWrite(dest).use { output ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        set { copy(bytesDone = bytesDone + n) }
                        if (paused.value) paused.first { !it }
                        if (cancelled) throw CancellationException()
                    }
                }
            }
            return dest
        }
    }

    private fun count(n: Int) = if (n == 1) "1 item" else "$n items"
}
