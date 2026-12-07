package com.intuition.szfiles.core.vfs

/**
 * What a folder held when it was last seen (the index's rows), so a folder opened for the first time paints at
 * once while the real listing is read. Set by the index feature; null or returning null means "not known".
 * Called off the main thread.
 */
object FolderSnapshots {
    @Volatile
    var source: ((VPath) -> List<FileEntry>?)? = null
}
