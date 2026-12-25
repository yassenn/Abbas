package ai.alal.desktop

import ai.alal.app.core.RustCore
import ai.alal.app.data.ChatSessionEntity
import ai.alal.app.data.MessageEntity
import ai.alal.app.inference.ModelCatalog
import ai.alal.desktop.data.DataDir
import ai.alal.desktop.data.LockState
import ai.alal.desktop.data.SecretServiceKeyring
import ai.alal.desktop.data.Vault
import ai.alal.desktop.chat.LlamaChatEngine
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
