package ai.alal.desktop

import ai.alal.app.data.ModelConfig
import ai.alal.app.voice.SpeechPlan
import ai.alal.app.voice.SpeechStream
import ai.alal.app.voice.conversation.ConversationEffect
import ai.alal.app.voice.conversation.ConversationEvent
import ai.alal.app.voice.conversation.ConversationMachine
import ai.alal.app.voice.conversation.ConversationPhase
import ai.alal.app.voice.conversation.ConversationState
import ai.alal.app.voice.neural.NeuralEngineType
import ai.alal.app.voice.neural.Sha256Verify
import ai.alal.app.voice.neural.VoicePack
import ai.alal.app.voice.stt.TurnRecognizer
import ai.alal.desktop.chat.ChatController
import ai.alal.desktop.chat.ChatEngine
import ai.alal.desktop.chat.EngineOptions
import ai.alal.desktop.chat.LoadedModel
import ai.alal.desktop.chat.Role
import ai.alal.desktop.chat.ThinkingMarkers
import ai.alal.desktop.data.AlalDatabase
import ai.alal.desktop.data.AppSettings
import ai.alal.desktop.models.ImportCheck
import ai.alal.desktop.models.ModelCheckCache
import ai.alal.desktop.models.ModelFiles
import ai.alal.desktop.voice.ActiveVoice
import ai.alal.desktop.voice.Audio
import ai.alal.desktop.voice.AudioOut
import ai.alal.desktop.voice.ConversationLoop
import ai.alal.desktop.voice.Dictation
import ai.alal.desktop.voice.MicStream
import ai.alal.desktop.voice.Microphone
import ai.alal.desktop.voice.PackImportException
import ai.alal.desktop.voice.PackKind
import ai.alal.desktop.voice.Speaker
import ai.alal.desktop.voice.SpeechDetector
import ai.alal.desktop.voice.Synthesizer
import ai.alal.desktop.voice.VoiceCenter
import ai.alal.desktop.voice.VoiceLibrary
import ai.alal.desktop.voice.VoiceParts
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Voice, with stand-ins for the speech engine and the sound devices: no pack, no sound. */
class VoiceTest {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    @After
    fun tearDown() = scope.cancel()

    private fun waitFor(what: String, done: () -> Boolean) {
        val until = System.currentTimeMillis() + 15_000
        while (!done()) {
            if (System.currentTimeMillis() > until) fail("timed out waiting for $what")
            Thread.sleep(10)
        }
    }

    private class FakeSynth : Synthesizer {
        val texts = CopyOnWriteArrayList<String>()
        val speeds = CopyOnWriteArrayList<Float>()
        override suspend fun load(pack: VoicePack, dir: File) = Unit
        override suspend fun synthesize(text: String, speakerId: Int, speed: Float): Audio {
            texts += text
            speeds += speed
            return Audio(FloatArray(160), 16_000)
        }
        override fun release() = Unit
    }

    private class FakeOut : AudioOut {
        override val available = true
        val plays = AtomicInteger()
        val stops = AtomicInteger()

        @Volatile
        var hold: CompletableDeferred<Unit>? = null
        override suspend fun play(audio: Audio) {
            plays.incrementAndGet()
            hold?.await()
        }
        override fun stop() {
            stops.incrementAndGet()
            hold?.complete(Unit)
        }
    }

    /** A microphone that gives silence for as long as it is read. */
    private class FakeMic : Microphone {
        override val available = true
        val opened = AtomicInteger()
        val closed = AtomicInteger()
        override fun open() = object : MicStream {
            init { opened.incrementAndGet() }
            override fun read(frame: FloatArray): Int {
                Thread.sleep(2)
                frame.fill(0f)
                return frame.size
            }
            override fun close() { closed.incrementAndGet() }
        }
    }

    /** Hears [say] once: the turn ends after three frames. Then it hears nothing more. */
    private class FakeRecognizer(@Volatile var say: String?) : TurnRecognizer {
        override val streaming = true
        private var frames = 0

        @Volatile
        var released = false
        override fun accept(samples: FloatArray, count: Int): String {
            frames++
            return say.orEmpty()
        }
        override fun turnEnded() = say != null && frames >= 3
        override fun finish(): String = say.orEmpty().also { say = null; frames = 0 }
        override fun reset() { frames = 0 }
        override fun release() { released = true }
    }

    private class FakeEngine : ChatEngine {
        override suspend fun load(path: String, options: EngineOptions) =
            LoadedModel("tiny", path, 1024, threads = 4, contextTokens = options.contextTokens)
        override fun reply(messages: List<Pair<String, String>>, maxTokens: Int, temperature: Float): Flow<String> = flow {
            for (piece in listOf("It is sunny today.", " Enjoy the garden.")) {
                delay(30)
                emit(piece)
            }
        }
        override fun thinkingMarkers() = ThinkingMarkers.NONE
        override fun stop() = Unit
        override suspend fun reset() = Unit
    }

    private val testVoice = VoicePack(
        id = "test-voice", displayName = "Test voice", engine = NeuralEngineType.PIPER, language = "en",
        approxSizeMb = 1, url = "https://example.invalid/test-voice.tar.bz2", sha256 = "",
    )

    private fun speaker(synth: FakeSynth, out: FakeOut, speed: Float = 1f) =
        Speaker(scope, synth, out) { ActiveVoice(testVoice, File("."), 0, speed) }

    // Sentence splitting for speech (the Android app's shared code, as the desktop uses it).

    @Test
    fun `a reply is cut into sentences for speech`() {
        val chunks = SpeechPlan.plan("Hello there. How are you today? I am fine.")
        assertEquals(3, chunks.size)
        assertTrue(chunks[0].text.startsWith("Hello"))
        assertTrue(chunks[1].text.endsWith("?"))
        assertTrue(chunks.all { it.pauseAfterMs >= 0 })
    }

    @Test
    fun `a reply that is still being written gives only its finished sentences`() {
        val stream = SpeechStream()
        val early = stream.push("The first sentence is finished. The second one is not fin").joinToString(" ") { it.text }
        assertTrue(early.contains("first"))
        assertFalse(early.contains("second"))
        val full = "The first sentence is finished. The second one is not finished yet."
        val rest = stream.finish(full).joinToString(" ") { it.text }
        assertTrue(rest.contains("second"))
        assertFalse(rest.contains("first"))
    }

    @Test
    fun `the speaker reads sentence by sentence at the chosen speed and falls silent`() {
        val synth = FakeSynth()
        val out = FakeOut()
        val speaker = speaker(synth, out, speed = 1.5f)
        speaker.speak("m1", "One sentence here. Another one follows.")
        assertEquals("m1", speaker.state.value.speakingId)
        waitFor("the end of speech") { speaker.state.value.speakingId == null }
        assertEquals(2, synth.texts.size)
        assertEquals(2, out.plays.get())
        assertTrue(synth.speeds.all { it == 1.5f })
        assertNull(speaker.state.value.problem)
    }

    @Test
    fun `stop ends speech at once`() {
        val synth = FakeSynth()
        val out = FakeOut().apply { hold = CompletableDeferred() }
        val speaker = speaker(synth, out)
        speaker.speak("m1", "One sentence here. Another one follows. And a third.")
        waitFor("the first sentence") { out.plays.get() == 1 }
        speaker.stop()
        assertNull(speaker.state.value.speakingId)
        assertTrue(out.stops.get() >= 1)
        Thread.sleep(100)
        assertEquals(1, out.plays.get())
    }

    @Test
    fun `without a voice the speaker says why and stays silent`() {
        val speaker = Speaker(scope, FakeSynth(), FakeOut()) { null }
        speaker.speak("m1", "Hello.")
        assertNull(speaker.state.value.speakingId)
        assertNotNull(speaker.state.value.problem)
    }

    // The conversation-mode state machine (shared with Android) and the loop that drives it.

    @Test
    fun `the conversation machine goes from listening to thinking to speaking and back`() {
        var s = ConversationState()
        assertTrue(s.transcribing)
        var step = ConversationMachine.reduce(s, ConversationEvent.Heard("   "))
        assertEquals(ConversationPhase.Listening, step.state.phase)
        step = ConversationMachine.reduce(s, ConversationEvent.Heard("Hello"))
        assertEquals(ConversationPhase.Thinking, step.state.phase)
        assertEquals(listOf(ConversationEffect.Send), step.effects)
        s = ConversationMachine.reduce(step.state, ConversationEvent.Reply(generating = true, speaking = false)).state
        assertEquals(ConversationPhase.Thinking, s.phase)
        s = ConversationMachine.reduce(s, ConversationEvent.Reply(generating = false, speaking = true)).state
        assertEquals(ConversationPhase.Speaking, s.phase)
        assertTrue(s.watchingForBargeIn)
        step = ConversationMachine.reduce(s, ConversationEvent.Reply(generating = false, speaking = false))
        assertEquals(ConversationPhase.Listening, step.state.phase)
        assertEquals(listOf(ConversationEffect.FreshTurn), step.effects)
    }

    @Test
    fun `speaking over a reply stops it, and pause and mute close the microphone`() {
        val speaking = ConversationState(phase = ConversationPhase.Speaking, sawReply = true)
        val barge = ConversationMachine.reduce(speaking, ConversationEvent.BargeIn)
        assertEquals(ConversationPhase.Listening, barge.state.phase)
        assertEquals(listOf(ConversationEffect.StopReply), barge.effects)
        assertTrue(ConversationMachine.reduce(ConversationState(), ConversationEvent.BargeIn).effects.isEmpty())

        val paused = ConversationMachine.reduce(speaking, ConversationEvent.Pause(true))
        assertFalse(paused.state.micOpen)
        assertEquals(listOf(ConversationEffect.StopReply), paused.effects)
        val muted = ConversationMachine.reduce(ConversationState(), ConversationEvent.Mute(true))
        assertFalse(muted.state.transcribing)
        assertEquals(listOf(ConversationEffect.FreshTurn), ConversationMachine.reduce(muted.state, ConversationEvent.Mute(false)).effects)

        val waiting = ConversationState(phase = ConversationPhase.Thinking)
        assertEquals(ConversationPhase.Listening, ConversationMachine.reduce(waiting, ConversationEvent.ReplyTimeout).state.phase)
    }

    private fun chat(): ChatController {
        val db = AlalDatabase.open(File(tempDir(), "alal.db"), randomKey())
        return ChatController(
            FakeEngine(), db.messages, scope, io = Dispatchers.Unconfined,
            settings = { AppSettings() }, catalogue = { emptyList<ModelConfig>() },
        ).also {
            it.loadModel("/models/tiny.gguf")
            waitFor("the stand-in model") { it.state.value.canSend }
        }
    }

    @Test
    fun `conversation mode sends what was heard, reads the reply and listens again`() {
        val chat = chat()
        val synth = FakeSynth()
        val out = FakeOut()
        val mic = FakeMic()
        val recognizer = FakeRecognizer("hello there")
        val speaker = speaker(synth, out)
        val loop = ConversationLoop(scope, chat, speaker, mic, { recognizer }, { null }, replyTimeoutMs = 2_000)
        loop.start()
        assertTrue(loop.state.value.active)
        waitFor("the reply") { chat.state.value.let { it.messages.size == 2 && !it.generating } }
        assertEquals("Hello there", chat.state.value.messages.first { it.role == Role.User }.text)
        waitFor("the reply read aloud") { synth.texts.size == 2 }
        waitFor("listening again") {
            loop.state.value.conversation.phase == ConversationPhase.Listening && speaker.state.value.speakingId == null
        }
        assertTrue(loop.state.value.active)
        assertFalse(loop.state.value.bargeIn)
        assertEquals(2, chat.state.value.messages.size)

        loop.end()
        assertFalse(loop.state.value.active)
        waitFor("the microphone to close") { mic.closed.get() == 1 && recognizer.released }
    }

    @Test
    fun `conversation mode does not start without a recognition pack and says why`() {
        val chat = chat()
        val loop = ConversationLoop(scope, chat, speaker(FakeSynth(), FakeOut()), FakeMic(), { null }, { null })
        loop.start()
        waitFor("the problem") { loop.state.value.problem != null }
        assertFalse(loop.state.value.active)
        assertTrue(chat.state.value.messages.isEmpty())
    }

    @Test
    fun `push to talk hands back what was said when it is stopped`() {
        val mic = FakeMic()
        val recognizer = FakeRecognizer("write this down")
        val dictation = Dictation(scope, mic, { recognizer })
        var said: String? = null
        dictation.start { said = it }
        waitFor("hearing") { dictation.state.value.heard.isNotEmpty() }
        assertTrue(dictation.state.value.listening)
        dictation.stop()
        waitFor("the text") { said != null }
        assertEquals("Write this down", said)
        waitFor("the end of listening") { !dictation.state.value.listening && recognizer.released && mic.closed.get() == 1 }
    }

    // Importing packs.

    private fun archive(file: File, entries: Map<String, String>) {
        TarArchiveOutputStream(BZip2CompressorOutputStream(file.outputStream())).use { tar ->
            for ((name, text) in entries) {
                val bytes = text.toByteArray()
                val entry = TarArchiveEntry(name)
                entry.size = bytes.size.toLong()
                tar.putArchiveEntry(entry)
                tar.write(bytes)
                tar.closeArchiveEntry()
            }
        }
    }

    private val piperFiles = mapOf(
        "test-voice/model.onnx" to "not really a model",
        "test-voice/tokens.txt" to "a 1\n",
        "test-voice/espeak-ng-data/phontab" to "x",
    )

    @Test
    fun `an archive from the list is imported when its checksum matches`() {
        val root = tempDir()
        val file = File(tempDir(), "test-voice.tar.bz2").also { archive(it, piperFiles) }
        val library = VoiceLibrary(root, voices = listOf(testVoice.copy(sha256 = Sha256Verify.hex(file))), recognition = emptyList())
        val pack = library.import(file)
        assertEquals("test-voice", pack.id)
        assertEquals("Test voice", pack.name)
        assertEquals(PackKind.Voice, pack.kind)
        assertTrue(pack.listed)
        assertTrue(pack.verified)
        assertTrue(File(pack.dir, "model.onnx").isFile)
        assertEquals(listOf("test-voice"), library.installed().map { it.id })
        assertTrue(library.notInstalled().isEmpty())
        library.delete(pack)
        assertTrue(library.installed().isEmpty())
    }

    @Test
    fun `an archive with the wrong checksum is refused and nothing of it is kept`() {
        val root = tempDir()
        val file = File(tempDir(), "test-voice.tar.bz2").also { archive(it, piperFiles) }
        val library = VoiceLibrary(root, voices = listOf(testVoice.copy(sha256 = "0".repeat(64))), recognition = emptyList())
        try {
            library.import(file)
            fail("the archive was imported")
        } catch (e: PackImportException) {
            assertTrue(e.message!!.contains("different"))
        }
        assertTrue(library.installed().isEmpty())
        assertTrue(root.walkTopDown().none { it.isFile })
    }

    @Test
    fun `an archive that reaches outside its folder is refused`() {
        val root = tempDir()
        val file = File(tempDir(), "other-voice.tar.bz2").also { archive(it, piperFiles + ("test-voice/../../../evil.txt" to "x")) }
        val library = VoiceLibrary(root, voices = emptyList(), recognition = emptyList())
        try {
            library.import(file)
            fail("the archive was imported")
        } catch (e: PackImportException) {
            assertTrue(e.message!!.contains("could not be unpacked"))
        }
        assertFalse(File(root.parentFile, "evil.txt").exists())
        assertFalse(File(root, "evil.txt").exists())
        assertTrue(library.installed().isEmpty())
        assertTrue(File(root, "voice-packs").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `a folder is imported as a voice or as speech recognition by what is in it`() {
        val root = tempDir()
        val library = VoiceLibrary(root, voices = emptyList(), recognition = emptyList())
        val voice = File(tempDir(), "My voice").apply {
            File(this, "espeak-ng-data").mkdirs()
            File(this, "en.onnx").writeText("m")
            File(this, "tokens.txt").writeText("a 1\n")
        }
        val recognition = File(tempDir(), "My recognition").apply {
            mkdirs()
            listOf("encoder.onnx", "decoder.onnx", "joiner.onnx", "tokens.txt").forEach { File(this, it).writeText("m") }
        }
        val v = library.import(voice)
        assertEquals(PackKind.Voice, v.kind)
        assertFalse(v.listed)
        assertFalse(v.verified)
        assertEquals(NeuralEngineType.PIPER, v.voice!!.engine)
        val r = library.import(recognition)
        assertEquals(PackKind.Recognition, r.kind)
        assertEquals(2, library.installed().size)
        // The folders that were imported are left as they were.
        assertTrue(File(voice, "en.onnx").isFile)

        val incomplete = File(tempDir(), "Half a voice").apply { mkdirs(); File(this, "en.onnx").writeText("m") }
        try {
            library.import(incomplete)
            fail("an incomplete pack was imported")
        } catch (e: PackImportException) {
            assertTrue(e.message!!.contains("not a complete"))
        }
        assertEquals(2, library.installed().size)
    }

    @Test
    fun `the voice centre keeps the chosen voice and speed in the encrypted settings`() {
        val dir = tempDir()
        val dbFile = File(dir, "alal.db")
        val key = randomKey()
        var db = AlalDatabase.open(dbFile, key)
        val library = VoiceLibrary(dir, voices = emptyList(), recognition = emptyList())
        library.import(File(tempDir(), "My voice").apply {
            File(this, "espeak-ng-data").mkdirs()
            File(this, "en.onnx").writeText("m")
            File(this, "tokens.txt").writeText("a 1\n")
        })
        val parts = VoiceParts(FakeSynth(), FakeOut(), FakeMic(), { FakeRecognizer(null) }, { null as SpeechDetector? })
        val chat = chat()
        val center = VoiceCenter(library, db.settings, chat, scope, parts, io = Dispatchers.Unconfined)
        waitFor("the packs") { center.state.value.voices.size == 1 }
        assertTrue(center.state.value.canSpeak)
        assertFalse(center.state.value.canListen)
        center.chooseVoice("My_voice")
        center.setSpeed(1.52f)
        center.setSpeed(9f)
        assertEquals(2.0f, center.state.value.settings.speed)
        center.setSpeed(1.52f)
        assertEquals(1.5f, center.state.value.settings.speed)
        waitFor("the settings to be saved") { db.settings.all()["voice_speed"] == "1.5" }
        db.close()
        db = AlalDatabase.open(dbFile, key)
        val again = VoiceCenter(library, db.settings, chat, scope, parts, io = Dispatchers.Unconfined)
        assertEquals(1.5f, again.state.value.settings.speed)
        assertEquals("My_voice", again.state.value.settings.packId)
        db.close()
    }

    // The checksum cache.

    @Test
    fun `a model's checksum is read once and again only when the file changes`() {
        val file = File(tempDir(), "Tiny-Q4.gguf").apply { writeText("GGUF not really a model") }
        val sha = ModelFiles.sha256(file)
        val list = listOf(
            ModelConfig(id = "test", name = "Test", ggufFile = "Tiny-Q4.gguf", baseUrl = "https://huggingface.co/x/", estimatedRamBytes = 1, sha256 = sha)
        )
        val saved = HashMap<String, String>()
        var reads = 0
        val cache = ModelCheckCache({ saved[it] }, { k, v -> saved[k] = v }) { reads++; ModelFiles.sha256(it) }

        assertTrue(cache.check(file, list) is ImportCheck.Verified)
        assertTrue(cache.check(file, list) is ImportCheck.Verified)
        assertEquals(1, reads)
        // A second cache over the same saved values (the next start of the app) does not read either.
        assertTrue(ModelCheckCache({ saved[it] }, { k, v -> saved[k] = v }) { reads++; "" }.check(file, list) is ImportCheck.Verified)
        assertEquals(1, reads)

        // Same size, later change time: read again.
        assertTrue(file.setLastModified(file.lastModified() + 5_000))
        assertTrue(cache.check(file, list) is ImportCheck.Verified)
        assertEquals(2, reads)

        // Changed contents: read again, and refused.
        file.appendText("!")
        assertTrue(cache.check(file, list) is ImportCheck.Mismatch)
        assertEquals(3, reads)
        assertTrue(cache.check(file, list) is ImportCheck.Mismatch)
        assertEquals(3, reads)

        // A file that is not in the list is never read.
        assertEquals(ImportCheck.NotListed, cache.check(File(file.parentFile, "Other.gguf").apply { writeText("x") }, list))
        assertEquals(3, reads)
    }
}
