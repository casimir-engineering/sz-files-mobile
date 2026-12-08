package com.intuition.szfiles

import android.content.ClipData
import android.content.Intent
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
import androidx.core.content.FileProvider
import com.intuition.szfiles.core.ui.SzTheme
import com.intuition.szfiles.core.vfs.FileEntry
import com.intuition.szfiles.ui.PermissionScreen
import com.intuition.szfiles.ui.PickRequest
import com.intuition.szfiles.ui.Shell
import java.io.File

/**
 * Other apps choose files through SZ Files here (ACTION_OPEN_DOCUMENT / ACTION_GET_CONTENT, e.g. ShenzhenPDF with
 * setPackage). It runs in the caller's task with its own browser state, so the person's tabs in [MainActivity] stay
 * as they were.
 *
 * Honours the intent's type and EXTRA_MIME_TYPES (other files are faded and can't be chosen) and EXTRA_ALLOW_MULTIPLE.
 * Returns RESULT_OK with content URIs from our FileProvider (`<applicationId>.files`, root path, so all of shared
 * storage): `data` = the first, `clipData` = all of them when several may be chosen, read and write granted
 * (persistable too for ACTION_OPEN_DOCUMENT, so takePersistableUriPermission works), and [EXTRA_PATHS] with the
 * absolute paths in the same order. Writing back through a URI ("w", "rwt") writes the file itself. Cancel or back:
 * RESULT_CANCELED. Servers and friends' folders are left out: only files on the device can be chosen.
 */
class PickActivity : ComponentActivity() {
    private var hasAccess by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        hasAccess = allFilesAccess()
        val i = intent
        val types = i.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.filterNotNull()?.takeIf { it.isNotEmpty() }
            ?: listOfNotNull(i.type)
        val request = PickRequest(
            mimeTypes = types,
            multiple = i.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false),
            onPicked = ::deliver,
            onCancel = { setResult(RESULT_CANCELED); finish() },
        )
        setResult(RESULT_CANCELED)
        setContent {
            SzTheme {
                if (hasAccess) Shell(pick = request) else PermissionScreen(onContinue = ::askForAccess)
            }
        }
        window.decorView.post { AppServices.startOnce() }
    }

    override fun onResume() {
        super.onResume()
        hasAccess = allFilesAccess()
    }

    private fun deliver(entries: List<FileEntry>) {
        val files = entries.mapNotNull { e -> e.path.localPath?.let { File(it) } }
        if (files.isEmpty()) return
        val authority = "$packageName.files"
        val uris = files.map { FileProvider.getUriForFile(this, authority, it) }
        var flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        if (intent.action == Intent.ACTION_OPEN_DOCUMENT) flags = flags or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        val result = Intent().setData(uris[0]).addFlags(flags)
            .putExtra(EXTRA_PATHS, files.map { it.absolutePath }.toTypedArray())
        if (intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)) {
            result.clipData = ClipData.newRawUri(null, uris[0]).also { c -> uris.drop(1).forEach { c.addItem(ClipData.Item(it)) } }
        }
        setResult(RESULT_OK, result)
        finish()
    }

    private fun allFilesAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun askForAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            val own = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
            runCatching { startActivity(own) }.onFailure { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
        } else {
            requestPermissions(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE, android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 1)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        hasAccess = allFilesAccess()
    }

    companion object {
        /** String[]: the chosen files' absolute paths, in the same order as the URIs. */
        const val EXTRA_PATHS = "com.intuition.szfiles.extra.PATHS"
    }
}
