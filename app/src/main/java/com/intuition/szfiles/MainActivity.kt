package com.intuition.szfiles

import com.intuition.szfiles.core.ui.*

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.intuition.szfiles.core.AppGraph
import kotlinx.coroutines.launch
import com.intuition.szfiles.ui.PermissionScreen
import com.intuition.szfiles.ui.Shell

class MainActivity : ComponentActivity() {
    private var hasAccess by mutableStateOf(false)
    private var servicesStarted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        hasAccess = allFilesAccess()
        com.intuition.szfiles.ui.Incoming.take(this, intent) || com.intuition.szfiles.ui.ShowFile.take(intent)
        addOnNewIntentListener { com.intuition.szfiles.ui.Incoming.take(this, it) || com.intuition.szfiles.ui.ShowFile.take(it) }
        setContent {
            SzTheme {
                if (hasAccess) Shell() else PermissionScreen(onContinue = ::askForAccess)
            }
        }
        // Background services start after the first frame, to keep cold start short.
        window.decorView.post { startServices() }
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean =
        (hasAccess && com.intuition.szfiles.ui.KeyRouter.handler?.invoke(event) == true) || super.dispatchKeyEvent(event)

    override fun onResume() {
        super.onResume()
        val had = hasAccess
        hasAccess = allFilesAccess()
        if (had != hasAccess) SzDocumentsProvider.accessChanged(this)
    }

    private fun startServices() {
        if (servicesStarted) return
        servicesStarted = true
        if (hasAccess) askMediaLocation()
        AppServices.startOnce()
    }

    private fun allFilesAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    /**
     * Photo places (where a picture was taken) are hidden from apps without ACCESS_MEDIA_LOCATION, even with all
     * files access. Asked with storage access ([askForAccess]), or once at start for installs that already had it.
     */
    private fun askMediaLocation(then: (() -> Unit)? = null): Boolean {
        val perm = Manifest.permission.ACCESS_MEDIA_LOCATION
        val prefs = getSharedPreferences("access", MODE_PRIVATE)
        if (checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED || prefs.getBoolean("askedMediaLocation", false)) return false
        prefs.edit().putBoolean("askedMediaLocation", true).apply()
        afterMediaLocation = then
        requestPermissions(arrayOf(perm), REQ_MEDIA_LOCATION)
        return true
    }

    private var afterMediaLocation: (() -> Unit)? = null

    private fun askForAccess() {
        if (askMediaLocation { askForAccess() }) return
        if (Build.VERSION.SDK_INT >= 30) {
            val own = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
            runCatching { startActivity(own) }.onFailure {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            requestPermissions(
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE), 1,
            )
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_MEDIA_LOCATION) { afterMediaLocation?.invoke(); afterMediaLocation = null; return }
        hasAccess = allFilesAccess()
    }

    private companion object {
        const val REQ_MEDIA_LOCATION = 2
    }
}
