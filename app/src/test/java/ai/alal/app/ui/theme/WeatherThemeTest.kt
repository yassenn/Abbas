package ai.alal.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WeatherThemeTest {
    private fun contrast(a: Color, b: Color): Double {
        val la = a.luminance() + 0.05
        val lb = b.luminance() + 0.05
        return (maxOf(la, lb) / minOf(la, lb)).toDouble()
    }

    @Test fun aPickedThemeIsShownWhateverTheWeather() {
        val rain = ManualWeather(WeatherCondition.RAINY)
        assertEquals(WeatherCondition.SUNNY, WeatherThemes.resolve(ThemeChoice.SUNNY, rain))
        assertNull(WeatherThemes.resolve(ThemeChoice.ALAL, rain))
    }

    @Test fun automaticFollowsTheProviderAndFallsBackWithoutOne() {
        val manual = ManualWeather()
        assertNull(WeatherThemes.resolve(ThemeChoice.AUTO_WEATHER, manual))
        manual.condition = WeatherCondition.SNOWY
        assertEquals(WeatherCondition.SNOWY, WeatherThemes.resolve(ThemeChoice.AUTO_WEATHER, manual))
        assertNull(WeatherThemes.resolve(ThemeChoice.AUTO_WEATHER, NoWeather))
    }

    @Test fun unknownSavedChoiceFallsBackToAlal() {
        assertEquals(ThemeChoice.ALAL, ThemeChoice.fromName(null))
        assertEquals(ThemeChoice.ALAL, ThemeChoice.fromName("GONE"))
        assertEquals(ThemeChoice.RAINY, ThemeChoice.fromName("RAINY"))
    }

    @Test fun backdropOnlyMovesWhenTheUserAndThePhoneAllowIt() {
        assertTrue(WeatherThemes.animates(true, 1f))
        assertFalse(WeatherThemes.animates(false, 1f))
        assertFalse(WeatherThemes.animates(true, 0f))
    }

    @Test fun everyThemeHasALightAndADarkVersionThatCanBeRead() {
        for (c in WeatherCondition.entries) {
            val light = WeatherThemes.colors(c, dark = false)
            val dark = WeatherThemes.colors(c, dark = true)
            assertTrue("$c light page is light", light.background.luminance() > 0.8f)
            assertTrue("$c dark page is dark", dark.background.luminance() < 0.05f)
            for ((name, s) in listOf("light" to light, "dark" to dark)) {
                assertTrue("$c $name text on page", contrast(s.onBackground, s.background) >= 7.0)
                assertTrue("$c $name text on surface", contrast(s.onSurface, s.surface) >= 7.0)
                assertTrue("$c $name secondary text", contrast(s.onSurfaceVariant, s.surfaceVariant) >= 4.5)
                assertTrue("$c $name button label", contrast(s.onPrimary, s.primary) >= 4.5)
                assertTrue("$c $name accent on page", contrast(s.primary, s.background) >= 4.5)
                assertTrue("$c $name container text", contrast(s.onPrimaryContainer, s.primaryContainer) >= 4.5)
                assertTrue("$c $name surface differs from page", s.surface != s.background)
            }
        }
        assertEquals(4, WeatherCondition.entries.map { WeatherThemes.colors(it, false).primary }.toSet().size)
    }
}
