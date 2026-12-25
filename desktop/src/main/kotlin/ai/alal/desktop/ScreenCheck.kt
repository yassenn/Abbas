package ai.alal.desktop

import ai.alal.app.voice.neural.VoicePack
import ai.alal.app.voice.stt.TurnRecognizer
import ai.alal.desktop.voice.Audio
import ai.alal.desktop.voice.AudioOut
import ai.alal.desktop.voice.MicStream
import ai.alal.desktop.voice.Microphone
import ai.alal.desktop.voice.Synthesizer
import ai.alal.desktop.voice.VoiceParts

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import ai.alal.desktop.chat.ChatEngine
import ai.alal.desktop.chat.EngineOptions
import ai.alal.desktop.chat.LoadedModel
import ai.alal.desktop.chat.ModelState
import ai.alal.desktop.chat.ThinkingMarkers
import ai.alal.desktop.data.Keyring
import ai.alal.desktop.data.LockState
import ai.alal.desktop.data.Vault
import ai.alal.desktop.ui.AlalDesktopApp
import ai.alal.desktop.ui.AppModel
import ai.alal.desktop.ui.Destination
import ai.alal.desktop.ui.Shown
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.nio.file.Files
import kotlin.coroutines.ContinuationInterceptor

/**
 * `Alal --screen-check <folder>`: draws every screen of the app, with made-up test data,
 * and saves one picture of each in the folder. It proves that each screen can be drawn by
 * the packaged app. Nothing of the person's is read: the data lives in a scratch folder
 * that is removed afterwards, the key stays in memory, and a stand-in writes the replies.
 * Exit code 0 means every screen was drawn.
 */
@OptIn(ExperimentalComposeUiApi::class)
object ScreenCheck {
    private const val WIDTH = 1180
    private const val HEIGHT = 760
    private const val SCALE = 2f

    private const val QUESTION = "What should I check before opening the greenhouse in spring?"
    private const val ANSWER = "The notes list three things: clean the glass, test the vents and check the heater. " +
        "They also say to wait for night temperatures above five degrees."
    private const val SUMMARY = "- Clean the glass and test the vents before spring.\n" +
        "- Check the heater and wait for nights above five degrees.\n- Water in the morning, not the evening."

    private val NOTES = buildString {
        appendLine("Greenhouse notes (test document made by Alal's screen check)")
        appendLine()
        repeat(6) {
            appendLine("Before opening the greenhouse in spring, clean the glass, test the vents and check the heater. ")
            appendLine("Wait until night temperatures stay above five degrees. Water in the morning, not the evening. ")
            appendLine("Tomatoes go on the south side, lettuce on the north side, and herbs near the door. ")
            appendLine()
        }
    }

    /** A keyring that lives in memory, so the real one is never touched. */
    private class MemoryKeyring(private val reachable: Boolean) : Keyring {
        private val keys = HashMap<String, ByteArray>()
        override fun available() = reachable
        override fun load(database: File) = keys[database.absolutePath]?.copyOf()
        override fun store(database: File, key: ByteArray) { keys[database.absolutePath] = key.copyOf() }
        override fun delete(database: File) { keys.remove(database.absolutePath) }
    }

    /** Stands in for a model: fixed replies, no file, no native code. */
    private class DemoEngine : ChatEngine {
        override suspend fun load(path: String, options: EngineOptions) =
            LoadedModel("Stand-in model (screen check)", path, 0, threads = 4, contextTokens = options.contextTokens)

        override fun reply(messages: List<Pair<String, String>>, maxTokens: Int, temperature: Float): Flow<String> = flow {
            val summary = messages.firstOrNull()?.second?.contains("text-processing tool") == true
            (if (summary) SUMMARY else ANSWER).split(" ").forEachIndexed { i, word ->
                delay(25)
                emit(if (i == 0) word else " $word")
            }
        }

        override fun thinkingMarkers() = ThinkingMarkers.NONE
        override fun stop() = Unit
        override suspend fun reset() = Unit
    }

    /** Stands in for the speech engine and the sound devices: nothing is played or recorded. */
    private fun demoVoice() = VoiceParts(
        synthesizer = object : Synthesizer {
            override suspend fun load(pack: VoicePack, dir: File) = Unit
            override suspend fun synthesize(text: String, speakerId: Int, speed: Float): Audio? = null
            override fun release() = Unit
        },
        out = object : AudioOut {
            override val available = true
            override suspend fun play(audio: Audio) = Unit
            override fun stop() = Unit
        },
        microphone = object : Microphone {
            override val available = true
            override fun open() = object : MicStream {
                override fun read(frame: FloatArray): Int {
                    Thread.sleep(30)
                    frame.fill(0f)
                    return frame.size
                }
                override fun close() = Unit
            }
        },
        recognizer = {
            object : TurnRecognizer {
                override val streaming = true
                override fun accept(samples: FloatArray, count: Int) = "which plants go on the south side"
                override fun turnEnded() = false
                override fun finish() = ""
                override fun reset() = Unit
                override fun release() = Unit
            }
        },
        detector = { null },
    )

    fun run(outPath: String?): Int {
        val out = File(outPath ?: "screens").absoluteFile
        val scratch = Files.createTempDirectory("alal-screen-check").toFile()
        return try {
            check(out.isDirectory || out.mkdirs()) { "the folder ${out.path} could not be made" }
            val saved = runBlocking { draw(out, scratch) }
            println("self-test: screen check ok, $saved screens saved in ${out.path}")
            0
        } catch (e: Throwable) {
            println("self-test: FAILED, screen check: ${e.message ?: e.javaClass.simpleName}")
            1
        } finally {
            scratch.deleteRecursively()
        }
    }

    private suspend fun CoroutineScope.draw(out: File, scratch: File): Int {
        // One thread for the app's work and the drawing, like the window's own.
        val thread = coroutineContext[ContinuationInterceptor]!!
        val scope = CoroutineScope(thread + SupervisorJob())
        var saved = 0
        var frame = 0L

        suspend fun until(what: String, done: () -> Boolean) = try {
            withTimeout(30_000) { while (!done()) delay(20) }
        } catch (e: Exception) {
            error("timed out waiting for $what")
        }

        suspend fun shoot(scene: ImageComposeScene, name: String) {
            var bytes: ByteArray? = null
            // About a second of frames, so that anything read in the background has arrived and
            // every fade between screens and dialogs has ended.
            repeat(30) {
                frame += 34_000_000L
                val image = scene.render(frame)
                bytes = image.encodeToData(EncodedImageFormat.PNG)?.bytes
                image.close()
                delay(15)
            }
            val png = bytes ?: error("the screen “$name” could not be saved as a picture")
            check(png.size > 8_000) { "the screen “$name” came out empty" }
            File(out, "alal-screen-$name.png").writeBytes(png)
            saved++
            println("self-test: screen $name drawn")
        }

        try {
            // 1. First start without a keyring: the screen that asks for a passphrase.
            val locked = AppModel(Vault(File(scratch, "locked"), MemoryKeyring(false)), DemoEngine(), scope, voiceParts = demoVoice())
            locked.start()
            until("the lock screen") { locked.lock != null }
            check(locked.lock is LockState.NeedsPassphrase) { "the lock screen did not ask for a passphrase" }
            val lockScene = ImageComposeScene(WIDTH * 2, HEIGHT * 2, Density(SCALE), thread) { AlalDesktopApp(locked, null) }
            try { shoot(lockScene, "01-unlock") } finally { lockScene.close() }

            // 2. The app itself, unlocked, with test data.
            val model = AppModel(Vault(File(scratch, "open"), MemoryKeyring(true)), DemoEngine(), scope, File(scratch, "stand-in.gguf").path, demoVoice())
            model.start()
            until("the store to open") { model.session != null }
            val session = model.session!!
            until("the stand-in model") { session.chat.state.value.model is ModelState.Ready }

            val notes = File(scratch, "Greenhouse notes.txt").apply { writeText(NOTES) }
            session.library.add(listOf(notes))
            until("the test document") { session.library.state.value.let { it.working == null && it.documents.isNotEmpty() } }
            check(session.library.state.value.problem == null) { "the test document could not be added" }
            val document = session.library.state.value.documents.first()

            session.chat.send(QUESTION)
            until("the test reply") { session.chat.state.value.let { !it.busy && it.messages.size == 2 } }
            check(session.chat.state.value.messages.last().sources.isNotEmpty()) { "the test reply named no source document" }
            until("the conversation list") { session.chat.state.value.conversations.isNotEmpty() }
            val conversation = session.chat.state.value.conversations.first()

            check(session.library.summarizeDocument(document.id, document.title)) { "the test summary could not be started" }
            until("the test summary") { session.chat.state.value.task == null && session.library.state.value.summaries.isNotEmpty() }
            val summary = session.library.state.value.summaries.first()
            session.library.seenNewSummary()

            // Two made-up packs: empty files with the names a pack has. They are never loaded.
            val testVoice = File(scratch, "Test voice (screen check)").apply {
                File(this, "espeak-ng-data").mkdirs()
                File(this, "model.onnx").writeText("test")
                File(this, "tokens.txt").writeText("a 1\n")
            }
            val testRecognition = File(scratch, "Test recognition (screen check)").apply {
                mkdirs()
                listOf("encoder.onnx", "decoder.onnx", "joiner.onnx", "tokens.txt").forEach { File(this, it).writeText("test") }
            }
            session.voice.import(testVoice)
            until("the test voice pack") { session.voice.state.value.let { it.working == null && it.voices.isNotEmpty() } }
            session.voice.import(testRecognition)
            until("the test recognition pack") { session.voice.state.value.let { it.working == null && it.recognition != null } }
            check(session.voice.state.value.problem == null) { "a test pack could not be imported" }

            val scene = ImageComposeScene(WIDTH * 2, HEIGHT * 2, Density(SCALE), thread) { AlalDesktopApp(model, null) }
            try {
                shoot(scene, "02-chat")
                session.chatUi.renaming = conversation
                shoot(scene, "03-chat-rename")
                session.chatUi.renaming = null
                session.chatUi.deleting = conversation
                shoot(scene, "04-chat-delete")
                session.chatUi.deleting = null

                model.destination = Destination.Models
                shoot(scene, "05-models")

                model.destination = Destination.Documents
                session.documentsUi.show(Shown.Document(document.id))
                shoot(scene, "06-documents")
                session.documentsUi.renaming = Shown.Document(document.id)
                shoot(scene, "07-document-rename")
                session.documentsUi.renaming = null
                session.documentsUi.deleting = Shown.Document(document.id)
                shoot(scene, "08-document-delete")
                session.documentsUi.deleting = null
                session.documentsUi.show(Shown.Summary(summary.id))
                shoot(scene, "09-summary")

                model.destination = Destination.Settings
                shoot(scene, "10-settings")

                model.destination = Destination.Voice
                shoot(scene, "11-voice")
                session.voiceUi.deleting = session.voice.state.value.voices.first()
                shoot(scene, "12-voice-delete")
                session.voiceUi.deleting = null

                model.destination = Destination.Chat
                session.voice.conversation.start()
                until("conversation mode") { session.voice.conversation.state.value.let { it.active && it.heard.isNotEmpty() } }
                shoot(scene, "13-chat-conversation")
                session.voice.conversation.end()
            } finally {
                scene.close()
            }
            (model.lock as? LockState.Open)?.database?.close()
        } finally {
            scope.cancel()
        }
        return saved
    }
}
