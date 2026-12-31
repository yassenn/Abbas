package ai.alal.desktop

import ai.alal.app.data.AgentScheduleEntity
import ai.alal.app.mcp.ApprovalDecision
import ai.alal.app.mcp.MemoryKind
import ai.alal.desktop.agent.AgentModel
import ai.alal.desktop.agent.Replier
import ai.alal.desktop.ui.AgentSection
import kotlinx.coroutines.flow.flowOf

import ai.alal.app.mcp.ImageRequest
import ai.alal.desktop.images.ImageEngine
import ai.alal.desktop.images.ImageProgress
import ai.alal.imagegen.SdImage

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
import ai.alal.desktop.ui.VoiceNeed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.Dispatchers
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
    internal const val WIDTH = 1180
    internal const val HEIGHT = 760
    internal const val SCALE = 2f

    internal const val QUESTION = "What should I check before opening the greenhouse in spring?"
    private const val ANSWER = "The notes list three things: clean the glass, test the vents and check the heater. " +
        "They also say to wait for night temperatures above five degrees."
    private const val SUMMARY = "- Clean the glass and test the vents before spring.\n" +
        "- Check the heater and wait for nights above five degrees.\n- Water in the morning, not the evening."

    internal val NOTES = buildString {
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
    internal class MemoryKeyring(private val reachable: Boolean, private val isLocked: Boolean = false) : Keyring {
        override fun locked() = isLocked
        private val keys = HashMap<String, ByteArray>()
        override fun available() = reachable
        override fun load(database: File) = keys[database.absolutePath]?.copyOf()
        override fun store(database: File, key: ByteArray) { keys[database.absolutePath] = key.copyOf() }
        override fun delete(database: File) { keys.remove(database.absolutePath) }
    }

    /** Stands in for a model: fixed replies, no file, no native code. */
    internal class DemoEngine : ChatEngine {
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
    internal fun demoVoice() = VoiceParts(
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

    /** Stands in for the image engine: draws a coloured test pattern, step by step. */
    internal class DemoImageEngine : ImageEngine {
        override fun unavailable(): String? = null
        override fun generate(model: File, request: ImageRequest, keepLoaded: Boolean, onProgress: (ImageProgress) -> Unit): SdImage {
            for (step in 1..request.steps) {
                onProgress(ImageProgress("Drawing: step $step of ${request.steps}", step, request.steps))
                Thread.sleep(15)
            }
            val w = request.width
            val h = request.height
            val rgb = ByteArray(w * h * 3)
            val shift = (request.seed % 200).toInt()
            for (y in 0 until h) for (x in 0 until w) {
                val i = (y * w + x) * 3
                val inside = (x - w / 2) * (x - w / 2) + (y - h / 2) * (y - h / 2) < (w / 3) * (w / 3)
                rgb[i] = (if (inside) 200 else 40 + x * 120 / w).toByte()
                rgb[i + 1] = (if (inside) 60 + shift / 2 else 60 + y * 120 / h).toByte()
                rgb[i + 2] = (if (inside) 70 else 120 + shift / 2).toByte()
            }
            return SdImage(w, h, rgb)
        }
        override fun cancel() = Unit
        override fun release() = Unit
    }

    /** Stands in for the model in agent tasks: asks to write one test file, then says it is done. */
    internal class DemoAgentModel : AgentModel {
        private val replies = ArrayDeque(
            listOf(
                "I will save the list as a file in the workspace.\n<tool_call>{\"name\":\"write_file\",\"arguments\":{\"path\":\"Workspace/greenhouse/plants.md\"," +
                    "\"content\":\"# Test greenhouse\\n\\n- Tomatoes, south side\\n- Lettuce, north side\\n\"}}</tool_call>",
                "The list of plants is saved as Workspace/greenhouse/plants.md.",
            ),
        )
        override fun unavailable(): String? = null
        override suspend fun <T : Any> use(label: String, work: suspend (Replier) -> T): T? =
            work(Replier { flowOf(replies.removeFirstOrNull() ?: "Done.") })
        override fun stop() = Unit
    }

    fun run(outPath: String?): Int {
        val out = File(outPath ?: "screens").absoluteFile
        val scratch = Files.createTempDirectory("alal-screen-check").toFile()
        return try {
            check(out.isDirectory || out.mkdirs()) { "the folder ${out.path} could not be made" }
            // On the window thread, as in the app: Compose runs some of its own delayed work there, and
            // drawing on another thread at the same time now and then broke its lists ("not found in RectList").
            val saved = runBlocking(Dispatchers.Swing) { draw(out, scratch) }
            println("self-test: screen check ok, $saved screens saved in ${out.path}")
            0
        } catch (e: Throwable) {
            println("self-test: FAILED, screen check: ${e.message ?: e.javaClass.simpleName}")
            // Where it happened: names of code only, and everything drawn here is test data.
            e.stackTrace.take(40).forEach { println("  at $it") }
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
            repeat(30) { n ->
                frame += 34_000_000L
                val image = scene.render(frame)
                if (n == 29) bytes = image.encodeToData(EncodedImageFormat.PNG)?.bytes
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
            val locked = AppModel(Vault(File(scratch, "locked"), MemoryKeyring(false)), DemoEngine(), scope, voiceParts = demoVoice(), imageEngine = DemoImageEngine())
            locked.start()
            until("the lock screen") { locked.lock != null }
            check(locked.lock is LockState.NeedsPassphrase) { "the lock screen did not ask for a passphrase" }
            val lockScene = ImageComposeScene(WIDTH * 2, HEIGHT * 2, Density(SCALE), thread) { AlalDesktopApp(locked, null) }
            try { shoot(lockScene, "01-unlock") } finally { lockScene.close() }

            // 1b. A keyring that is there but locked: how to go on, not an error.
            val shut = AppModel(Vault(File(scratch, "shut"), MemoryKeyring(true, isLocked = true)), DemoEngine(), scope, voiceParts = demoVoice(), imageEngine = DemoImageEngine())
            shut.start()
            until("the locked keyring screen") { shut.lock != null }
            check(shut.lock is LockState.KeyringLocked) { "a locked keyring was not shown as locked" }
            val shutScene = ImageComposeScene(WIDTH * 2, HEIGHT * 2, Density(SCALE), thread) { AlalDesktopApp(shut, null) }
            try { shoot(shutScene, "21-keyring-locked") } finally { shutScene.close() }

            // 1c. A new user: no models or packs yet. Every feature offers its download where it is missing.
            val fresh = AppModel(Vault(File(scratch, "fresh"), MemoryKeyring(true)), DemoEngine(), scope, voiceParts = demoVoice(), imageEngine = DemoImageEngine(),
                fetch = { item, progress ->
                    progress(item.sizeBytes / 3, item.sizeBytes)
                    kotlinx.coroutines.awaitCancellation()
                },
            )
            fresh.start()
            until("the new user's store") { fresh.session != null }
            val news = fresh.session!!
            val newScene = ImageComposeScene(WIDTH * 2, HEIGHT * 2, Density(SCALE), thread) { AlalDesktopApp(fresh, null) }
            try {
                shoot(newScene, "33-chat-no-model")
                news.ask(news.offers.chat(ai.alal.desktop.models.ChatModels.offered.first()), networkAllowed = false)
                check(news.downloads.state.value.isEmpty() && !news.settings.settings.value.networkAllowed) { "a download started with the network off" }
                shoot(newScene, "34-network-off")
                news.asked = null
                news.settings.update { it.copy(networkAllowed = true) }
                val chatOffer = news.offers.chat(ai.alal.desktop.models.ChatModels.offered.first())
                news.get(chatOffer)
                until("the new user's download") { (news.downloads.state.value[chatOffer.id]?.read ?: 0L) > 0L }
                shoot(newScene, "35-chat-downloading")
                news.chatUi.need = VoiceNeed.Conversation
                shoot(newScene, "36-conversation-needs")
                news.chatUi.need = null
                fresh.destination = Destination.Images
                shoot(newScene, "37-images-no-model")
                fresh.destination = Destination.Voice
                shoot(newScene, "38-voice-empty")
                news.downloads.cancel(chatOffer.id)
                news.settings.update { it.copy(networkAllowed = false) }
            } finally {
                newScene.close()
            }
            (fresh.lock as? LockState.Open)?.database?.close()

            // 2. The app itself, unlocked, with test data.
            val model = AppModel(Vault(File(scratch, "open"), MemoryKeyring(true)), DemoEngine(), scope, File(scratch, "stand-in.gguf").path, demoVoice(), DemoImageEngine(), { DemoAgentModel() },
                // A made-up home folder and no other programs: the screen check touches nothing of the person's.
                agentHome = File(scratch, "home").apply { mkdirs() }, computer = null,
                // A download that gets a third of the way and waits: the screen check never connects anywhere.
                fetch = { item, progress ->
                    val total = if (item.sizeBytes > 0) item.sizeBytes else 3_600_000_000L
                    progress(total / 3, total)
                    kotlinx.coroutines.awaitCancellation()
                },
            )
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

            // A made-up image model file (never loaded) and two test images from the stand-in engine.
            session.images.setModel(File(scratch, "test-image-model-turbo.gguf").apply { writeText("test") })
            until("the test image model") { session.images.state.value.model != null }
            for ((seed, prompt) in listOf(11L to "A test pattern with a green centre", 150L to "A test pattern for Alal's screen check")) {
                session.images.generate(prompt, "", 256, 4, seed)
                until("a test image") { session.images.state.value.let { !it.running && it.gallery.any { g -> g.seed == seed } } }
            }
            check(session.images.state.value.notice == null) { "a test image could not be made" }
            session.imagesUi.prompt = "A test pattern for Alal's screen check"

            // Made-up agent data: one remembered item and one schedule.
            session.agent.awaitReady()
            session.agent.saveMemory(0, MemoryKind.PREFERENCE, "Prefers short lists (test item)")
            session.agent.saveSchedule(
                AgentScheduleEntity(
                    goal = "Write a list of what was planted in the test greenhouse this week", kind = "WEEKLY", hour = 9, minute = 0, dayOfWeek = 1,
                    dayOfMonth = 1, intervalHours = 6, onceAt = 0, enabled = true, allowedTools = "create_report", maxSteps = 6, minBattery = 0,
                    createdAt = System.currentTimeMillis(),
                ),
            )
            until("the test schedule") { session.agent.state.value.let { it.schedules.isNotEmpty() && it.memories.isNotEmpty() } }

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
                // The whole Models page with the network on: one download under way, the others offered.
                session.settings.update { it.copy(networkAllowed = true) }
                val entry = ai.alal.desktop.models.ChatModels.offered.first()
                session.downloadModel(entry)
                until("the stand-in download") { (session.downloads.state.value["model:${entry.id}"]?.read ?: 0L) > 0L }
                val tallModels = ImageComposeScene(WIDTH * 2, HEIGHT * 7, Density(SCALE), thread) { AlalDesktopApp(model, null) }
                try { shoot(tallModels, "24-models-downloads") } finally { tallModels.close() }
                session.downloads.cancel("model:${entry.id}")
                session.settings.update { it.copy(networkAllowed = false) }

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
                // The whole Settings page on a tall window, graphics card switches included.
                val tall = ImageComposeScene(WIDTH * 2, HEIGHT * 7, Density(SCALE), thread) { AlalDesktopApp(model, null) }
                try { shoot(tall, "22-settings-whole") } finally { tall.close() }
                // The Network section with the switch on and a proxy chosen.
                session.settings.update { it.copy(networkAllowed = true, proxyMode = "SOCKS", proxyHost = "127.0.0.1", proxyPort = 1080) }
                val tallNetwork = ImageComposeScene(WIDTH * 2, HEIGHT * 6, Density(SCALE), thread) { AlalDesktopApp(model, null) }
                try { shoot(tallNetwork, "26-settings-network") } finally { tallNetwork.close() }
                session.settings.update { it.copy(proxyMode = "TOR") }

                // The three opt-in features, with a made-up key and made-up mail. Nothing connects.
                session.cloudUi.confirmingOn = true
                shoot(scene, "27-cloud-confirm")
                session.cloudUi.confirmingOn = false
                session.cloud.setKey(session.cloud.providerId, "made-up key (screen check)")
                session.cloud.setModel(session.cloud.providerId, "stand-in/model")
                session.settings.update { it.copy(cloudEnabled = true, webSearchEnabled = true, emailEnabled = true) }
                until("the cloud model to be offered") { session.chat.state.value.let { it.cloudAvailable != null && it.webAvailable } }
                val tallCloud = ImageComposeScene(WIDTH * 2, HEIGHT * 7, Density(SCALE), thread) { AlalDesktopApp(model, null) }
                try { shoot(tallCloud, "28-settings-cloud") } finally { tallCloud.close() }
                session.chat.setUseCloud(true)
                session.chat.setUseWeb(true)
                model.destination = Destination.Chat
                shoot(scene, "29-chat-cloud")
                session.chat.setUseCloud(false)
                session.chat.setUseWeb(false)
                val database = (model.lock as LockState.Open).database
                ai.alal.desktop.mail.MailAccounts(database.settings).upsert(
                    ai.alal.app.data.EmailAccount("screen-check", "example.org", "gardener@example.org", "imap.example.org", secret = "made up")
                )
                database.mail.insert(
                    listOf("Seed list" to "Could you send the seed list before Friday?", "Heater check" to "The heater was checked and works.")
                        .mapIndexed { i, (subject, text) ->
                            ai.alal.app.data.IngestedItemEntity(
                                source = "EMAIL", sourceKey = "email:screen-check:1:$i", app = "example.org", sender = "Test sender",
                                title = subject, body = "Subject: $subject. $text", timestamp = System.currentTimeMillis() - i * 3_600_000L,
                            )
                        }
                )
                session.mail.reload()
                until("the test mail") { session.mail.state.value.items.size == 2 }
                model.destination = Destination.Email
                shoot(scene, "30-email")
                session.emailUi.adding = true
                shoot(scene, "31-email-add")
                session.emailUi.adding = false
                session.emailUi.removing = session.mail.state.value.accounts.first()
                shoot(scene, "32-email-remove")
                session.emailUi.removing = null
                session.settings.update { it.copy(cloudEnabled = false, webSearchEnabled = false, emailEnabled = false) }

                model.destination = Destination.Images
                shoot(scene, "14-images")
                session.imagesUi.deleting = session.images.state.value.shown
                shoot(scene, "15-image-delete")
                session.imagesUi.deleting = null

                model.destination = Destination.Agent
                session.agentUi.goal = "Save a list of the plants in the test greenhouse"
                session.agent.start(session.agentUi.goal)
                until("the agent to ask") { session.agent.state.value.pending != null }
                check(!File(session.agent.workspaceDir, "greenhouse/plants.md").exists()) { "the agent wrote a file before it was allowed to" }
                shoot(scene, "16-agent-approval")
                session.agentUi.editingStep = session.agent.state.value.pending?.index
                shoot(scene, "23-agent-edit-first")
                session.agentUi.editingStep = null
                session.agent.decide(ApprovalDecision.Approve)
                until("the agent to finish") { session.agent.state.value.let { !it.running && it.outcome != null } }
                check(File(session.agent.workspaceDir, "greenhouse/plants.md").isFile) { "the agent's test file is missing" }
                shoot(scene, "17-agent-result")
                session.agentUi.section = AgentSection.Schedules
                shoot(scene, "18-agent-schedules")
                session.agentUi.section = AgentSection.Memory
                shoot(scene, "19-agent-memory")
                session.agentUi.section = AgentSection.Tools
                shoot(scene, "20-agent-tools")
                check(session.agent.state.value.let { !it.filesRead && !it.filesWrite && !it.computerUse }) { "an agent permission was on before anyone switched it on" }
                session.agent.setFilesRead(true)
                until("reading files to be on") { session.agent.state.value.filesRead }
                shoot(scene, "33-agent-permissions")
                session.agent.setFilesRead(false)
                session.agentUi.section = AgentSection.Tasks

                model.destination = Destination.Control
                shoot(scene, "34-control")

                model.destination = Destination.Voice
                shoot(scene, "11-voice")
                session.voice.downloadable().firstOrNull()?.let { pack ->
                    session.get(session.offers.pack(pack))
                    until("the stand-in pack download") { (session.downloads.state.value["pack:${pack.id}"]?.read ?: 0L) > 0L }
                    session.downloads.pause("pack:${pack.id}")
                }
                val tallVoice = ImageComposeScene(WIDTH * 2, HEIGHT * 7, Density(SCALE), thread) { AlalDesktopApp(model, null) }
                try { shoot(tallVoice, "25-voice-downloads") } finally { tallVoice.close() }
                session.voice.downloadable().forEach { session.downloads.cancel("pack:${it.id}") }
                session.settings.update { it.copy(networkAllowed = false, proxyMode = "OFF") }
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
