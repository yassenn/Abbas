package ai.alal.app.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import ai.alal.app.ui.theme.AppearanceSettings
import ai.alal.app.ui.theme.ThemeChoice
import ai.alal.app.ui.theme.WeatherThemes

/** Settings > Appearance: the theme picker and the animated-backdrop switch. */
@Composable
fun AppearancePage(onBack: () -> Unit) {
    val context = LocalContext.current
    val choice by AppearanceSettings.choice.collectAsState()
    val animate by AppearanceSettings.animate.collectAsState()
    val systemAllowsMotion = AppearanceSettings.systemAnimatorScale(context) > 0f

    SettingsSystemPage("Appearance", onBack) {
        SettingsSection("Theme") {
            Text(
                "Each theme has a light and a dark version and follows your phone's dark mode.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Column(Modifier.selectableGroup()) {
                ThemeChoice.entries.forEach { option ->
                    Row(
                        Modifier.fillMaxWidth()
                            .selectable(selected = choice == option, role = Role.RadioButton, onClick = { AppearanceSettings.setChoice(context, option) })
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = choice == option, onClick = null)
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(option.label, style = MaterialTheme.typography.bodyLarge)
                            if (option == ThemeChoice.AUTO_WEATHER) {
                                Text(
                                    if (WeatherThemes.resolve(option, AppearanceSettings.weather) == null)
                                        "No weather source is set up yet, so this shows the Alal theme. The app does not look the weather up or read your location."
                                    else "Follows the weather source you set up.",
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
        SettingsSection("Backdrop") {
            Row(
                Modifier.fillMaxWidth().toggleable(value = animate, role = Role.Switch, onValueChange = { AppearanceSettings.setAnimate(context, it) }),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Animated backdrop", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        if (systemAllowsMotion) "A faint moving sky behind the weather themes. Off shows a still one."
                        else "Your phone is set to remove animations, so the backdrop stays still.",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = animate && systemAllowsMotion, onCheckedChange = null, enabled = systemAllowsMotion)
            }
        }
    }
}
