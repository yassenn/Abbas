package ai.alal.app.ui.theme

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

@Composable
fun GemmaAndroidAppTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false, // Alal theme should be consistent
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    remember { AppearanceSettings.load(context); true }
    val choice by AppearanceSettings.choice.collectAsState()
    val animate by AppearanceSettings.animate.collectAsState()
    val weather = WeatherThemes.resolve(choice, AppearanceSettings.weather)
    val colorScheme = when {
        weather != null -> WeatherThemes.colors(weather, darkTheme)
        darkTheme -> AlalDarkColors
        else -> AlalLightColors
    }
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !darkTheme
            WindowCompat.getInsetsController(window, view).isAppearanceLightNavigationBars = !darkTheme
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = AlalTypography,
        shapes = AlalShapes
    ) {
        if (weather == null) content() else Box {
            content()
            // Read on every composition so a change to the phone's animation setting is picked up on return.
            val moving = WeatherThemes.animates(animate, AppearanceSettings.systemAnimatorScale(context))
            WeatherBackdrop(weather, WeatherThemes.backdropTint(weather, darkTheme), moving)
        }
    }
}
