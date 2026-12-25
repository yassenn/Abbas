package ai.alal.desktop

import ai.alal.app.core.RustCore
import ai.alal.app.data.ChatSessionEntity
import ai.alal.app.data.MessageEntity
import ai.alal.app.inference.ModelCatalog
import ai.alal.desktop.data.DataDir
import ai.alal.desktop.data.LockState
import ai.alal.desktop.data.SecretServiceKeyring
import ai.alal.desktop.data.Vault
import ai.alal.desktop.chat.ChatController
import ai.alal.desktop.chat.LlamaChatEngine
import ai.alal.desktop.chat.ModelState
import ai.alal.desktop.data.AlalDatabase
import ai.alal.desktop.data.AppSettings
import ai.alal.desktop.docs.DocumentImport
import ai.alal.desktop.docs.DocumentSearch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import java.security.SecureRandom
import kotlin.coroutines.ContinuationInterceptor
import ai.alal.desktop.nativelib.NativeLibs
import kotlinx.coroutines.runBlocking

/**
 * `Alal --self-test [model.gguf]`: checks, without a window, that the bundled native
 * libraries load and, when a model file is given, that it answers one fixed prompt.
 * Prints numbers only, never the reply. Exit code 0 means everything worked.
 */
object SelfTest {
    private const val PROMPT = "Write three short sentences about the sea."

    fun run(modelPath: String?): Int = try {
        println("self-test: Alal ${AppInfo.version}, libraries in ${NativeLibs.dir ?: "(missing)"}")
        println("self-test: rust core ${if (RustCore.available) "loaded" else "not loaded (Kotlin fallback)"}")
        println("self-test: model list ${if (ModelCatalog.verified) "signature verified, ${ModelCatalog.models.size} models" else "NOT verified"}")
        check(ModelCatalog.verified) { "the bundled model list failed its signature check" }
        NativeLibs.loadLlama()
        println("self-test: model engine loaded")
        if (modelPath != null) runBlocking { chat(modelPath) }
        println("self-test: ok")
        0
    } catch (e: Throwable) {
        println("self-test: FAILED, ${e.message ?: e.javaClass.simpleName}")
        1
    }

    /**
     * `Alal --self-test-store write|read|forget`: checks that a conversation survives a
     * restart. `write` saves a fixed test conversation in the encrypted store, `read` (a
     * new process) finds it and removes it, `forget` removes the store's key from the
     * keyring. Meant to be run with XDG_DATA_HOME pointing at a scratch folder.
     */
    fun store(step: String?): Int = try {
        val keyring = SecretServiceKeyring()
        val vault = Vault(DataDir.default(), keyring)
        if (step == "forget") {
            keyring.delete(vault.databaseFile)
            println("self-test: store key removed from the keyring")
        } else {
            val open = vault.start() as? LockState.Open ?: error("the store did not open with the keyring")
            open.database.use { db ->
                runBlocking {
                    when (step) {
                        "write" -> {
                            db.messages.insertSession(ChatSessionEntity(TEST_ID, "Self-test", TEST_TEXT, 1L))
                            db.messages.insertMessage(MessageEntity(id = TEST_ID, sessionId = TEST_ID, text = TEST_TEXT, isUser = true, timestamp = 1L))
                            println("self-test: store write ok, key kept in ${open.keyKeptIn.name.lowercase()}, file ${db.file}")
                        }
                        "read" -> {
                            val found = db.messages.messages(TEST_ID).any { it.text == TEST_TEXT } &&
                                db.messages.sessions().any { it.id == TEST_ID }
                            db.messages.deleteMessagesForSession(TEST_ID)
                            db.messages.deleteSession(TEST_ID)
                            check(found) { "the conversation written before the restart was not found" }
                            println("self-test: store read ok, the conversation survived a restart")
                        }
                        else -> error("use write, read or forget")
                    }
                }
            }
        }
        0
    } catch (e: Throwable) {
        println("self-test: FAILED, ${e.message ?: e.javaClass.simpleName}")
        1
    }

    /**
     * `Alal --self-test-docs <model.gguf>`: adds a made-up test document to an encrypted
     * store in a scratch folder, asks the model a question only that document answers, and
     * checks the reply has the fact and names the document. Prints numbers only, never the
     * reply. The scratch folder is removed afterwards and no keyring is used.
     */
    fun documents(modelPath: String?): Int {
        val scratch = Files.createTempDirectory("alal-self-test").toFile()
        return try {
            requireNotNull(modelPath) { "give the path of a model file" }
            NativeLibs.loadLlama()
            runBlocking { documentAnswer(modelPath, scratch) }
            println("self-test: ok")
            0
        } catch (e: Throwable) {
            println("self-test: FAILED, ${e.message ?: e.javaClass.simpleName}")
            1
        } finally {
            scratch.deleteRecursively()
        }
    }

    private const val DOC_NAME = "Alal test greenhouse.txt"
    private const val DOC_FACT = "7421"

    private suspend fun CoroutineScope.documentAnswer(modelPath: String, scratch: File) {
        val text = buildString {
            repeat(4) { appendLine("The Alal test greenhouse grows tomatoes on the south side and lettuce on the north side. It is watered every morning.") }
            appendLine("The access code for the door of the Alal test greenhouse is $DOC_FACT.")
            repeat(4) { appendLine("Visitors of the test greenhouse are asked to close the vents in the evening and to leave the tools by the door.") }
        }
        val file = File(scratch, DOC_NAME).apply { writeText(text) }
        val key = ByteArray(AlalDatabase.KEY_BYTES).also { SecureRandom().nextBytes(it) }
        val scope = CoroutineScope(coroutineContext[ContinuationInterceptor]!! + SupervisorJob())
        try {
            AlalDatabase.open(File(scratch, "alal.db"), key).use { db ->
                DocumentImport.add(db.knowledge, file, System.currentTimeMillis())
                val parts = db.knowledge.documents().single().chunkCount
                val chat = ChatController(
                    LlamaChatEngine(), db.messages, scope,
                    settings = { AppSettings(temperature = 0.1f) }, knowledge = DocumentSearch(db.knowledge),
                )
                chat.loadModel(modelPath, check = false)
                val loaded = withTimeout(600_000) { chat.state.first { it.model is ModelState.Ready || it.model is ModelState.Failed } }
                (loaded.model as? ModelState.Failed)?.let { error("the model did not load: ${it.reason}") }
                val started = System.nanoTime()
                chat.send("What is the access code for the door of the Alal test greenhouse?")
                val done = withTimeout(600_000) { chat.state.first { !it.generating } }
                done.error?.let { error("the model gave no reply: $it") }
                val reply = done.messages.lastOrNull()?.takeIf { it.role == ai.alal.desktop.chat.Role.Assistant }
                    ?: error("the model gave no reply")
                check(DOC_NAME in reply.sources) { "the reply did not name the test document as its source" }
                check(DOC_FACT in reply.text) { "the reply did not have the fact from the test document" }
                println(
                    "self-test: documents ok, 1 test document in $parts part(s), the reply had the fact from it and named it as source, " +
                        "${reply.stats?.tokens ?: 0} tokens in ${(System.nanoTime() - started) / 1_000_000} ms"
                )
            }
        } finally {
            key.fill(0)
            scope.cancel()
        }
    }

    private const val TEST_ID = "alal-self-test"
    private const val TEST_TEXT = "Alal self-test conversation"

    private suspend fun chat(modelPath: String) {
        val engine = LlamaChatEngine()
        val loadStart = System.nanoTime()
        val model = engine.load(modelPath)
        val loadMs = (System.nanoTime() - loadStart) / 1_000_000
        var pieces = 0
        var chars = 0
        var firstAt = 0L
        var lastAt = 0L
        val sent = System.nanoTime()
        engine.reply(listOf("user" to PROMPT), maxTokens = 128).collect { piece ->
            lastAt = System.nanoTime()
            if (pieces == 0) firstAt = lastAt
            pieces++
            chars += piece.length
        }
        check(pieces > 0) { "the model returned no text" }
        val seconds = (lastAt - firstAt) / 1e9
        val speed = if (pieces > 1 && seconds > 0) (pieces - 1) / seconds else 0.0
        println(
            "self-test: model ${model.name}, ${model.threads} threads, loaded in $loadMs ms, " +
                "prompt ${engine.lastPromptTokens} tokens, first token after ${(firstAt - sent) / 1_000_000} ms, " +
                "$pieces tokens ($chars characters) at ${"%.1f".format(speed)} tokens/s"
        )
    }
}
