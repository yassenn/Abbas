package ai.alal.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/** The brand colour. In composables use `MaterialTheme.colorScheme.primary`, which adapts to dark mode. */
val AlalBlue = Color(0xFF5A4FCF)

/**
 * Roles follow Material 3. One convention of this app: `background` is the page and
 * `surface` is one step up from it (cards, the composer, bars), so depth comes from a flat
 * tone change and a hairline instead of shadows or blur.
 */
internal val AlalLightColors: ColorScheme = lightColorScheme(
    primary = AlalBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE4DFFF),
    onPrimaryContainer = Color(0xFF170065),
    inversePrimary = Color(0xFFC6BFFF),
    secondary = Color(0xFF5D5C72),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE3E0F9),
    onSecondaryContainer = Color(0xFF1A1A2C),
    tertiary = Color(0xFF7A5368),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFD8EA),
    onTertiaryContainer = Color(0xFF2F1124),
    background = Color(0xFFFCFBFF),
    onBackground = Color(0xFF1B1B1F),
    surface = Color(0xFFF5F3FA),
    onSurface = Color(0xFF1B1B1F),
    surfaceVariant = Color(0xFFE8E5F0),
    onSurfaceVariant = Color(0xFF47464F),
    surfaceTint = AlalBlue,
    inverseSurface = Color(0xFF303034),
    inverseOnSurface = Color(0xFFF3EFF4),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    outline = Color(0xFF787680),
    outlineVariant = Color(0xFFC8C5D0),
    scrim = Color.Black,
)

internal val AlalDarkColors: ColorScheme = darkColorScheme(
    primary = Color(0xFFC6BFFF),
    onPrimary = Color(0xFF2A1A9E),
    primaryContainer = Color(0xFF41379F),
    onPrimaryContainer = Color(0xFFE4DFFF),
    inversePrimary = AlalBlue,
    secondary = Color(0xFFC7C4DD),
    onSecondary = Color(0xFF2F2E42),
    secondaryContainer = Color(0xFF454559),
    onSecondaryContainer = Color(0xFFE3E0F9),
    tertiary = Color(0xFFEBB9D0),
    onTertiary = Color(0xFF472639),
    tertiaryContainer = Color(0xFF603C50),
    onTertiaryContainer = Color(0xFFFFD8EA),
    background = Color(0xFF121214),
    onBackground = Color(0xFFE5E1E6),
    surface = Color(0xFF1C1B20),
    onSurface = Color(0xFFE5E1E6),
    surfaceVariant = Color(0xFF2B2A31),
    onSurfaceVariant = Color(0xFFC8C5D0),
    surfaceTint = Color(0xFFC6BFFF),
    inverseSurface = Color(0xFFE5E1E6),
    inverseOnSurface = Color(0xFF303034),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF928F9A),
    outlineVariant = Color(0xFF47464F),
    scrim = Color.Black,
)

private val ColorScheme.isDark: Boolean get() = background.luminance() < 0.5f

/** Cautions that are not errors: "too big for this phone", "experimental". */
val ColorScheme.warning: Color get() = if (isDark) Color(0xFFFFB95C) else Color(0xFF8A5100)

/** Positive status: "installed", "connected". */
val ColorScheme.success: Color get() = if (isDark) Color(0xFF7FDA9A) else Color(0xFF1F6C3A)

/** A hairline between surfaces. */
val ColorScheme.hairline: Color get() = outlineVariant.copy(alpha = if (isDark) 0.7f else 0.6f)
