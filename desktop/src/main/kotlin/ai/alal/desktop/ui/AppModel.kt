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
import ai.alal.desktop.computer.ControlLoop
import ai.alal.desktop.computer.DesktopScreen
import ai.alal.desktop.computer.ScreenHelper
import ai.alal.desktop.chat.ModelState
import ai.alal.desktop.images.ChatSlot
import ai.alal.desktop.images.ImageController
import ai.alal.desktop.images.ImageEngine
import ai.alal.desktop.images.SdImageEngine
import ai.alal.desktop.models.ModelCheckCache
import ai.alal.app.data.ModelConfig
import ai.alal.desktop.data.SettingsDao
import ai.alal.desktop.images.ImageChoice
import ai.alal.desktop.images.ImageModels
import ai.alal.desktop.models.ChatModels
import ai.alal.desktop.net.Downloader
import ai.alal.desktop.net.Downloads
import ai.alal.desktop.net.Net
import ai.alal.desktop.net.Remote
import ai.alal.desktop.voice.PackKind
import ai.alal.desktop.mail.MailAccounts
import ai.alal.desktop.mail.MailCenter
import ai.alal.desktop.net.NetConfig
import ai.alal.desktop.online.CloudAccounts
import ai.alal.desktop.online.DesktopOnline
import ai.alal.desktop.voice.VoiceCenter
import ai.alal.desktop.voice.VoiceLibrary
import ai.alal.desktop.voice.VoiceParts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** The model list as the Models screen shows it; [version] changes when an update is accepted. */
class CatalogueUi {
    var note by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
    var version by mutableStateOf(ModelCatalog.version)
}

/** A file to delete, once the person has said yes. */
class Deleting(val name: String, val sizeBytes: Long, val delete: () -> Unit)

/** What exists once the encrypted store is open. */
class Session(
    val settings: SettingsRepository,
    val chat: ChatController,
    val library: Library,
    val keyPlace: KeyPlace,
    val voice: VoiceCenter,
    val images: ImageController,
    val agent: AgentCenter,
    val control: ControlLoop,
    val downloads: Downloads,
    val cloud: CloudAccounts,
    val online: DesktopOnline,
    val mail: MailCenter,
    /** Alal's data folder: downloaded models go in folders inside it. */
    private val dataDir: File,
    private val store: SettingsDao,
    private val scope: CoroutineScope,
) {
    val catalogue = CatalogueUi()
    val offers = Offers(dataDir)

    /** The download waiting for the person to allow the network, or not. */
    var asked by mutableStateOf<Offer?>(null)

    /** The file the person is asked about before it is deleted. */
    var deleting by mutableStateOf<Deleting?>(null)

    /** Changes when a model file was deleted, so that the lists look again. */
    var filesVersion by mutableStateOf(0)
        private set

    /** A page that no browser could be started for, to be shown instead. */
    var pageNotOpened by mutableStateOf<String?>(null)

    fun modelFile(entry: ModelConfig) = offers.modelFile(entry)

    /** Starts or goes on with a download; with the network off it asks first. It never turns the network on. */
    fun ask(offer: Offer, networkAllowed: Boolean) {
        if (networkAllowed) get(offer) else asked = offer
    }

    /** Turns “Allow network” on or off, for the switch beside a download. */
    fun allowNetwork(on: Boolean) {
        settings.update { it.copy(networkAllowed = on) }
        Net.config = NetConfig.from(settings.settings.value)
    }

    fun get(offer: Offer) {
        if (downloads.state.value.containsKey(offer.id)) return downloads.resume(offer.id)
        downloads.start(offer.id, offer.name, offer.items) { finish(offer) }
    }

    /** What follows a finished download: its feature starts using it. */
    private suspend fun finish(offer: Offer) {
        val file = offer.items.first().target
        when {
            offer.id.startsWith("image:") -> images.setModel(file)
            offer.id.startsWith("pack:") -> offers.packs().firstOrNull { "pack:${it.id}" == offer.id }?.let { voice.importDownloaded(it, offers.packDir(it.id)) }
            // With no chat model in use, the one just downloaded is what the person was waiting for.
            else -> if (chat.state.value.let { !it.busy && (it.model is ModelState.None || it.model is ModelState.Failed) }) chat.loadModel(file.path, check = true)
        }
    }

    fun downloadModel(entry: ModelConfig) = get(offers.chat(entry))

    fun imageOffers(): List<Offer> = ImageModels.choices.map(offers::image)

    /** Packs that are not on this computer, the recommended ones first. */
    fun packOffers(voice: Boolean = true, recognition: Boolean = true): List<Offer> =
        this.voice.downloadable().filter { if (it.kind == PackKind.Voice) voice else recognition }.sortedBy { !it.recommended }.map(offers::pack)

    fun openPage(url: String) {
        if (!openInBrowser(url)) pageNotOpened = url
    }

    /** Asks whether to delete a downloaded chat model. */
    fun askDeleteModel(entry: ModelConfig) {
        val file = modelFile(entry)
        deleting = Deleting(entry.name, file.length()) {
            scope.launch {
                val loaded = (chat.state.value.model as? ModelState.Ready)?.model?.path
                try {
                    if (loaded == file.path) chat.unloadForOtherWork()
                } catch (_: IllegalStateException) {
                    return@launch
                }
                if (settings.settings.value.defaultModelPath == file.path) settings.update { it.copy(defaultModelPath = "") }
                withContext(Dispatchers.IO) { file.delete() }
                filesVersion++
            }
        }
    }

    /** Asks whether to delete a downloaded image model. */
    fun askDeleteImage(choice: ImageChoice) {
        val file = offers.imageFile(choice)
        deleting = Deleting(choice.name, file.length()) {
            scope.launch {
                if (images.state.value.running) return@launch
                if (images.state.value.model?.path == file.absolutePath) images.removeModel()
                withContext(Dispatchers.IO) { file.delete() }
                filesVersion++
            }
        }
    }

    /** Asks for a newer signed model list. The list in use stays unless a newer one verifies. */
    fun checkCatalogue() {
        if (catalogue.busy) return
        catalogue.busy = true
        scope.launch {
            catalogue.note = withContext(Dispatchers.IO) {
                ModelCatalog.refresh(Net.gate) { json, signature ->
                    store.put(KEY_CATALOGUE, json)
                    store.put(KEY_CATALOGUE_SIG, signature)
                }
            }
            catalogue.version = ModelCatalog.version
            catalogue.busy = false
        }
    }

    companion object {
        const val KEY_CATALOGUE = "catalog_json"
        const val KEY_CATALOGUE_SIG = "catalog_sig"
    }

    val agentUi = AgentUi()
    var controlText by mutableStateOf("")
    val cloudUi = CloudUi()
    val emailUi = EmailUi()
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
    /** The folder the agent may be allowed into, and the way it reaches other programs. Tests replace both. */
    private val agentHome: File? = File(System.getProperty("user.home")),
    private val computer: ((() -> Boolean) -> DesktopScreen)? = { enabled -> DesktopScreen(ScreenHelper(), enabled) },
    /** Downloads one file. Null for the real downloader; the screen check passes a stand-in. */
    private val fetch: (suspend (Remote, (Long, Long) -> Unit) -> Unit)? = null,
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
        // A model list update kept from an earlier run is verified again before it is used.
        state.database.settings.all().let { ModelCatalog.loadSaved(it[Session.KEY_CATALOGUE], it[Session.KEY_CATALOGUE_SIG]) }
        val checks = ModelCheckCache(read = { state.database.settings.all()[it] }, write = state.database.settings::put)
        val cloud = CloudAccounts(state.database.settings) { settings.settings.value.let { it.networkAllowed && it.cloudEnabled } }
        val online = DesktopOnline(
            cloud, web = { settings.settings.value.let { it.networkAllowed && it.webSearchEnabled } },
            personalData = {
                settings.settings.value.emailEnabled || state.database.mail.recent(1).isNotEmpty() || state.database.knowledge.documents().isNotEmpty()
            },
        )
        val chat = ChatController(
            engine, state.database.messages, scope,
            settings = { settings.settings.value },
            catalogue = { ChatModels.all },
            checker = checks::check,
            knowledge = DocumentSearch(state.database.knowledge),
            online = online,
            availableMemory = ai.alal.desktop.models.Memory::availableBytes,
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
            online = online,
            // Both stay closed until the person switches them on in Agent > Tools.
            home = agentHome, screen = computer,
        )
        agent.startScheduler()
        scope.launch {
            settings.settings.collect {
                Net.config = NetConfig.from(it)
                chat.refreshOnline()
                agent.refreshTools()
            }
        }
        val library = Library(state.database.knowledge, summaries, chat, scope)
        val mail = MailCenter(
            state.database.mail, MailAccounts(state.database.settings), summaries, chat, scope, onSummary = library::reload,
        )
        val control = ControlLoop(scope, agent, voice.speaker, voiceParts.microphone, voice::recognizer, { voice.state.value.canSpeak })
        session = Session(settings, chat, library, state.keyKeptIn, voice, images, agent, control,
            Downloads(scope, fetch ?: Downloader(Net.gate)::fetch), cloud, online, mail, vault.dir, state.database.settings, scope,
        )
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
