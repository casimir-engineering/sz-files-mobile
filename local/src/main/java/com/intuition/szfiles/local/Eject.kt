package com.intuition.szfiles.local

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.Settings
import android.util.Log
import com.intuition.szfiles.core.vfs.Location
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.io.File
import kotlin.coroutines.resume

/**
 * Ejects a removable volume: `sm unmount <volumeId>` through Shizuku when it runs and SZ Files may use it,
 * otherwise opens the system storage page, where people eject it themselves.
 */
internal object Eject {
    private const val TAG = "SzfEject"
    private const val REQUEST = 4711

    suspend fun eject(context: Context, location: Location) {
        try {
            if (shizukuAllowed()) {
                val id = volumeId(context, location)
                if (id != null && run("sm", "unmount", id) == 0) return
                Log.w(TAG, "unmount through Shizuku failed for ${location.id} (volume id $id)")
            }
            openStorageSettings(context)
        } finally {
            LocalFeature.refreshVolumes()
        }
    }

    /** True if Shizuku runs and has granted us access, asking once when it has not been asked yet. */
    private suspend fun shizukuAllowed(): Boolean {
        val alive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (!alive || runCatching { Shizuku.isPreV11() }.getOrDefault(true)) return false
        if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) return true
        if (Shizuku.shouldShowRequestPermissionRationale()) return false // refused before: don't nag
        return withTimeoutOrNull(60_000) {
            suspendCancellableCoroutine { cont ->
                val listener = object : Shizuku.OnRequestPermissionResultListener {
                    override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                        if (requestCode != REQUEST) return
                        Shizuku.removeRequestPermissionResultListener(this)
                        if (cont.isActive) cont.resume(grantResult == PackageManager.PERMISSION_GRANTED)
                    }
                }
                Shizuku.addRequestPermissionResultListener(listener)
                cont.invokeOnCancellation { Shizuku.removeRequestPermissionResultListener(listener) }
                Shizuku.requestPermission(REQUEST)
            }
        } ?: false
    }

    /** The vold id ("public:179,1") of the volume at [location]'s root. */
    private suspend fun volumeId(context: Context, location: Location): String? {
        val sm = context.getSystemService(StorageManager::class.java)
        val vol: StorageVolume? = sm.getStorageVolume(File(location.root.path))
        vol?.let { v ->
            runCatching { StorageVolume::class.java.getMethod("getId").invoke(v) as? String }.getOrNull()
                ?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        val uuid = vol?.uuid ?: location.id.removePrefix(LocalFeature.VOLUME_PREFIX)
        val out = StringBuilder()
        if (run("sm", "list-volumes", "public", output = out) != 0) return null
        // Lines look like "public:179,1 mounted 1234-ABCD".
        return out.lineSequence().map { it.trim().split(Regex("\\s+")) }
            .firstOrNull { it.size >= 3 && it[2].equals(uuid, ignoreCase = true) }?.get(0)
    }

    /** Runs a command as the shell user through Shizuku; returns its exit code (-1 if it could not run). */
    private suspend fun run(vararg cmd: String, output: StringBuilder? = null): Int = withContext(Dispatchers.IO) {
        try {
            val m = Shizuku::class.java.getDeclaredMethod(
                "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java,
            )
            m.isAccessible = true
            val p = m.invoke(null, arrayOf(*cmd), null, null) as Process
            val text = p.inputStream.bufferedReader().readText()
            p.errorStream.bufferedReader().readText().takeIf { it.isNotBlank() }?.let { Log.w(TAG, "${cmd.joinToString(" ")}: $it") }
            output?.append(text)
            p.waitFor()
        } catch (t: Throwable) {
            Log.w(TAG, "could not run ${cmd.joinToString(" ")}", t)
            -1
        }
    }

    private fun openStorageSettings(context: Context) {
        for (action in listOf(Settings.ACTION_INTERNAL_STORAGE_SETTINGS, Settings.ACTION_MEMORY_CARD_SETTINGS)) {
            val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(intent) }.isSuccess) return
        }
    }
}
