package com.intuition.szfiles.ui

import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.LocalContentColor
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.runtime.mutableStateOf

import com.intuition.szfiles.core.ui.*

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.unit.dp
import com.intuition.szfiles.core.AppGraph
import com.intuition.szfiles.core.settings.CoreSettings
import com.intuition.updates.UpdateActivity
import com.intuition.updates.Updater

/** A full-screen page (Settings or a feature's screen) over the panes, with a back arrow. */
@Composable
fun PageHost(app: AppState, page: Page) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).windowInsetsPadding(WindowInsets.safeDrawing)) {
        when (page) {
            is Page.Settings -> {
                val p = page.pageId?.let { id -> remember { AppGraph.features.settingsPages() }.firstOrNull { it.id == id } }
                PageTop(app, p?.title ?: "Settings")
                // On tablets settings keep a readable column instead of stretching across the screen.
                Box(Modifier.weight(1f).fillMaxWidth(), Alignment.TopCenter) {
                    Box(Modifier.widthIn(max = 760.dp).fillMaxSize()) { if (p != null) p.content() else SettingsList(app) }
                }
            }
            is Page.Screen -> {
                val screen = remember(page.route) { AppGraph.features.screens().firstOrNull { it.route == page.route } }
                if (screen != null) screen.content(page.arg) else { PageTop(app, ""); EmptyState(Icons.Rounded.Folder, "This page isn't available") }
            }
        }
    }
}

@Composable
private fun PageTop(app: AppState, title: String) {
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { app.back() }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun SettingsList(app: AppState) {
    val context = LocalContext.current
    val pages = remember { AppGraph.features.settingsPages() }
    // The updater changes its state from its own threads; re-read it whenever it says so.
    var tick by remember { mutableIntStateOf(0) }
    DisposableEffect(Unit) {
        val l = Updater.Listener { tick++ }
        Updater.setListener(l)
        onDispose { Updater.clearListener(l) }
    }
    val colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface,
        leadingIconColor = MaterialTheme.colorScheme.onSurfaceVariant)
    LazyColumn {
        item {
            var themeMenu by remember { mutableStateOf(false) }
            Box {
                ListItem(colors = colors, modifier = Modifier.clickable { themeMenu = true },
                    leadingContent = { Icon(Icons.Outlined.Palette, null) },
                    headlineContent = { Text("Theme") },
                    supportingContent = { Text(com.intuition.szfiles.core.ui.ThemePref.mode.label) })
                SzMenu(themeMenu, { themeMenu = false }, offset = androidx.compose.ui.unit.DpOffset(56.dp, 0.dp)) {
                    for (m in com.intuition.szfiles.core.ui.ThemePref.Mode.entries) androidx.compose.material3.DropdownMenuItem(
                        text = { Text(m.label) },
                        trailingIcon = { if (m == com.intuition.szfiles.core.ui.ThemePref.mode) Icon(Icons.Rounded.Check, null) },
                        onClick = { themeMenu = false; com.intuition.szfiles.core.ui.ThemePref.set(context, m) },
                    )
                }
            }
            ListItem(colors = colors, modifier = Modifier.clickable { app.set(CoreSettings.showHidden, !app.showHidden) },
                leadingContent = { Icon(Icons.Outlined.Visibility, null) },
                headlineContent = { Text("Show hidden files") },
                trailingContent = { Switch(app.showHidden, { app.set(CoreSettings.showHidden, it) }) })
            ListItem(colors = colors, modifier = Modifier.clickable { app.set(CoreSettings.foldersFirst, !app.foldersFirst) },
                leadingContent = { Icon(Icons.Outlined.Folder, null) },
                headlineContent = { Text("Folders first") },
                trailingContent = { Switch(app.foldersFirst, { app.set(CoreSettings.foldersFirst, it) }) })
        }
        items(pages, key = { it.id }) { p ->
            ListItem(
                colors = colors,
                modifier = Modifier.clickable { app.openSettings(p.id) },
                leadingContent = { Icon(p.icon?.let { IconStyle.line(it) } ?: Icons.Outlined.Settings, contentDescription = null) },
                headlineContent = { Text(p.title) },
                supportingContent = p.summary?.let { { Text(it) } },
            )
        }
        item {
            @Suppress("UNUSED_EXPRESSION") tick
            val offer = Updater.offer
            val newer = offer != null && offer.version != Updater.skipped(context) && Updater.status == Updater.Status.AVAILABLE
            ListItem(
                colors = colors,
                modifier = Modifier.clickable { context.startActivity(Intent(context, UpdateActivity::class.java)) },
                leadingContent = { Icon(Icons.Outlined.SystemUpdate, null, tint = if (newer) MaterialTheme.colorScheme.primary else LocalContentColor.current) },
                headlineContent = { Text(if (newer) "Version ${offer!!.version} is available" else "Check for updates") },
                supportingContent = { Text(if (newer) "See what's new" else "Version ${Updater.installedVersion(context)}") },
            )
        }
    }
}

/** First run: asks for all-files access (DESIGN.md § 23). */
@Composable
fun PermissionScreen(onContinue: () -> Unit, denied: Boolean = false) {
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).windowInsetsPadding(WindowInsets.safeDrawing).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.weight(1f).widthIn(max = 480.dp), verticalArrangement = Arrangement.Center) {
            AppIcon(64.dp)
            Spacer(Modifier.height(24.dp))
            Text("Let SZ Files see your files", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(12.dp))
            Text(
                if (denied) buildAnnotatedString { append("SZ Files can't show your files until access is on.") }
                else buildAnnotatedString {
                    append("To find, preview and organise everything on this $deviceNoun, Android needs your permission. On the next screen, turn on ")
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append("Allow access to manage all files") }
                    append(".")
                },
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(24.dp))
            Bullet(Icons.Rounded.Bolt, "Find any file as you type")
            Bullet(Icons.Rounded.Download, "Downloads from every app in one place")
            Bullet(Icons.Rounded.Lock, "Nothing leaves this $deviceNoun unless you send it")
        }
        Button(onClick = onContinue, modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth()) { Text("Continue") }
    }
}

/** The launcher icon's two layers, cropped as the launcher shows them (the middle 72 of 108). */
@Composable
fun AppIcon(size: androidx.compose.ui.unit.Dp) {
    Box(Modifier.size(size).clip(RoundedCornerShape(size / 4)), Alignment.Center) {
        val full = Modifier.requiredSize(size * 1.5f)
        Image(painterResource(com.intuition.szfiles.R.drawable.ic_launcher_bg), null, full)
        Image(painterResource(com.intuition.szfiles.R.drawable.ic_launcher_fg), null, full)
    }
}

@Composable
private fun Bullet(icon: ImageVector, text: String) {
    Row(Modifier.height(40.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(16.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}
