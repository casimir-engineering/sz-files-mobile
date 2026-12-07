package com.intuition.szfiles.index

import android.content.Context
import android.os.FileObserver
import java.io.File

/**
 * Files Shenzhen Friends received on this phone: the only files the index tags as coming from Friends. `:friends`
 * appends each received file's path to [FILE] (in the app's files folder, one absolute path per line) when Friends
 * publishes it; the index reads that list at start and again whenever it changes, and re-classifies new paths.
 */
internal object FriendsReceived {
    /** Shared with `:friends` (ReceivedLog.kt). */
    const val FILE = "friends-received.txt"

    @Volatile
    private var paths: Set<String> = emptySet()
    private var observer: FileObserver? = null

    operator fun contains(path: String) = path in paths

    fun start(context: Context) {
        val file = File(context.filesDir, FILE)
        paths = read(file)
        val o = object : FileObserver(context.filesDir, CLOSE_WRITE or MOVED_TO) {
            override fun onEvent(event: Int, name: String?) {
                if (name != FILE) return
                val now = read(file)
                val added = now - paths
                paths = now
                added.forEach(Indexer::pathChanged)
            }
        }
        o.startWatching()
        observer = o
    }

    private fun read(file: File): Set<String> =
        runCatching { file.readLines().filter { it.startsWith("/") }.toHashSet() }.getOrDefault(emptySet())
}
