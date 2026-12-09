package ai.alal.app.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

sealed interface SpeechInputState {
    object Idle : SpeechInputState
    object Listening : SpeechInputState
    data class Partial(val text: String) : SpeechInputState
    data class Final(val text: String) : SpeechInputState
    data class Error(val message: String) : SpeechInputState
}

/**
 * On-device speech-to-text. Must be created and used on the main thread.
 *
 * API 31+: only SpeechRecognizer.createOnDeviceSpeechRecognizer is used; if no on-device
 * recognizer exists we report [OFFLINE_MISSING] instead of falling back to a cloud one.
 * API 26-30: voice input is unavailable (no on-device-only API; EXTRA_PREFER_OFFLINE is
 * only a hint, so the default recognizer is never used). Transcripts are never logged.
 */
class SpeechInput(context: Context) {
    private val appContext = context.applicationContext
    private val _state = MutableStateFlow<SpeechInputState>(SpeechInputState.Idle)
    val state: StateFlow<SpeechInputState> = _state

    private var recognizer: SpeechRecognizer? = null
    private var disposed = false

    init {
        checkMain()
    }

    private fun checkMain() {
        check(Looper.myLooper() == Looper.getMainLooper()) { "SpeechInput must be used on the main thread" }
    }

    fun start() {
        checkMain()
        if (disposed) return
        val rec = ensureRecognizer() ?: return
        _state.value = SpeechInputState.Listening
        try {
            rec.startListening(buildIntent())
        } catch (e: Exception) {
            fail("Voice input could not start.")
        }
    }

    /** Stop listening; the recognizer still delivers a final result. */
    fun stop() {
        checkMain()
        try {
            recognizer?.stopListening()
        } catch (_: Exception) {
        }
    }

    /** Abort without delivering a result. */
    fun cancel() {
        checkMain()
        try {
            recognizer?.cancel()
        } catch (_: Exception) {
        }
        _state.value = SpeechInputState.Idle
    }

    /** Called by the UI after it consumed a Final or Error state. */
    fun reset() {
        _state.value = SpeechInputState.Idle
    }

    fun dispose() {
        checkMain()
        disposed = true
        destroyRecognizer()
        _state.value = SpeechInputState.Idle
    }

    private fun destroyRecognizer() {
        try {
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (_: Exception) {
        }
        recognizer = null
    }

    private fun fail(message: String) {
        _state.value = SpeechInputState.Error(message)
    }

    private fun ensureRecognizer(): SpeechRecognizer? {
        recognizer?.let { return it }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            fail(UNSUPPORTED_MESSAGE)
            return null
        }
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)) {
            fail(OFFLINE_MISSING)
            return null
        }
        val created = SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
        created.setRecognitionListener(listener)
        recognizer = created
        return created
    }

    private fun buildIntent(): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }

    private fun firstResult(bundle: Bundle?): String =
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        override fun onPartialResults(partialResults: Bundle?) {
            val text = firstResult(partialResults)
            if (text.isNotBlank()) _state.value = SpeechInputState.Partial(text)
        }

        override fun onResults(results: Bundle?) {
            val text = firstResult(results)
            _state.value = if (text.isBlank()) SpeechInputState.Idle else SpeechInputState.Final(text)
        }

        override fun onError(error: Int) {
            when (error) {
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> fail("Didn't catch that. Try again.")
                // 12 = ERROR_LANGUAGE_NOT_SUPPORTED, 13 = ERROR_LANGUAGE_UNAVAILABLE (API 31).
                SpeechRecognizer.ERROR_NETWORK,
                SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                SpeechRecognizer.ERROR_SERVER,
                12, 13 -> fail(OFFLINE_MISSING)
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                    fail("Microphone permission is required for voice input.")
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                    destroyRecognizer()
                    fail("Speech recognizer is busy. Try again.")
                }
                SpeechRecognizer.ERROR_CLIENT -> _state.value = SpeechInputState.Idle
                else -> fail("Voice input failed (code $error).")
            }
        }
    }

    companion object {
        /** Below Android 12 there is no on-device-only recognizer API, so voice input is off. */
        val isSupported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

        const val UNSUPPORTED_MESSAGE = "Voice input needs Android 12+ (on-device recognizer)"

        const val OFFLINE_MISSING =
            "Offline speech pack not installed. Install an offline language pack in your phone's speech settings."
    }
}
