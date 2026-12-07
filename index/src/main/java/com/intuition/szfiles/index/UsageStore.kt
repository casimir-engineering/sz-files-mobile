package com.intuition.szfiles.index

import com.intuition.szfiles.core.usage.Usage
import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.pow

/**
 * Frecency of what the person opens (reported by the app through [Usage]): each open adds 1 to a score that halves
 * every [HALF_LIFE_DAYS]. Opening a file counts half an open for its folder. Feeds Most used folders, Recent and
 * the search ranking.
 */
internal object UsageStore : Usage.Sink {
    private const val HALF_LIFE_DAYS = 10.0
    private const val HALF_LIFE_MS = HALF_LIFE_DAYS * 86_400_000.0

    private class Entry(var score: Double, var last: Long, val isDir: Boolean)

    private val entries = ConcurrentHashMap<String, Entry>()

    fun load() {
        for (u in Indexer.db.usage()) entries[u.path] = Entry(u.score, u.last, u.isDir)
        for ((path, e) in entries) boost(path, e)
    }

    override fun opened(path: VPath, isDir: Boolean) {
        if (path.scheme != Schemes.FILE) return
        val now = System.currentTimeMillis()
        Indexer.scope.launch {
            if (!Indexer.ready.value) return@launch
            record(path.path, isDir, now, 1.0)
            if (!isDir) path.parent?.let { record(it.path, true, now, 0.5) }
            Indexer.changed(force = true)
        }
    }

    private fun record(path: String, isDir: Boolean, now: Long, weight: Double) {
        val e = entries.getOrPut(path) { Entry(0.0, now, isDir) }
        e.score = decayed(e, now) + weight
        e.last = now
        Indexer.db.recordOpen(path, isDir, now, HALF_LIFE_MS, weight)
        boost(path, e)
    }

    private fun decayed(e: Entry, now: Long) = e.score * 0.5.pow((now - e.last) / HALF_LIFE_MS)

    private fun boost(path: String, e: Entry) {
        val id = Indexer.db.idByPathW(path) ?: return
        Indexer.names.setBoost(id, decayed(e, System.currentTimeMillis()).toFloat())
    }

    /** Most used folders, best first (paths). */
    fun topFolders(n: Int): List<String> {
        val now = System.currentTimeMillis()
        return entries.entries.filter { it.value.isDir && java.io.File(it.key).isDirectory }
            .sortedByDescending { decayed(it.value, now) }.take(n).map { it.key }
    }

    /** Files opened recently: path to time of last open, newest first. */
    fun recentFiles(n: Int): List<Pair<String, Long>> =
        entries.entries.filter { !it.value.isDir }.sortedByDescending { it.value.last }.take(n).map { it.key to it.value.last }

    fun hasFolders() = entries.values.any { it.isDir }
}
