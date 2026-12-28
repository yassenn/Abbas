package ai.alal.app.voice

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import ai.alal.app.voice.neural.CustomVoices
import ai.alal.app.voice.neural.NeuTtsPack
import ai.alal.app.voice.neural.NeuralSpeaker
import ai.alal.app.voice.neural.NeuralEngineType
import ai.alal.app.voice.neural.NeuralTtsEngine
import ai.alal.app.voice.neural.VoiceSpeakers
import ai.alal.app.voice.neural.VoicePack
import ai.alal.app.voice.neural.VoicePackManager
import ai.alal.app.voice.neural.VoicePacks
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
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
    private val customVoices = CustomVoices(appContext)
    private val neuralEngine = NeuralTtsEngine(
        llmOnGpu = { ai.alal.app.inference.LlamaEngineManager.shared(appContext).gpuInUse.value != null },
        nativeLibDir = appContext.applicationInfo.nativeLibraryDir,
        addedVoice = { customVoices.load(it) },
    )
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
            val id = speakerFor(pack)
            val name = speakers.firstOrNull { it.id == id }?.name
                ?: (if (pack.engine == NeuralEngineType.NEUTTS) customVoices.load(id)?.name else null)
                ?: "Voice $id"
            val engineName = pack.engine.label
            if (pack.speakers.size == 1 && pack.engine != NeuralEngineType.KOKORO) "$engineName · ${pack.speakers[0].name}" else "$engineName · $name"
        }
    }

    /** Speaks the sample sentence with an explicit pack/speaker (does not change the selection). */
    /**
     * Has a voice say [sentences] without playing them, then lets the voice model go so that the
     * recognizer has room. Null when it was stopped. End it early with [stopSilently].
     */
    suspend fun speakSilently(pack: VoicePack, speakerId: Int, sentences: List<String>, onSentence: (Int) -> Unit): List<FloatArray>? {
        stop()
        neuralEngine.load(pack, packManager.packDir(pack))
        try {
            return sentences.mapIndexed { i, sentence ->
                onSentence(i)
                neuralEngine.synthesize(sentence, speakerId, 1f) ?: return null
            }
        } finally {
            withContext(NonCancellable) { neuralEngine.release() }
        }
    }

    fun stopSilently() = neuralEngine.interrupt()

    fun preview(pack: VoicePack, speakerId: Int, name: String) {
        if (disposed || !packManager.isInstalled(pack)) return
        stop()
        _neuralError.value = null
        val gen = ++generation
        _speakingMessageId.value = "preview:${pack.id}:$speakerId"
        neuralSpeaker.speak(
            pack = pack,
            packDir = packManager.packDir(pack),
            chunks = listOf(SpeechChunk(if (isArabicPack(pack)) VoiceSpeakers.SAMPLE_DARIJA else VoiceSpeakers.sample(name), 0)),
            speakerId = speakerId,
            speed = _settings.value.speed,
            onError = { neuralFailed(it) },
        ) { if (gen == generation) _speakingMessageId.value = null }
    }

    /** The pack to speak with, or null when system TTS should be used (engine choice or nothing installed). */
    private fun activeNeuralPack(): VoicePack? {
        val s = _settings.value
        languagePack()?.let { return it }
        if (s.engine != VoiceEngineChoice.NEURAL) return null
        val chosen = VoicePacks.byId(s.packId)?.takeIf { packManager.isInstalled(it) }
        return chosen ?: packManager.installed().firstOrNull()
    }

    /**
     * Set while a voice conversation is held in a language that has its own voice ("ary"):
     * that voice then speaks, whatever voice is chosen for reading aloud. Null otherwise.
     */
    @Volatile var languageHint: String? = null
        set(value) {
            field = value
            refreshAvailability()
        }

    private fun languagePack(code: String? = languageHint): VoicePack? =
        if (code == "ary" && _highQualityDarija.value && packManager.isInstalled(NeuTtsPack.pack)) NeuTtsPack.pack
        else code?.let { VoicePacks.forLanguage(it) }?.takeIf { packManager.isInstalled(it) }

    /** Darija is spoken by the slower, more natural NeuTTS voice instead of Piper. Off unless switched on. */
    private val _highQualityDarija = MutableStateFlow(voicePrefs.getBoolean("darija_high_quality", false))
    val highQualityDarija: StateFlow<Boolean> = _highQualityDarija

    /** Which of the NeuTTS voices speaks. */
    private val _darijaSpeaker = MutableStateFlow(voicePrefs.getInt("darija_high_quality_speaker", 0))
    val darijaSpeaker: StateFlow<Int> = _darijaSpeaker

    fun setHighQualityDarija(on: Boolean) {
        _highQualityDarija.value = on
        voicePrefs.edit().putBoolean("darija_high_quality", on).apply()
        refreshAvailability()
    }

    fun setDarijaSpeaker(id: Int) {
        _darijaSpeaker.value = id
        voicePrefs.edit().putInt("darija_high_quality_speaker", id).apply()
        refreshAvailability()
    }

    private fun speakerFor(pack: VoicePack): Int = when (pack.id) {
        NeuTtsPack.pack.id -> _darijaSpeaker.value
        _settings.value.packId -> _settings.value.speakerId.coerceAtLeast(0)
        else -> 0
    }

    /** True when the voice for [code] is installed. */
    fun hasVoiceFor(code: String): Boolean = languagePack(code) != null

    private fun isArabicPack(pack: VoicePack?): Boolean = pack != null && pack.language.startsWith("ar")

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
        systemReady = true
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

        override fun onDone(utteranceId: String?) = utteranceEnded(utteranceId, failed = false)

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) = utteranceEnded(utteranceId, failed = true)

        override fun onStop(utteranceId: String?, interrupted: Boolean) = utteranceEnded(utteranceId, failed = true)
    }

    // System-voice queue bookkeeping. Utterance ids look like "generation:index".
    @Volatile private var sysQueued = 0
    @Volatile private var sysDone = 0
    @Volatile private var sysInputEnded = true

    private fun utteranceEnded(utteranceId: String?, failed: Boolean) {
        val parts = utteranceId?.split(":") ?: return
        if (parts.size != 2 || parts[0].toIntOrNull() != generation) return
        val index = parts[1].toIntOrNull() ?: return
        sysDone = maxOf(sysDone, index + 1)
        if (failed || (sysInputEnded && sysDone >= sysQueued)) _speakingMessageId.value = null
    }

    /** Loudness of the neural voice while it plays (0..1); 0 for the system voice. */
    val level: StateFlow<Float> get() = neuralSpeaker.level

    private fun isEnglish(pack: VoicePack?): Boolean =
        if (pack != null) pack.language.startsWith("en") || pack.language == "multi"
        else (appContext.resources.configuration.locales[0] ?: Locale.getDefault()).language == "en"

    @Volatile private var stream: SpeechStream? = null
    @Volatile private var streamId: String? = null
    @Volatile private var streamNeural = false
    /** Speed of a stream whose voice is not chosen yet; null once it is. */
    @Volatile private var undecidedRate: Float? = null
    /** The system voice was set up, whether or not a neural one is installed. */
    @Volatile private var systemReady = false

    /**
     * A voice conversation opened or closed. While open, the voice is loaded ahead of the
     * first reply and kept loaded between replies.
     */
    fun setConversationOpen(open: Boolean) {
        if (disposed) return
        neuralEngine.hold(open)
        if (open) activeNeuralPack()?.let { neuralSpeaker.warmUp(it, packManager.packDir(it)) }
    }

    /** Speaks a finished text. */
    fun speak(messageId: String, text: String, rate: Float) {
        if (!beginStream(messageId, rate)) return
        endStream(messageId, text)
    }

    /**
     * Starts speaking a reply that is still being written. Follow with [feed] each time the
     * text grows and [endStream] when it is complete. Returns false when nothing can speak.
     */
    fun beginStream(messageId: String, rate: Float): Boolean {
        if (disposed) return false
        val pack = activeNeuralPack()
        if (pack == null && !systemVoiceReady()) return false
        if (languageHint == null && languagePack("ary") != null) {
            // Arabic text read with an English voice is noise, and so is the reverse: the voice is
            // chosen once the first words show the language.
            stop()
            generation++
            _neuralError.value = null
            streamId = messageId
            undecidedRate = rate
            _speakingMessageId.value = messageId
            return true
        }
        return openStream(messageId, rate, pack)
    }

    private fun systemVoiceReady(): Boolean = tts != null && systemReady

    /** The voice for [text] when both an Arabic and another voice could speak. Null is the system voice. */
    private fun packFor(text: String): VoicePack? {
        if (ArabicScript.isMostlyArabic(text)) return languagePack("ary")
        val pack = activeNeuralPack()
        if (!isArabicPack(pack)) return pack
        return packManager.installed().firstOrNull { !isArabicPack(it) } ?: if (systemVoiceReady()) null else pack
    }

    /** Chooses the voice of a stream that waited for its first words. False when there is no stream to feed. */
    private fun decideVoice(messageId: String, text: String, complete: Boolean): Boolean {
        val rate = undecidedRate ?: return true
        if (!complete && text.count { it.isLetter() } < LETTERS_TO_DECIDE) return false
        return openStream(messageId, rate, packFor(text))
    }

    private fun openStream(messageId: String, rate: Float, pack: VoicePack?): Boolean {
        stop()
        val gen = ++generation
        _neuralError.value = null
        stream = SpeechStream(isEnglish(pack), isArabicPack(pack))
        streamId = messageId
        streamNeural = pack != null
        _speakingMessageId.value = messageId
        if (ai.alal.app.BuildConfig.DEBUG) android.util.Log.i("AlalVoice", "begin stream: pack=${pack?.id ?: "system"} speaker=${_settings.value.speakerId} rate=$rate")
        if (pack != null) {
            neuralSpeaker.begin(
                pack = pack,
                packDir = packManager.packDir(pack),
                speakerId = speakerFor(pack),
                speed = rate,
                onError = { neuralFailed(it) },
            ) { if (gen == generation) _speakingMessageId.value = null }
        } else {
            sysQueued = 0
            sysDone = 0
            sysInputEnded = false
            tts?.setSpeechRate(rate.coerceIn(0.5f, 2.0f))
        }
        return true
    }

    /** [fullText] is the whole reply so far. Sentences that are complete are queued. */
    fun feed(messageId: String, fullText: String) {
        if (streamId != messageId || !decideVoice(messageId, fullText, complete = false)) return
        val s = stream ?: return
        queue(s.push(fullText))
    }

    fun endStream(messageId: String, fullText: String) {
        if (streamId != messageId || !decideVoice(messageId, fullText, complete = true)) return
        val s = stream ?: return
        queue(s.finish(fullText))
        stream = null
        streamId = null
        if (streamNeural) {
            neuralSpeaker.endInput()
        } else {
            sysInputEnded = true
            if (sysDone >= sysQueued) _speakingMessageId.value = null
        }
    }

    /** True while [messageId] is being fed through [feed]. */
    fun isStreaming(messageId: String): Boolean = streamId == messageId

    private fun queue(chunks: List<SpeechChunk>) {
        if (chunks.isEmpty()) return
        if (ai.alal.app.BuildConfig.DEBUG) android.util.Log.i("AlalVoice", "queued ${chunks.size} chunk(s), chars=${chunks.map { it.text.length }}")
        if (streamNeural) {
            neuralSpeaker.enqueue(chunks)
            return
        }
        val engine = tts ?: return
        val gen = generation
        val maxChunk = (TextToSpeech.getMaxSpeechInputLength() - 1).coerceIn(1, 1500)
        for (chunk in chunks) {
            for (piece in SpeechText.chunk(chunk.text, maxChunk)) {
                if (engine.speak(piece, TextToSpeech.QUEUE_ADD, null, "$gen:${sysQueued++}") != TextToSpeech.SUCCESS) {
                    stop()
                    return
                }
            }
            if (chunk.pauseAfterMs > 0) {
                engine.playSilentUtterance(chunk.pauseAfterMs.toLong(), TextToSpeech.QUEUE_ADD, "$gen:${sysQueued++}")
            }
        }
    }

    fun stop() {
        if (ai.alal.app.BuildConfig.DEBUG) android.util.Log.i("AlalVoice", "stop (was speaking=${_speakingMessageId.value != null})")
        generation++
        stream = null
        streamId = null
        undecidedRate = null
        sysInputEnded = true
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

/** Letters of a reply that are seen before its voice is chosen. */
private const val LETTERS_TO_DECIDE = 12
