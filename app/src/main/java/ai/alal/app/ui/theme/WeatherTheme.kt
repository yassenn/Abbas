package ai.alal.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color

enum class WeatherCondition(val label: String) { SUNNY("Sunny"), CLOUDY("Cloudy"), RAINY("Rainy"), SNOWY("Snowy") }

/** What the user picked under Settings > Appearance. */
enum class ThemeChoice(val label: String, val condition: WeatherCondition?) {
    ALAL("Alal", null),
    SUNNY("Sunny", WeatherCondition.SUNNY),
    CLOUDY("Cloudy", WeatherCondition.CLOUDY),
    RAINY("Rainy", WeatherCondition.RAINY),
    SNOWY("Snowy", WeatherCondition.SNOWY),
    AUTO_WEATHER("Automatic by weather", null);

    companion object {
        fun fromName(name: String?): ThemeChoice = entries.firstOrNull { it.name == name } ?: ALAL
    }
}

/**
 * Where "Automatic by weather" gets the weather from. The app ships no source that looks the
 * weather up: there is no network call and no location read here. Until a source is chosen,
 * [NoWeather] is used and automatic falls back to the Alal theme.
 */
interface WeatherConditionProvider {
    /** The weather right now, or null when it is not known. Must not block. */
    fun current(): WeatherCondition?
}

/** Stub: the weather is never known. */
object NoWeather : WeatherConditionProvider {
    override fun current(): WeatherCondition? = null
}

/** The weather is whatever was set by hand, e.g. for trying a theme out. */
class ManualWeather(@Volatile var condition: WeatherCondition? = null) : WeatherConditionProvider {
    override fun current(): WeatherCondition? = condition
}

object WeatherThemes {
    /** The weather theme to show, or null for the plain Alal theme. */
    fun resolve(choice: ThemeChoice, provider: WeatherConditionProvider): WeatherCondition? =
        if (choice == ThemeChoice.AUTO_WEATHER) provider.current() else choice.condition

    /** The backdrop moves only when the user left it on and the phone is not set to remove animations. */
    fun animates(animateSetting: Boolean, systemAnimatorScale: Float): Boolean = animateSetting && systemAnimatorScale > 0f

    /**
     * Each theme keeps Alal's structure (page, one step up for cards, hairlines) and its error and
     * on-colours, and changes the accent and the tone of the surfaces.
     */
    fun colors(condition: WeatherCondition, dark: Boolean): ColorScheme {
        val base = if (dark) AlalDarkColors else AlalLightColors
        val p = palette(condition, dark)
        return base.copy(
            primary = p.primary, onPrimary = p.onPrimary,
            primaryContainer = p.container, onPrimaryContainer = p.onContainer,
            inversePrimary = palette(condition, !dark).primary,
            secondaryContainer = p.surfaceVariant, onSecondaryContainer = base.onSurface,
            background = p.background, surface = p.surface, surfaceVariant = p.surfaceVariant,
            surfaceTint = p.primary, outlineVariant = p.hairline
        )
    }

    /** The colour the backdrop is drawn in, already faint. */
    fun backdropTint(condition: WeatherCondition, dark: Boolean): Color = palette(condition, dark).primary

    internal class Palette(
        val primary: Color, val onPrimary: Color, val container: Color, val onContainer: Color,
        val background: Color, val surface: Color, val surfaceVariant: Color, val hairline: Color
    )

    internal fun palette(condition: WeatherCondition, dark: Boolean): Palette = when (condition) {
        WeatherCondition.SUNNY -> if (!dark) Palette(
            Color(0xFF8A5300), Color.White, Color(0xFFFFDDB0), Color(0xFF2C1700),
            Color(0xFFFFFBF5), Color(0xFFFBF1E2), Color(0xFFF1E3CC), Color(0xFFD9C8AC)
        ) else Palette(
            Color(0xFFFFB84D), Color(0xFF482900), Color(0xFF693D00), Color(0xFFFFDDB0),
            Color(0xFF15120D), Color(0xFF201B13), Color(0xFF30291D), Color(0xFF4A402E)
        )
        WeatherCondition.CLOUDY -> if (!dark) Palette(
            Color(0xFF4A5F74), Color.White, Color(0xFFD3E4F7), Color(0xFF051D2E),
            Color(0xFFF9FAFC), Color(0xFFEFF2F5), Color(0xFFE0E5EA), Color(0xFFC3CAD1)
        ) else Palette(
            Color(0xFFB4C8DE), Color(0xFF1D3244), Color(0xFF34495C), Color(0xFFD3E4F7),
            Color(0xFF111316), Color(0xFF1A1D21), Color(0xFF282C32), Color(0xFF3F454D)
        )
        WeatherCondition.RAINY -> if (!dark) Palette(
            Color(0xFF00658E), Color.White, Color(0xFFC7E7FF), Color(0xFF001E2E),
            Color(0xFFF7FBFE), Color(0xFFEAF2F8), Color(0xFFD9E6EF), Color(0xFFBCCDD9)
        ) else Palette(
            Color(0xFF85CFFF), Color(0xFF00344C), Color(0xFF004C6C), Color(0xFFC7E7FF),
            Color(0xFF0D1317), Color(0xFF141D23), Color(0xFF1F2C35), Color(0xFF33444F)
        )
        WeatherCondition.SNOWY -> if (!dark) Palette(
            Color(0xFF3A5BA9), Color.White, Color(0xFFDAE2FF), Color(0xFF001848),
            Color(0xFFFCFDFF), Color(0xFFF1F4FB), Color(0xFFE2E7F3), Color(0xFFC5CCDD)
        ) else Palette(
            Color(0xFFB3C5FF), Color(0xFF002B75), Color(0xFF1F4290), Color(0xFFDAE2FF),
            Color(0xFF111318), Color(0xFF191C23), Color(0xFF262A35), Color(0xFF3D4353)
        )
    }
}
