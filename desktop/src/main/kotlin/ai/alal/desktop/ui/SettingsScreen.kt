package ai.alal.desktop.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import ai.alal.app.core.RustCore
import ai.alal.app.ui.theme.Space
import ai.alal.desktop.AppInfo
import ai.alal.desktop.nativelib.NativeLibs
import ai.alal.desktop.chat.Threads
import ai.alal.desktop.data.AppSettings
import ai.alal.desktop.data.KeyPlace
import ai.alal.desktop.data.ThemeChoice
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    settings: AppSettings,
    keyPlace: KeyPlace,
    update: ((AppSettings) -> AppSettings) -> Unit,
    pickDefaultModel: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(Space.xl),
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Space.xl)
            .padding(bottom = Space.xl)
            .widthIn(max = 620.dp),
    ) {
        SettingsGroup("Appearance") {
            Column(Modifier.selectableGroup()) {
                ThemeChoice.entries.forEach { choice ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(Space.touch)
                            .selectable(
                                selected = choice == settings.theme,
                                onClick = { update { it.copy(theme = choice) } },
                                role = Role.RadioButton,
                            )
                            .padding(horizontal = Space.l),
                    ) {
                        RadioButton(selected = choice == settings.theme, onClick = null)
                        Spacer(Modifier.width(Space.m))
                        Text(choice.label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }

        SettingsGroup("Model") {
            Column(verticalArrangement = Arrangement.spacedBy(Space.l), modifier = Modifier.padding(Space.l)) {
                val logical = Runtime.getRuntime().availableProcessors().coerceIn(1, AppSettings.MAX_THREADS)
                var threads by remember(settings.threads) { mutableStateOf(settings.threads.coerceAtMost(logical).toFloat()) }
                val auto = Threads.forThisComputer().generate
                Column {
                    Text(
                        if (threads.roundToInt() == 0) "Threads: automatic ($auto, one per core)" else "Threads: ${threads.roundToInt()}",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Slider(
                        value = threads,
                        onValueChange = { threads = it },
                        onValueChangeFinished = { update { it.copy(threads = threads.roundToInt()) } },
                        valueRange = 0f..logical.toFloat(),
                        steps = (logical - 1).coerceAtLeast(0),
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                    Text("Context size", style = MaterialTheme.typography.bodyLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                        AppSettings.CONTEXT_CHOICES.forEach { tokens ->
                            FilterChip(
                                selected = tokens == settings.contextTokens,
                                onClick = { update { it.copy(contextTokens = tokens) } },
                                label = { Text("%,d".format(tokens)) },
                            )
                        }
                    }
                    Text(
                        "How many tokens of conversation the model keeps in view. Larger uses more memory. " +
                            "Threads and context size take effect the next time a model is loaded.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                SwitchRow(
                    title = "Use the graphics card for chat",
                    detail = if (NativeLibs.gpuBackend() == null) "This copy of Alal was built without graphics card support."
                    else "Off by default. When on, as much of the model as fits goes to the graphics card (Vulkan) and the rest " +
                        "stays on the processor. If the card cannot be used, the model runs on the processor and the Models " +
                        "screen says why. Takes effect the next time a model is loaded.",
                    checked = settings.useGpu,
                    enabled = NativeLibs.gpuBackend() != null,
                    onChange = { on -> update { it.copy(useGpu = on) } },
                )
                if (NativeLibs.sdGpuLib() != null) {
                    SwitchRow(
                        title = "Use the graphics card for images",
                        detail = "Off by default. Used from the next image on. If the card cannot draw an image, it is drawn on the processor and you are told why.",
                        checked = settings.imagesUseGpu,
                        enabled = true,
                        onChange = { on -> update { it.copy(imagesUseGpu = on) } },
                    )
                }

                var temperature by remember(settings.temperature) { mutableStateOf(settings.temperature) }
                Column {
                    Text("Temperature: ${"%.1f".format(temperature)}", style = MaterialTheme.typography.bodyLarge)
                    Slider(
                        value = temperature,
                        onValueChange = { temperature = (it * 10).roundToInt() / 10f },
                        onValueChangeFinished = { update { it.copy(temperature = temperature) } },
                        valueRange = 0f..2f,
                        steps = 19,
                    )
                    Text(
                        "Lower gives steadier, more predictable replies; higher gives more varied ones.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        SettingsGroup("System prompt") {
            var draft by remember(settings.systemPrompt) { mutableStateOf(settings.systemPrompt) }
            Column(verticalArrangement = Arrangement.spacedBy(Space.m), modifier = Modifier.padding(Space.l)) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it.take(AppSettings.MAX_PROMPT_CHARS) },
                    placeholder = { Text("Instructions the model follows in every conversation. Leave empty for none.") },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    Button(onClick = { update { it.copy(systemPrompt = draft) } }, enabled = draft != settings.systemPrompt) {
                        Text("Save prompt")
                    }
                    TextButton(onClick = { draft = settings.systemPrompt }, enabled = draft != settings.systemPrompt) {
                        Text("Discard changes")
                    }
                }
            }
        }

        SettingsGroup("Default model") {
            Column(verticalArrangement = Arrangement.spacedBy(Space.m), modifier = Modifier.padding(Space.l)) {
                Text(
                    settings.defaultModelPath.ifEmpty { "None. Alal starts without a model." },
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    OutlinedButton(onClick = pickDefaultModel) { Text("Choose a model file") }
                    TextButton(
                        onClick = { update { it.copy(defaultModelPath = "") } },
                        enabled = settings.defaultModelPath.isNotEmpty(),
                    ) { Text("Clear default") }
                }
                Text(
                    "This model is loaded when Alal starts.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        SettingsGroup("Privacy") {
            Text(
                "Alal makes no network connections. Chats and settings are encrypted on this computer. " +
                    when (keyPlace) {
                        KeyPlace.Keyring -> "The key is kept in your desktop keyring."
                        KeyPlace.Passphrase -> "They open with your passphrase, which is not stored anywhere."
                    },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(Space.l),
            )
        }
        SettingsGroup("Engine") {
            Text(
                if (RustCore.available) "Search and text tools run on the built-in Rust core."
                else "The Rust core is not available; search and text tools use their built-in fallback.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(Space.l),
            )
        }
        SettingsGroup("About") {
            Text(
                "${AppInfo.NAME} ${AppInfo.version}",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(Space.l),
            )
        }
    }
}

@Composable
private fun SwitchRow(title: String, detail: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.l)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}
