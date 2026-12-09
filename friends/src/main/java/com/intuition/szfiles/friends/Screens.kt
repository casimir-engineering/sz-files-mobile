package com.intuition.szfiles.friends

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.shenzhen.friends.plugin.FriendsOpen
import app.shenzhen.friends.plugin.FriendsPanel
import app.shenzhen.friends.plugin.FriendsSettings
import app.shenzhen.friends.plugin.FriendsTheme
import com.intuition.szfiles.core.feature.LocalNavigator
import com.intuition.szfiles.core.ui.LocalSz

/**
 * Friends in SZ Files' look (DESIGN.md § 3, § 6, § 8): the app's Material theme as it is (blue accent, greys, type,
 * corners, outlined fields, segmented buttons, pill buttons, switches), with SZ Files' own differences: 56 dp title bar,
 * menus, dialogs and sheets on the dialog colour with the medium corner, and borders instead of tones on e-ink.
 * Follows Settings › Appearance (light, dark, e-ink), as the app's Material theme does.
 */
@Composable
internal fun szFriendsTheme(): FriendsTheme {
    val cs = MaterialTheme.colorScheme
    val sz = LocalSz.current
    val base = FriendsTheme.fromMaterial()
    // E-ink has no tones: what is a tone elsewhere gets the outline (DESIGN.md § 3, E-ink surfaces).
    val edge = if (sz.eink) cs.outline else Color.Transparent
    return base.copy(
        colors = base.colors.copy(
            sheet = sz.dialog, dialog = sz.dialog, menu = sz.dialog,
            menuLine = if (sz.dark && !sz.eink) cs.outlineVariant else edge,
            search = cs.surfaceContainerHigh, searchLine = edge, cardLine = edge, dialogLine = edge,
            footer = cs.surface, footerLine = cs.outlineVariant,
        ),
        shapes = base.shapes.copy(menu = 12.dp),
        layout = base.layout.copy(headingHeight = 56.dp),
    )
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
