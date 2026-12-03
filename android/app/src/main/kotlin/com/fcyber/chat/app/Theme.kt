package com.fcyber.chat.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

/** Mirrors `profile.theme_mode` (`:core:store`'s `VALID_THEME_MODES`). */
enum class ThemeMode { DARK, LIGHT, AUTO }

/** Mirrors `profile.accent` (`:core:store`'s `VALID_ACCENTS`). Each has its own dark/light seed so contrast holds in both modes. */
enum class AccentColor(val id: String, val dark: Color, val light: Color) {
    TEAL("teal", Color(0xFF4FD1C5), Color(0xFF0D9488)),
    BLUE("blue", Color(0xFF6C8EFF), Color(0xFF3D5FD1)),
    PURPLE("purple", Color(0xFFB18CFF), Color(0xFF7B4FD1)),
    GREEN("green", Color(0xFF7ED99A), Color(0xFF1E8A56)),
    ORANGE("orange", Color(0xFFFF9F6B), Color(0xFFD1703A)),
    /** Owner 2026-12-02: neon cyan on deep navy (dark) / on a pale blue-grey (light) -- the owner's design. */
    NEON("neon", Color(0xFF00E0F0), Color(0xFF0891A6)),
    ;

    companion object {
        fun fromId(id: String): AccentColor = entries.find { it.id == id } ?: TEAL
    }
}

fun themeModeFromString(s: String): ThemeMode = when (s) {
    "dark" -> ThemeMode.DARK
    "light" -> ThemeMode.LIGHT
    else -> ThemeMode.AUTO
}

private val BgDark = Color(0xFF10131A)
private val SurfaceDark = Color(0xFF1A1F29)
private val SurfaceVariantDark = Color(0xFF1D2230)
private val OutlineDark = Color(0xFF2A3140)
private val OnSurfaceDark = Color(0xFFF2F4F7)
private val OnSurfaceVariantDark = Color(0xFF98A2B3)
private val OnAccentDark = Color(0xFF0B1613)

private val BgLight = Color(0xFFF7F8FA)
private val SurfaceLight = Color(0xFFFFFFFF)
private val SurfaceVariantLight = Color(0xFFEEF1F4)
private val OutlineLight = Color(0xFFE4E7EC)
private val OnSurfaceLight = Color(0xFF1A1F29)
private val OnSurfaceVariantLight = Color(0xFF6B7280)
private val OnAccentLight = Color(0xFFFFFFFF)

// "FCyber" neon look (owner's design 2026-12-02): flat deep navy, slightly lighter navy for the
// search pill / avatars / FAB, cyan accent. Light mode keeps the same structure on pale blue-grey.
private fun neonDark() = darkColorScheme(
    primary = AccentColor.NEON.dark,
    onPrimary = Color(0xFF00141A),
    primaryContainer = Color(0xFF1C2A3B),
    onPrimaryContainer = Color(0xFFEAF6FA),
    secondary = Color(0xFF6FA8C8),
    onSecondary = Color(0xFF0B1620),
    secondaryContainer = Color(0xFF1C2A3B),
    onSecondaryContainer = Color(0xFF9FD8E6),
    background = Color(0xFF0E1824),
    onBackground = Color(0xFFEFF4F8),
    surface = Color(0xFF0E1824),
    onSurface = Color(0xFFEFF4F8),
    surfaceVariant = Color(0xFF1A2737),
    onSurfaceVariant = Color(0xFF8FA3B8),
    surfaceContainer = Color(0xFF111D2B),
    surfaceContainerHigh = Color(0xFF16222F),
    surfaceContainerHighest = Color(0xFF1A2737),
    surfaceContainerLow = Color(0xFF0F1A27),
    outline = Color(0xFF24344A),
    outlineVariant = Color(0xFF1C2A3B),
    error = Color(0xFFFF5C7A),
)

private fun neonLight() = lightColorScheme(
    primary = AccentColor.NEON.light,
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD5E7F0),
    onPrimaryContainer = Color(0xFF0E1824),
    secondary = Color(0xFF3F7F9E),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD5E7F0),
    onSecondaryContainer = Color(0xFF0E3A4A),
    background = Color(0xFFF1F6F9),
    onBackground = Color(0xFF0E1824),
    surface = Color(0xFFF1F6F9),
    onSurface = Color(0xFF0E1824),
    surfaceVariant = Color(0xFFE0EBF2),
    onSurfaceVariant = Color(0xFF55687A),
    surfaceContainer = Color(0xFFE7F0F5),
    surfaceContainerHigh = Color(0xFFE2ECF2),
    surfaceContainerHighest = Color(0xFFE0EBF2),
    surfaceContainerLow = Color(0xFFEDF4F8),
    outline = Color(0xFFC6D6E1),
    outlineVariant = Color(0xFFD9E5EC),
    error = Color(0xFFD1453A),
)

private fun darkScheme(accent: AccentColor) = if (accent == AccentColor.NEON) neonDark() else darkColorScheme(
    primary = accent.dark,
    onPrimary = OnAccentDark,
    background = BgDark,
    onBackground = OnSurfaceDark,
    surface = SurfaceDark,
    onSurface = OnSurfaceDark,
    surfaceVariant = SurfaceVariantDark,
    onSurfaceVariant = OnSurfaceVariantDark,
    outline = OutlineDark,
    error = Color(0xFFF97066),
)

private fun lightScheme(accent: AccentColor) = if (accent == AccentColor.NEON) neonLight() else lightColorScheme(
    primary = accent.light,
    onPrimary = OnAccentLight,
    background = BgLight,
    onBackground = OnSurfaceLight,
    surface = SurfaceLight,
    onSurface = OnSurfaceLight,
    surfaceVariant = SurfaceVariantLight,
    onSurfaceVariant = OnSurfaceVariantLight,
    outline = OutlineLight,
    error = Color(0xFFD1453A),
)

/**
 * The owner asked for a light option after seeing the first (dark-only) mockup -- "hay persona
 * no le gusta el negro de fondo" -- plus a choice of accent colors, not just a binary toggle.
 * `AUTO` follows the system theme; `DARK`/`LIGHT` override it. A single [MaterialTheme] call at
 * the app root (`MainActivity`) is enough: every screen's default `Text`/`Button`/etc. colors
 * come from the ambient `colorScheme`, so none of the `feature:*` composables need to know this
 * type exists -- they stay plain Material3 components with no hardcoded colors.
 */
@Composable
fun FCyberChatTheme(themeMode: ThemeMode, accent: AccentColor, content: @Composable () -> Unit) {
    val useDark = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.AUTO -> isSystemInDarkTheme()
    }
    val scheme = if (useDark) darkScheme(accent) else lightScheme(accent)

    // Real bug found 2026-11-09: targetSdk 36 makes Android 15+ draw edge-to-edge by default, so
    // our content (not just the manifest's static base theme) now sits behind the status bar.
    // The manifest theme (`Theme.Material.Light`) always asked for DARK status-bar icons, which
    // vanish against this app's actual (often dark) background -- reported as "no veo nada en la
    // barra de arriba" on a real S25 (targetSdk 36 device); an older-Android A33 wasn't hitting
    // the edge-to-edge default yet, so it looked fine there. Icon color must follow the REAL
    // scheme in use, not the static manifest theme.
    val view = LocalView.current
    SideEffect {
        val window = (view.context as? android.app.Activity)?.window ?: return@SideEffect
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !useDark
        // Reported 2026-11-09 on a real S25 after the fix above: battery/signal icons recolored
        // correctly, but the clock specifically stayed invisible in dark mode. The modern
        // WindowInsetsControllerCompat call above is the documented way to do this, but some OEM
        // skins (Samsung's One UI among them) are known to only repaint the status-bar clock from
        // the legacy `View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR` bit, not the newer insets-controller
        // path, when it's set after the window already exists rather than at creation. Setting
        // both is the standard workaround -- belt and suspenders, since the legacy call is a
        // no-op on versions/skins where the first call already worked.
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = if (useDark) {
            window.decorView.systemUiVisibility and android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
        } else {
            window.decorView.systemUiVisibility or android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        }
    }

    MaterialTheme(colorScheme = scheme, content = content)
}
