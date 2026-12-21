package ai.alal.app.voice

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Voice settings, stored locally in SharedPreferences. */
class VoicePrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("voice_prefs", Context.MODE_PRIVATE)

    private val _voiceInputEnabled = MutableStateFlow(prefs.getBoolean(KEY_INPUT, true))
    val voiceInputEnabled: StateFlow<Boolean> = _voiceInputEnabled

    private val _autoRead = MutableStateFlow(prefs.getBoolean(KEY_AUTO_READ, false))
    val autoRead: StateFlow<Boolean> = _autoRead

    private val _speechRate = MutableStateFlow(prefs.getFloat(KEY_RATE, 1.0f).coerceIn(0.5f, 2.0f))
    val speechRate: StateFlow<Float> = _speechRate

    /**
     * Speaking over a reply stops it even on the loudspeaker. Off unless switched on: measured
     * on a Galaxy S25, the echo canceller lets enough of Alal's own voice through that it
     * stopped itself one to three seconds into every reply.
     */
    private val _bargeInOnSpeaker = MutableStateFlow(prefs.getBoolean(KEY_BARGE_IN, false))
    val bargeInOnSpeaker: StateFlow<Boolean> = _bargeInOnSpeaker

    /** The language the hands-free voice conversation is held in. */
    private val _conversationLanguage = MutableStateFlow(VoiceLanguage.byCode(prefs.getString(KEY_LANGUAGE, null)))
    val conversationLanguage: StateFlow<VoiceLanguage> = _conversationLanguage

    fun setConversationLanguage(v: VoiceLanguage) {
        _conversationLanguage.value = v
        prefs.edit().putString(KEY_LANGUAGE, v.code).apply()
    }

    fun setBargeInOnSpeaker(v: Boolean) {
        _bargeInOnSpeaker.value = v
        prefs.edit().putBoolean(KEY_BARGE_IN, v).apply()
    }

    fun setVoiceInputEnabled(v: Boolean) {
        _voiceInputEnabled.value = v
        prefs.edit().putBoolean(KEY_INPUT, v).apply()
    }

    fun setAutoRead(v: Boolean) {
        _autoRead.value = v
        prefs.edit().putBoolean(KEY_AUTO_READ, v).apply()
    }

    fun setSpeechRate(v: Float) {
        val r = v.coerceIn(0.5f, 2.0f)
        _speechRate.value = r
        prefs.edit().putFloat(KEY_RATE, r).apply()
    }

    private companion object {
        const val KEY_INPUT = "voice_input_enabled"
        const val KEY_AUTO_READ = "auto_read_replies"
        const val KEY_RATE = "speech_rate"
        const val KEY_BARGE_IN = "barge_in_on_speaker"
        const val KEY_LANGUAGE = "conversation_language"
    }
}

/** Bundles speech input, speech output and settings. Main thread only. */
class VoiceController(context: Context) {
    val prefs = VoicePrefs(context)
    val input = SpeechInput(context)
    val output = SpeechOutput(context)

    fun speak(messageId: String, text: String) {
        input.cancel()
        output.speak(messageId, text, prefs.speechRate.value)
    }

    /** Starts reading a reply that is still being written; see [SpeechOutput.beginStream]. */
    fun beginReply(messageId: String): Boolean {
        input.cancel()
        return output.beginStream(messageId, prefs.speechRate.value)
    }

    fun stopSpeaking() = output.stop()

    fun dispose() {
        input.dispose()
        output.dispose()
    }
}
