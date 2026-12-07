package com.intuition.szfiles.core

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Environment
import android.util.Log
import com.intuition.szfiles.core.feature.Feature
import com.intuition.szfiles.core.feature.FeatureRegistry
import com.intuition.szfiles.core.ops.FileOps
import com.intuition.szfiles.core.settings.SettingsStore
import com.intuition.szfiles.core.vfs.VPath
import com.intuition.szfiles.core.vfs.Vfs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * The app's singletons. No DI framework: everything is reached through here.
 * [init] runs first in `Application.onCreate`; then the app sets [fileOps] and starts [features].
 */
@SuppressLint("StaticFieldLeak") // application context only
object AppGraph {
    /** The application context. */
    lateinit var context: Context
        private set

    /** Lives as long as the process; use for work that must outlive a screen. Failures don't cancel siblings. */
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val vfs = Vfs()
    val features = FeatureRegistry()
    lateinit var settings: SettingsStore
        private set

    /** Set by `:app` (its implementation lives with the progress UI). */
    lateinit var fileOps: FileOps

    /** True for debug and suffixed test builds. */
    var isDebugBuild: Boolean = false
        private set

    fun init(context: Context, debug: Boolean) {
        this.context = context.applicationContext
        isDebugBuild = debug
        settings = SettingsStore(this.context)
        @Suppress("DEPRECATION")
        vfs.home = VPath.file(Environment.getExternalStorageDirectory())
    }

    /**
     * Finds every feature declared in the merged manifest (see [Feature]), registers it and runs its
     * [Feature.onStart]. A feature that fails to load is logged and skipped so the rest of the app still works.
     */
    fun loadFeatures() {
        val info = context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
        val meta = info.metaData ?: return
        val names = meta.keySet().filter { meta.getString(it) == FeatureRegistry.MANIFEST_VALUE }.sorted()
        for (name in names) {
            try {
                val cls = Class.forName(name)
                val f = (runCatching { cls.getField("INSTANCE").get(null) }.getOrNull()
                    ?: cls.getDeclaredConstructor().newInstance()) as Feature
                features.register(f)
            } catch (t: Throwable) {
                Log.e("AppGraph", "feature $name failed to load", t)
            }
        }
        for (f in features.all) {
            try { f.onStart(this) } catch (t: Throwable) { Log.e("AppGraph", "feature ${f.id} failed to start", t) }
        }
    }
}
