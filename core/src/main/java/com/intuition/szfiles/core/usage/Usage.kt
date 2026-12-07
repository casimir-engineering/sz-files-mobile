package com.intuition.szfiles.core.usage

import com.intuition.szfiles.core.vfs.VPath

/**
 * What the person opens, for Recent and Most used folders on the home screen. The app shell calls [opened] each
 * time the person opens a folder or a file (from anywhere: browser, home, search, agents acting on screen);
 * the index feature sets [sink] at start-up and keeps the counts.
 */
object Usage {
    fun interface Sink {
        fun opened(path: VPath, isDir: Boolean)
    }

    @Volatile
    var sink: Sink? = null

    fun opened(path: VPath, isDir: Boolean) {
        sink?.opened(path, isDir)
    }
}
