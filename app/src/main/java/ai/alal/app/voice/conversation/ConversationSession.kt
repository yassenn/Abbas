package ai.alal.app.voice.conversation

import ai.alal.app.voice.VoiceController
import ai.alal.app.voice.stt.SttPack
import ai.alal.app.voice.stt.SttPackManager
import ai.alal.app.voice.stt.AudioLlmRecognizer
import ai.alal.app.voice.stt.SttKind
import ai.alal.app.voice.stt.StreamingRecognizer
import ai.alal.app.voice.stt.TurnRecognizer
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One hands-free voice conversation: listens, sends what was said, lets the reply be read
 * aloud, and listens again. Everything runs on the phone. Audio is never stored and what is
 * said is never logged; the only record is the chat itself.
 *
 * Public methods are for the main thread.
 */
class ConversationSession(
    context: Context,
    private val voice: VoiceController,
    private val pack: SttPack,
    private val onSend: (String) -> Unit,
    private val onStopGeneration: () -> Unit,
) {
    private val appContext = context.applicationContext
    private val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(ConversationState())
    val state: StateFlow<ConversationState> = _state

    /** What the person is saying right now, as far as it has been understood. */
    private val _partial = MutableStateFlow("")
    val partial: StateFlow<String> = _partial

    /** Loudness at the microphone, 0..1. */
    private val _micLevel = MutableStateFlow(0f)
    val micLevel: StateFlow<Float> = _micLevel

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    /** False until speech recognition is loaded. */
    private val _ready = MutableStateFlow(false)
    val ready: StateFlow<Boolean> = _ready

    /** True while what was just said is being turned into text (recognizers that wait for the pause). */
    private val _understanding = MutableStateFlow(false)
    val understanding: StateFlow<Boolean> = _understanding

    @Volatile private var activeRecognizer: TurnRecognizer? = null

    /** True when speaking over Alal stops the reply; otherwise only a tap does. */
    private val _voiceBargeIn = MutableStateFlow(false)
    val voiceBargeIn: StateFlow<Boolean> = _voiceBargeIn

    @Volatile private var snapshot = ConversationState()
    private val freshTurn = AtomicBoolean(true)
    private val keepPreRoll = AtomicBoolean(false)
    private var micJob: Job? = null
    private var timeoutJob: Job? = null
    private var focusLost = false
    private var inBackground = false
    private var ended = false

    private val focusRequest: AudioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        .setOnAudioFocusChangeListener({ change ->
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    focusLost = true
                    applyPause()
                }
                AudioManager.AUDIOFOCUS_GAIN -> {
                    focusLost = false
                    applyPause()
                }
            }
        }, main)
        .build()

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = refreshRoute()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = refreshRoute()
    }

    /** Headphones were pulled out: stop talking instead of carrying on through the loudspeaker. */
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) interrupt()
        }
    }

    fun start() {
        if (micJob != null || ended) return
        voice.input.cancel()
        voice.stopSpeaking()
        voice.output.setConversationOpen(true)
        if (audio.requestAudioFocus(focusRequest) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) focusLost = true
        audio.registerAudioDeviceCallback(deviceCallback, main)
        ContextCompat.registerReceiver(
            appContext, noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        refreshRoute()
        applyPause()
        micJob = scope.launch(Dispatchers.Default) { micLoop() }
    }

    /** Tell the session what the reply is doing; call whenever either value changes. */
    fun reply(generating: Boolean, speaking: Boolean) = dispatch(ConversationEvent.Reply(generating, speaking))

    /** Cut the reply short and listen. */
    fun interrupt() = dispatch(ConversationEvent.BargeIn)

    fun setMuted(on: Boolean) = dispatch(ConversationEvent.Mute(on, if (on) _partial.value else ""))

    /** The screen went off or the app left the foreground: the microphone is released. */
    fun setInBackground(on: Boolean) {
        inBackground = on
        applyPause()
    }

    /** Take the audio back after a call or another app. */
    fun resume() {
        focusLost = audio.requestAudioFocus(focusRequest) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        applyPause()
    }

    fun end() {
        if (ended) return
        ended = true
        timeoutJob?.cancel()
        if (_state.value.phase != ConversationPhase.Listening) stopReply()
        activeRecognizer?.cancel()
        voice.output.setConversationOpen(false)
        scope.cancel()
        try {
            audio.abandonAudioFocusRequest(focusRequest)
            audio.unregisterAudioDeviceCallback(deviceCallback)
            appContext.unregisterReceiver(noisyReceiver)
        } catch (_: Exception) {
        }
        _micLevel.value = 0f
    }

    private fun applyPause() = dispatch(ConversationEvent.Pause(focusLost || inBackground))

    private fun refreshRoute() {
        val headset = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in HEADSET_TYPES }
        // With a headset the microphone cannot hear the reply. On the loudspeaker it can, so
        // speaking over Alal only works where the phone removes the echo.
        _voiceBargeIn.value = headset ||
            (MicCapture.echoCancellerAvailable && voice.prefs.bargeInOnSpeaker.value)
        bargeInMs = if (headset) BargeInDetector.HEADSET_MS else BargeInDetector.SPEAKER_MS
    }

    @Volatile private var bargeInMs = BargeInDetector.SPEAKER_MS

    private fun dispatch(event: ConversationEvent) {
        if (ended) return
        val step = ConversationMachine.reduce(_state.value, event)
        if (ai.alal.app.BuildConfig.DEBUG) android.util.Log.i("AlalVoice", "event ${event.javaClass.simpleName}${if (event is ConversationEvent.Reply) " gen=${event.generating} speak=${event.speaking}" else ""} -> ${step.state.phase} fx=${step.effects}")
        _state.value = step.state
        snapshot = step.state
        for (fx in step.effects) when (fx) {
            ConversationEffect.Send -> {
                val text = when (event) {
                    is ConversationEvent.Heard -> event.text
                    is ConversationEvent.Mute -> event.heard
                    else -> ""
                }
                onSend(text)
                timeoutJob?.cancel()
                timeoutJob = scope.launch {
                    delay(REPLY_TIMEOUT_MS)
                    dispatch(ConversationEvent.ReplyTimeout)
                }
            }
            ConversationEffect.StopReply -> stopReply()
            ConversationEffect.FreshTurn -> {
                freshTurn.set(true)
                _partial.value = ""
            }
        }
        if (step.state.phase != ConversationPhase.Listening) _partial.value = ""
    }

    private fun stopReply() {
        voice.stopSpeaking()
        onStopGeneration()
    }

    private fun fail(message: String) {
        _error.value = message
    }

    private suspend fun micLoop() {
        val mic = MicCapture()
        var recognizer: TurnRecognizer? = null
        var vad: Vad? = null
        try {
            try {
                val dir = SttPackManager(appContext).packDir(pack)
                recognizer = if (pack.kind == SttKind.AUDIO_LLM) AudioLlmRecognizer(appContext, dir, VAD_ASSET)
                else StreamingRecognizer(dir)
                activeRecognizer = recognizer
                vad = Vad(
                    assetManager = appContext.assets,
                    config = VadModelConfig(
                        sileroVadModelConfig = SileroVadModelConfig(
                            model = VAD_ASSET, threshold = 0.5f, minSilenceDuration = 0.1f,
                            minSpeechDuration = 0.1f, windowSize = MicCapture.FRAME, maxSpeechDuration = 30f,
                        ),
                        sampleRate = MicCapture.SAMPLE_RATE, numThreads = 1, provider = "cpu", debug = false,
                    ),
                )
            } catch (t: Throwable) {
                withContext(Dispatchers.Main) { fail("Speech recognition could not start.") }
                return
            }
            _ready.value = true
            val frame = FloatArray(MicCapture.FRAME)
            val preRoll = PreRoll(MicCapture.SAMPLE_RATE * PRE_ROLL_MS / 1000)
            var skipFrames = 0
            var wasWatching = false
            var lastText = ""
            var needMs = bargeInMs
            var detectorNow = BargeInDetector(needMs)
            while (scope.isActive) {
                val s = snapshot
                if (!s.micOpen) {
                    // Muted or paused: let go of the microphone completely.
                    if (mic.isOpen) {
                        mic.close()
                        _micLevel.value = 0f
                    }
                    delay(80)
                    continue
                }
                if (!mic.isOpen) {
                    try {
                        mic.open()
                    } catch (e: Exception) {
                        val msg = e.message ?: "The microphone could not be opened."
                        withContext(Dispatchers.Main) { fail(msg) }
                        return
                    }
                    freshTurn.set(true)
                }
                val n = mic.read(frame)
                if (n <= 0) {
                    mic.close()
                    delay(200)
                    continue
                }
                _micLevel.value = MicCapture.level(frame, n)

                if (s.transcribing) {
                    if (keepPreRoll.getAndSet(false)) {
                        // Someone cut in: what they said while Alal was still talking counts.
                        freshTurn.set(false)
                        recognizer.reset()
                        val before = preRoll.drain()
                        if (before.isNotEmpty()) recognizer.accept(before)
                        skipFrames = 0
                    } else if (freshTurn.getAndSet(false)) {
                        recognizer.reset()
                        preRoll.drain()
                        // Skip the tail of Alal's own voice.
                        skipFrames = if (wasWatching) SETTLE_MS / MicCapture.FRAME_MS else 0
                        lastText = ""
                    }
                    wasWatching = false
                    if (skipFrames > 0) {
                        skipFrames--
                        continue
                    }
                    val text = recognizer.accept(frame, n)
                    if (text != lastText) {
                        lastText = text
                        _partial.value = TranscriptText.tidy(text)
                    }
                    if (recognizer.turnEnded()) {
                        if (!recognizer.streaming) {
                            _understanding.value = true
                            _micLevel.value = 0f
                        }
                        val heard = try {
                            TranscriptText.tidy(recognizer.finish())
                        } finally {
                            _understanding.value = false
                        }
                        // Transcribing took a moment: what the microphone queued meanwhile is stale.
                        if (!recognizer.streaming) mic.close()
                        lastText = ""
                        if (TranscriptText.hasWords(heard)) {
                            withContext(Dispatchers.Main) { dispatch(ConversationEvent.Heard(heard)) }
                        } else {
                            _partial.value = ""
                        }
                    }
                } else {
                    if (!wasWatching) {
                        wasWatching = true
                        vad.reset()
                        preRoll.drain()
                        if (needMs != bargeInMs) {
                            needMs = bargeInMs
                            detectorNow = BargeInDetector(needMs)
                        }
                        detectorNow.reset()
                    }
                    preRoll.add(frame, n)
                    if (_voiceBargeIn.value) {
                        vad.acceptWaveform(frame)
                        while (!vad.empty()) vad.pop()
                        if (detectorNow.onFrame(vad.isSpeechDetected(), MicCapture.FRAME_MS)) {
                            detectorNow.reset()
                            keepPreRoll.set(true)
                            withContext(Dispatchers.Main) { dispatch(ConversationEvent.BargeIn) }
                        }
                    }
                }
            }
        } finally {
            mic.close()
            activeRecognizer = null
            _understanding.value = false
            recognizer?.release()
            try {
                vad?.release()
            } catch (_: Throwable) {
            }
        }
    }

    companion object {
        const val VAD_ASSET = "vad/silero_vad.onnx"
        private const val REPLY_TIMEOUT_MS = 8_000L
        private const val PRE_ROLL_MS = 1_200
        private const val SETTLE_MS = 250

        private val HEADSET_TYPES = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID,
            26, // TYPE_BLE_HEADSET (API 31)
        )
    }
}
