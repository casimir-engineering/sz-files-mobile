package com.intuition.szfiles.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ManageSearch
import androidx.compose.material.icons.automirrored.rounded.ManageSearch
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderShared
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Lan
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SdCard
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.TabletAndroid
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material.icons.outlined.Downloading
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderShared
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.SdCard
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.TabletAndroid
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * Places and settings show line glyphs, and the filled glyph only for the place you are in (DESIGN.md § 7, the
 * mockups). Features hand over either style; these pick the right one.
 */
object IconStyle {
    private val pairs: List<Pair<ImageVector, ImageVector>> by lazy {
        listOf(
            Icons.Rounded.Schedule to Icons.Outlined.Schedule,
            Icons.Rounded.Star to Icons.Outlined.StarOutline,
            Icons.Rounded.Home to Icons.Outlined.Home,
            Icons.Rounded.Description to Icons.Outlined.Description,
            Icons.Rounded.Download to Icons.Outlined.FileDownload,
            Icons.Rounded.Downloading to Icons.Outlined.Downloading,
            Icons.Rounded.MusicNote to Icons.Outlined.MusicNote,
            Icons.Rounded.Image to Icons.Outlined.Image,
            Icons.Rounded.Movie to Icons.Outlined.Movie,
            Icons.Rounded.Delete to Icons.Outlined.Delete,
            Icons.Rounded.PhoneAndroid to Icons.Outlined.PhoneAndroid,
            Icons.Rounded.TabletAndroid to Icons.Outlined.TabletAndroid,
            Icons.Rounded.SdCard to Icons.Outlined.SdCard,
            Icons.Rounded.Usb to Icons.Outlined.Usb,
            Icons.Rounded.Lan to Icons.Outlined.Lan,
            Icons.Rounded.Bookmark to Icons.Outlined.BookmarkBorder,
            Icons.Rounded.Folder to Icons.Outlined.Folder,
            Icons.Rounded.FolderShared to Icons.Outlined.FolderShared,
            Icons.Rounded.People to Icons.Outlined.People,
            Icons.Rounded.Settings to Icons.Outlined.Settings,
            Icons.Rounded.Dns to Icons.Outlined.Dns,
            Icons.Rounded.Cloud to Icons.Outlined.Cloud,
            Icons.Rounded.FileOpen to Icons.Outlined.FileOpen,
            Icons.Rounded.Add to Icons.Outlined.Add,
            Icons.Rounded.SmartToy to Icons.Outlined.SmartToy,
            Icons.AutoMirrored.Rounded.ManageSearch to Icons.AutoMirrored.Outlined.ManageSearch,
        )
    }
    private val toLine by lazy { pairs.associate { (f, l) -> f.name to l } }
    private val toFill by lazy { pairs.associate { (f, l) -> l.name to f } }

    fun line(v: ImageVector): ImageVector =
        toLine[v.name] ?: if (v.name.endsWith("ManageSearch")) Icons.AutoMirrored.Outlined.ManageSearch else v
    fun filled(v: ImageVector): ImageVector = toFill[v.name] ?: v
}
