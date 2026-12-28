@file:OptIn(
    androidx.compose.material3.ExperimentalMaterial3Api::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class
)

package ai.alal.app.ui.settings

import ai.alal.app.inference.DownloadProgress
import ai.alal.app.inference.ModelCatalog
import ai.alal.app.ui.APP_VERSION
import ai.alal.app.ui.CollectedDataEntryCard
import ai.alal.app.ui.EmailAndImportCard
import ai.alal.app.ui.GenerationSettingsDialog
import ai.alal.app.ui.ModelUpdatesRow
import ai.alal.app.ui.NetworkPrivacyCard
import ai.alal.app.ui.SourcesCard
import ai.alal.app.ui.promptbuilder.PromptBuilder
import ai.alal.app.ui.promptbuilder.PromptPreset
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import ai.alal.app.ui.SystemPromptScreen
import ai.alal.app.ui.WriteAccessSection
import ai.alal.app.viewmodel.ChatViewModel
import ai.alal.app.viewmodel.PersonalViewModel
import ai.alal.app.voice.SpeechInput
import ai.alal.app.voice.TtsAvailability
import ai.alal.app.voice.VoiceController
import ai.alal.app.voice.VoiceEngineChoice
import ai.alal.app.voice.neural.NeuralEngineType
import ai.alal.app.voice.neural.VoicePack
import ai.alal.app.voice.neural.VoicePackManager
import ai.alal.app.voice.neural.VoicePacks
import ai.alal.app.voice.neural.VoiceSpeakers
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CardDefaults
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private fun SettingsSystem.icon(): ImageVector = when (this) {
    SettingsSystem.MODEL -> Icons.Outlined.Memory
    SettingsSystem.CHAT -> Icons.Outlined.Psychology
    SettingsSystem.VOICE -> Icons.Outlined.RecordVoiceOver
    SettingsSystem.PHONE -> Icons.Outlined.PhoneAndroid
    SettingsSystem.SUMMARIES -> Icons.Outlined.AutoAwesome
    SettingsSystem.PRIVACY -> Icons.Outlined.Lock
    SettingsSystem.CATALOGUE -> Icons.Outlined.CloudSync
    SettingsSystem.APPEARANCE -> Icons.Outlined.Palette
    SettingsSystem.STORAGE -> Icons.Outlined.Storage
    SettingsSystem.ABOUT -> Icons.Outlined.Info
}

/**
 * The one Settings home: a hub of nine systems, each opening a [SettingsSystemPage] of grouped controls.
 * Shown as a full-screen dialog (the app has no NavHost); back goes system page -> hub -> chat.
 */
@Composable
fun SettingsHubScreen(
    chatViewModel: ChatViewModel,
    personalViewModel: PersonalViewModel,
    voice: VoiceController,
    onClose: () -> Unit,
    onOpenDocuments: () -> Unit,
    onOpenModels: () -> Unit,
    onClearChats: () -> Unit,
    initialPage: String? = null
) {
    var pageName by rememberSaveable { mutableStateOf<String?>(initialPage) }
    val page = pageName?.let { n -> SettingsSystem.values().firstOrNull { it.name == n } }

    // Permissions and system toggles are granted in other screens; re-read on return.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) personalViewModel.refresh()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    Dialog(
        onDismissRequest = { if (page != null) pageName = null else onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.systemBarsPadding().imePadding()) {
                if (page == null) {
                    HubHome(
                        chatViewModel, personalViewModel, voice,
                        onOpen = { pageName = it.name },
                        onClose = onClose
                    )
                } else {
                    SystemPageHost(
                        page, chatViewModel, personalViewModel, voice,
                        onBack = { pageName = null },
                        onOpenDocuments = onOpenDocuments,
                        onOpenModels = onOpenModels,
                        onClearChats = onClearChats
                    )
                }
            }
        }
    }
}

@Composable
private fun HubHome(
    chatViewModel: ChatViewModel,
    personalViewModel: PersonalViewModel,
    voice: VoiceController,
    onOpen: (SettingsSystem) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    val currentModel by chatViewModel.currentModel.collectAsState()
    val gen by chatViewModel.generationSettings.collectAsState()
    val prompt by chatViewModel.systemPromptSettings.collectAsState()
    val sources by personalViewModel.sources.collectAsState()
    val voiceSettings by voice.output.settings.collectAsState()
    val packManager = remember { VoicePackManager(context.applicationContext) }
    val activePack = if (voiceSettings.engine == VoiceEngineChoice.NEURAL) {
        VoicePacks.byId(voiceSettings.packId)?.takeIf { packManager.isInstalled(it) } ?: packManager.installed().firstOrNull()
    } else null

    val themeChoice by ai.alal.app.ui.theme.AppearanceSettings.choice.collectAsState()
    fun status(system: SettingsSystem): String = when (system) {
        SettingsSystem.MODEL -> "${currentModel?.name ?: "No model"} · temp ${"%.1f".format(gen.temperature)}"
        SettingsSystem.CHAT -> if (prompt.isConfigured) "Custom prompt on" else "Default prompt"
        SettingsSystem.VOICE ->
            if (activePack != null) "Natural voice · ${packEngineName(activePack)}" else "System voice"
        SettingsSystem.PHONE ->
            "${sources.contextMode.lowercase().replaceFirstChar { it.uppercase() }} · ${sources.dataBudgetPercent}%"
        SettingsSystem.SUMMARIES -> if (sources.background) "Background on" else "Manual only"
        SettingsSystem.PRIVACY -> "Tor / proxy · HTTPS-only"
        SettingsSystem.CATALOGUE -> if (ModelCatalog.isAutoUpdate(context)) "Auto-update on" else "Auto-update off"
        SettingsSystem.APPEARANCE -> themeChoice.label
        SettingsSystem.STORAGE -> "Chats · data · voice packs"
        SettingsSystem.ABOUT -> APP_VERSION
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = "Close settings") }
            Text("Settings", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text("Search all settings") },
            leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, contentDescription = "Clear search") }
                }
            }
        )
        Spacer(Modifier.height(12.dp))

        if (query.isBlank()) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(SettingsSystem.values().toList()) { system ->
                    // Identical fixed height for every card; grows with font scale so text never clips.
                    val cardHeight = (132f * maxOf(1f, LocalDensity.current.fontScale)).dp
                    OutlinedCard(
                        modifier = Modifier.fillMaxWidth().height(cardHeight).clip(RoundedCornerShape(16.dp)).clickable { onOpen(system) },
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.15f))
                    ) {
                        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Icon(system.icon(), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
                                Spacer(Modifier.weight(1f))
                                Text(
                                    "${SettingsRegistry.countFor(system)}",
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                system.title,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                status(system),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        } else {
            val results = remember(query) { SettingsSearch.search(query) }
            if (results.isEmpty()) {
                Text("No settings match \"$query\".", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
                    items(results.size) { i ->
                        val entry = results[i]
                        OutlinedCard(
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onOpen(entry.system) },
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.15f))
                        ) {
                            Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(entry.system.icon(), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(entry.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "${entry.system.title} · ${entry.description}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A system page: back arrow + title, then grouped sections. Set [scroll] false when content scrolls itself. */
@Composable
fun SettingsSystemPage(
    title: String,
    onBack: () -> Unit,
    scroll: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, contentDescription = "Back to settings") }
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
        val body = if (scroll) Modifier.fillMaxWidth().verticalScroll(rememberScrollState()) else Modifier.fillMaxWidth().weight(1f)
        Column(
            body.padding(horizontal = 16.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content
        )
    }
}

@Composable
fun SettingsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = 8.dp)
        )
        content()
    }
}

@Composable
fun SettingsToggleRow(label: String, description: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(description, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(checkedTrackColor = MaterialTheme.colorScheme.primary)
        )
    }
}

@Composable
fun SettingsInfoRow(label: String, description: String) {
    Column(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text(description, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun SettingsActionRow(label: String, description: String, actionLabel: String, destructive: Boolean = false, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(description, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = onClick) {
            Text(actionLabel, color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        }
    }
}

private fun packEngineName(p: VoicePack) = p.engine.label

@Composable
private fun SystemPageHost(
    system: SettingsSystem,
    chatViewModel: ChatViewModel,
    personalViewModel: PersonalViewModel,
    voice: VoiceController,
    onBack: () -> Unit,
    onOpenDocuments: () -> Unit,
    onOpenModels: () -> Unit,
    onClearChats: () -> Unit
) {
    when (system) {
        SettingsSystem.MODEL -> ModelPage(chatViewModel, onBack, onOpenModels)
        SettingsSystem.CHAT -> ChatPage(chatViewModel, onBack, onOpenDocuments)
        SettingsSystem.VOICE -> VoicePage(voice, onBack)
        SettingsSystem.PHONE -> PhonePage(personalViewModel, onBack)
        SettingsSystem.SUMMARIES -> SummariesSettingsPage(personalViewModel, onBack)
        SettingsSystem.PRIVACY -> SettingsSystemPage("Privacy & network", onBack) {
            SettingsSection("Network") { NetworkPrivacyCard() }
            SettingsSection("On-device processing") {
                SettingsInfoRow(
                    "Nothing is uploaded unless you choose to",
                    "Chats and collected phone data stay on this phone, in encrypted storage. Only chats where you switch a cloud model on are sent out."
                )
            }
            SettingsSection("Cloud models (optional)") { CloudModelsSection(chatViewModel) }
        }
        SettingsSystem.CATALOGUE -> SettingsSystemPage("Models & catalogue", onBack) {
            SettingsSection("Model list") { ModelUpdatesRow(chatViewModel) }
            SettingsSection("Models") {
                SettingsActionRow("Browse and download models", "Open the model hub to download or load a model", "Open", onClick = onOpenModels)
            }
        }
        SettingsSystem.APPEARANCE -> AppearancePage(onBack)
        SettingsSystem.STORAGE -> StoragePage(personalViewModel, onBack, onClearChats)
        SettingsSystem.ABOUT -> SettingsSystemPage("About", onBack) {
            SettingsSection("App") { SettingsInfoRow("Version", APP_VERSION) }
            SettingsSection("Diagnostics") {
                val ctx = androidx.compose.ui.platform.LocalContext.current
                val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
                val events = remember {
                    ai.alal.app.inference.ModelLoadLog.attach(ai.alal.app.data.SecurityUtils.getEncryptedPrefs(ctx))
                    ai.alal.app.inference.ModelLoadLog.snapshot().asReversed()
                }
                Text("Last ${ai.alal.app.inference.ModelLoadLog.MAX} model-load events (no chat or personal data).", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (events.isEmpty()) Text("No model loads recorded yet.", style = MaterialTheme.typography.bodyMedium)
                events.forEach {
                    Text(
                        ai.alal.app.inference.ModelLoadLog.line(it),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (it.ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error
                    )
                }
                OutlinedButton(onClick = {
                    val header = "Alal $APP_VERSION | Android SDK ${android.os.Build.VERSION.SDK_INT} | ABI ${android.os.Build.SUPPORTED_ABIS.firstOrNull()}"
                    clipboard.setText(androidx.compose.ui.text.AnnotatedString(ai.alal.app.inference.ModelLoadLog.report(header)))
                }) { Text("Copy diagnostics") }
            }
            SettingsSection("Open-source licences") {
                SettingsInfoRow("sherpa-onnx", "Apache-2.0 — on-device neural speech engine")
                SettingsInfoRow("Kokoro", "Apache-2.0 — natural voice model")
                SettingsInfoRow("Piper voices", "Licences vary per voice; see each voice's model card")
            }
        }
    }
}

@Composable
private fun ModelPage(chatViewModel: ChatViewModel, onBack: () -> Unit, onOpenModels: () -> Unit) {
    val currentModel by chatViewModel.currentModel.collectAsState()
    val gen by chatViewModel.generationSettings.collectAsState()
    var editing by remember { mutableStateOf(false) }
    if (editing) {
        GenerationSettingsDialog(
            settings = gen,
            onDismiss = { editing = false },
            onSave = { chatViewModel.updateGenerationSettings(it); editing = false }
        )
    }
    SettingsSystemPage("Model & generation", onBack) {
        SettingsSection("Loaded model") {
            SettingsActionRow("Loaded model", currentModel?.name ?: "No model loaded", "Change", onClick = onOpenModels)
        }
        SettingsSection("Processor") {
            val useGpu by chatViewModel.useGpu.collectAsState()
            val gpuInUse by chatViewModel.gpuInUse.collectAsState()
            val cpuReason by chatViewModel.cpuReason.collectAsState()
            SettingsToggleRow(
                "Always use the graphics chip",
                "Off: each model runs where it is fastest, which on tested phones is the main processor. On: every model goes on the graphics chip, with the main processor as the fallback.",
                checked = useGpu,
                onChange = { chatViewModel.setUseGpu(it) }
            )
            SettingsInfoRow(
                "Running on",
                when {
                    currentModel == null -> "No model loaded"
                    gpuInUse != null -> "Graphics chip: $gpuInUse"
                    else -> "Main processor" + (cpuReason?.let { ". $it" } ?: "")
                }
            )
        }
        SettingsSection("Generation") {
            SettingsInfoRow("Temperature", "%.1f — higher is more creative".format(gen.temperature))
            SettingsInfoRow("Top P", "%.2f".format(gen.topP))
            SettingsInfoRow("Max tokens", "${gen.maxTokens}")
            SettingsInfoRow("Thinking mode", if (gen.enableThinking) "On — reasoning models think first" else "Off")
            OutlinedButton(onClick = { editing = true }) { Text("Edit generation parameters") }
        }
        SettingsSection("Context window") {
            val ctx = androidx.compose.ui.platform.LocalContext.current
            val modelDefault = currentModel?.contextSize ?: 4096
            val trained = currentModel?.trainedContext ?: 0
            val totalRam = remember {
                val mi = android.app.ActivityManager.MemoryInfo()
                (ctx.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(mi)
                mi.totalMem
            }
            val options = ai.alal.app.data.ContextWindow.options(trained)
            val effective = ai.alal.app.data.ContextWindow.effective(gen.contextWindow, modelDefault, trained, totalRam)
            var idx by remember(effective, options) {
                mutableStateOf(options.indexOf(ai.alal.app.data.ContextWindow.snap(effective, options)).coerceAtLeast(0).toFloat())
            }
            val chosen = options[idx.toInt().coerceIn(0, options.lastIndex)]
            Text("Context window: $chosen tokens", style = MaterialTheme.typography.bodyMedium)
            androidx.compose.material3.Slider(
                value = idx,
                onValueChange = { idx = it.toInt().toFloat() },
                onValueChangeFinished = {
                    val v = options[idx.toInt().coerceIn(0, options.lastIndex)]
                    chatViewModel.updateGenerationSettings(gen.copy(contextWindow = v))
                },
                valueRange = 0f..options.lastIndex.toFloat(),
                steps = (options.size - 2).coerceAtLeast(0)
            )
            if (trained > 0) {
                Text("Model trained up to $trained tokens.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (ai.alal.app.data.ContextWindow.kvExceedsRamShare(chosen, totalRam)) {
                Text(
                    "Warning: the KV cache (~${ai.alal.app.data.ContextWindow.kvBytes(chosen) / (1024 * 1024)} MB) is over 25% of this device's RAM. The model may fail to load.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Text("Model reloads to apply.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun ChatPage(chatViewModel: ChatViewModel, onBack: () -> Unit, onOpenDocuments: () -> Unit) {
    val saved by chatViewModel.systemPromptSettings.collectAsState()
    SettingsSystemPage("Chat & prompts", onBack, scroll = false) {
        SettingsActionRow("Documents", "Files attached to your chats", "Open", onClick = onOpenDocuments)
        SettingsSection("Prompt builder presets") { PromptBuilderPresets() }
        SettingsSection("System prompt") {}
        Box(Modifier.weight(1f).fillMaxWidth()) {
            SystemPromptScreen(
                savedSettings = saved,
                onSave = chatViewModel::updateSystemPromptSettings,
                onReset = chatViewModel::resetSystemPromptSettings
            )
        }
    }
}

@Composable
private fun VoicePage(voice: VoiceController, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val manager = remember { VoicePackManager(context.applicationContext) }
    var refresh by remember { mutableStateOf(0) }
    val installed = remember(refresh) { manager.installed() }
    val voiceInputOn by voice.prefs.voiceInputEnabled.collectAsState()
    val autoReadOn by voice.prefs.autoRead.collectAsState()
    val speechRate by voice.prefs.speechRate.collectAsState()
    val availability by voice.output.availability.collectAsState()
    val vs by voice.output.settings.collectAsState()
    val activeVoice by voice.output.activeVoice.collectAsState()
    val neuralError by voice.output.neuralError.collectAsState()
    var progress by remember { mutableStateOf<Map<String, DownloadProgress>>(emptyMap()) }
    var jobs by remember { mutableStateOf<Map<String, Job>>(emptyMap()) }
    var error by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<VoicePack?>(null) }

    fun install(pack: VoicePack) {
        error = null
        val job = scope.launch {
            try {
                manager.install(pack).collect { progress = progress + (pack.id to it) }
                // Neural becomes the default engine as soon as a pack is installed.
                voice.output.updateSettings { it.copy(engine = VoiceEngineChoice.NEURAL, packId = pack.id, speakerId = 0) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Download failed"
            } finally {
                progress = progress - pack.id
                jobs = jobs - pack.id
                refresh++
            }
        }
        jobs = jobs + (pack.id to job)
    }

    deleting?.let { pack ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete voice pack?") },
            text = { Text("${pack.displayName} (~${pack.approxSizeMb} MB) will be removed from this phone. You can download it again later.") },
            confirmButton = {
                TextButton(onClick = {
                    manager.delete(pack)
                    voice.output.refreshAvailability()
                    refresh++
                    deleting = null
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } }
        )
    }

    SettingsSystemPage("Voice", onBack) {
        SettingsSection("Input (on-device only)") {
            SettingsToggleRow(
                "Voice input", "Dictate messages with the on-device recognizer",
                checked = voiceInputOn && SpeechInput.isSupported, enabled = SpeechInput.isSupported,
                onChange = { voice.prefs.setVoiceInputEnabled(it) }
            )
            if (!SpeechInput.isSupported) {
                Text(SpeechInput.UNSUPPORTED_MESSAGE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        ConversationSettingsSection(voice)
        SettingsSection("Read aloud") {
            SettingsToggleRow(
                "Read replies aloud", "Speak each reply as it is written",
                checked = autoReadOn, enabled = availability == TtsAvailability.Ready,
                onChange = { voice.prefs.setAutoRead(it) }
            )
            (availability as? TtsAvailability.Unavailable)?.let {
                Text(it.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("Speech rate: ${"%.1f".format(speechRate)}x", style = MaterialTheme.typography.bodyMedium)
            Slider(value = speechRate, onValueChange = { voice.prefs.setSpeechRate(it); voice.output.updateSettings { s -> s.copy(speed = it) } }, valueRange = 0.5f..2.0f)
            Text("Speaking with: $activeVoice", style = MaterialTheme.typography.bodyMedium)
            neuralError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
        SettingsSection("Voice picker") {
            Text("Natural voices need a downloaded voice pack; otherwise the system voice is used.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (installed.isEmpty()) {
                val rec = VoicePacks.all.firstOrNull { it.recommended }
                if (rec != null) {
                    Text("Recommended: ${rec.displayName} (~${rec.approxSizeMb} MB). ${rec.note}", style = MaterialTheme.typography.bodyMedium)
                    if (progress[rec.id] == null) {
                        Button(onClick = { install(rec) }, colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)) {
                            Text("Download ${rec.displayName} (~${rec.approxSizeMb} MB)")
                        }
                    } else {
                        LinearProgressIndicator(progress = progress[rec.id]!!.progress, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = vs.engine == VoiceEngineChoice.NEURAL,
                    onClick = { voice.output.updateSettings { it.copy(engine = VoiceEngineChoice.NEURAL) } },
                    label = { Text("Natural (neural)") }
                )
                FilterChip(
                    selected = vs.engine == VoiceEngineChoice.SYSTEM,
                    onClick = { voice.output.updateSettings { it.copy(engine = VoiceEngineChoice.SYSTEM) } },
                    label = { Text("System voice") }
                )
            }
            if (vs.engine == VoiceEngineChoice.NEURAL && installed.isNotEmpty()) {
                val chosen = VoicePacks.byId(vs.packId)?.takeIf { it in installed } ?: installed.first()
                Text("Voice pack", style = MaterialTheme.typography.bodyMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    installed.forEach { p ->
                        FilterChip(
                            selected = p.id == chosen.id,
                            onClick = { voice.output.updateSettings { it.copy(packId = p.id, speakerId = 0) } },
                            label = { Text(p.displayName) }
                        )
                    }
                }
                Text("Voices in ${chosen.displayName}", style = MaterialTheme.typography.bodyMedium)
                val speakers = remember(chosen.id, refresh) { VoiceSpeakers.forPack(chosen, manager.packDir(chosen)) }
                val speakingId by voice.output.speakingMessageId.collectAsState()
                speakers.forEach { sp ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            // No pack chosen yet means this one is in use: show its voice as selected.
                            selected = (vs.packId == null || vs.packId == chosen.id) && vs.speakerId == sp.id,
                            onClick = { voice.output.updateSettings { it.copy(engine = VoiceEngineChoice.NEURAL, packId = chosen.id, speakerId = sp.id) } }
                        )
                        Column(Modifier.weight(1f)) {
                            Text(sp.name, style = MaterialTheme.typography.bodyMedium)
                            if (sp.tag.isNotEmpty()) Text(sp.tag, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        val playing = speakingId == "preview:${chosen.id}:${sp.id}"
                        TextButton(onClick = { if (playing) voice.output.stop() else voice.output.preview(chosen, sp.id, sp.name) }) {
                            Text(if (playing) "■ Stop" else "▶ Preview")
                        }
                    }
                }
            }
        }
        SettingsSection("Voice packs") {
            Text("Downloads use your Network privacy settings and are checksum-verified.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            VoicePacks.offered(installed).forEach { pack ->
                val isInstalled = pack in installed
                val p = progress[pack.id]
                Column(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(pack.displayName, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${packEngineName(pack)} · ${pack.language} · ~${pack.approxSizeMb} MB",
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (pack.note.isNotEmpty()) Text(pack.note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (pack.license.isNotEmpty()) Text("Voice data: ${pack.license}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        when {
                            p != null -> TextButton(onClick = { jobs[pack.id]?.cancel() }) { Text("Cancel") }
                            isInstalled -> TextButton(onClick = { deleting = pack }) {
                                Text("Delete", color = MaterialTheme.colorScheme.error)
                            }
                            !pack.downloadable -> Text("Unavailable", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            else -> Button(onClick = { install(pack) }, colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)) {
                                Text("Download")
                            }
                        }
                    }
                    if (p != null) {
                        LinearProgressIndicator(progress = p.progress, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                        Text(p.status, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun PhonePage(vm: PersonalViewModel, onBack: () -> Unit) {
    val sources by vm.sources.collectAsState()
    val counts by vm.counts.collectAsState()
    SettingsSystemPage("Phone data", onBack) {
        SettingsSection("Collection sources") { SourcesCard(sources, counts.associate { it.source to it.count }, vm) }
        SettingsSection("Collected data") { CollectedDataEntryCard() }
        SettingsSection("Email, context mode & budget") { EmailAndImportCard(vm, sources) }
        SettingsSection("Write access") { WriteAccessSection(vm, sources) }
    }
}

/** Presets saved from the prompt builder (prompt_builder prefs, key "presets"): rename or delete. */
@Composable
private fun PromptBuilderPresets() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("prompt_builder", android.content.Context.MODE_PRIVATE) }
    var presets by remember { mutableStateOf(PromptBuilder.decodePresets(prefs.getString("presets", null))) }
    var renaming by remember { mutableStateOf<PromptPreset?>(null) }
    var deleting by remember { mutableStateOf<PromptPreset?>(null) }
    fun save(list: List<PromptPreset>) {
        prefs.edit().putString("presets", PromptBuilder.encodePresets(list)).apply()
        presets = list
    }
    if (presets.isEmpty()) {
        SettingsInfoRow("Prompt builder presets", "None yet. Save one from the prompt builder button in the chat composer.")
    }
    presets.forEach { p ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(p.name, style = MaterialTheme.typography.bodyMedium)
                Text("${p.blockIds.size} blocks", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = { renaming = p }) { Icon(Icons.Outlined.Edit, contentDescription = "Rename preset ${p.name}") }
            IconButton(onClick = { deleting = p }) { Icon(Icons.Outlined.Delete, contentDescription = "Delete preset ${p.name}") }
        }
    }
    renaming?.let { target ->
        var name by remember(target) { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Rename preset") },
            text = { OutlinedTextField(value = name, onValueChange = { name = it.take(40) }, singleLine = true, label = { Text("Name") }) },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    save(presets.map { if (it == target) it.copy(name = name.trim()) else it })
                    renaming = null
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } }
        )
    }
    deleting?.let { target ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete preset?") },
            text = { Text("\"${target.name}\" will be removed from the prompt builder.") },
            confirmButton = { TextButton(onClick = { save(presets.filter { it != target }); deleting = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun StoragePage(vm: PersonalViewModel, onBack: () -> Unit, onClearChats: () -> Unit) {
    val context = LocalContext.current
    var erase by remember { mutableStateOf(false) }
    val packs = remember { VoicePackManager(context.applicationContext).installed() }
    if (erase) {
        AlertDialog(
            onDismissRequest = { erase = false },
            title = { Text("Erase collected data?") },
            text = { Text("Deletes every collected message, call, notification, document, usage, health, location and screen record, plus all summaries and to-dos. Your chats are not affected.") },
            confirmButton = {
                TextButton(onClick = { vm.eraseAll(); erase = false }) { Text("Erase", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { erase = false }) { Text("Cancel") } }
        )
    }
    SettingsSystemPage("Storage", onBack) {
        SettingsSection("Chats") {
            SettingsActionRow("Clear all chats", "Deletes every chat session. Downloaded models are kept.", "Clear", destructive = true, onClick = onClearChats)
        }
        SettingsSection("Collected data") {
            SettingsActionRow("Erase collected data", "Deletes phone data, summaries and to-dos. Chats, mail accounts and settings are kept.", "Erase", destructive = true, onClick = { erase = true })
        }
        SettingsSection("Voice packs") {
            SettingsInfoRow(
                "Voice pack storage",
                if (packs.isEmpty()) "None downloaded" else "${packs.size} downloaded (~${packs.sumOf { it.approxSizeMb }} MB) — delete them in Voice"
            )
        }
    }
}
