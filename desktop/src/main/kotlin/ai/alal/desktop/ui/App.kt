package ai.alal.desktop.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Surface
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import ai.alal.app.ui.theme.Space
import ai.alal.app.ui.theme.hairline
import ai.alal.desktop.data.ThemeChoice
import java.awt.Frame
import java.awt.datatransfer.DataFlavor
import java.io.File

/** The whole window: the lock screen until the encrypted store is open, then the app. */
@Composable
fun AlalDesktopApp(model: AppModel, window: Frame?) {
    val session = model.session
    val theme = session?.settings?.settings?.collectAsState()?.value?.theme ?: ThemeChoice.System
    AlalDesktopTheme(theme) {
        Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
            if (session == null) LockScreen(model.lock, model.busy, model::unlock, model::retry, model::usePassphrase) else Sections(model, session, window)
        }
    }
}

/** The files of something dropped on the window; empty when it was not files. */
@OptIn(ExperimentalComposeUiApi::class)
private fun droppedFiles(event: DragAndDropEvent): List<File> = try {
    val dropped = event.awtTransferable
    if (!dropped.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) emptyList()
    else (dropped.getTransferData(DataFlavor.javaFileListFlavor) as? List<*>).orEmpty().filterIsInstance<File>()
} catch (_: Exception) {
    emptyList()
}

/** A navigation rail on the left and the selected section beside it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Sections(model: AppModel, session: Session, window: Frame?) {
    val chat by session.chat.state.collectAsState()
    val settings by session.settings.settings.collectAsState()
    val downloads by session.downloads.state.collectAsState()
    val library by session.library.state.collectAsState()
    val images by session.images.state.collectAsState()
    val pickModel = { pickModelFile(window)?.let { session.chat.loadModel(it) }; Unit }
    val current = model.destination
    // Files dropped anywhere on the window are added to the documents.
    val drop = remember(session) {
        object : DragAndDropTarget {
            override fun onDrop(event: DragAndDropEvent): Boolean {
                val files = droppedFiles(event).filter { it.isFile }
                if (files.isEmpty()) return false
                session.library.add(files)
                model.destination = Destination.Documents
                return true
            }
        }
    }

    Row(Modifier.fillMaxSize().dragAndDropTarget(shouldStartDragAndDrop = { true }, target = drop)) {
        NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
            Spacer(Modifier.height(Space.s))
            Destination.entries.forEach { destination ->
                NavigationRailItem(
                    selected = destination == current,
                    onClick = { model.destination = destination },
                    icon = { Icon(destination.icon, contentDescription = null) },
                    label = { Text(destination.label) },
                )
            }
        }
        Divider()
        Column(Modifier.fillMaxSize()) {
            if (current != Destination.Chat) {
                Text(
                    current.label,
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.padding(horizontal = Space.xl, vertical = Space.l),
                )
            }
            when (current) {
                Destination.Chat -> ChatScreen(
                    chat, session.chat, pickModel, session.chatUi, session.voice,
                    ChatDocuments(
                        count = library.documents.size,
                        summaryReady = library.newSummary != null,
                        onSummarize = { session.library.summarizeConversation(it.id, it.title) },
                        onViewSummary = {
                            session.documentsUi.show(Shown.Summary(library.newSummary ?: return@ChatDocuments))
                            session.library.seenNewSummary()
                            model.destination = Destination.Documents
                        },
                    ),
                    session, downloads, settings.networkAllowed, onOpenModels = { model.destination = Destination.Models },
                )
                Destination.Models -> ModelsScreen(
                    chat.model, chat.busy, settings.defaultModelPath, pickModel,
                    onMakeDefault = { path -> session.settings.update { it.copy(defaultModelPath = path) } },
                    images = images,
                    onImportImage = { pickImageModelFile(window)?.let(session.images::setModel) },
                    onRemoveImage = session.images::removeModel,
                    session = session, downloads = downloads, networkAllowed = settings.networkAllowed,
                )
                Destination.Documents -> DocumentsScreen(
                    library, session.library, session.documentsUi,
                    task = chat.task, canSummarize = chat.canUseModel, onStopTask = session.chat::stop,
                    onAdd = { session.library.add(pickDocumentFiles(window)) },
                )
                Destination.Settings -> SettingsScreen(
                    settings, session.keyPlace,
                    update = session.settings::update,
                    pickDefaultModel = { pickModelFile(window)?.let { path -> session.settings.update { it.copy(defaultModelPath = path) } } },
                    testProxy = { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ai.alal.desktop.net.Net.gate.proxyReachable() } },
                    session = session,
                )
                Destination.Email -> EmailScreen(
                    session.mail.state.collectAsState().value, session.mail, session.emailUi,
                    on = settings.networkAllowed && settings.emailEnabled,
                    canSummarize = chat.canUseModel, task = chat.task,
                    onOpenSettings = { model.destination = Destination.Settings },
                    onViewSummary = { id ->
                        session.documentsUi.show(Shown.Summary(id))
                        model.destination = Destination.Documents
                    },
                )
                Destination.Agent -> AgentScreen(session.agent, session.agentUi, pickSkill = { pickSkillFile(window) }, voice = session.voice)
                Destination.Control -> ControlScreen(
                    session.control, session.agent, session.voice,
                    text = session.controlText, onText = { session.controlText = it },
                    onOpenPermissions = {
                        session.agentUi.section = AgentSection.Tools
                        model.destination = Destination.Agent
                    },
                    onOpenVoice = { model.destination = Destination.Voice },
                    slowWithoutCard = !settings.useGpu && ai.alal.desktop.nativelib.NativeLibs.gpuBackend() != null &&
                        (chat.model as? ai.alal.desktop.chat.ModelState.Ready)?.model?.gpu?.isEmpty() == true,
                    onOpenSettings = { model.destination = Destination.Settings },
                )
                Destination.Images -> ImagesScreen(
                    session.images, session.imagesUi,
                    onOpenModels = { model.destination = Destination.Models },
                    session = session, downloads = downloads, networkAllowed = settings.networkAllowed,
                    pickExport = { suggested -> pickExportFile(window, suggested) },
                )
                Destination.Voice -> VoiceScreen(
                    session.voice, session.voiceUi,
                    canTalk = chat.canSend,
                    pickArchive = { pickPackArchive(window) },
                    pickFolder = { pickPackFolder(window) },
                    onStartConversation = {
                        model.destination = Destination.Chat
                        session.voice.conversation.start()
                    },
                    session = session, downloads = downloads, networkAllowed = settings.networkAllowed,
                )
                else -> EmptyState(current)
            }
        }
    }
    NetworkOffDialog(session, settings.networkAllowed)
    DeleteDialog(session)
    session.pageNotOpened?.let { page ->
        AlertDialog(
            onDismissRequest = { session.pageNotOpened = null },
            title = { Text("No browser could be opened") },
            text = { androidx.compose.foundation.text.selection.SelectionContainer { Text("The page is $page") } },
            confirmButton = { TextButton(onClick = { session.pageNotOpened = null }) { Text("Close") } },
        )
    }
}

@Composable
internal fun Divider() {
    Box(Modifier.fillMaxHeight().width(1.dp).background(MaterialTheme.colorScheme.hairline))
}

/** A section with nothing in it yet: what will show up here, in the middle of the pane. */
@Composable
internal fun EmptyState(destination: Destination) {
    Box(Modifier.fillMaxSize().padding(Space.xl), contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Space.m),
            modifier = Modifier.widthIn(max = 420.dp),
        ) {
            Icon(
                destination.icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(40.dp),
            )
            Text(destination.emptyTitle, style = MaterialTheme.typography.titleMedium)
            Text(
                destination.emptyBody,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** A titled block of related settings or facts on a raised surface. */
@Composable
internal fun SettingsGroup(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Text(
            title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth(),
        ) { content() }
    }
}
