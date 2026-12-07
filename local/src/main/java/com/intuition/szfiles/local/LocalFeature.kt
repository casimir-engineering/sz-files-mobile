package com.intuition.szfiles.local

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.text.format.Formatter
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SdCard
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.TabletAndroid
import androidx.compose.material.icons.rounded.Usb
import androidx.core.content.ContextCompat
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.settings.CoreSettings
import com.intuition.szfiles.core.feature.Feature
import com.intuition.szfiles.core.feature.LeftPaneOrder
import com.intuition.szfiles.core.feature.LeftPaneSection
import com.intuition.szfiles.core.feature.PlaceItem
import com.intuition.szfiles.core.vfs.Location
import com.intuition.szfiles.core.vfs.Schemes
import com.intuition.szfiles.core.vfs.VPath
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Local storage: the `file:` provider, Trash, Starred, storage volumes, and the Places/Devices groups of the left pane. */
object LocalFeature : Feature {
    override val id = "local"

    /** Prefix of the [Location.id] of every volume this feature publishes; the rest is the uuid or "primary". */
    const val VOLUME_PREFIX = "volume:"

    private val LOCAL_KINDS = setOf(Location.Kind.INTERNAL, Location.Kind.SD_CARD, Location.Kind.USB)

    override fun onStart(app: AppGraph) {
        app.vfs.register(LocalProvider())
        app.vfs.register(TrashProvider())
        app.vfs.register(StarredProvider())
        if (app.vfs.providerOrNull(VPath(Schemes.RECENT)) == null) app.vfs.register(RecentProvider())
        app.vfs.publishLocations(id, volumes(app.context))
        watchVolumes(app.context)
    }

    override fun searchSources() = listOf(NameSearch)

    /** Publishes the volumes again (after a mount, unmount or eject). */
    fun refreshVolumes() {
        AppGraph.scope.launch { AppGraph.vfs.publishLocations(id, volumes(AppGraph.context)) }
    }

    private fun watchVolumes(context: Context) {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
            addDataScheme("file")
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) = refreshVolumes()
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        if (Build.VERSION.SDK_INT >= 30) {
            context.getSystemService(StorageManager::class.java).registerStorageVolumeCallback(
                context.mainExecutor,
                object : StorageManager.StorageVolumeCallback() {
                    override fun onStateChanged(volume: StorageVolume) = refreshVolumes()
                },
            )
        }
    }

    /** Mounted volumes (internal storage, SD cards, USB drives). Call again when one is plugged in or out. */
    fun volumes(context: Context): List<Location> {
        val sm = context.getSystemService(StorageManager::class.java)
        return sm.storageVolumes.mapNotNull { v ->
            if (v.state != Environment.MEDIA_MOUNTED && v.state != Environment.MEDIA_MOUNTED_READ_ONLY) return@mapNotNull null
            val dir = if (Build.VERSION.SDK_INT >= 30) v.directory else if (v.isPrimary) {
                @Suppress("DEPRECATION") Environment.getExternalStorageDirectory()
            } else {
                // API 29: StorageVolume.getPath() is hidden; removable volumes are mounted at /storage/<uuid>.
                v.uuid?.let { java.io.File("/storage/$it") }?.takeIf { it.isDirectory }
            }
            dir ?: return@mapNotNull null
            val stat = runCatching { StatFs(dir.path) }.getOrNull()
            val kind = when {
                v.isPrimary -> Location.Kind.INTERNAL
                v.getDescription(context).contains("USB", ignoreCase = true) -> Location.Kind.USB
                else -> Location.Kind.SD_CARD
            }
            Location(
                id = VOLUME_PREFIX + (v.uuid ?: "primary"),
                label = if (v.isPrimary) "Internal storage" else v.getDescription(context),
                root = VPath.file(dir),
                kind = kind,
                removable = v.isRemovable,
                totalBytes = stat?.totalBytes ?: -1,
                freeBytes = stat?.availableBytes ?: -1,
            )
        }
    }

    override fun leftPaneSections(): List<LeftPaneSection> {
        val home = AppGraph.vfs.home
        val places = listOf(
            PlaceItem("recent", "Recent", Icons.Rounded.Schedule, VPath(Schemes.RECENT)),
            PlaceItem("starred", "Starred", Icons.Rounded.Star, VPath(Schemes.STARRED)),
            PlaceItem("home", "Home", Icons.Rounded.Home, home),
            PlaceItem("documents", "Documents", Icons.Rounded.Description, home.resolve(Environment.DIRECTORY_DOCUMENTS)),
            PlaceItem("download", "Download", Icons.Rounded.Download, home.resolve(Environment.DIRECTORY_DOWNLOADS)),
            PlaceItem("unified_download", "Unified Download", Icons.Rounded.Downloading, VPath(Schemes.UNIFIED)),
            PlaceItem("music", "Music", Icons.Rounded.MusicNote, home.resolve(Environment.DIRECTORY_MUSIC)),
            PlaceItem("pictures", "Pictures", Icons.Rounded.Image, home.resolve(Environment.DIRECTORY_PICTURES)),
            PlaceItem("videos", "Videos", Icons.Rounded.Movie, home.resolve(Environment.DIRECTORY_MOVIES)),
            PlaceItem("trash", "Trash", Icons.Rounded.Delete, VPath(Schemes.TRASH)),
        )
        val ctx = AppGraph.context
        val tablet = ctx.resources.configuration.smallestScreenWidthDp >= 600
        val devices = AppGraph.vfs.locations.map { list ->
            list.filter { it.kind in LOCAL_KINDS }.map { l ->
                PlaceItem(
                    id = l.id,
                    label = l.label,
                    icon = when (l.kind) {
                        Location.Kind.USB -> Icons.Rounded.Usb
                        Location.Kind.SD_CARD -> Icons.Rounded.SdCard
                        else -> if (tablet) Icons.Rounded.TabletAndroid else Icons.Rounded.PhoneAndroid
                    },
                    target = l.root,
                    subtitle = if (l.freeBytes >= 0 && l.totalBytes > 0) {
                        Formatter.formatShortFileSize(ctx, l.freeBytes) + " free of " +
                            Formatter.formatShortFileSize(ctx, l.totalBytes)
                    } else null,
                    usage = if (l.totalBytes > 0 && l.freeBytes >= 0) {
                        ((l.totalBytes - l.freeBytes).toFloat() / l.totalBytes).coerceIn(0f, 1f)
                    } else null,
                    onEject = if (l.removable) ({ Eject.eject(ctx, l) }) else null,
                )
            }
        }
        // Bookmarked folders follow the standard places, in the order they were added.
        val withBookmarks = AppGraph.settings.flow(CoreSettings.bookmarks).map { saved ->
            places + saved.split('\n').mapNotNull { VPath.parse(it.trim()) }.map { p ->
                PlaceItem(
                    id = "bookmark:$p",
                    label = AppGraph.vfs.locationOf(p)?.takeIf { it.root == p }?.label ?: p.name.ifEmpty { p.authority.ifEmpty { "/" } },
                    icon = Icons.Rounded.Bookmark,
                    target = p,
                    onRemove = {
                        AppGraph.settings.edit { prefs ->
                            val k = CoreSettings.bookmarks.key
                            prefs[k] = (prefs[k] ?: "").split('\n').filter { it.isNotBlank() && it != p.toString() }.joinToString("\n")
                        }
                    },
                )
            }
        }
        return listOf(
            LeftPaneSection("places", null, LeftPaneOrder.PLACES, withBookmarks),
            LeftPaneSection("devices", "Devices", LeftPaneOrder.DEVICES, devices),
        )
    }
}
