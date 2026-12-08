package com.intuition.szfiles.friends

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.shenzhen.friends.plugin.FriendsOpen
import app.shenzhen.friends.plugin.FriendsPanel
import app.shenzhen.friends.plugin.FriendsSettings
import app.shenzhen.friends.plugin.FriendsTheme
import com.intuition.szfiles.core.feature.LocalNavigator
import com.intuition.szfiles.core.ui.LocalSz

/**
 * Friends in SZ Files' look (DESIGN.md): the app's greys, type and corners, Friends' jade as the theme's tertiary
 * colour, screens on the app's background and sheets on its dialog colour. Follows Settings › Appearance (light, dark,
 * e-ink), as the app's Material theme does.
 */
@Composable
internal fun szFriendsTheme(): FriendsTheme {
    val cs = MaterialTheme.colorScheme
    val base = FriendsTheme.fromMaterial(accent = cs.tertiary, onAccent = cs.onTertiary)
    return base.copy(colors = base.colors.copy(surface = cs.background, sheet = LocalSz.current.dialog))
}

/** The Friends screen: `open:<conversation id>` opens a conversation, `shared` files another app shared. */
@Composable
internal fun FriendsScreen(arg: String) {
    val nav = LocalNavigator.current
    val theme = szFriendsTheme()
    val open = when {
        arg == "shared" -> FriendsOpen.SharedFiles
        arg.startsWith("open:") -> FriendsOpen.Conversation(arg.removePrefix("open:").ifEmpty { null })
        else -> null
    }
    Box(Modifier.fillMaxSize().background(theme.colors.surface).systemBarsPadding().imePadding()) {
        FriendsPanel(Modifier.fillMaxSize(), theme = theme, open = open, onClose = { nav.back() })
    }
}

/** Settings › Friends. */
@Composable
internal fun FriendsSettingsScreen() {
    val theme = szFriendsTheme()
    Box(Modifier.fillMaxSize().background(theme.colors.surface).systemBarsPadding().imePadding()) {
        FriendsSettings(Modifier.fillMaxSize(), theme = theme)
    }
}
