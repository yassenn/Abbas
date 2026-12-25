package ai.alal.app.ui

import ai.alal.app.ui.theme.warning

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import ai.alal.app.ui.theme.Space
import ai.alal.app.ui.theme.hairline
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import ai.alal.app.BuildConfig
import ai.alal.app.data.ModelConfig
import ai.alal.app.repository.IngestedDocument
import ai.alal.app.viewmodel.ChatMessage
import ai.alal.app.viewmodel.ChatUiState
import ai.alal.app.viewmodel.ChatViewModel
import ai.alal.app.viewmodel.PersonalViewModel
import ai.alal.app.viewmodel.ImageViewModel
import ai.alal.app.personal.PhoneAction
import ai.alal.app.personal.PhoneActionParser
import com.halilibo.richtext.markdown.Markdown
import com.halilibo.richtext.ui.material3.Material3RichText
import kotlinx.coroutines.launch
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.core.content.ContextCompat
import ai.alal.app.voice.LocalVoice
import ai.alal.app.voice.MicButton
import ai.alal.app.voice.SpeakerButton
import ai.alal.app.voice.SpeechInput
import ai.alal.app.voice.SpeechInputState
import ai.alal.app.voice.SpeechText
import ai.alal.app.voice.TtsAvailability
import ai.alal.app.voice.VoiceAutoRead
import ai.alal.app.voice.conversation.ConversationScreen
import ai.alal.app.voice.VoiceController
import ai.alal.app.voice.rememberVoice

const val APP_VERSION = "v${BuildConfig.VERSION_NAME}"

private enum class AppTab { CHAT, HUB, IMAGES, DIGEST, DOCS, PROMPTS }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    /** Set when a scheduled task's notification was tapped: -1 opens Agent Tasks, an id opens that run. */
    openAgentTask: Long? = null,
    onAgentTaskOpened: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsState()
    val sessions by viewModel.sessions.collectAsState()
    val currentSessionId by viewModel.currentSessionId.collectAsState()
    val chatsWithoutMemory by viewModel.chatsWithoutMemory.collectAsState()
    val currentModel by viewModel.currentModel.collectAsState()
    val isWebSearchEnabled by viewModel.isWebSearchEnabled.collectAsState()
    val cloudAvailable by viewModel.cloudAvailable.collectAsState()
    val cloudLabel by viewModel.cloudLabel.collectAsState()
    val generationSettings by viewModel.generationSettings.collectAsState()
    val documents by viewModel.documents.collectAsState()
    val attachedDocuments by viewModel.attachedDocuments.collectAsState()
    val systemPromptSettings by viewModel.systemPromptSettings.collectAsState()

    var currentTab by rememberSaveable { mutableStateOf(AppTab.CHAT) }
    var settingsPage by remember { mutableStateOf<String?>(null) }
    var showAddCustomModel by remember { mutableStateOf(false) }
    var showClearChats by remember { mutableStateOf(false) }
    var showDocumentPicker by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showGenerationSettings by remember { mutableStateOf(false) }
    var showAgentTasks by rememberSaveable { mutableStateOf(false) }

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val voice = rememberVoice()
    var showConversation by remember { mutableStateOf(false) }

    val filePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { viewModel.ingestDocument(it) }
    }

    // .gguf has no registered MIME type, so accept anything; the importer checks the GGUF header.
    val modelFileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { viewModel.importModelFile(it) }
    }

    // Observe transient errors
    LaunchedEffect(viewModel.errors) {
        viewModel.errors.collect { error ->
            snackbarHostState.showSnackbar(
                message = error,
                duration = SnackbarDuration.Long
            )
        }
    }

    if (showAddCustomModel) {
        AddCustomModelDialog(
            onDismiss = { showAddCustomModel = false },
            onAdd = { model ->
                viewModel.addCustomModel(model)
                showAddCustomModel = false
            }
        )
    }

    if (showDocumentPicker) {
        DocumentPickerDialog(
            documents = documents,
            currentSessionId = currentSessionId,
            onDismiss = { showDocumentPicker = false },
            onPick = { ids ->
                viewModel.attachExistingDocuments(ids)
                showDocumentPicker = false
            }
        )
    }

    if (showClearChats) {
        AlertDialog(
            onDismissRequest = { showClearChats = false },
            title = { Text("Clear all chats?") },
            text = {
                Text(
                    "All chat sessions and their messages will be permanently deleted. " +
                        "This cannot be undone. Downloaded models are not affected."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.clearAllChats()
                        showClearChats = false
                    }
                ) { Text("Clear", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showClearChats = false }) { Text("Cancel") }
            }
        )
    }

    if (showGenerationSettings) {
        GenerationSettingsDialog(
            settings = viewModel.generationSettings.collectAsState().value,
            onDismiss = { showGenerationSettings = false },
            onSave = { settings ->
                viewModel.updateGenerationSettings(settings)
                showGenerationSettings = false
            }
        )
    }

    if (showSettings) {
        ai.alal.app.ui.settings.SettingsHubScreen(
            chatViewModel = viewModel,
            personalViewModel = androidx.lifecycle.viewmodel.compose.viewModel<PersonalViewModel>(),
            voice = voice,
            onClose = { showSettings = false; settingsPage = null },
            initialPage = settingsPage,
            onOpenDocuments = {
                currentTab = AppTab.DOCS
                showSettings = false
            },
            onOpenModels = {
                currentTab = AppTab.HUB
                showSettings = false
            },
            onClearChats = { showClearChats = true }
        )
    }

    var agentTaskToOpen by remember { mutableStateOf<Long?>(null) }
    var showProjects by remember { mutableStateOf(false) }
    var projectToOpen by remember { mutableStateOf<Long?>(null) }
    var showLibrary by remember { mutableStateOf(false) }
    var showSearch by remember { mutableStateOf(false) }
    var agentPaneToOpen by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(openAgentTask) {
        if (openAgentTask != null) {
            agentTaskToOpen = openAgentTask
            showAgentTasks = true
            onAgentTaskOpened()
        }
    }
    if (showAgentTasks) {
        AgentTaskScreen(
            onClose = { showAgentTasks = false; agentTaskToOpen = null; agentPaneToOpen = null },
            openTaskId = agentTaskToOpen, openPane = agentPaneToOpen
        )
    }

    if (showLibrary) {
        LibraryScreen(onClose = { showLibrary = false })
    }

    if (showSearch) {
        SearchScreen(
            onClose = { showSearch = false },
            onOpen = { r ->
                showSearch = false
                when (r.type) {
                    ai.alal.app.search.SearchType.CHAT -> { viewModel.selectSession(r.ref); currentTab = AppTab.CHAT }
                    ai.alal.app.search.SearchType.TASK -> { agentTaskToOpen = r.ref.toLongOrNull(); showAgentTasks = true }
                    ai.alal.app.search.SearchType.MEMORY -> { agentPaneToOpen = "memory"; showAgentTasks = true }
                    ai.alal.app.search.SearchType.LIBRARY -> showLibrary = true
                    ai.alal.app.search.SearchType.PROJECT -> { projectToOpen = r.ref.toLongOrNull(); showProjects = true }
                }
            }
        )
    }

    if (showProjects) {
        ProjectsScreen(
            onClose = { showProjects = false; projectToOpen = null },
            onOpenChat = { id ->
                viewModel.selectSession(id); currentTab = AppTab.CHAT
                showProjects = false; projectToOpen = null
            },
            onNewChat = { projectId ->
                viewModel.newChatInProject(projectId); currentTab = AppTab.CHAT
                showProjects = false; projectToOpen = null
            },
            onOpenTask = { taskId ->
                agentTaskToOpen = taskId; showAgentTasks = true
                showProjects = false; projectToOpen = null
            },
            openProjectId = projectToOpen
        )
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(
                modifier = Modifier.width(300.dp),
                drawerContainerColor = MaterialTheme.colorScheme.surface
            ) {
                val drawerItemColors = NavigationDrawerItemDefaults.colors(
                    selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f),
                    selectedTextColor = MaterialTheme.colorScheme.primary,
                    selectedIconColor = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(12.dp))

                NavigationDrawerItem(
                    label = { Text("Chat") },
                    selected = currentTab == AppTab.CHAT,
                    onClick = {
                        currentTab = AppTab.CHAT
                        scope.launch { drawerState.close() }
                    },
                    icon = {
                        Icon(
                            if (currentTab == AppTab.CHAT) Icons.Filled.Chat else Icons.Outlined.Chat,
                            contentDescription = null
                        )
                    },
                    modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding),
                    colors = drawerItemColors
                )
                NavigationDrawerItem(
                    label = { Text("AI Hub") },
                    selected = currentTab == AppTab.HUB,
                    onClick = {
                        currentTab = AppTab.HUB
                        scope.launch { drawerState.close() }
                    },
                    icon = {
                        BadgedBox(badge = { DownloadBadge(viewModel) }) {
                            Icon(
                                if (currentTab == AppTab.HUB) Icons.Filled.CloudDownload else Icons.Outlined.CloudDownload,
                                contentDescription = null
                            )
                        }
                    },
                    modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding),
                    colors = drawerItemColors
                )
                NavigationDrawerItem(
                    label = { Text("Images") },
                    selected = currentTab == AppTab.IMAGES,
                    onClick = {
                        currentTab = AppTab.IMAGES
                        scope.launch { drawerState.close() }
                    },
                    icon = {
                        Icon(
                            if (currentTab == AppTab.IMAGES) Icons.Filled.Brush else Icons.Outlined.Brush,
                            contentDescription = null
                        )
                    },
                    modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding),
                    colors = drawerItemColors
                )
                NavigationDrawerItem(
                    label = { Text("Summaries & To-dos") },
                    selected = currentTab == AppTab.DIGEST,
                    onClick = {
                        currentTab = AppTab.DIGEST
                        scope.launch { drawerState.close() }
                    },
                    icon = {
                        Icon(
                            if (currentTab == AppTab.DIGEST) Icons.Filled.AutoAwesome else Icons.Outlined.AutoAwesome,
                            contentDescription = null
                        )
                    },
                    modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding),
                    colors = drawerItemColors
                )
                Divider(modifier = Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outline.copy(alpha = 0.1f))

                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Outlined.History, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        "Chat History",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
                Divider(modifier = Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outline.copy(alpha = 0.1f))


                NavigationDrawerItem(
                    label = { Text("New Chat") },
                    selected = currentSessionId == null,
                    onClick = {
                        viewModel.newChat()
                        scope.launch { drawerState.close() }
                    },
                    icon = { Icon(Icons.Outlined.Add, contentDescription = null) },
                    modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding),
                    colors = NavigationDrawerItemDefaults.colors(
                        selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f),
                        selectedTextColor = MaterialTheme.colorScheme.primary,
                        selectedIconColor = MaterialTheme.colorScheme.primary
                    )
                )

                Spacer(Modifier.height(8.dp))

                LazyColumn(
                    modifier = Modifier.weight(1f)
                ) {
                    items(sessions, key = { it.id }) { session ->
                        val isSelected = session.id == currentSessionId
                        Box(modifier = Modifier.fillMaxWidth().padding(NavigationDrawerItemDefaults.ItemPadding)) {
                            NavigationDrawerItem(
                                label = {
                                    Column {
                                        Text(
                                            session.title,
                                            maxLines = 1,
                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                        )
                                        Text(
                                            session.lastMessage,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                        )
                                    }
                                },
                                selected = isSelected,
                                onClick = {
                                    viewModel.selectSession(session.id)
                                    scope.launch { drawerState.close() }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                colors = NavigationDrawerItemDefaults.colors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f),
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    selectedIconColor = MaterialTheme.colorScheme.primary
                                )
                            )
                            
                            IconButton(
                                onClick = { viewModel.deleteSession(session.id) },
                                modifier = Modifier.align(Alignment.CenterEnd).size(32.dp).padding(end = 8.dp)
                            ) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = "Delete Chat",
                                    tint = if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.5f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
                
                Divider(modifier = Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outline.copy(alpha = 0.1f))

                NavigationDrawerItem(
                    label = { Text("Projects") },
                    selected = false,
                    onClick = {
                        showProjects = true
                        scope.launch { drawerState.close() }
                    },
                    icon = { Icon(Icons.Outlined.Folder, contentDescription = null) },
                    modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
                )
                NavigationDrawerItem(
                    label = { Text("Library") },
                    selected = false,
                    onClick = {
                        showLibrary = true
                        scope.launch { drawerState.close() }
                    },
                    icon = { Icon(Icons.Outlined.Inventory2, contentDescription = null) },
                    modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
                )
                NavigationDrawerItem(
                    label = { Text("Agent Tasks") },
                    selected = false,
                    onClick = {
                        showAgentTasks = true
                        scope.launch { drawerState.close() }
                    },
                    icon = { Icon(Icons.Outlined.PlayArrow, contentDescription = null) },
                    modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
                )
                NavigationDrawerItem(
                    label = { Text("Settings") },
                    selected = false,
                    onClick = {
                        showSettings = true
                        scope.launch { drawerState.close() }
                    },
                    icon = { Icon(Icons.Outlined.Settings, contentDescription = null) },
                    modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
                )
                NavigationDrawerItem(
                    label = { Text("Clear All Chats") },
                    selected = false,
                    onClick = {
                        showClearChats = true
                        scope.launch { drawerState.close() }
                    },
                    icon = { Icon(Icons.Outlined.DeleteSweep, contentDescription = null) },
                    modifier = Modifier.padding(NavigationDrawerItemDefaults.ItemPadding)
                )
                Spacer(Modifier.height(8.dp))
            }
        }
    ) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                when {
                    currentTab == AppTab.CHAT -> CenterAlignedTopAppBar(
                        title = {
                            ModelDropdown(
                                currentModel = currentModel,
                                onSwitchModel = viewModel::switchModel
                            )
                        },
                        navigationIcon = {
                            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                Icon(Icons.Outlined.Menu, contentDescription = "History")
                            }
                        },
                        actions = {
                            IconButton(onClick = { showSearch = true }) {
                                Icon(Icons.Outlined.Search, contentDescription = "Search this phone")
                            }
                            if (uiState is ChatUiState.Ready) {
                                IconButton(onClick = { showConversation = true }) {
                                    Icon(Icons.Outlined.GraphicEq, contentDescription = "Start voice conversation")
                                }
                            }
                            IconButton(onClick = { viewModel.newChat() }) {
                                Icon(Icons.Outlined.Add, contentDescription = "New Chat")
                            }
                        },
                        colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                            containerColor = MaterialTheme.colorScheme.background
                        )
                    )
                    // AI Hub top bar lives here so it shares the Chat screen's inset
                    // handling (otherwise it re-applies the status-bar inset itself).
                    currentTab == AppTab.DOCS -> CenterAlignedTopAppBar(
                        title = {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    "Documents",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    "Knowledge Base",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        },
                        navigationIcon = {
                            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                Icon(Icons.Outlined.Menu, contentDescription = "Menu")
                            }
                        },
                        colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                            containerColor = MaterialTheme.colorScheme.background
                        )
                    )
                    currentTab == AppTab.IMAGES -> CenterAlignedTopAppBar(
                        title = {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    "Images",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    "Made on this phone",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        },
                        navigationIcon = {
                            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                Icon(Icons.Outlined.Menu, contentDescription = "Menu")
                            }
                        },
                        colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                            containerColor = MaterialTheme.colorScheme.background
                        )
                    )
                    currentTab == AppTab.DIGEST -> CenterAlignedTopAppBar(
                        title = {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    "Summaries & To-dos",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    "From your phone activity",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        },
                        navigationIcon = {
                            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                Icon(Icons.Outlined.Menu, contentDescription = "Menu")
                            }
                        },
                        colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                            containerColor = MaterialTheme.colorScheme.background
                        )
                    )
                    currentTab == AppTab.PROMPTS -> CenterAlignedTopAppBar(
                        title = {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    "System Prompts",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    "Persona & tone",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        },
                        navigationIcon = {
                            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                Icon(Icons.Outlined.Menu, contentDescription = "Menu")
                            }
                        },
                        actions = {
                            if (systemPromptSettings.isConfigured) {
                                Icon(
                                    Icons.Default.CheckCircle,
                                    contentDescription = "System prompt active",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(end = 16.dp).size(20.dp)
                                )
                            }
                        },
                        colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                            containerColor = MaterialTheme.colorScheme.background
                        )
                    )
                    else -> CenterAlignedTopAppBar(
                        title = {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    "AI Hub",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    "Model Weights",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        },
                        navigationIcon = {
                            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                Icon(Icons.Outlined.Menu, contentDescription = "Menu")
                            }
                        },
                        actions = {
                            IconButton(onClick = { modelFileLauncher.launch(arrayOf("*/*")) }) {
                                Icon(Icons.Outlined.FileOpen, contentDescription = "Import .gguf file")
                            }
                            IconButton(onClick = { showAddCustomModel = true }) {
                                Icon(Icons.Outlined.AddCircleOutline, contentDescription = "Add custom model")
                            }
                        },
                        colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                            containerColor = MaterialTheme.colorScheme.background
                        )
                    )
                }
            },
            containerColor = MaterialTheme.colorScheme.background
        ) { paddingValues ->
            Box(modifier = Modifier.fillMaxSize()) {
                if (currentTab == AppTab.HUB) {
                    Column(modifier = Modifier.fillMaxSize().padding(paddingValues)) {
                        AiHubScreen(
                            viewModel = viewModel,
                            onOpenChat = { currentTab = AppTab.CHAT },
                            onOpenSettings = { settingsPage = "CATALOGUE"; showSettings = true }
                        )
                    }
                } else if (currentTab == AppTab.IMAGES) {
                    Column(modifier = Modifier.fillMaxSize().padding(paddingValues)) {
                        ImageScreen(vm = androidx.lifecycle.viewmodel.compose.viewModel<ImageViewModel>())
                    }
                } else if (currentTab == AppTab.DIGEST) {
                    Column(modifier = Modifier.fillMaxSize().padding(paddingValues)) {
                        DigestScreen(
                            viewModel = androidx.lifecycle.viewmodel.compose.viewModel<PersonalViewModel>(),
                            onOpenSettings = { settingsPage = "SUMMARIES"; showSettings = true }
                        )
                    }
                } else if (currentTab == AppTab.DOCS) {
                    Column(modifier = Modifier.fillMaxSize().padding(paddingValues)) {
                        DocumentsScreen(
                            documents = documents,
                            onDelete = viewModel::deleteDocument
                        )
                    }
                } else if (currentTab == AppTab.PROMPTS) {
                    Column(modifier = Modifier.fillMaxSize().padding(paddingValues)) {
                        SystemPromptScreen(
                            savedSettings = systemPromptSettings,
                            onSave = viewModel::updateSystemPromptSettings,
                            onReset = viewModel::resetSystemPromptSettings
                        )
                    }
                } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(paddingValues)
                ) {
                    when (uiState) {
                        is ChatUiState.Initializing -> {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                                    Spacer(modifier = Modifier.height(16.dp))
                                    Text("Starting Alal…", color = MaterialTheme.colorScheme.onBackground)
                                }
                            }
                        }
                        is ChatUiState.SelectingModel -> {
                            val state = uiState as ChatUiState.SelectingModel
                            // Scoped here so download progress ticks don't
                            // recompose the drawer/top bar.
                            val downloadedModelIds by viewModel.downloadedModelIds.collectAsState()
                            ModelLoadScreen(
                                models = state.models.filter { downloadedModelIds.contains(it.id) },
                                onInitialize = viewModel::initModel,
                                tooBigReason = { m -> if (viewModel.isModelCapable(m)) null else viewModel.modelTooBigReason(m) },
                                onOpenHub = { currentTab = AppTab.HUB },
                                onCancel = if (currentModel != null) { { viewModel.onCancelModelSelection() } } else null
                            )
                        }
                        is ChatUiState.LoadingModel -> {
                            val state = uiState as ChatUiState.LoadingModel
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                                Spacer(modifier = Modifier.height(20.dp))
                                Text(
                                    "Loading ${state.model.name}",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(bottom = 6.dp)
                                )
                                Text(
                                    state.status,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        is ChatUiState.Error -> {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                                    Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(64.dp))
                                    Spacer(modifier = Modifier.height(16.dp))
                                    Text(
                                        text = "Something went wrong",
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text(
                                        text = (uiState as ChatUiState.Error).message,
                                        color = MaterialTheme.colorScheme.error,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Spacer(modifier = Modifier.height(32.dp))
                                    
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                                    ) {
                                        OutlinedButton(
                                            onClick = { viewModel.switchModel() },
                                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
                                        ) {
                                            Text("Switch model", color = MaterialTheme.colorScheme.primary)
                                        }

                                        Button(
                                            onClick = { viewModel.newChat() },
                                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                                        ) {
                                            Text("Retry")
                                        }
                                    }
                                }
                            }
                        }
                        is ChatUiState.Corrupted -> {
                            val state = uiState as ChatUiState.Corrupted
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                                    Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(64.dp))
                                    Spacer(modifier = Modifier.height(16.dp))
                                    Text(
                                        text = "Model Corrupted",
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text(
                                        text = "The model files for ${state.model.name} appear to be incomplete or corrupted. They need to be re-downloaded.",
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Spacer(modifier = Modifier.height(12.dp))
                                    Text(
                                        text = "Reason: ${state.message}",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Spacer(modifier = Modifier.height(32.dp))
                                    
                                    Column(
                                        verticalArrangement = Arrangement.spacedBy(12.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Button(
                                            onClick = {
                                                viewModel.deleteCorruptedAndRetry(state.model)
                                                currentTab = AppTab.HUB
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text("Re-download Model")
                                        }

                                        OutlinedButton(
                                            onClick = { viewModel.deleteModelWeights(state.model) },
                                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Text("Delete Corrupted Files")
                                        }

                                        TextButton(
                                            onClick = { viewModel.switchModel() },
                                            modifier = Modifier.align(Alignment.CenterHorizontally)
                                        ) {
                                            Text("Switch to Different Model", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                        }
                        is ChatUiState.Incompatible -> {
                            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
                                    Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(48.dp))
                                    Spacer(modifier = Modifier.height(16.dp))
                                    Text(
                                        "Device Incompatible",
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onBackground
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                    Text(
                                        "Your device does not meet the minimum requirements for any available offline LLMs. At least 4GB of RAM and Vulkan support are generally required.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                    )
                                }
                            }
                        }
                        is ChatUiState.Ready -> {
                            // Collected here, not at the top of ChatScreen: the
                            // message list changes ~10x/second while a reply
                            // streams, and at the top it recomposed the drawer,
                            // top bar and composer along with it.
                            val messages by viewModel.messages.collectAsState()
                            val actionStates by viewModel.actionStates.collectAsState()
                            CompositionLocalProvider(LocalVoice provides voice) {
                            VoiceAutoRead(messages, voice, force = showConversation)
                            if (showConversation) {
                                ConversationScreen(
                                    messages = messages,
                                    voice = voice,
                                    onSend = viewModel::sendMessage,
                                    onStopGeneration = viewModel::stopGeneration,
                                    onReplyLanguage = viewModel::setReplyLanguage,
                                    onClose = { showConversation = false },
                                )
                            }
                            if (messages.isEmpty()) {
                                ChatEmptyState(
                                    modelName = currentModel?.name,
                                    onPick = viewModel::sendMessage,
                                    modifier = Modifier.weight(1f)
                                )
                            } else {
                                MessageList(
                                    messages = messages,
                                    onRegenerate = { viewModel.regenerate() },
                                    actionStates = actionStates,
                                    onConfirmAction = viewModel::confirmAction,
                                    onDismissAction = viewModel::dismissAction,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            MessageInput(
                                onSendMessage = viewModel::sendMessage,
                                onStopGeneration = viewModel::stopGeneration,
                                isGenerating = messages.lastOrNull()?.isGenerating == true,
                                onAttach = {
                                    filePickerLauncher.launch(
                                        arrayOf(
                                            "text/plain",
                                            "text/markdown",
                                            "text/csv",
                                            "application/pdf",
                                            "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                                        )
                                    )
                                },
                                onAddExisting = { showDocumentPicker = true },
                                isWebSearchEnabled = isWebSearchEnabled,
                                onToggleWebSearch = { viewModel.toggleWebSearch() },
                                cloudAvailable = cloudAvailable,
                                cloudLabel = cloudLabel,
                                onToggleCloud = { viewModel.toggleCloud() },
                                isThinkingEnabled = generationSettings.enableThinking,
                                onToggleThinking = { viewModel.toggleThinking() },
                                isMemoryEnabled = currentSessionId == null || currentSessionId !in chatsWithoutMemory,
                                onToggleMemory = { viewModel.toggleMemory() },
                                attachedDocuments = attachedDocuments,
                                onDetachDocument = viewModel::detachDocument,
                                onVoiceMessage = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } }
                            )
                            }
                        }
                    }
                }
                }

                // App version is shown at the bottom of the Settings sheet.
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DownloadBadge(viewModel: ChatViewModel) {
    // Collected locally: download progress updates several times a second and
    // should only repaint this badge, not the whole screen.
    val downloadStates by viewModel.downloadStates.collectAsState()
    if (downloadStates.isNotEmpty()) {
        Badge { Text("${downloadStates.size}") }
    }
}

@Composable
fun ModelDropdown(
    currentModel: ModelConfig?,
    onSwitchModel: () -> Unit
) {
    // The title is the model picker: tapping it opens the load screen where a downloaded
    // model can be chosen and loaded into the engine.
    val modelName = currentModel?.name ?: "Choose a model"
    Column(
        modifier = Modifier
            .clip(MaterialTheme.shapes.small)
            .clickable(onClickLabel = "Change model", role = androidx.compose.ui.semantics.Role.Button) { onSwitchModel() }
            .heightIn(min = Space.touch)
            .padding(horizontal = Space.m, vertical = Space.xs)
            .semantics(mergeDescendants = true) {},
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("Alal", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                modelName,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 180.dp)
            )
            Icon(
                Icons.Default.KeyboardArrowDown,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelLoadScreen(
    models: List<ModelConfig>,
    onInitialize: (ModelConfig) -> Unit,
    /** Null when the model fits this phone; otherwise the reason it is greyed out. */
    tooBigReason: (ModelConfig) -> String? = { null },
    onOpenHub: () -> Unit,
    onCancel: (() -> Unit)? = null
) {
    var selectedModel by remember { mutableStateOf<ModelConfig?>(null) }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (onCancel != null) {
            IconButton(
                onClick = onCancel,
                modifier = Modifier.align(Alignment.TopStart).padding(16.dp)
            ) {
                Icon(Icons.Default.Close, contentDescription = "Cancel")
            }
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(32.dp).fillMaxWidth()
        ) {
            Icon(
                Icons.Outlined.Memory,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(64.dp)
            )
            Spacer(modifier = Modifier.height(24.dp))
            Text(
                if (models.isEmpty()) "No models ready" else "Load a model",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                if (models.isEmpty())
                    "You haven't downloaded any model weights yet."
                else
                    "Pick a downloaded model to chat with",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
            Spacer(modifier = Modifier.height(24.dp))

            if (models.isEmpty()) {
                Button(
                    onClick = onOpenHub,
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                    shape = RoundedCornerShape(28.dp)
                ) {
                    Icon(Icons.Outlined.CloudDownload, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Open AI Hub to download", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(models, key = { it.id }) { model ->
                        val isSelected = model.id == selectedModel?.id
                        // Too big for this phone: shown greyed out with the reason, not selectable.
                        val blockedReason = remember(model.id) { tooBigReason(model) }

                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .alpha(if (blockedReason == null) 1f else 0.45f)
                                .clickable(enabled = blockedReason == null) { selectedModel = model },
                            colors = CardDefaults.cardColors(
                                containerColor = when {
                                    blockedReason != null -> MaterialTheme.colorScheme.outline.copy(alpha = 0.12f)
                                    isSelected -> MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
                                    else -> MaterialTheme.colorScheme.surface
                                }
                            ),
                            border = if (isSelected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth().padding(16.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(model.name, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        "~${String.format("%.1f", model.estimatedRamBytes / (1024 * 1024 * 1024.0))} GB RAM",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    blockedReason?.let {
                                        Text(
                                            "Too big for this phone. $it.",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.warning
                                        )
                                    }
                                }
                                Icon(
                                    Icons.Default.CheckCircle,
                                    contentDescription = "Downloaded",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                Button(
                    onClick = { selectedModel?.let { onInitialize(it) } },
                    enabled = selectedModel != null,
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                    shape = RoundedCornerShape(28.dp)
                ) {
                    Text(
                        "Load model",
                        fontSize = 16.sp, fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
fun MessageList(
    messages: List<ChatMessage>,
    onRegenerate: () -> Unit,
    modifier: Modifier = Modifier,
    actionStates: Map<String, String> = emptyMap(),
    onConfirmAction: (String, PhoneAction) -> Unit = { _, _ -> },
    onDismissAction: (String) -> Unit = {}
) {
    val listState = rememberLazyListState()
    val lastMessage = messages.lastOrNull()
    val lastMessageId = lastMessage?.id

    // Whether the list follows the answer as it grows. Only the reader's own gestures change
    // it. The moment a finger drags the list, following stops, so new words cannot pull a
    // flick back down while it is still moving. When that gesture comes to rest, following
    // resumes only if it ended at the very bottom. The list's own scrolling never changes it.
    var follow by remember { mutableStateOf(true) }
    val dragged by listState.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(listState) {
        var byReader = false
        snapshotFlow { dragged to listState.isScrollInProgress }.collect { (dragging, moving) ->
            if (dragging) {
                byReader = true
                follow = false
            } else if (!moving && byReader) {
                byReader = false
                follow = !listState.canScrollForward
            }
        }
    }
    // A new message (sent or received) always brings the list back to the bottom.
    LaunchedEffect(messages.size) { follow = true }

    // Follow the answer while it streams. The offset puts the END of the newest message at
    // the bottom of the screen; scrolling to the item alone showed its first line, which
    // threw the reader back to the top of a long answer on every new word.
    LaunchedEffect(lastMessageId, lastMessage?.text, lastMessage?.thought, messages.size) {
        if (messages.isNotEmpty() && follow) {
            listState.scrollToItem(messages.lastIndex, Int.MAX_VALUE / 2)
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = Space.l, vertical = Space.m),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        items(
            items = messages,
            key = { it.id },
            // Separate reuse pools: user rows are cheap, bot rows render markdown.
            contentType = { if (it.isUser) "user" else "assistant" }
        ) { message ->
            MessageBubble(
                message = message,
                isLastMessage = message.id == lastMessageId,
                onRegenerate = onRegenerate,
                actionStates = actionStates,
                onConfirmAction = onConfirmAction,
                onDismissAction = onDismissAction
            )
        }
    }
}

@Composable
fun MessageBubble(
    message: ChatMessage,
    isLastMessage: Boolean = false,
    onRegenerate: () -> Unit = {},
    actionStates: Map<String, String> = emptyMap(),
    onConfirmAction: (String, PhoneAction) -> Unit = { _, _ -> },
    onDismissAction: (String) -> Unit = {}
) {
    val isUser = message.isUser
    // Action tags are machine-readable; show the sentence and render confirm cards instead.
    val displayText = remember(message.text, isUser) {
        if (isUser) message.text else PhoneActionParser.strip(message.text)
    }
    val actions = remember(message.text, message.isGenerating, isUser) {
        if (isUser || message.isGenerating) emptyList() else PhoneActionParser.parse(message.text)
    }
    var isThoughtExpanded by remember { mutableStateOf(true) }
    val context = androidx.compose.ui.platform.LocalContext.current
    
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .then(if (isUser) Modifier.widthIn(max = 320.dp) else Modifier.fillMaxWidth())
        ) {
            if (!isUser) {
                Text(
                    "Alal",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(bottom = Space.xs)
                )
            }

            // Thought Block (Alal style)
            if (!isUser && (message.thought != null || (message.isGenerating && message.text.isEmpty()))) {
                Column(
                    modifier = Modifier
                        .padding(bottom = 8.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.surface)
                        .border(1.dp, MaterialTheme.colorScheme.hairline, MaterialTheme.shapes.medium)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClickLabel = if (isThoughtExpanded) "Hide reasoning" else "Show reasoning") {
                                isThoughtExpanded = !isThoughtExpanded
                            }
                            .heightIn(min = 40.dp)
                            .padding(horizontal = Space.m, vertical = Space.xs),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (isThoughtExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                if (message.isGenerating && message.thought == null) "Thinking" else "Reasoning",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (message.isGenerating && message.thought == null) {
                            ThinkingAnimation(color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    if (isThoughtExpanded && message.thought != null) {
                        SelectionContainer {
                            Material3RichText(
                                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                            ) {
                                ProvideTextStyle(MaterialTheme.typography.bodyMedium.copy(
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )) {
                                    Markdown(content = message.thought)
                                }
                            }
                        }
                    }
                }
            }

            if (displayText.isNotEmpty()) {
                // The person's words sit in a tinted bubble; the answer is plain text on the
                // page, which leaves long answers the full width of a small screen.
                Surface(
                    color = if (isUser) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                    shape = if (isUser) RoundedCornerShape(20.dp, 20.dp, 6.dp, 20.dp) else RoundedCornerShape(0.dp)
                ) {
                    // Format live as tokens arrive so markdown renders immediately,
                    // instead of staying plain text until generation completes.
                    SelectionContainer {
                        // One composable per markdown block: while a reply streams only the
                        // block being written is parsed and laid out again.
                        val blocks = remember(displayText) { MarkdownBlocks.split(displayText) }
                        Column(
                            modifier = if (isUser) Modifier.padding(horizontal = 14.dp, vertical = 10.dp) else Modifier,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            blocks.forEachIndexed { index, block ->
                                key(index) { MarkdownBlock(block, isUser) }
                            }
                        }
                    }
                }
            }

            actions.forEachIndexed { index, action ->
                val key = "${message.id}#$index"
                PhoneActionCard(
                    action = action,
                    state = actionStates[key],
                    onConfirm = { onConfirmAction(key, action) },
                    onDismiss = { onDismissAction(key) }
                )
            }

            // Action Row and Metrics
            if (!isUser && !message.isGenerating) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, start = 4.dp, end = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Metrics. A cloud reply always says so, and which service wrote it.
                    if (message.tokensPerSecond != null || message.cloudModel != null) {
                        val cloudNote = message.cloudModel?.let { "Cloud: $it" }
                        val speedText = if (message.tokensPerSecond == null) null else when {
                            message.thoughtTimeMs != null -> {
                                String.format("%.1f t/s • Thought for %.1fs", message.tokensPerSecond, message.thoughtTimeMs / 1000f)
                            }
                            message.generationTimeMs != null -> {
                                String.format("%.1f t/s • Response in %.1fs", message.tokensPerSecond, message.generationTimeMs / 1000f)
                            }
                            else -> {
                                String.format("%.1f tokens/s", message.tokensPerSecond)
                            }
                        }
                        val metricsText = listOfNotNull(cloudNote, speedText).joinToString(" • ")

                        Text(
                            text = metricsText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        Spacer(modifier = Modifier.width(1.dp))
                    }
                    
                    // Actions
                    Row {
                        IconButton(
                            onClick = { copySensitive(context, displayText) },
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy answer", modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (!isUser && !message.isGenerating && displayText.isNotBlank()) {
                            SpeakerButton(messageId = message.id, text = displayText)
                        }
                        if (isLastMessage) {
                            IconButton(
                                onClick = onRegenerate,
                                modifier = Modifier.size(40.dp)
                            ) {
                                Icon(Icons.Default.Refresh, contentDescription = "Write the answer again", modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }

    }
}

@Composable
private fun MarkdownBlock(text: String, isUser: Boolean) {
    Material3RichText {
        ProvideTextStyle(MaterialTheme.typography.bodyLarge.copy(
            color = if (isUser) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onBackground
        )) {
            Markdown(content = text)
        }
    }
}

@Composable
fun ThinkingAnimation(color: Color) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(vertical = 4.dp)
    ) {
        repeat(3) { _ ->
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(color.copy(alpha = 0.5f))
            )
        }
    }
}

@Composable
fun MessageInput(
    onSendMessage: (String) -> Unit,
    onStopGeneration: () -> Unit,
    isGenerating: Boolean,
    onAttach: () -> Unit,
    onAddExisting: () -> Unit = {},
    isWebSearchEnabled: Boolean,
    onToggleWebSearch: () -> Unit,
    cloudAvailable: Boolean = false,
    cloudLabel: String? = null,
    onToggleCloud: () -> Unit = {},
    isThinkingEnabled: Boolean,
    onToggleThinking: () -> Unit,
    isMemoryEnabled: Boolean = true,
    onToggleMemory: () -> Unit = {},
    attachedDocuments: List<IngestedDocument> = emptyList(),
    onDetachDocument: (Long) -> Unit = {},
    onVoiceMessage: (String) -> Unit = {}
) {
    var textState by remember { mutableStateOf(TextFieldValue("")) }
    var showPromptBuilder by remember { mutableStateOf(false) }

    val voice = LocalVoice.current
    val context = LocalContext.current
    val voiceInputEnabled = SpeechInput.isSupported &&
        voice?.prefs?.voiceInputEnabled?.collectAsState()?.value == true
    val inputState = voice?.input?.state?.collectAsState()?.value ?: SpeechInputState.Idle
    val isListening = inputState is SpeechInputState.Listening || inputState is SpeechInputState.Partial
    var dictationBase by remember { mutableStateOf("") }
    var showMicRationale by remember { mutableStateOf(false) }

    fun startDictation() {
        val v = voice ?: return
        v.stopSpeaking()
        dictationBase = textState.text
        v.input.start()
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startDictation()
        else onVoiceMessage("Microphone permission denied. Voice input needs it to listen.")
    }

    val onMicClick: () -> Unit = {
        val v = voice
        if (v != null) {
            if (isListening) {
                v.input.stop()
            } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                startDictation()
            } else {
                showMicRationale = true
            }
        }
    }

    // Partial text streams into the field; the final text stays there for the user to send.
    LaunchedEffect(inputState) {
        val v = voice ?: return@LaunchedEffect
        when (val s = inputState) {
            is SpeechInputState.Partial -> {
                val t = SpeechText.joinDictation(dictationBase, s.text)
                textState = TextFieldValue(t, TextRange(t.length))
            }
            is SpeechInputState.Final -> {
                val t = SpeechText.joinDictation(dictationBase, s.text)
                textState = TextFieldValue(t, TextRange(t.length))
                v.input.reset()
            }
            is SpeechInputState.Error -> {
                onVoiceMessage(s.message)
                v.input.reset()
            }
            else -> Unit
        }
    }

    if (showMicRationale) {
        AlertDialog(
            onDismissRequest = { showMicRationale = false },
            title = { Text("Allow microphone?") },
            text = {
                Text(
                    "Voice input turns your speech into text using on-device recognition. " +
                        "Audio never leaves your phone and is not stored."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showMicRationale = false
                    micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }) { Text("Continue") }
            },
            dismissButton = {
                TextButton(onClick = { showMicRationale = false }) { Text("Not now") }
            }
        )
    }

    val canSend = textState.text.isNotBlank()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = Space.m, end = Space.m, top = Space.s, bottom = Space.s)
    ) {
        if (attachedDocuments.isNotEmpty()) {
            AttachmentStrip(documents = attachedDocuments, onDetach = onDetachDocument)
            Spacer(modifier = Modifier.height(Space.s))
        }
        if (cloudLabel != null) {
            CloudBanner(label = cloudLabel, onTurnOff = onToggleCloud)
            Spacer(modifier = Modifier.height(Space.s))
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.hairline)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = Space.xs, vertical = Space.xs),
                verticalAlignment = Alignment.Bottom
            ) {
                var optionsExpanded by remember { mutableStateOf(false) }
                val optionsOn = isWebSearchEnabled || isThinkingEnabled || cloudLabel != null

                // Attach, web search and thinking live behind one "+".
                Box {
                    ComposerButton(
                        icon = Icons.Default.Add,
                        description = if (optionsOn) "More options, some are on" else "More options",
                        onClick = { optionsExpanded = true },
                        container = if (optionsOn) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                        content = if (optionsOn) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    DropdownMenu(
                        expanded = optionsExpanded,
                        onDismissRequest = { optionsExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("Attach file") },
                            leadingIcon = { Icon(Icons.Outlined.AttachFile, contentDescription = null) },
                            onClick = {
                                optionsExpanded = false
                                onAttach()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Add from documents") },
                            leadingIcon = { Icon(Icons.Outlined.Description, contentDescription = null) },
                            onClick = {
                                optionsExpanded = false
                                onAddExisting()
                            }
                        )
                        Divider(color = MaterialTheme.colorScheme.hairline)
                        ComposerToggleItem(
                            label = "Web search",
                            icon = if (isWebSearchEnabled) Icons.Filled.Public else Icons.Outlined.Public,
                            on = isWebSearchEnabled,
                            onClick = onToggleWebSearch
                        )
                        if (cloudAvailable) {
                            ComposerToggleItem(
                                label = "Answer with cloud model",
                                icon = if (cloudLabel != null) Icons.Filled.Cloud else Icons.Outlined.Cloud,
                                on = cloudLabel != null,
                                onClick = onToggleCloud
                            )
                        }
                        ComposerToggleItem(
                            label = "Thinking",
                            icon = Icons.Outlined.Psychology,
                            on = isThinkingEnabled,
                            onClick = onToggleThinking
                        )
                        ComposerToggleItem(
                            label = "Use memory in this chat",
                            icon = Icons.Outlined.Bookmarks,
                            on = isMemoryEnabled,
                            onClick = onToggleMemory
                        )
                    }
                }

                BasicTextField(
                    value = textState,
                    onValueChange = { textState = it },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 40.dp, max = 160.dp)
                        .padding(horizontal = Space.s, vertical = 10.dp),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    decorationBox = { innerTextField ->
                        if (textState.text.isEmpty()) {
                            Text(
                                if (isListening) "Listening…" else "Message Alal",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        innerTextField()
                    }
                )

                if (!isGenerating) {
                    ComposerButton(
                        icon = Icons.Outlined.AutoFixHigh,
                        description = "Prompt builder",
                        onClick = { showPromptBuilder = true },
                        container = Color.Transparent,
                        content = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (showPromptBuilder) {
                    ai.alal.app.ui.promptbuilder.PromptBuilderSheet(
                        draft = textState.text,
                        onInsert = { composed ->
                            textState = TextFieldValue(composed, androidx.compose.ui.text.TextRange(composed.length))
                            showPromptBuilder = false
                        },
                        onDismiss = { showPromptBuilder = false }
                    )
                }

                if (voiceInputEnabled && !isGenerating) {
                    MicButton(isListening = isListening, onClick = onMicClick)
                }

                if (isGenerating) {
                    ComposerButton(
                        icon = Icons.Outlined.Stop,
                        description = "Stop writing",
                        onClick = onStopGeneration,
                        container = MaterialTheme.colorScheme.errorContainer,
                        content = MaterialTheme.colorScheme.onErrorContainer
                    )
                } else {
                    ComposerButton(
                        icon = Icons.Default.Send,
                        description = "Send message",
                        enabled = canSend,
                        onClick = {
                            voice?.stopSpeaking()
                            voice?.input?.cancel()
                            onSendMessage(textState.text)
                            textState = TextFieldValue("")
                        },
                        container = if (canSend) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                        content = if (canSend) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                    )
                }
            }
        }
        Text(
            "Alal can make mistakes. Check important info.",
            modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = Space.xs),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** A round composer control: 36dp disc inside a 44dp touch area. */
/** Always on screen while replies go to a cloud model, with a one-tap way back. */
@Composable
private fun CloudBanner(label: String, onTurnOff: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer
    ) {
        Row(
            modifier = Modifier.padding(start = Space.m, top = Space.xs, bottom = Space.xs, end = Space.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Filled.Cloud, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(Space.s))
            Column(Modifier.weight(1f)) {
                Text("Cloud model on", style = MaterialTheme.typography.labelLarge)
                Text(
                    "This chat is sent to $label. Phone data stays here.",
                    style = MaterialTheme.typography.labelSmall
                )
            }
            TextButton(onClick = onTurnOff) { Text("Use on-device") }
        }
    }
}

@Composable
internal fun ComposerButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    onClick: () -> Unit,
    container: Color,
    content: Color,
    enabled: Boolean = true
) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier.size(36.dp).clip(CircleShape).background(container),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = description, tint = content, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun ComposerToggleItem(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    on: Boolean,
    onClick: () -> Unit
) {
    DropdownMenuItem(
        text = { Text(label) },
        leadingIcon = {
            Icon(
                icon,
                contentDescription = null,
                tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
        },
        trailingIcon = {
            if (on) Icon(Icons.Default.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        },
        modifier = Modifier.semantics { stateDescription = if (on) "On" else "Off" },
        onClick = onClick
    )
}

/** Shown before the first message of a chat. */
@Composable
fun ChatEmptyState(modelName: String?, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Space.xl),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "What can I help with?",
            style = MaterialTheme.typography.headlineSmall,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
        Spacer(Modifier.height(Space.s))
        Text(
            if (modelName != null) "$modelName runs on this phone. Your chats stay here."
            else "Everything runs on this phone. Your chats stay here.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
        Spacer(Modifier.height(Space.xl))
        Column(verticalArrangement = Arrangement.spacedBy(Space.s), modifier = Modifier.widthIn(max = 360.dp)) {
            EMPTY_STATE_PROMPTS.forEach { prompt ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.medium)
                        .clickable(onClickLabel = "Send this", role = androidx.compose.ui.semantics.Role.Button) { onPick(prompt) },
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.hairline)
                ) {
                    Text(
                        prompt,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.heightIn(min = Space.touch).padding(horizontal = Space.l, vertical = 14.dp)
                    )
                }
            }
        }
    }
}

private val EMPTY_STATE_PROMPTS = listOf(
    "Explain something to me in simple words",
    "Help me write a message",
    "Give me ideas for dinner tonight",
)

@Composable
fun HfTokenItem(viewModel: ChatViewModel) {
    val hfToken by viewModel.hfToken.collectAsState()
    var showDialog by remember { mutableStateOf(false) }
    var tempToken by remember { mutableStateOf("") }

    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Outlined.VpnKey, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("Hugging Face Token", style = MaterialTheme.typography.bodyMedium)
                Text(
                    text = if (hfToken.isBlank()) "No token set" else "••••" + hfToken.takeLast(4),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = { 
                tempToken = hfToken
                showDialog = true 
            }) {
                Text(if (hfToken.isBlank()) "Set" else "Edit", color = MaterialTheme.colorScheme.primary)
            }
        }
    }

    if (showDialog) {
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text("Hugging Face Token") },
            text = {
                Column {
                    Text(
                        "Required for gated models. Accept the license on HF first.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    OutlinedTextField(
                        value = tempToken,
                        onValueChange = { tempToken = it },
                        label = { Text("Enter Read Token") },
                        modifier = Modifier.fillMaxWidth(),
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        singleLine = true
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.updateHfToken(tempToken)
                        showDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

/**
 * Copy a reply flagged as sensitive, so Android 13+ hides it from the clipboard
 * preview and keyboards' clipboard history.
 */
private fun copySensitive(context: android.content.Context, text: String) {
    val clip = android.content.ClipData.newPlainText("Alal", text)
    clip.description.extras = android.os.PersistableBundle().apply {
        putBoolean("android.content.extra.IS_SENSITIVE", true)
    }
    (context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(clip)
}
