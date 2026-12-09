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
 * Other apps choose files through SZ Files here: ACTION_OPEN_DOCUMENT and ACTION_GET_CONTENT (our own apps send
 * them with setPackage; other apps reach us from the system picker's menu or a chooser), and ACTION_PICK for images,
 * videos and audio (the chooser where "Always" can make SZ Files the one). It runs in the caller's task with its own
 * browser state, so the person's tabs in [MainActivity] stay as they were.
 *
 * Honours the intent's type, or its data's type for ACTION_PICK on a MediaStore folder, and EXTRA_MIME_TYPES (other
 * files are faded and can't be chosen), and EXTRA_ALLOW_MULTIPLE. EXTRA_LOCAL_ONLY needs nothing: only files on the
 * device can be chosen (servers and friends' folders are left out).
 * Returns RESULT_OK with content URIs from our FileProvider (`<applicationId>.files`, root path, so all of shared
 * storage): `data` = the first, `clipData` = all of them when several may be chosen, and [EXTRA_PATHS] with the
 * absolute paths in the same order. ACTION_OPEN_DOCUMENT grants read and write, persistable (so
 * takePersistableUriPermission works; writing back through a URI, "w" or "rwt", writes the file itself);
 * ACTION_GET_CONTENT and ACTION_PICK grant read, for this answer only. Cancel or back: RESULT_CANCELED.
 */
class PickActivity : ComponentActivity() {
    private var hasAccess by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        hasAccess = allFilesAccess()
        val i = intent
        val types = (i.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.filterNotNull()?.takeIf { it.isNotEmpty() }
            ?: listOfNotNull(i.type ?: i.data?.let { runCatching { contentResolver.getType(it) }.getOrNull() }))
            .map(::fileType)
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
        val had = hasAccess
        hasAccess = allFilesAccess()
        if (had != hasAccess) SzDocumentsProvider.accessChanged(this)
    }

    private fun deliver(entries: List<FileEntry>) {
        val files = entries.mapNotNull { e -> e.path.localPath?.let { File(it) } }
        if (files.isEmpty()) return
        val authority = "$packageName.files"
        val uris = files.map { FileProvider.getUriForFile(this, authority, it) }
        val flags = if (intent.action == Intent.ACTION_OPEN_DOCUMENT) {
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        } else Intent.FLAG_GRANT_READ_URI_PERMISSION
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

    /** A MediaStore folder's type (ACTION_PICK on `content://media/.../images/media`) as the files it holds. */
    private fun fileType(type: String): String = when (type.lowercase()) {
        "vnd.android.cursor.dir/image" -> "image/*"
        "vnd.android.cursor.dir/video" -> "video/*"
        "vnd.android.cursor.dir/audio" -> "audio/*"
        else -> type
    }

    companion object {
        /** String[]: the chosen files' absolute paths, in the same order as the URIs. */
        const val EXTRA_PATHS = "com.intuition.szfiles.extra.PATHS"
    }
}
