package com.intuition.szfiles.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.intuition.szfiles.core.feature.Feature
import com.intuition.szfiles.core.feature.SettingsPage

/**
 * Settings › Choosing files in other apps: what Android lets SZ Files be. Apps that ask for a photo, video or song
 * (ACTION_PICK) let Android ask which app to use, so "Always" can make it SZ Files; this page says which app opens
 * now and gives the one tap that helps (another app's settings to clear its default, or ours to ask again).
 * Apps that open Android's own file picker can't be redirected: SZ Files is in that picker's menu.
 */
object PickerFeature : Feature {
    override val id = "picker"

    override fun settingsPages() = listOf(
        SettingsPage("picker", "Choosing files in other apps", 250, Icons.Outlined.FileOpen) { ChoosingFilesSettings() },
    )
}

private sealed interface Opens {
    data object SzFiles : Opens
    data object Asks : Opens
    data class Other(val label: String, val packageName: String) : Opens
}

/** Which app opens when an app asks for a photo: SZ Files, another app set with "Always", or nobody yet (Android asks). */
private fun photoPicker(context: Context): Opens {
    val pm = context.packageManager
    val found = pm.resolveActivity(Intent(Intent.ACTION_PICK).setType("image/*"), PackageManager.MATCH_DEFAULT_ONLY)
        ?.activityInfo ?: return Opens.Asks
    return when (found.packageName) {
        context.packageName -> Opens.SzFiles
        "android" -> Opens.Asks
        else -> Opens.Other(found.applicationInfo.loadLabel(pm).toString(), found.packageName)
    }
}

@Composable
private fun ChoosingFilesSettings() {
    val context = LocalContext.current
    // Read again whenever the page comes back (after the other app's settings, or after choosing in a picker).
    var tick by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { tick++ } }
    val opens = remember(tick) { photoPicker(context) }
    val colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface)

    Column(Modifier.verticalScroll(rememberScrollState())) {
        ListItem(
            colors = colors,
            headlineContent = { Text("Photos, videos and music") },
            supportingContent = {
                Text(
                    when (opens) {
                        Opens.SzFiles -> "When an app asks for one, SZ Files opens."
                        Opens.Asks -> "When an app asks for one, Android asks which app to use. Tap SZ Files, then Always."
                        is Opens.Other -> "When an app asks for one, ${opens.label} opens. To use SZ Files instead, " +
                            "open ${opens.label} settings, tap Open by default, then clear its default preferences. " +
                            "Next time, tap SZ Files, then Always."
                    },
                )
            },
            trailingContent = when (opens) {
                Opens.SzFiles -> {
                    {
                        TextButton(onClick = {
                            @Suppress("DEPRECATION") context.packageManager.clearPackagePreferredActivities(context.packageName)
                            tick++
                        }) { Text("Ask each time") }
                    }
                }
                is Opens.Other -> {
                    {
                        TextButton(onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${opens.packageName}"))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }
                        }) { Text("${opens.label} settings") }
                    }
                }
                Opens.Asks -> null
            },
        )
        ListItem(
            colors = colors,
            headlineContent = { Text("Other files") },
            supportingContent = {
                Text(
                    "Most apps open Android's own file picker, and Android doesn't let another app take its place. " +
                        "In that picker, open the menu (☰) and tap SZ Files.",
                )
            },
        )
    }
}
