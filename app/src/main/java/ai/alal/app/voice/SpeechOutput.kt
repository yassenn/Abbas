package ai.alal.app.voice

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import ai.alal.app.voice.neural.NeuralSentences
import ai.alal.app.voice.neural.NeuralSpeaker
import ai.alal.app.voice.neural.NeuralEngineType
import ai.alal.app.voice.neural.NeuralTtsEngine
import ai.alal.app.voice.neural.VoiceSpeakers
import ai.alal.app.voice.neural.VoicePack
import ai.alal.app.voice.neural.VoicePackManager
import ai.alal.app.voice.neural.VoicePacks
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

sealed interface TtsAvailability {
    object Initializing : TtsAvailability
    object Ready : TtsAvailability
    data class Unavailable(val message: String) : TtsAvailability
}

/**
 * On-device text-to-speech. Only voices that do not require a network connection are used;
 * if none exist for the locale, read-aloud is disabled with a message. Spoken text is never logged.
 */
class SpeechOutput(context: Context) {
    private val appContext = context.applicationContext
    private val _availability = MutableStateFlow<TtsAvailability>(TtsAvailability.Initializing)
    val availability: StateFlow<TtsAvailability> = _availability
    private val _speakingMessageId = MutableStateFlow<String?>(null)
    val speakingMessageId: StateFlow<String?> = _speakingMessageId

    private var tts: TextToSpeech? = null
    @Volatile private var generation = 0
    @Volatile private var disposed = false

    private val packManager = VoicePackManager(appContext)
    private val neuralEngine = NeuralTtsEngine()
    private val neuralSpeaker = NeuralSpeaker(neuralEngine)
    private val voicePrefs = appContext.getSharedPreferences("voice_prefs", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<VoiceSettings> = _settings

    /** "Neural voice failed: …" while the last neural attempt failed; null otherwise. Never silent. */
    private val _neuralError = MutableStateFlow<String?>(null)
    val neuralError: StateFlow<String?> = _neuralError

    /** "Speaking with: Kokoro · Bella" or "System voice". */
    private val _activeVoice = MutableStateFlow("System voice")
    val activeVoice: StateFlow<String> = _activeVoice

    private fun loadSettings() = VoiceSettings(
        engine = if (voicePrefs.getString("tts_engine", "NEURAL") == "SYSTEM") VoiceEngineChoice.SYSTEM else VoiceEngineChoice.NEURAL,
        packId = voicePrefs.getString("tts_pack_id", null),
        speakerId = voicePrefs.getInt("tts_speaker_id", 0),
        speed = voicePrefs.getFloat("speech_rate", 1.0f).coerceIn(0.5f, 2.0f),
    )

    fun updateSettings(transform: (VoiceSettings) -> VoiceSettings) {
        val s = transform(_settings.value)
        _settings.value = s
        voicePrefs.edit()
            .putString("tts_engine", s.engine.name)
            .putString("tts_pack_id", s.packId)
            .putInt("tts_speaker_id", s.speakerId)
            .putFloat("speech_rate", s.speed.coerceIn(0.5f, 2.0f))
            .apply()
        refreshAvailability()
    }

    private fun neuralFailed(message: String) {
        _neuralError.value = "Neural voice failed: $message"
    }

    private fun updateActiveVoice() {
        val pack = activeNeuralPack()
        _activeVoice.value = if (pack == null) "System voice" else {
            val speakers = VoiceSpeakers.forPack(pack, packManager.packDir(pack))
            val name = speakers.firstOrNull { it.id == _settings.value.speakerId }?.name ?: "Voice ${_settings.value.speakerId}"
            val engineName = if (pack.engine == NeuralEngineType.KOKORO) "Kokoro" else "Piper"
            if (pack.speakers.size == 1 && pack.engine == NeuralEngineType.PIPER) "$engineName · ${pack.speakers[0].name}" else "$engineName · $name"
        }
    }

    /** Speaks the sample sentence with an explicit pack/speaker (does not change the selection). */
    fun preview(pack: VoicePack, speakerId: Int, name: String) {
        if (disposed || !packManager.isInstalled(pack)) return
        stop()
        _neuralError.value = null
        val gen = ++generation
        _speakingMessageId.value = "preview:${pack.id}:$speakerId"
        neuralSpeaker.speak(
            pack = pack,
            packDir = packManager.packDir(pack),
            sentences = listOf(VoiceSpeakers.sample(name)),
            speakerId = speakerId,
            speed = _settings.value.speed,
            onError = { neuralFailed(it) },
        ) { if (gen == generation) _speakingMessageId.value = null }
    }

    /** The pack to speak with, or null when system TTS should be used (engine choice or nothing installed). */
    private fun activeNeuralPack(): VoicePack? {
        val s = _settings.value
        if (s.engine != VoiceEngineChoice.NEURAL) return null
        val chosen = VoicePacks.byId(s.packId)?.takeIf { packManager.isInstalled(it) }
        return chosen ?: packManager.installed().firstOrNull()
    }

    /** Call after installing/deleting a voice pack so availability reflects it. */
    fun refreshAvailability() {
        if (disposed) return
        updateActiveVoice()
        if (activeNeuralPack() != null) _availability.value = TtsAvailability.Ready
        else if (tts == null) _availability.value = TtsAvailability.Initializing
    }

    private fun setUnavailable(message: String) {
        _availability.value = if (activeNeuralPack() != null) TtsAvailability.Ready else TtsAvailability.Unavailable(message)
    }

    init {
        // So neural-voice failures reach About → Diagnostics even if no model was loaded yet.
        try {
            ai.alal.app.inference.ModelLoadLog.attach(ai.alal.app.data.SecurityUtils.getEncryptedPrefs(appContext))
        } catch (_: Exception) {
        }
        tts = TextToSpeech(appContext) { status -> onInit(status) }
        refreshAvailability()
    }

    private fun onInit(status: Int) {
        val engine = tts ?: return
        if (disposed) {
            engine.shutdown()
            return
        }
        if (status != TextToSpeech.SUCCESS) {
            setUnavailable("Text-to-speech is not available on this device.")
            return
        }
        val locale = appContext.resources.configuration.locales[0] ?: Locale.getDefault()
        val voice = pickOfflineVoice(engine, locale)
        if (voice == null || engine.setVoice(voice) != TextToSpeech.SUCCESS) {
            setUnavailable(
                "No offline voice installed for ${locale.displayLanguage}. Read-aloud is disabled. " +
                    "Install an offline voice in your phone's text-to-speech settings."
            )
            return
        }
        engine.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        engine.setOnUtteranceProgressListener(progressListener)
        _availability.value = TtsAvailability.Ready
    }

    private fun pickOfflineVoice(engine: TextToSpeech, locale: Locale): Voice? {
        val all: Set<Voice> = try {
            engine.voices ?: emptySet()
        } catch (e: Exception) {
            emptySet()
        }
        val candidates = all.filter {
            !it.isNetworkConnectionRequired &&
                !requiresNetwork(it) &&
                !it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) &&
                it.locale.language == locale.language
        }
        return candidates.firstOrNull { it.locale.country == locale.country } ?: candidates.firstOrNull()
    }

    private fun requiresNetwork(v: Voice): Boolean {
        val f = v.features ?: return false
        return f.contains(TextToSpeech.Engine.KEY_FEATURE_NETWORK_SYNTHESIS) ||
            f.contains(TextToSpeech.Engine.KEY_FEATURE_NETWORK_RETRIES_COUNT) ||
            f.contains(TextToSpeech.Engine.KEY_FEATURE_NETWORK_TIMEOUT_MS)
    }

    private val progressListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {}

        override fun onDone(utteranceId: String?) {
            finishIfLast(utteranceId, requireLast = true)
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            finishIfLast(utteranceId, requireLast = false)
        }

        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            finishIfLast(utteranceId, requireLast = false)
        }
    }

    /** Utterance ids look like "generation:index:total". Stale generations are ignored. */
    private fun finishIfLast(utteranceId: String?, requireLast: Boolean) {
        val parts = utteranceId?.split(":") ?: return
        if (parts.size != 3) return
        val gen = parts[0].toIntOrNull() ?: return
        val index = parts[1].toIntOrNull() ?: return
        val total = parts[2].toIntOrNull() ?: return
        if (gen != generation) return
        if (!requireLast || index == total - 1) _speakingMessageId.value = null
    }

    fun speak(messageId: String, text: String, rate: Float) {
        if (disposed) return
        val pack = activeNeuralPack()
        if (pack != null) {
            stop()
            val sentences = NeuralSentences.split(text)
            if (sentences.isEmpty()) return
            val gen = ++generation
            _speakingMessageId.value = messageId
            _neuralError.value = null
            neuralSpeaker.speak(
                pack = pack,
                packDir = packManager.packDir(pack),
                sentences = sentences,
                speakerId = _settings.value.speakerId.coerceAtLeast(0),
                speed = rate,
                onError = { neuralFailed(it) },
            ) { if (gen == generation) _speakingMessageId.value = null }
            return
        }
        val engine = tts ?: return
        if (_availability.value != TtsAvailability.Ready) return
        stop()
        val maxChunk = (TextToSpeech.getMaxSpeechInputLength() - 1).coerceIn(1, 1500)
        val chunks = SpeechText.prepare(text, maxChunk)
        if (chunks.isEmpty()) return
        val gen = ++generation
        engine.setSpeechRate(rate.coerceIn(0.5f, 2.0f))
        _speakingMessageId.value = messageId
        chunks.forEachIndexed { i, chunk ->
            val result = engine.speak(chunk, TextToSpeech.QUEUE_ADD, null, "$gen:$i:${chunks.size}")
            if (result != TextToSpeech.SUCCESS) {
                stop()
                return
            }
        }
    }

    fun stop() {
        generation++
        neuralSpeaker.stop()
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
        _speakingMessageId.value = null
    }

    @OptIn(DelicateCoroutinesApi::class)
    fun dispose() {
        disposed = true
        generation++
        neuralSpeaker.dispose()
        kotlinx.coroutines.GlobalScope.launch { neuralEngine.release() }
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        }
        tts = null
        _speakingMessageId.value = null
    }
}
