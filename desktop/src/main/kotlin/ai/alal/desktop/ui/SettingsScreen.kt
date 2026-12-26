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
import ai.alal.app.cloud.CloudProviders
import ai.alal.app.core.RustCore
import ai.alal.app.ui.theme.Space
import ai.alal.desktop.AppInfo
import ai.alal.desktop.nativelib.NativeLibs
import ai.alal.desktop.chat.Threads
import ai.alal.desktop.data.AppSettings
import ai.alal.desktop.data.KeyPlace
import ai.alal.desktop.data.ThemeChoice
import ai.alal.desktop.net.NetFeature
import ai.alal.desktop.net.NetRoute
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    settings: AppSettings,
    keyPlace: KeyPlace,
    update: ((AppSettings) -> AppSettings) -> Unit,
    pickDefaultModel: () -> Unit,
    /** Asks the chosen proxy whether it answers. */
    testProxy: suspend () -> Boolean,
    session: Session,
) {
    ConfirmCloud(session.cloudUi) { update { it.copy(cloudEnabled = true) } }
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

        SettingsGroup("Network") {
            Column(verticalArrangement = Arrangement.spacedBy(Space.m), modifier = Modifier.padding(Space.l)) {
                SwitchRow(
                    "Allow network",
                    "Off by default. While it is off, Alal makes no connections at all. " +
                        "While it is on, Alal connects only when you start one of the things listed below.",
                    checked = settings.networkAllowed, enabled = true,
                ) { on -> update { it.copy(networkAllowed = on) } }

                val online = settings.networkAllowed
                SwitchRow(
                    "Cloud models",
                    "Off by default. Lets a chat you choose be answered by a service such as ${CloudProviders.all.first().name}, with your own key. " +
                        "That chat then leaves this computer.",
                    checked = settings.cloudEnabled, enabled = online,
                ) { on -> if (on) session.cloudUi.confirmingOn = true else update { it.copy(cloudEnabled = false) } }
                SwitchRow(
                    "Web search",
                    "Off by default. Lets a chat, or the agent after asking you, look something up with DuckDuckGo and read the pages it finds. " +
                        "Questions about your own mail and documents are not sent.",
                    checked = settings.webSearchEnabled, enabled = online,
                ) { on -> update { it.copy(webSearchEnabled = on) } }
                SwitchRow(
                    "Email",
                    "Off by default. Reads new mail from accounts you add on the Email screen, when you ask. Nothing on the server is changed.",
                    checked = settings.emailEnabled, enabled = online,
                ) { on -> update { it.copy(emailEnabled = on) } }

                Text("Route", style = MaterialTheme.typography.titleSmall)
                Column(Modifier.selectableGroup()) {
                    ROUTES.forEach { (mode, label) ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(Space.touch)
                                .selectable(
                                    selected = mode == settings.proxyMode,
                                    onClick = { update { it.copy(proxyMode = mode) } },
                                    role = Role.RadioButton,
                                ),
                        ) {
                            RadioButton(selected = mode == settings.proxyMode, onClick = null)
                            Spacer(Modifier.width(Space.m))
                            Text(label, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
                if (settings.proxyMode == NetRoute.SOCKS) ProxyFields(settings, update)
                if (settings.proxyMode != NetRoute.OFF) {
                    val scope = rememberCoroutineScope()
                    var testing by remember { mutableStateOf(false) }
                    var result by remember(settings.networkAllowed, settings.proxyMode, settings.proxyHost, settings.proxyPort) { mutableStateOf<Boolean?>(null) }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                        OutlinedButton(
                            onClick = {
                                testing = true
                                result = null
                                scope.launch {
                                    result = testProxy()
                                    testing = false
                                }
                            },
                            enabled = settings.networkAllowed && !testing,
                        ) { Text("Test connection") }
                        Text(
                            when {
                                !settings.networkAllowed -> "Turn on “Allow network” to test."
                                testing -> "Testing"
                                result == true -> "Reachable"
                                result == false -> "Not reachable"
                                else -> "Asks the proxy only; no site is contacted."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (result == false && !testing) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        "Everything goes through the proxy, and the proxy looks host names up, not this computer. " +
                            "If the proxy cannot be reached, nothing is sent: Alal never falls back to a direct connection.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Text("What may connect, and where", style = MaterialTheme.typography.titleSmall)
                NetFeature.entries.forEach { feature ->
                    Text(
                        feature.label + (if (feature.optIn) " (own switch)" else "") + ": " + (feature.hosts + listOfNotNull(feature.also)).joinToString(", "),
                        style = MaterialTheme.typography.bodyMedium)
                }
                Text(
                    "Each starts only when you choose it, always encrypted (HTTPS, or TLS for mail). Those sites pass a download on to their own file servers. " +
                        "Alal sends no usage data, does not check for new versions of itself, and adds nothing to a request that identifies you or this computer.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (settings.networkAllowed && settings.cloudEnabled) {
            SettingsGroup("Cloud models") { CloudSection(session) }
        }

        SettingsGroup("Privacy") {
            Text(
                (if (settings.networkAllowed) "Alal connects only for what the Network section lists, when you start it. "
                else "The network is off: Alal makes no network connections. ") +
                    "Chats and settings are encrypted on this computer. " +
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

private val ROUTES = listOf(
    NetRoute.OFF to "Direct. Sites see this computer's address.",
    NetRoute.TOR to "Tor on this computer (${NetRoute.TOR_HOST}:${NetRoute.TOR_PORT})",
    NetRoute.SOCKS to "A SOCKS5 proxy you name",
)

@Composable
private fun ProxyFields(settings: AppSettings, update: ((AppSettings) -> AppSettings) -> Unit) {
    var host by remember(settings.proxyHost) { mutableStateOf(settings.proxyHost) }
    var port by remember(settings.proxyPort) { mutableStateOf(settings.proxyPort.toString()) }
    val number = port.trim().toIntOrNull()?.takeIf { it in 1..65535 }
    val changed = host.trim() != settings.proxyHost || number != settings.proxyPort
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        OutlinedTextField(host, { host = it.take(253) }, label = { Text("Proxy host") }, singleLine = true, modifier = Modifier.weight(1f))
        OutlinedTextField(
            port, { port = it.filter(Char::isDigit).take(5) }, label = { Text("Port") }, singleLine = true, isError = number == null,
            supportingText = if (number == null) ({ Text("1 to 65535") }) else null,
            modifier = Modifier.width(120.dp),
        )
        OutlinedButton(
            onClick = { number?.let { p -> update { it.copy(proxyHost = host.trim(), proxyPort = p) } } },
            enabled = changed && number != null && host.isNotBlank(),
        ) { Text("Save proxy") }
    }
}

@Composable
internal fun SwitchRow(title: String, detail: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.l)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}
