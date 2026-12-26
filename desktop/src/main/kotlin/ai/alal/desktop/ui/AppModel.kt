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
import ai.alal.app.data.ModelConfig
import ai.alal.desktop.data.SettingsDao
import ai.alal.desktop.images.ImageModels
import ai.alal.desktop.net.Downloader
import ai.alal.desktop.net.Downloads
import ai.alal.desktop.net.Net
import ai.alal.desktop.net.NetFeature
import ai.alal.desktop.net.Remote
import ai.alal.desktop.net.Sources
import ai.alal.desktop.voice.PackDownload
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

/** What exists once the encrypted store is open. */
class Session(
    val settings: SettingsRepository,
    val chat: ChatController,
    val library: Library,
    val keyPlace: KeyPlace,
    val voice: VoiceCenter,
    val images: ImageController,
    val agent: AgentCenter,
    val downloads: Downloads,
    val cloud: CloudAccounts,
    val online: DesktopOnline,
    val mail: MailCenter,
    /** Alal's data folder: downloaded models go in folders inside it. */
    private val dataDir: File,
    private val store: SettingsDao,
    private val scope: CoroutineScope,
) {
    val modelsDir = File(dataDir, "models")
    val catalogue = CatalogueUi()

    /** Where a model from the list is, or would be, once downloaded. The list's file names are plain names. */
    fun modelFile(entry: ModelConfig) = File(modelsDir, File(entry.ggufFile).name)

    fun downloadModel(entry: ModelConfig) = downloads.start(
        "model:${entry.id}", entry.name,
        listOf(Remote(NetFeature.ModelDownloads, entry.baseUrl + entry.ggufFile, entry.sha256.orEmpty(), 0L, modelFile(entry))),
    )

    fun downloadImageModel() {
        val file = File(File(dataDir, "image-models"), ImageModels.BUILTIN_FILE)
        downloads.start(
            IMAGE_DOWNLOAD, ImageModels.BUILTIN_NAME,
            listOf(Remote(NetFeature.ImageDownload, Sources.imageModelUrl, ImageModels.BUILTIN_SHA256, ImageModels.BUILTIN_BYTES, file)),
        ) { images.setModel(file) }
    }

    fun downloadPack(pack: PackDownload) {
        val archive = File(File(dataDir, "downloads"), File(pack.archiveName).name)
        downloads.start(
            "pack:${pack.id}", pack.name,
            listOf(Remote(NetFeature.VoiceDownloads, pack.url, pack.sha256, pack.sizeBytes, archive)),
        ) { voice.importDownloaded(archive) }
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
        const val IMAGE_DOWNLOAD = "image"
        const val KEY_CATALOGUE = "catalog_json"
        const val KEY_CATALOGUE_SIG = "catalog_sig"
    }

    val agentUi = AgentUi()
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
            catalogue = { ModelCatalog.models },
            checker = checks::check,
            knowledge = DocumentSearch(state.database.knowledge),
            online = online,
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
        session = Session(settings, chat, library, state.keyKeptIn, voice, images, agent,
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
