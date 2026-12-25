package ai.alal.desktop

import ai.alal.app.core.RustCore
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
        NativeLibs.loadLlama()
        println("self-test: model engine loaded")
        if (modelPath != null) runBlocking { chat(modelPath) }
        println("self-test: ok")
        0
    } catch (e: Throwable) {
        println("self-test: FAILED, ${e.message ?: e.javaClass.simpleName}")
        1
    }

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
