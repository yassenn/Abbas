package ai.alal.desktop.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ai.alal.app.inference.ModelCatalog
import ai.alal.desktop.chat.ChatController
import ai.alal.desktop.chat.ChatEngine
import ai.alal.desktop.data.KeyPlace
import ai.alal.desktop.data.LockState
import ai.alal.desktop.data.SettingsRepository
import ai.alal.desktop.data.Vault
import ai.alal.desktop.docs.DocumentSearch
import ai.alal.desktop.docs.Library
import ai.alal.desktop.docs.Summaries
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
) {
    val chatUi = ChatUi()
    val documentsUi = DocumentsUi()
}

/** The app from start to unlocked: opens the store, then builds everything that needs it. */
class AppModel(
    private val vault: Vault,
    private val engine: ChatEngine,
    private val scope: CoroutineScope,
    private val startModel: String? = null,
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
        val chat = ChatController(
            engine, state.database.messages, scope,
            settings = { settings.settings.value },
            catalogue = { ModelCatalog.models },
            knowledge = DocumentSearch(state.database.knowledge),
        )
        val summaries = Summaries(state.database.summaries, state.database.knowledge, state.database.messages)
        session = Session(settings, chat, Library(state.database.knowledge, summaries, chat, scope), state.keyKeptIn)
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
