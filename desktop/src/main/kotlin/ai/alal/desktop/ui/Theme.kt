package ai.alal.desktop.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import ai.alal.app.ui.theme.AlalDarkColors
import ai.alal.app.ui.theme.AlalLightColors
import ai.alal.app.ui.theme.AlalShapes
import ai.alal.app.ui.theme.AlalTypography

/** What the person picked in Settings. Kept in memory only for now. */
enum class ThemeChoice(val label: String) {
    System("Match system"),
    Light("Light"),
    Dark("Dark"),
}

/**
 * The Android app's Material 3 theme on the desktop. Colours, type and shapes come from
 * the Android sources themselves (ui/theme/Color.kt and Type.kt), so the two cannot drift.
 */
@Composable
fun AlalDesktopTheme(choice: ThemeChoice, content: @Composable () -> Unit) {
    val dark = when (choice) {
        ThemeChoice.System -> isSystemInDarkTheme()
        ThemeChoice.Light -> false
        ThemeChoice.Dark -> true
    }
    MaterialTheme(
        colorScheme = if (dark) AlalDarkColors else AlalLightColors,
        typography = AlalTypography,
        shapes = AlalShapes,
        content = content,
    )
}
