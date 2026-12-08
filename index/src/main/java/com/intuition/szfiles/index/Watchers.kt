package com.intuition.szfiles.index

import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.FileObserver
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import java.io.File

/**
 * Incremental updates: MediaStore's change notifications (any app saving or deleting media/downloads) and inotify
 * ([FileObserver]) on the folders where new files usually land (every known download folder, Download and its
 * subfolders, camera, documents, the most used folders).
 */
internal object Watchers {
    private val thread = HandlerThread("szf-watch").apply { start() }
    private val handler = Handler(thread.looper)
    private val observers = HashMap<String, FileObserver>()
    private val syncRunnable = Runnable { Indexer.syncMediaStore() }

    fun start(context: Context) {
        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean, uris: Collection<Uri>, flags: Int) {
                if (Build.VERSION.SDK_INT >= 30 && flags and ContentResolver.NOTIFY_DELETE != 0) {
                    for (u in uris) u.lastPathSegment?.toLongOrNull()?.let(Indexer::mediaDeleted)
                }
                scheduleSync()
            }

            override fun onChange(selfChange: Boolean, uri: Uri?) = scheduleSync()
        }
        // Every MediaStore change: it reports a volume's changes under that volume's name (external_primary, an SD
        // card's id), not always under "external". inotify on shared storage misses other apps' writes since FUSE.
        context.contentResolver.registerContentObserver(MediaStore.AUTHORITY_URI, true, observer)
        handler.post { watchFolders() }
    }

    /** At most [SYNC_DELAY_MS] after the first change of a burst: the rest of the burst joins that sync. */
    private fun scheduleSync() {
        if (!handler.hasCallbacks(syncRunnable)) handler.postDelayed(syncRunnable, SYNC_DELAY_MS)
    }

    private const val SYNC_DELAY_MS = 250L

    /** (Re)watches the usual landing folders plus the most used ones. Safe to call again. */
    fun watchFolders() {
        val dirs = LinkedHashSet<String>()
        for ((root, _) in Indexer.roots) {
            for (s in Sources.all) for (f in s.folders) dirs += "$root/$f"
            dirs += "$root/Download"
            File("$root/Download").listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }?.forEach { dirs += it.path }
            for (d in listOf("DCIM/Camera", "Pictures", "Documents", "Movies", "Music", "Pictures/Screenshots")) dirs += "$root/$d"
        }
        dirs += UsageStore.topFolders(16)
        handler.post {
            for (d in dirs) {
                if (d in observers || !File(d).isDirectory) continue
                val o = object : FileObserver(File(d), MASK) {
                    override fun onEvent(event: Int, path: String?) {
                        if (path == null || event and MASK == 0) return
                        Indexer.pathChanged("$d/$path")
                    }
                }
                o.startWatching()
                observers[d] = o
            }
        }
    }

    private const val MASK = FileObserver.CREATE or FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO or
        FileObserver.MOVED_FROM or FileObserver.DELETE
}
