package com.intuition.szfiles.core.ui

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// DESIGN.md §§ 2–6: libadwaita greys and blue accent, jade for Friends, no dynamic colour; e-ink and high-contrast
// variants. Every module draws with these, so a theme picked in Settings applies everywhere at once.

/** Settings › Appearance. Kept in SharedPreferences so the very first frame is drawn in the right theme. */
object ThemePref {
    enum class Mode(val label: String) { SYSTEM("System"), LIGHT("Light"), DARK("Dark"), EINK("E-ink") }

    var mode by mutableStateOf(Mode.SYSTEM)
        private set
    private var loaded = false

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        val prefs = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
        val saved = prefs.getString("theme", null)
        mode = when {
            saved != null -> runCatching { Mode.valueOf(saved) }.getOrDefault(Mode.SYSTEM)
            // Boox and other ONYX e-readers start in E-ink; the person can change it.
            Build.MANUFACTURER.equals("ONYX", ignoreCase = true) -> Mode.EINK
            else -> Mode.SYSTEM
        }
    }

    fun set(context: Context, m: Mode) {
        mode = m
        context.getSharedPreferences("appearance", Context.MODE_PRIVATE).edit().putString("theme", m.name).apply()
    }
}

/** Colours that are not in [ColorScheme] (DESIGN.md § 3 "Extra"), plus which variant is showing. */
data class SzExtraColors(
    val dialog: Color,
    val caution: Color,
    val success: Color,
    val progressTrack: Color,
    val activePane: Color,
    val dark: Boolean,
    val eink: Boolean,
    val highContrast: Boolean = false,
) {
    /** Type-badge fill opacity (DESIGN.md § 4). */
    val badgeAlpha: Float get() = if (eink) 0f else if (dark) 0.22f else 0.14f
}

private val LightExtra = SzExtraColors(Color.White, Color(0xFFA15C00), Color(0xFF1F8B57), Color(0xFFE2E2E6), Color(0xFF1C71D8), dark = false, eink = false)
private val DarkExtra = SzExtraColors(Color(0xFF36363A), Color(0xFFF5B83D), Color(0xFF5FD49A), Color(0xFF38383D), Color(0xFF6AA6EE), dark = true, eink = false)
private val EinkExtra = SzExtraColors(Color.White, Color.Black, Color.Black, Color.White, Color.Black, dark = false, eink = true)

val LocalSz = staticCompositionLocalOf { LightExtra }

private val Light = lightColorScheme(
    background = Color(0xFFFAFAFB), onBackground = Color(0xFF1E1E22),
    surface = Color(0xFFFFFFFF), onSurface = Color(0xFF1E1E22),
    surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFF4F4F6),
    surfaceContainer = Color(0xFFEBEBED), surfaceContainerHigh = Color(0xFFE4E4E8),
    surfaceContainerHighest = Color(0xFFDADADF), surfaceVariant = Color(0xFFE4E4E8),
    surfaceBright = Color(0xFFFFFFFF), surfaceDim = Color(0xFFDADADF),
    onSurfaceVariant = Color(0xFF5E5E66),
    outline = Color(0xFF8E8E96), outlineVariant = Color(0xFFE2E2E6),
    primary = Color(0xFF1C71D8), onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE9FB), onPrimaryContainer = Color(0xFF0B3E7A),
    secondary = Color(0xFF1C71D8), onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCE9FB), onSecondaryContainer = Color(0xFF0B3E7A),
    tertiary = Color(0xFF197655), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFD6F1E5), onTertiaryContainer = Color(0xFF0B3D2B),
    error = Color(0xFFC01C28), onError = Color.White,
    errorContainer = Color(0xFFFBE0E0), onErrorContainer = Color(0xFF7A0F16),
    inverseSurface = Color(0xFF2E2E32), inverseOnSurface = Color(0xFFF4F4F6), inversePrimary = Color(0xFF99C1F1),
    surfaceTint = Color.Transparent, scrim = Color.Black,
)

private val Dark = darkColorScheme(
    background = Color(0xFF222226), onBackground = Color(0xFFF4F4F6),
    surface = Color(0xFF1D1D20), onSurface = Color(0xFFF4F4F6),
    surfaceContainerLowest = Color(0xFF18181B), surfaceContainerLow = Color(0xFF26262A),
    surfaceContainer = Color(0xFF2E2E32), surfaceContainerHigh = Color(0xFF36363A),
    surfaceContainerHighest = Color(0xFF404045), surfaceVariant = Color(0xFF36363A),
    surfaceBright = Color(0xFF404045), surfaceDim = Color(0xFF18181B),
    onSurfaceVariant = Color(0xFFA6A6AF),
    outline = Color(0xFF7A7A82), outlineVariant = Color(0xFF38383D),
    primary = Color(0xFF6AA6EE), onPrimary = Color(0xFF08213F),
    primaryContainer = Color(0xFF1E3A5F), onPrimaryContainer = Color(0xFFD2E4FC),
    secondary = Color(0xFF6AA6EE), onSecondary = Color(0xFF08213F),
    secondaryContainer = Color(0xFF1E3A5F), onSecondaryContainer = Color(0xFFD2E4FC),
    tertiary = Color(0xFF74DFB7), onTertiary = Color(0xFF102B22),
    tertiaryContainer = Color(0xFF1B3E31), onTertiaryContainer = Color(0xFFBFF0DC),
    error = Color(0xFFFF8A80), onError = Color(0xFF3B0A0A),
    errorContainer = Color(0xFF5C1A1D), onErrorContainer = Color(0xFFFFDAD6),
    inverseSurface = Color(0xFFEDEDF0), inverseOnSurface = Color(0xFF1D1D20), inversePrimary = Color(0xFF1C71D8),
    surfaceTint = Color.Transparent, scrim = Color.Black,
)

/** High-contrast dark: the Dark theme with black surfaces, white text and stronger outlines (DESIGN.md § 3). */
private val ContrastDark = Dark.copy(
    background = Color.Black, surface = Color.Black, surfaceContainerLowest = Color.Black,
    onSurface = Color.White, onBackground = Color.White, onSurfaceVariant = Color(0xFFD4D4DA),
    outline = Color.White.copy(alpha = 0.6f), outlineVariant = Color.White.copy(alpha = 0.6f),
    primary = Color(0xFF9AC6FF),
)

/** E-ink: black on white, selection inverted, hierarchy from weight and borders (DESIGN.md § 25). */
private val Eink = lightColorScheme(
    background = Color.White, onBackground = Color.Black, surface = Color.White, onSurface = Color.Black,
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White, surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White, surfaceContainerHighest = Color.White, surfaceVariant = Color.White,
    surfaceBright = Color.White, surfaceDim = Color.White,
    onSurfaceVariant = Color.Black, outline = Color.Black, outlineVariant = Color.Black,
    primary = Color.Black, onPrimary = Color.White, primaryContainer = Color.Black, onPrimaryContainer = Color.White,
    secondary = Color.Black, onSecondary = Color.White, secondaryContainer = Color.Black, onSecondaryContainer = Color.White,
    tertiary = Color.Black, onTertiary = Color.White, tertiaryContainer = Color.Black, onTertiaryContainer = Color.White,
    error = Color.Black, onError = Color.White, errorContainer = Color.White, onErrorContainer = Color.Black,
    inverseSurface = Color.Black, inverseOnSurface = Color.White, inversePrimary = Color.White,
    surfaceTint = Color.Transparent, scrim = Color.Transparent,
)

private val SzShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp), small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp), extraLarge = RoundedCornerShape(28.dp),
)

private fun style(size: Int, line: Int, weight: Int, eink: Boolean) = TextStyle(
    fontFamily = FontFamily.Default,
    fontSize = (if (eink) size + 1 else size).sp,
    lineHeight = (if (eink) line + 1 else line).sp,
    fontWeight = FontWeight(if (eink) weight + 100 else weight),
    letterSpacing = TextUnit.Unspecified,
)

/** DESIGN.md § 5 (e-ink: +1 sp and +100 weight). */
private fun typography(eink: Boolean) = Typography(
    headlineSmall = style(24, 32, 400, eink),
    titleLarge = style(22, 28, 400, eink),
    titleMedium = style(16, 24, 500, eink),
    titleSmall = style(14, 20, 500, eink),
    bodyLarge = style(16, 22, 400, eink),
    bodyMedium = style(14, 20, 400, eink),
    bodySmall = style(12, 16, 400, eink),
    labelLarge = style(14, 20, 500, eink),
    labelMedium = style(12, 16, 500, eink),
    labelSmall = style(11, 14, 500, eink),
)
private val TypeLcd = typography(false)
private val TypeEink = typography(true)

/** Extra text styles (DESIGN.md § 5): read them inside composables, they follow the e-ink variant. */
object SzType {
    private val metaLcd = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontFeatureSettings = "tnum")
    private val metaEink = TextStyle(fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum")
    private val tileLcd = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
    private val tileEink = TextStyle(fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold)
    private val pathLcd = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontFamily = FontFamily.Monospace)
    private val pathEink = TextStyle(fontSize = 14.sp, lineHeight = 19.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium)

    val meta: TextStyle @Composable @ReadOnlyComposable get() = if (LocalSz.current.eink) metaEink else metaLcd
    val tileName: TextStyle @Composable @ReadOnlyComposable get() = if (LocalSz.current.eink) tileEink else tileLcd
    val path: TextStyle @Composable @ReadOnlyComposable get() = if (LocalSz.current.eink) pathEink else pathLcd
}

private fun highTextContrast(context: Context): Boolean =
    runCatching { Settings.Secure.getInt(context.contentResolver, "high_text_contrast_enabled", 0) == 1 }.getOrDefault(false)

/** The app theme: Settings › Appearance, else the system's light/dark; ONYX devices start in E-ink. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SzTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    ThemePref.load(context)
    val systemDark = isSystemInDarkTheme()
    val mode = ThemePref.mode
    val eink = mode == ThemePref.Mode.EINK
    val dark = !eink && (mode == ThemePref.Mode.DARK || mode == ThemePref.Mode.SYSTEM && systemDark)
    val contrast = dark && highTextContrast(context)
    val scheme = when {
        eink -> Eink
        contrast -> ContrastDark
        dark -> Dark
        else -> Light
    }
    val extra = when {
        eink -> EinkExtra
        dark -> DarkExtra.copy(highContrast = contrast)
        else -> LightExtra
    }
    // One provider for every variant, so switching theme keeps the screen's state.
    val overscroll = LocalOverscrollFactory.current
    CompositionLocalProvider(
        LocalSz provides extra,
        LocalRippleConfiguration provides if (eink) null else RippleConfiguration(),
        LocalOverscrollFactory provides if (eink) null else overscroll,
    ) {
        MaterialTheme(colorScheme = scheme, typography = if (eink) TypeEink else TypeLcd, shapes = SzShapes) {
            // Text and icons outside a Surface take the theme's colour, not the platform default black.
            CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides scheme.onSurface, content = content)
        }
    }
    // Status and navigation bar icons follow the app's theme, which can differ from the system's.
    val view = androidx.compose.ui.platform.LocalView.current
    if (!view.isInEditMode) androidx.compose.runtime.SideEffect {
        val window = generateSequence(view.context) { (it as? android.content.ContextWrapper)?.baseContext }
            .filterIsInstance<android.app.Activity>().firstOrNull()?.window ?: return@SideEffect
        androidx.core.view.WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }
}

/** Animation duration in ms, or 0 on e-ink (DESIGN.md § 24). */
@Composable
@ReadOnlyComposable
fun motion(ms: Int): Int = if (LocalSz.current.eink) 0 else ms
