package com.intuition.szfiles

import android.app.Application
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.ops.SimpleFileOps
import kotlinx.coroutines.launch

class SzFilesApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppGraph.init(this, debug = BuildConfig.DEBUG || BuildConfig.ID_SUFFIX.isNotEmpty())
        AppGraph.fileOps = SimpleFileOps(AppGraph.vfs, AppGraph.scope)
        AppGraph.loadFeatures()
        com.intuition.szfiles.ui.preview.Thumbnails.install(this)
        // Side-by-side test builds (-PidSuffix) are not what people install: no daily update check for them.
        if (BuildConfig.ID_SUFFIX.isEmpty()) com.intuition.updates.Updater.onAppStart(this)
    }
}

/** Features' background services (index, Friends…), started once per process by whichever window opens first. */
object AppServices {
    private var started = false

    fun startOnce() {
        if (started) return
        started = true
        for (s in AppGraph.features.services()) runCatching { s.start(AppGraph) }
        AppGraph.scope.launch { com.intuition.szfiles.ui.Collation.warm() }
    }
}
