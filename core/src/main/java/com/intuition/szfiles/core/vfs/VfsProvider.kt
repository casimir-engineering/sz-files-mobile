package com.intuition.szfiles.core.vfs

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.toList
import java.io.InputStream
import java.io.OutputStream

/**
 * A file system behind one or more [Schemes]: local storage, a server, a friend's shares, a virtual folder.
 *
 * Rules every provider follows:
 * - All functions are safe to call from any coroutine; the provider switches to its own dispatcher (usually
 *   `Dispatchers.IO`) for blocking work. Cancellation must stop work promptly.
 * - Failures are thrown as [VfsException] subclasses so the UI can say something useful.
 * - Paths given to a provider always have one of its [schemes]. Paths it returns keep the caller's authority.
 * - Operations that the [capabilities] say are unsupported throw [VfsException.NotSupported]; the default
 *   implementations below do exactly that, so a read-only provider only implements [list], [stat] and [openRead].
 */
interface VfsProvider {
    /** Schemes this provider serves, e.g. `setOf(Schemes.FILE)`. */
    val schemes: Set<String>

    /** What can be done under [path] (may differ per authority, e.g. a read-only share). */
    fun capabilities(path: VPath): Capabilities

    /**
     * Lists the folder [dir]. The flow emits *batches* to append (not cumulative snapshots) and completes when the
     * listing is complete, so a slow server can show its first page early; a fast provider emits one batch.
     * Hidden entries are included (the UI filters them); [options] are hints a provider may honour to save work.
     */
    fun list(dir: VPath, options: ListOptions = ListOptions()): Flow<List<FileEntry>>

    /** Facts about one path. Throws [VfsException.NotFound] if it does not exist. */
    suspend fun stat(path: VPath): FileEntry

    /** True if [path] exists. */
    suspend fun exists(path: VPath): Boolean =
        try { stat(path); true } catch (_: VfsException.NotFound) { false }

    /** Opens [path] for reading from byte [offset]. The caller closes the stream. */
    suspend fun openRead(path: VPath, offset: Long = 0): InputStream

    /**
     * Opens [path] for writing, creating it or replacing its content ([append] = false). The parent folder must
     * exist. The write is complete when the stream is closed without an exception.
     */
    suspend fun openWrite(path: VPath, append: Boolean = false): OutputStream =
        throw VfsException.NotSupported(path, "write")

    /** Creates the folder [path] (parents must exist) and returns it. Throws [VfsException.AlreadyExists]. */
    suspend fun mkdir(path: VPath): FileEntry = throw VfsException.NotSupported(path, "mkdir")

    /** Deletes [path] permanently; a non-empty folder only when [recursive]. Trash is a [com.intuition.szfiles.core.ops.FileOps] job. */
    suspend fun delete(path: VPath, recursive: Boolean = false): Unit = throw VfsException.NotSupported(path, "delete")

    /** Renames [path] in place and returns the new path. Throws [VfsException.AlreadyExists] if the name is taken. */
    suspend fun rename(path: VPath, newName: String): VPath = throw VfsException.NotSupported(path, "rename")

    /**
     * Moves [from] to [to] inside this provider (same scheme and authority) without copying bytes, if it can.
     * [to] is the full destination path, which must not exist. [FileOps] falls back to copy + delete otherwise.
     */
    suspend fun move(from: VPath, to: VPath): VPath = throw VfsException.NotSupported(from, "move")

    /**
     * Copies a *file* [from] to [to] inside this provider server-side or with a fast local path, reporting bytes
     * copied so far through [progress]. [FileOps] falls back to streaming with [openRead]/[openWrite] otherwise,
     * and walks folders itself.
     */
    suspend fun copy(from: VPath, to: VPath, progress: (bytesDone: Long) -> Unit = {}): VPath =
        throw VfsException.NotSupported(from, "copy")

    /** Emits whenever the content of [dir] may have changed (for live refresh). Empty if the provider cannot tell. */
    fun changes(dir: VPath): Flow<Unit> = emptyFlow()

    /** Convenience: the whole listing as one list. */
    suspend fun listAll(dir: VPath, options: ListOptions = ListOptions()): List<FileEntry> =
        list(dir, options).toList().flatten()
}

/** What a provider can do under a path. Everything off by default. */
data class Capabilities(
    val write: Boolean = false,
    val rename: Boolean = false,
    val delete: Boolean = false,
    /** [VfsProvider.move] works without copying bytes. */
    val moveWithin: Boolean = false,
    /** [VfsProvider.copy] is faster than streaming. */
    val copyWithin: Boolean = false,
    /** Deleting can go to the Trash (local volumes). */
    val trash: Boolean = false,
    /** [VfsProvider.openRead] honours an offset cheaply (media seeking, archives). */
    val seek: Boolean = true,
    /** [VfsProvider.changes] emits. */
    val watch: Boolean = false,
    /** Files are on another machine: slow, may need sign-in, may disappear. */
    val remote: Boolean = false,
) {
    companion object {
        val READ_ONLY = Capabilities()
        val LOCAL = Capabilities(
            write = true, rename = true, delete = true, moveWithin = true, copyWithin = true,
            trash = true, seek = true, watch = true,
        )
    }
}

/** Hints for [VfsProvider.list]. */
data class ListOptions(
    /** Skip hidden entries if that saves work (the UI filters anyway). */
    val includeHidden: Boolean = true,
    /** Batch size for providers that page; 0 = provider's choice. */
    val pageSize: Int = 0,
)

/** Errors from providers. [message] is for logs; the UI picks its own words from the subclass. */
sealed class VfsException(val path: VPath?, message: String, cause: Throwable? = null) :
    java.io.IOException(message, cause) {
    class NotFound(path: VPath, cause: Throwable? = null) : VfsException(path, "not found: $path", cause)
    class AlreadyExists(path: VPath, cause: Throwable? = null) : VfsException(path, "already exists: $path", cause)
    class AccessDenied(path: VPath, cause: Throwable? = null) : VfsException(path, "access denied: $path", cause)
    class NotEmpty(path: VPath) : VfsException(path, "folder not empty: $path")
    class NotSupported(path: VPath?, what: String) : VfsException(path, "$what not supported for $path")
    /** Needs a (new) password, key or sign-in; the remote module shows its sign-in for [path]'s authority. */
    class AuthRequired(path: VPath, cause: Throwable? = null) : VfsException(path, "sign-in needed: $path", cause)
    /** Server, friend or volume cannot be reached right now. */
    /** [title] and [detail], when the provider gives them, are what the person reads instead of the general words. */
    class Unavailable(path: VPath, cause: Throwable? = null, val title: String? = null, val detail: String? = null) :
        VfsException(path, "unavailable: $path", cause)
    class NoSpace(path: VPath, cause: Throwable? = null) : VfsException(path, "no space left: $path", cause)
    class Io(path: VPath?, message: String, cause: Throwable? = null) : VfsException(path, message, cause)
}
