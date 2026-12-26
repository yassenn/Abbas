package ai.alal.desktop.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ai.alal.app.inference.ModelCatalog
import ai.alal.desktop.chat.ChatController
import ai.alal.desktop.chat.ChatEngine
import ai.alal.desktop.data.KeyPlace
import ai.alal.desktop.data.LockState
import ai.alal.desktop.nativelib.NativeLibs
import ai.alal.desktop.data.SettingsRepository
import ai.alal.desktop.data.Vault
import ai.alal.desktop.docs.DocumentSearch
import ai.alal.desktop.docs.Library
import ai.alal.desktop.docs.Summaries
import ai.alal.desktop.agent.AgentCenter
import ai.alal.desktop.agent.AgentModel
import ai.alal.desktop.agent.ChatAgentModel
import ai.alal.desktop.agent.DesktopWorkspaceFs
import ai.alal.desktop.chat.ModelState
import ai.alal.desktop.images.ChatSlot
import ai.alal.desktop.images.ImageController
import ai.alal.desktop.images.ImageEngine
import ai.alal.desktop.images.SdImageEngine
import ai.alal.desktop.models.ModelCheckCache
import ai.alal.desktop.net.Net
import ai.alal.desktop.net.NetConfig
import ai.alal.desktop.voice.VoiceCenter
import ai.alal.desktop.voice.VoiceLibrary
import ai.alal.desktop.voice.VoiceParts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** What exists once the encrypted store is open. */
class Session(
    val settings: SettingsRepository,
    val chat: ChatController,
    val library: Library,
    val keyPlace: KeyPlace,
    val voice: VoiceCenter,
    val images: ImageController,
    val agent: AgentCenter,
) {
    val agentUi = AgentUi()
    val imagesUi = ImagesUi()
    val voiceUi = VoiceUi()
    val chatUi = ChatUi()
    val documentsUi = DocumentsUi()
}

/** The app from start to unlocked: opens the store, then builds everything that needs it. */
class AppModel(
    private val vault: Vault,
    private val engine: ChatEngine,
    private val scope: CoroutineScope,
    private val startModel: String? = null,
    /** Speech synthesis, recognition and the sound devices. Tests and the screen check pass stand-ins. */
    private val voiceParts: VoiceParts = VoiceParts.real(),
    /** Draws images. Tests and the screen check pass a stand-in. */
    private val imageEngine: ImageEngine = SdImageEngine(),
    /** The model as the agent uses it. Null for the chat model; the screen check passes a stand-in. */
    private val agentModel: ((ChatController) -> AgentModel)? = null,
) {
    /** Null while the store is being opened. */
    var lock by mutableStateOf<LockState?>(null)
        private set

    /** True while a passphrase is being checked. */
    var busy by mutableStateOf(false)
        private set

    var session by mutableStateOf<Session?>(null)
        private set

    /** The section on screen. */
    var destination by mutableStateOf(Destination.Chat)

    fun start() {
        scope.launch { apply(withContext(Dispatchers.IO) { vault.start() }) }
    }

    /** Looks at the keyring again, after the person unlocked it. */
    fun retry() {
        if (busy) return
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) { vault.start() }
            busy = false
            apply(result)
        }
    }

    fun usePassphrase() {
        if (lock is LockState.KeyringLocked) lock = vault.choosePassphrase()
    }

    fun unlock(passphrase: CharArray) {
        if (busy) return
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) { vault.unlock(passphrase) }
            busy = false
            apply(result)
        }
    }

    private fun apply(state: LockState) {
        lock = state
        if (state !is LockState.Open) return
        val settings = SettingsRepository(state.database.settings)
        NativeLibs.imagesOnGpu = settings.settings.value.imagesUseGpu
        Net.config = NetConfig.from(settings.settings.value)
        scope.launch {
            settings.settings.collect {
                NativeLibs.imagesOnGpu = it.imagesUseGpu
                Net.config = NetConfig.from(it)
            }
        }
        // A model's checksum is remembered in the encrypted settings with the file's size and the time
        // it was last changed, so an unchanged model is not read through again at every start.
        val checks = ModelCheckCache(read = { state.database.settings.all()[it] }, write = state.database.settings::put)
        val chat = ChatController(
            engine, state.database.messages, scope,
            settings = { settings.settings.value },
            catalogue = { ModelCatalog.models },
            checker = checks::check,
            knowledge = DocumentSearch(state.database.knowledge),
        )
        val summaries = Summaries(state.database.summaries, state.database.knowledge, state.database.messages)
        val voice = VoiceCenter(VoiceLibrary(vault.dir), state.database.settings, chat, scope, voiceParts)
        // The chat model as image generation sees it: it leaves memory when both do not fit.
        val chatSlot = object : ChatSlot {
            override val loadedBytes get() = (chat.state.value.model as? ModelState.Ready)?.model?.sizeBytes ?: 0L
            override val busy get() = chat.state.value.let { it.busy || it.model is ModelState.Loading }
            override suspend fun unload() = chat.unloadForOtherWork()
            override fun reload(token: String) = chat.loadModel(token)
        }
        val images = ImageController(imageEngine, state.database.images, state.database.settings, chatSlot, scope, checker = checks::check)
        // The agent works in one folder of its own beside the database, and nowhere else.
        val agent = AgentCenter(
            state.database.agent, state.database.settings, agentModel?.invoke(chat) ?: ChatAgentModel(chat),
            DesktopWorkspaceFs(File(vault.dir, "workspace")), DocumentSearch(state.database.knowledge), images, scope,
        )
        agent.startScheduler()
        session = Session(settings, chat, Library(state.database.knowledge, summaries, chat, scope), state.keyKeptIn, voice, images, agent)
        val explicit = startModel
        val default = settings.settings.value.defaultModelPath
        when {
            explicit != null -> chat.loadModel(explicit)
            // Checked against the model list again at every start: a file that was changed since
            // it was chosen is not loaded, and the chat screen says why.
            default.isNotEmpty() && File(default).isFile -> chat.loadModel(default, check = true)
        }
    }
}
