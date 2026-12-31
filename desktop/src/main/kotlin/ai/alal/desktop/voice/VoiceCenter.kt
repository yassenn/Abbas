package ai.alal.desktop.voice

import ai.alal.app.voice.VoiceSettings
import ai.alal.app.voice.neural.VoicePack
import ai.alal.app.voice.neural.VoiceSpeaker
import ai.alal.app.voice.neural.VoiceSpeakers
import ai.alal.app.voice.stt.PackFile
import ai.alal.app.voice.stt.SttKind
import ai.alal.app.voice.stt.SttPack
import ai.alal.app.voice.stt.SttPacks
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
    /** The chosen speech recognition pack. */
    val recognitionId: String? = null,
    /** What is being imported right now, in words for the person. */
    val working: String? = null,
    val problem: String? = null,
    val microphone: Boolean = false,
    val output: Boolean = false,
) {
    val voices: List<InstalledPack> get() = packs.filter { it.kind == PackKind.Voice }
    val recognitions: List<InstalledPack> get() = packs.filter { it.kind == PackKind.Recognition }

    /** The pack that writes down what is said: the chosen one, else the English one, else any. */
    val recognition: InstalledPack?
        get() = recognitions.firstOrNull { it.id == recognitionId } ?: recognitions.firstOrNull { it.id == SttPacks.english.id } ?: recognitions.firstOrNull()

    /** The voice replies are read with: the chosen one, or the first installed. */
    val voice: InstalledPack? get() = voices.firstOrNull { it.id == settings.packId } ?: voices.firstOrNull()
    val canSpeak: Boolean get() = voice != null && output
    val canListen: Boolean get() = recognition != null && microphone
}

/** A pack from Alal's list that can be downloaded. */
data class PackDownload(
    val id: String, val name: String, val kind: PackKind,
    /** Its files, each with its own checksum. An archive comes first. */
    val files: List<PackFile>,
    val note: String, val licence: String, val recommended: Boolean,
) {
    /** The page the pack's first file is published on. */
    val page: String = files.first().url.let {
        if ("/releases/download/" in it) it.replace("/releases/download/", "/releases/tag/").substringBeforeLast('/') else it.substringBefore("/resolve/")
    }

    companion object {
        /**
         * Packs whose file was replaced on its host after Alal's list was made (seen 2026-12-26 with
         * scripts/check-downloads.py). A download could only fail its checksum, so it is not offered;
         * an archive that does match the list can still be imported.
         */
        val WITHDRAWN = setOf("kokoro-int8-multi-lang-v1_1")

        fun of(pack: VoicePack) = PackDownload(
            pack.id, pack.displayName, PackKind.Voice,
            pack.files.ifEmpty { listOf(PackFile(pack.archiveName, pack.url, pack.sha256, pack.sizeBytes)) + pack.extraFiles.map { PackFile(it.fileName, it.url, it.sha256, it.sizeBytes) } },
            // The notes are the Android app's; what they say of phones does not help here.
            pack.note.split(". ").map { it.trim().trimEnd('.') }.filter { it.isNotEmpty() && "phone" !in it }.joinToString("") { "$it. " }.trim(),
            pack.license, pack.recommended,
        )

        fun of(pack: SttPack) = PackDownload(
            pack.id, pack.displayName, PackKind.Recognition,
            pack.files.ifEmpty { listOf(PackFile(pack.archiveName, pack.url, pack.sha256, pack.sizeBytes)) },
            if (pack.kind == SttKind.AUDIO_LLM) "Moroccan Arabic, with the French and English words mixed in. Text appears when you stop talking." else "Text appears while you talk.",
            pack.license, pack.id == SttPacks.english.id,
        )
    }
}

/** Everything voice does, without any UI: packs, the chosen voice, speaking, listening. */

class VoiceCenter(
    private val library: VoiceLibrary,
    private val store: SettingsDao,
    chat: ChatController,
    private val scope: CoroutineScope,
    private val parts: VoiceParts,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val _state = MutableStateFlow(VoiceState(settings = readSettings(), recognitionId = store.all()[KEY_RECOGNITION]))
    val state: StateFlow<VoiceState> = _state.asStateFlow()

    val speaker = Speaker(scope, parts.synthesizer, parts.out, ::activeVoice)
    val dictation = Dictation(scope, parts.microphone, { newRecognizer()?.also { (it as? AudioRecognizer)?.untilStopped() } }, io)
    val conversation = ConversationLoop(scope, chat, speaker, parts.microphone, ::newRecognizer, parts.detector, io)

    init {
        scope.launch { refresh() }
    }

    /** Imports a pack folder or archive. Problems are put in [VoiceState.problem]. */
    fun import(source: File) {
        if (_state.value.working != null) return
        _state.update { it.copy(working = "Importing ${source.name}…", problem = null) }
        scope.launch { importNow(source) { library.import(source) } }
    }

    /** Installs a pack whose files Alal downloaded into [folder], then removes the folder. Waits for an import under way. */
    suspend fun importDownloaded(pack: PackDownload, folder: File) {
        state.first { it.working == null }
        try {
            importNow(folder) { library.install(pack, folder) }
        } finally {
            withContext(io + NonCancellable) { folder.deleteRecursively() }
        }
    }

    /** Packs Alal can download: every one has a pinned checksum. */
    fun downloadable(): List<PackDownload> =
        (library.notInstalled().map(PackDownload::of) + library.recognitionNotInstalled().map(PackDownload::of))
            .filter { pack -> pack.id !in PackDownload.WITHDRAWN && pack.files.all { it.sha256.isNotBlank() && it.url.startsWith("https://") } }

    private suspend fun importNow(source: File, install: () -> InstalledPack) {
        _state.update { it.copy(working = "Importing ${source.name}…", problem = null) }
        run {
            var problem: String? = null
            try {
                withContext(io) { install() }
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

    fun chooseRecognition(packId: String) {
        _state.update { it.copy(recognitionId = packId) }
        scope.launch { withContext(io) { store.put(KEY_RECOGNITION, packId) } }
    }

    private fun activeVoice(): ActiveVoice? {
        val now = _state.value
        val pack = now.voice ?: return null
        return ActiveVoice(pack.voice ?: return null, pack.dir, now.settings.speakerId, now.settings.speed)
    }

    /** A recogniser of the chosen pack for another listener (Control), or null when no pack is installed. */
    fun recognizer(): TurnRecognizer? = newRecognizer()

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
        private const val KEY_RECOGNITION = "voice_recognition"
        private const val KEY_PACK = "voice_pack"
        private const val KEY_SPEAKER = "voice_speaker"
        private const val KEY_SPEED = "voice_speed"
    }
}
