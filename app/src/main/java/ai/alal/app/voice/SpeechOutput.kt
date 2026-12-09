package ai.alal.app.voice

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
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

    init {
        tts = TextToSpeech(appContext) { status -> onInit(status) }
    }

    private fun onInit(status: Int) {
        val engine = tts ?: return
        if (disposed) {
            engine.shutdown()
            return
        }
        if (status != TextToSpeech.SUCCESS) {
            _availability.value = TtsAvailability.Unavailable("Text-to-speech is not available on this device.")
            return
        }
        val locale = appContext.resources.configuration.locales[0] ?: Locale.getDefault()
        val voice = pickOfflineVoice(engine, locale)
        if (voice == null || engine.setVoice(voice) != TextToSpeech.SUCCESS) {
            _availability.value = TtsAvailability.Unavailable(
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
        val engine = tts ?: return
        if (disposed || _availability.value != TtsAvailability.Ready) return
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
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
        _speakingMessageId.value = null
    }

    fun dispose() {
        disposed = true
        generation++
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        }
        tts = null
        _speakingMessageId.value = null
    }
}
