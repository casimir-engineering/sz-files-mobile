package com.intuition.szfiles.core.ops

import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.core.vfs.VPath
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The queue of long file operations (copy, move, delete, trash, compress, extract...). It works across providers
 * (local to SFTP, friend to local...) using [com.intuition.szfiles.core.vfs.VfsProvider] calls, so every module
 * gets copy/paste, progress, conflicts and undo for free. One instance: [com.intuition.szfiles.core.AppGraph.fileOps].
 *
 * Anything that changes files on behalf of the person (UI, MCP agents, Friends) goes through here, so it shows in
 * the progress panel and can be undone.
 */
interface FileOps {
    /** Every job not yet dismissed, oldest first (running, queued, paused, finished with errors...). */
    val jobs: StateFlow<List<FileJob>>

    /** Queues [request]; returns at once. Jobs run one at a time per destination volume. */
    fun submit(request: JobRequest): FileJob

    /**
     * Asked when a destination already exists. Set by the UI (shows the Replace / Skip / Keep both dialog);
     * agents and background callers pass their own policy in [JobRequest.onConflict] instead.
     */
    var conflictHandler: ConflictHandler

    /** Finished jobs that can be undone, most recent first. */
    val undoable: StateFlow<List<FileJob>>

    /** Queues the reverse of [job] (move back, restore from trash, delete the copies...) and returns that job. */
    fun undo(job: FileJob): FileJob

    /** Removes a finished/failed/cancelled job from [jobs]. */
    fun dismiss(job: FileJob)

    /** Each job once, when it stops (done, failed or cancelled), so the index can re-read what it changed. */
    val finished: SharedFlow<FileJob>
}

/** What to do. Destinations are folders unless the property says otherwise. */
sealed interface JobRequest {
    /** Used instead of [FileOps.conflictHandler] when not null (e.g. an agent asked "skip existing"). */
    val onConflict: ConflictChoice? get() = null

    data class Copy(val sources: List<VPath>, val targetDir: VPath, override val onConflict: ConflictChoice? = null) : JobRequest
    data class Move(val sources: List<VPath>, val targetDir: VPath, override val onConflict: ConflictChoice? = null) : JobRequest
    data class Rename(val path: VPath, val newName: String) : JobRequest
    /** Several renames as one undoable job (batch rename). */
    data class BatchRename(val renames: List<Pair<VPath, String>>) : JobRequest
    data class CreateFolder(val path: VPath) : JobRequest
    /** Moves to the Trash (`trash:///`) where the volume supports it; restorable. */
    data class Trash(val paths: List<VPath>) : JobRequest
    /** Restores items listed in the Trash to where they came from. */
    data class Restore(val trashed: List<VPath>) : JobRequest
    /** Deletes permanently. Not undoable. */
    data class Delete(val paths: List<VPath>) : JobRequest
    data class Compress(val sources: List<VPath>, val archive: VPath, val format: ArchiveFormat, val password: CharArray? = null) : JobRequest
    data class Extract(val archive: VPath, val targetDir: VPath, val password: CharArray? = null, override val onConflict: ConflictChoice? = null) : JobRequest
}

enum class ArchiveFormat(val extension: String) { ZIP("zip"), SEVEN_Z("7z"), TAR_GZ("tar.gz") }

/** A queued or running operation. Observe [progress]; control with [pause], [resume], [cancel]. */
interface FileJob {
    val id: Long
    val request: JobRequest
    /** Short description for the progress panel, e.g. "Copying 12 files to Download". */
    val title: String
    val progress: StateFlow<JobProgress>
    fun pause()
    fun resume()
    fun cancel()
}

data class JobProgress(
    val state: JobState = JobState.QUEUED,
    val bytesDone: Long = 0,
    /** -1 while still counting. */
    val bytesTotal: Long = -1,
    val itemsDone: Int = 0,
    /** -1 while still counting. */
    val itemsTotal: Int = -1,
    /** The file being worked on. */
    val current: VPath? = null,
    /** Items that failed, with a short reason, when [state] is FAILED or DONE with errors. */
    val errors: List<Pair<VPath, String>> = emptyList(),
    /** Where the results are (copied/extracted/created paths), for "Show" and for undo. */
    val results: List<VPath> = emptyList(),
)

enum class JobState { QUEUED, RUNNING, PAUSED, WAITING_FOR_USER, DONE, FAILED, CANCELLED }

/** A destination that already exists. */
data class Conflict(val job: FileJob, val source: FileEntry, val existing: FileEntry)

enum class ConflictChoice { REPLACE, SKIP, KEEP_BOTH, CANCEL }

data class ConflictResolution(val choice: ConflictChoice, val applyToAll: Boolean = false)

/** Decides a [Conflict]; may suspend while the person chooses. */
fun interface ConflictHandler {
    suspend fun resolve(conflict: Conflict): ConflictResolution
}
