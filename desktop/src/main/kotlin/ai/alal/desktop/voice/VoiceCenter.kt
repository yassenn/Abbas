package ai.alal.desktop.voice

import ai.alal.app.voice.VoiceSettings
import ai.alal.app.voice.neural.VoiceSpeaker
import ai.alal.app.voice.neural.VoiceSpeakers
import ai.alal.app.voice.stt.TurnRecognizer
import ai.alal.desktop.chat.ChatController
import ai.alal.desktop.data.SettingsDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File

data class VoiceState(
    val packs: List<InstalledPack> = emptyList(),
    /** The chosen voice, the speaker within it and the speed: the Android app's settings class. */
    val settings: VoiceSettings = VoiceSettings(),
    /** What is being imported right now, in words for the person. */
    val working: String? = null,
    val problem: String? = null,
    val microphone: Boolean = false,
    val output: Boolean = false,
) {
    val voices: List<InstalledPack> get() = packs.filter { it.kind == PackKind.Voice }
    val recognition: InstalledPack? get() = packs.firstOrNull { it.kind == PackKind.Recognition }

    /** The voice replies are read with: the chosen one, or the first installed. */
    val voice: InstalledPack? get() = voices.firstOrNull { it.id == settings.packId } ?: voices.firstOrNull()
    val canSpeak: Boolean get() = voice != null && output
    val canListen: Boolean get() = recognition != null && microphone
}

/** Everything voice does, without any UI: packs, the chosen voice, speaking, listening. */
/** A pack from Alal's list that can be downloaded. */
data class PackDownload(val id: String, val name: String, val url: String, val sha256: String, val sizeBytes: Long, val archiveName: String)

class VoiceCenter(
    private val library: VoiceLibrary,
    private val store: SettingsDao,
    chat: ChatController,
    private val scope: CoroutineScope,
    private val parts: VoiceParts,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _state = MutableStateFlow(VoiceState(settings = readSettings()))
    val state: StateFlow<VoiceState> = _state.asStateFlow()

    val speaker = Speaker(scope, parts.synthesizer, parts.out, ::activeVoice)
    val dictation = Dictation(scope, parts.microphone, ::newRecognizer, io)
    val conversation = ConversationLoop(scope, chat, speaker, parts.microphone, ::newRecognizer, parts.detector, io)

    init {
        scope.launch { refresh() }
    }

    /** Imports a pack folder or archive. Problems are put in [VoiceState.problem]. */
    fun import(source: File) {
        if (_state.value.working != null) return
        _state.update { it.copy(working = "Importing ${source.name}…", problem = null) }
        scope.launch { importNow(source) }
    }

    /** Installs an archive Alal downloaded, then removes the archive. Waits for an import under way. */
    suspend fun importDownloaded(source: File) {
        state.first { it.working == null }
        try {
            importNow(source)
        } finally {
            withContext(io + NonCancellable) { source.delete() }
        }
    }

    /** Packs Alal can download: every one has a pinned checksum. */
    fun downloadable(): List<PackDownload> =
        library.notInstalled().filter { it.downloadable && it.extraFiles.isEmpty() && it.url.startsWith("https://") }
            .map { PackDownload(it.id, it.displayName, it.url, it.sha256, it.sizeBytes, it.archiveName) } +
            listOfNotNull(library.recognitionToGet()?.let { PackDownload(it.id, "English speech recognition", it.url, it.sha256, it.sizeBytes, it.archiveName) })

    private suspend fun importNow(source: File) {
        _state.update { it.copy(working = "Importing ${source.name}…", problem = null) }
        run {
            var problem: String? = null
            try {
                withContext(io) { library.import(source) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: PackImportException) {
                problem = e.message
            } catch (e: Exception) {
                problem = "“${source.name}” could not be imported."
            }
            refresh()
            _state.update { it.copy(working = null, problem = problem) }
        }
    }

    fun delete(pack: InstalledPack) {
        speaker.stop()
        scope.launch {
            withContext(io) {
                if (pack.kind == PackKind.Voice) parts.synthesizer.release()
                library.delete(pack)
            }
            refresh()
        }
    }

    fun chooseVoice(packId: String) = change { it.copy(packId = packId, speakerId = 0) }

    fun chooseSpeaker(id: Int) = change { it.copy(speakerId = id) }

    fun setSpeed(speed: Float) = change { it.copy(speed = (Math.round(speed.coerceIn(MIN_SPEED, MAX_SPEED) * 20f) / 20f)) }

    /** The speakers of a voice pack, with the names the Android app gives them. */
    fun speakers(pack: InstalledPack): List<VoiceSpeaker> = pack.voice?.let { VoiceSpeakers.forPack(it, pack.dir) }.orEmpty()

    /** Reads a short sample with the chosen voice. */
    fun preview() {
        val voice = _state.value.voice ?: return
        val name = speakers(voice).firstOrNull { it.id == _state.value.settings.speakerId }?.name ?: voice.name
        speaker.speak(PREVIEW_ID, VoiceSpeakers.sample(name))
    }

    fun dismissProblem() = _state.update { it.copy(problem = null) }

    /** Packs from Alal's list that are not installed, as "name: archive file". */
    fun notInstalled(): List<Pair<String, String>> =
        library.notInstalled().map { it.displayName to it.archiveName } +
            if (_state.value.recognition == null) listOf("English speech recognition" to library.recognitionArchive) else emptyList()

    private fun activeVoice(): ActiveVoice? {
        val now = _state.value
        val pack = now.voice ?: return null
        return ActiveVoice(pack.voice ?: return null, pack.dir, now.settings.speakerId, now.settings.speed)
    }

    private fun newRecognizer(): TurnRecognizer? = _state.value.recognition?.let { parts.recognizer(it.dir) }

    private fun change(how: (VoiceSettings) -> VoiceSettings) {
        val before = _state.value.settings
        val after = how(before)
        if (after == before) return
        _state.update { it.copy(settings = after) }
        scope.launch {
            withContext(io) {
                // One save at a time, each writing what is chosen at that moment: two quick changes
                // can then never be saved in the wrong order.
                synchronized(saving) {
                    val latest = _state.value.settings
                    store.put(KEY_PACK, latest.packId.orEmpty())
                    store.put(KEY_SPEAKER, latest.speakerId.toString())
                    store.put(KEY_SPEED, latest.speed.toString())
                }
            }
        }
    }

    private val saving = Any()

    private fun readSettings(): VoiceSettings {
        val saved = store.all()
        return VoiceSettings(
            packId = saved[KEY_PACK]?.takeIf { it.isNotEmpty() },
            speakerId = saved[KEY_SPEAKER]?.toIntOrNull() ?: 0,
            speed = saved[KEY_SPEED]?.toFloatOrNull()?.coerceIn(MIN_SPEED, MAX_SPEED) ?: 1.0f,
        )
    }

    private suspend fun refresh() {
        val (packs, devices) = withContext(io) { library.installed() to (parts.microphone.available to parts.out.available) }
        _state.update { it.copy(packs = packs, microphone = devices.first, output = devices.second) }
    }

    companion object {
        const val MIN_SPEED = 0.5f
        const val MAX_SPEED = 2.0f
        const val PREVIEW_ID = "preview"
        private const val KEY_PACK = "voice_pack"
        private const val KEY_SPEAKER = "voice_speaker"
        private const val KEY_SPEED = "voice_speed"
    }
}
