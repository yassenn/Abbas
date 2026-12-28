package ai.alal.llama

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.json.JSONArray
import org.json.JSONObject

/**
 * High-level Kotlin wrapper around llama.cpp JNI.
 *
 * Manages the lifecycle (init → loadModel → createContext → chat → unload → shutdown)
 * on a single dedicated thread. Callers should ensure all calls are serialized.
 *
 * Message format uses a simplified JSON structure compatible with the JNI parser:
 *   [{"role":"user","content":"Hello"}, {"role":"assistant","content":"Hi!"}]
 */
class LlamaEngine(private val context: Context) {

    /**
     * Reasoning delimiters declared by the loaded model's chat template.
     *
     * Thinking models open the trace inside the generation prompt and close it with
     * a marker token, so the streamed output carries only the closing marker —
     * everything before it is the reasoning trace.
     *
     * @param supported whether the template frames a reasoning section at all
     * @param start the opening marker (may be absent from the stream if pre-opened)
     * @param ends every marker that closes the reasoning section
     */
    /**
     * What the last prompt submission cost. Numbers only (no prompt content), so it is
     * safe to log and to show.
     *
     * @param promptTokens tokens in the rendered prompt
     * @param reusedTokens tokens that were still in the KV cache from the previous turn
     * @param evaluatedTokens tokens the model had to read for this turn
     * @param droppedTurns oldest turns dropped to fit the context window
     * @param renderMs chat-template rendering + tokenization
     * @param prefillMs prompt evaluation
     */
    data class SubmitStats(
        val promptTokens: Int,
        val reusedTokens: Int,
        val evaluatedTokens: Int,
        val droppedTurns: Int,
        val renderMs: Int,
        val prefillMs: Int
    )

    /** Stats of the most recent [chat] prompt, or null before the first one. */
    @Volatile
    var lastSubmitStats: SubmitStats? = null
        private set

    data class ThinkingTags(
        val supported: Boolean,
        val start: String,
        val ends: List<String>
    ) {
        companion object {
            val NONE = ThinkingTags(supported = false, start = "", ends = emptyList())
        }
    }

    companion object {
        private const val TAG = "LlamaEngine"
        private const val DEFAULT_CONTEXT_SIZE = 4096
        private const val DEFAULT_THREADS = 4
        private const val DEFAULT_BATCH = 512

        /**
         * Length of the longest prefix of [buf] that ends on a complete UTF-8
         * character boundary. An incomplete trailing sequence (multi-byte
         * character not yet fully received) or an invalid lead byte stops the
         * scan so those bytes are carried over to the next call.
         */
        private fun longestValidUtf8Prefix(buf: ByteArray): Int {
            var i = 0
            while (i < buf.size) {
                val b = buf[i].toInt() and 0xFF
                val len = when {
                    b < 0x80 -> 1
                    b in 0xC2..0xDF -> 2
                    b in 0xE0..0xEF -> 3
                    b in 0xF0..0xF4 -> 4
                    else -> return i   // invalid lead byte
                }
                if (i + len > buf.size) return i // incomplete tail
                for (j in 1 until len) {
                    val c = buf[i + j].toInt() and 0xFF
                    if (c < 0x80 || c > 0xBF) return i
                }
                i += len
            }
            return i
        }
    }

    private var initialized = false
    private var modelLoaded = false
    private var contextCreated = false

    /**
     * Initialize the llama backend. Must be called once before anything else.
     */
    fun init() {
        if (initialized) return
        val nativeLibDir = context.applicationInfo.nativeLibraryDir
        require(nativeLibDir.isNotBlank()) { "Invalid native library path" }

        // The OpenCL backend (GPU builds) compiles its kernels on first use, which takes tens
        // of seconds. Keep the compiled programs in the app's cache folder for the next start.
        try {
            val dir = java.io.File(context.cacheDir, "opencl-kernels").apply { mkdirs() }
            android.system.Os.setenv("GGML_OPENCL_KERNEL_CACHE_DIR", dir.absolutePath, true)
            // The screen is drawn on the same GPU: let it go first.
            android.system.Os.setenv("GGML_OPENCL_PRIORITY", "low", true)
        } catch (_: Exception) {
        }
        System.loadLibrary("alal-llama")
        LlamaJni.init(nativeLibDir)
        initialized = true
        Log.i(TAG, "Initialized. System info:\n${LlamaJni.systemInfo()}")
    }

    /**
     * Load a GGUF model file. Must be called after [init].
     */
    fun loadModel(modelPath: String, useGpu: Boolean = true) {
        check(initialized) { "Engine not initialized" }
        unload() // clean up any previous model

        val file = java.io.File(modelPath)
        require(file.exists()) { "Model file not found: $modelPath" }
        require(file.canRead()) { "Cannot read model file: $modelPath" }

        Log.i(TAG, "Loading model: $modelPath")
        val result = LlamaJni.loadModel(modelPath, useGpu)
        if (result != 0) {
            throw RuntimeException("Failed to load model (error code $result)")
        }
        modelLoaded = true
        Log.i(TAG, "Model loaded")
    }

    /** True when this build has a GPU backend and the phone offers a GPU to it. */
    fun gpuAvailable(): Boolean = initialized && LlamaJni.gpuAvailable()

    /** Name of the graphics chip the loaded model runs on, or null on the CPU. */
    fun gpuInUse(): String? = if (modelLoaded) LlamaJni.gpuInUse().ifBlank { null } else null

    /**
     * Create inference context. Must be called after [loadModel].
     */
    fun createContext(nCtx: Int = DEFAULT_CONTEXT_SIZE,
                      nThreads: Int = DEFAULT_THREADS,
                      nBatch: Int = DEFAULT_BATCH,
                      nThreadsBatch: Int = nThreads) {
        check(modelLoaded) { "No model loaded" }

        Log.i(TAG, "Creating context: nCtx=$nCtx, threads=$nThreads, batchThreads=$nThreadsBatch")
        val result = LlamaJni.createContext(nCtx, nThreads, nThreadsBatch, nBatch)
        if (result != 0) {
            throw RuntimeException("Failed to create context (error code $result)")
        }
        contextCreated = true
        Log.i(TAG, "Context created")
    }

    /**
     * Set sampling parameters for generation.
     */
    fun setSamplerParams(temperature: Float, topP: Float, seed: Int?) {
        check(contextCreated) { "No context created" }
        LlamaJni.setSamplerParams(temperature, topP, seed ?: -1)
    }

    /**
     * Submit conversation history and start generating tokens.
     *
     * @param messages List of role/content pairs representing the conversation.
     * @param maxTokens Maximum number of tokens to generate.
     * @param keepStop True when the caller already called [clearStop] and a Stop pressed
     *        since then must end this generation before it starts.
     * @return Flow of generated token strings.
     */
    fun chat(
        messages: List<Pair<String, String>>,
        maxTokens: Int = 512,
        enableThinking: Boolean = true,
        keepStop: Boolean = false
    ): Flow<String> = flow {
        check(contextCreated) { "No context created" }
        if (!keepStop) LlamaJni.resetStop()

        val jsonStr = messagesJson(messages)

        Log.d(TAG, "Submitting ${messages.size} messages, maxTokens=$maxTokens, thinking=$enableThinking")
        val result = LlamaJni.submitMessages(jsonStr, maxTokens, enableThinking)
        lastSubmitStats = LlamaJni.lastSubmitStats()?.takeIf { it.size >= 6 }?.let {
            SubmitStats(it[0], it[1], it[2], it[3], it[4], it[5])
        }
        if (result != 0) {
            throw RuntimeException(
                when (result) {
                    3 -> "This message is too long for the model's context window. Shorten it or pick a larger context size."
                    4 -> "This model's chat template could not format the conversation. Start a new chat or try another model."
                    else -> "Failed to submit messages (error code $result)"
                }
            )
        }

        // Generate tokens. Native returns raw UTF-8 bytes; buffer them so a
        // multi-byte character split across two tokens is emitted as one unit
        // instead of two invalid fragments (which decoded to mojibake).
        val pending = java.io.ByteArrayOutputStream()
        while (true) {
            val tokenBytes = LlamaJni.nextToken() ?: break
            if (tokenBytes.isEmpty()) continue
            // Common case: nothing carried over and the piece is whole characters.
            if (pending.size() == 0 && longestValidUtf8Prefix(tokenBytes) == tokenBytes.size) {
                emit(String(tokenBytes, Charsets.UTF_8))
                continue
            }
            pending.write(tokenBytes, 0, tokenBytes.size)

            val buffered = pending.toByteArray()
            val validLen = longestValidUtf8Prefix(buffered)
            if (validLen > 0) {
                emit(String(buffered, 0, validLen, Charsets.UTF_8))
                pending.reset()
                if (validLen < buffered.size) {
                    pending.write(buffered, validLen, buffered.size - validLen)
                }
            }
        }
        // Flush any trailing bytes that never formed a complete character.
        if (pending.size() > 0) {
            emit(String(pending.toByteArray(), Charsets.UTF_8))
        }
        Log.d(TAG, "Generation complete")
    }

    /**
     * Evaluate [messages] into the model's cache without generating anything. The next
     * [chat] that starts with the same turns only has to read what is new. Returns false
     * when the prompt could not be evaluated (nothing is thrown: warming is optional).
     */
    fun prefill(messages: List<Pair<String, String>>, enableThinking: Boolean): Boolean {
        if (!contextCreated) return false
        LlamaJni.resetStop()
        return LlamaJni.submitMessages(messagesJson(messages), 1, enableThinking) == 0
    }

    private fun messagesJson(messages: List<Pair<String, String>>): String {
        val jsonArray = JSONArray()
        for ((role, content) in messages) {
            jsonArray.put(JSONObject().apply {
                put("role", role)
                put("content", content)
            })
        }
        return JSONObject().apply { put("messages", jsonArray) }.toString()
    }

    /**
     * Request generation to stop. The flow will emit one more token then close.
     */
    fun stopGeneration() {
        LlamaJni.stopGeneration()
    }

    /** Forget an earlier [stopGeneration], before deciding whether the next [chat] may start. */
    fun clearStop() {
        LlamaJni.resetStop()
    }

    /**
     * Clear chat history and KV cache for a fresh conversation.
     */
    fun resetChat() {
        LlamaJni.resetChat()
    }

    /**
     * Reasoning delimiters for the loaded model. Call after [createContext]; returns
     * [ThinkingTags.NONE] when no model/template is loaded.
     */
    fun thinkingTags(): ThinkingTags {
        if (!contextCreated) return ThinkingTags.NONE
        return try {
            val o = JSONObject(LlamaJni.getThinkingTags())
            val ends = o.optJSONArray("ends")?.let { a -> List(a.length()) { a.getString(it) } }
                ?: emptyList()
            ThinkingTags(
                supported = o.optBoolean("thinking", false),
                start = o.optString("start", ""),
                ends = ends.filter { it.isNotEmpty() }
            )
        } catch (e: Exception) {
            Log.w(TAG, "Could not read thinking tags: ${e.message}")
            ThinkingTags.NONE
        }
    }

    /**
     * Unload the current model and free context.
     */
    fun unload() {
        if (contextCreated || modelLoaded) {
            LlamaJni.unload()
            contextCreated = false
            modelLoaded = false
        }
    }

    /**
     * Full shutdown — releases all resources.
     */
    fun shutdown() {
        unload()
        if (initialized) {
            LlamaJni.shutdown()
            initialized = false
        }
    }
}