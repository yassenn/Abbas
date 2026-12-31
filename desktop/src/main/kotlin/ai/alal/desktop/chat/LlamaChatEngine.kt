package ai.alal.desktop.chat

import ai.alal.desktop.nativelib.GpuJni
import ai.alal.desktop.nativelib.NativeLibs
import ai.alal.desktop.nativelib.Stderr
import ai.alal.llama.LlamaJni
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * The llama.cpp engine, through the same JNI class and native code as the Android app.
 * CPU only. Every native call runs on one dedicated thread, as the JNI layer requires.
 * Nothing here logs, and prompts and replies are never written anywhere.
 */
class LlamaChatEngine : ChatEngine {
    private val executor = Executors.newSingleThreadExecutor { task ->
        // Chat templates are rendered recursively in native code: give the thread room.
        Thread(null, task, "alal-llama", 32L * 1024 * 1024).apply { isDaemon = true }
    }
    private val dispatcher = executor.asCoroutineDispatcher()

    private var initialized = false
    private var loaded = false

    @Volatile
    private var markers = ThinkingMarkers.NONE

    /** Counts of the last prompt: tokens in it and tokens the model had to read. Never content. */
    @Volatile
    var lastPromptTokens: Int = 0
        private set

    /** One reply's cost in numbers only: tokens in the prompt, tokens reused from the last prompt, ms reading the prompt, tokens written, ms writing. */
    class ReplyCost(val prompt: Int, val reused: Int, val readMs: Long, val written: Int, val writeMs: Long)

    /** The costs of the latest replies, newest last. Numbers only, in memory only. */
    val costs = java.util.concurrent.ConcurrentLinkedDeque<ReplyCost>()

    override suspend fun load(path: String, options: EngineOptions): LoadedModel = withContext(dispatcher) {
        val file = File(path)
        if (!file.isFile) throw IllegalStateException("That file no longer exists.")
        if (!file.canRead()) throw IllegalStateException("Alal is not allowed to read that file.")
        if (!isGguf(file)) throw IllegalStateException("That is not a GGUF model file.")

        if (!initialized) {
            val folder = NativeLibs.loadLlama()
            LlamaJni.init(folder.absolutePath)
            initialized = true
        }
        if (loaded) {
            LlamaJni.unload()
            loaded = false
            markers = ThinkingMarkers.NONE
        }
        val plan = if (options.threads > 0) ThreadPlan(options.threads, options.threads) else Threads.forThisComputer()
        var gpuName = ""
        var gpuLayers = 0
        var layerCount = 0
        var gpuNote: String? = null
        if (options.gpu) {
            // The card is tried first; anything that goes wrong there leaves the model on the processor, with the reason.
            var reason = Gpu.start()
            if (reason == null) {
                val blocks = GpuJni.blockCount(file.absolutePath)
                val free = GpuJni.memory()[0]
                val layers = Gpu.layers(file.length(), blocks, free, options.contextTokens)
                if (layers <= 0) {
                    reason = "the graphics card has too little free memory for this model"
                } else {
                    // If the card runs out all the same, three quarters as many layers are tried, four times at most:
                    // every layer kept on the card is time saved on every reply.
                    var tryLayers = if (layers == Gpu.ALL_LAYERS && blocks > 0) blocks + 1 else layers
                    var ok = false
                    for (attempt in 0 until 5) {
                        GpuJni.setLayers(if (blocks > 0 && tryLayers >= blocks + 1) Gpu.ALL_LAYERS else tryLayers)
                        ok = Stderr.quiet {
                            LlamaJni.loadModel(file.absolutePath, true) == 0 &&
                                LlamaJni.createContext(options.contextTokens, plan.generate, plan.batch, BATCH) == 0
                        }
                        if (ok) break
                        LlamaJni.unload()
                        if (layers == Gpu.ALL_LAYERS && blocks <= 0) break
                        tryLayers = tryLayers * 3 / 4
                        if (tryLayers < 1) break
                    }
                    GpuJni.setLayers(-1)
                    if (ok) {
                        gpuName = GpuJni.deviceName().ifEmpty { LlamaJni.gpuInUse() }
                        layerCount = if (blocks > 0) blocks + 1 else 0
                        gpuLayers = if (blocks > 0) tryLayers.coerceAtMost(layerCount) else 0
                    } else {
                        reason = "the graphics card could not hold this model"
                    }
                }
            }
            if (reason != null) gpuNote = "Running on the processor: $reason."
        }
        if (gpuName.isEmpty()) {
            if (LlamaJni.loadModel(file.absolutePath, false) != 0) {
                throw IllegalStateException("The model could not be loaded. The file may be damaged, or of a kind this version does not support.")
            }
            if (LlamaJni.createContext(options.contextTokens, plan.generate, plan.batch, BATCH) != 0) {
                LlamaJni.unload()
                throw IllegalStateException("There is not enough free memory to run this model.")
            }
        }
        loaded = true
        markers = readMarkers()
        LoadedModel(
            name = file.name.removeSuffix(".gguf"),
            path = file.absolutePath,
            sizeBytes = file.length(),
            threads = plan.generate,
            contextTokens = options.contextTokens,
            gpu = gpuName,
            gpuLayers = gpuLayers,
            layerCount = layerCount,
            gpuNote = gpuNote,
        )
    }

    override fun reply(messages: List<Pair<String, String>>, maxTokens: Int, temperature: Float): Flow<String> =
        reply(messages, maxTokens, temperature, thinking = true)

    override fun replyPlain(messages: List<Pair<String, String>>, maxTokens: Int, temperature: Float): Flow<String> =
        reply(messages, maxTokens, temperature, thinking = false)

    private fun reply(messages: List<Pair<String, String>>, maxTokens: Int, temperature: Float, thinking: Boolean): Flow<String> = flow {
        check(loaded) { "No model is loaded." }
        LlamaJni.setSamplerParams(temperature.coerceIn(0f, 2f), TOP_P, -1)
        val submitted = System.nanoTime()
        val result = LlamaJni.submitMessages(messagesJson(messages), maxTokens, thinking)
        val stats = LlamaJni.lastSubmitStats()
        lastPromptTokens = stats?.getOrNull(0) ?: 0
        val read = System.nanoTime()
        var written = 0
        if (result != 0) {
            throw IllegalStateException(
                when (result) {
                    3 -> "This conversation is too long for the model. Start a new chat or send a shorter message."
                    4 -> "This model's chat template could not format the conversation. Start a new chat or try another model."
                    else -> "The model could not read the message (code $result)."
                }
            )
        }
        val text = Utf8Stream()
        while (true) {
            val bytes = LlamaJni.nextToken() ?: break
            written++
            if (bytes.isEmpty()) continue
            val piece = text.feed(bytes)
            if (piece.isNotEmpty()) emit(piece)
        }
        costs += ReplyCost(lastPromptTokens, stats?.getOrNull(1) ?: 0, (read - submitted) / 1_000_000, written, (System.nanoTime() - read) / 1_000_000)
        while (costs.size > 64) costs.pollFirst()
        val rest = text.finish()
        if (rest.isNotEmpty()) emit(rest)
    }.flowOn(dispatcher)

    override fun thinkingMarkers(): ThinkingMarkers = markers

    override suspend fun unload() = withContext(dispatcher) {
        if (loaded) {
            LlamaJni.unload()
            loaded = false
            markers = ThinkingMarkers.NONE
        }
    }

    override fun stop() {
        if (loaded) LlamaJni.stopGeneration()
    }

    override suspend fun reset() = withContext(dispatcher) {
        if (loaded) LlamaJni.resetChat()
    }

    private fun readMarkers(): ThinkingMarkers = try {
        val o = JSONObject(LlamaJni.getThinkingTags())
        val ends = o.optJSONArray("ends")?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList()
        ThinkingMarkers(
            supported = o.optBoolean("thinking", false),
            start = o.optString("start", ""),
            ends = ends.filter { it.isNotEmpty() },
        )
    } catch (_: Exception) {
        ThinkingMarkers.NONE
    }

    private fun messagesJson(messages: List<Pair<String, String>>): String {
        val array = JSONArray()
        for ((role, content) in messages) {
            array.put(JSONObject().put("role", role).put("content", content))
        }
        return JSONObject().put("messages", array).toString()
    }

    private fun isGguf(file: File): Boolean = try {
        file.inputStream().use { input ->
            val magic = ByteArray(4)
            input.read(magic) == 4 && String(magic, Charsets.US_ASCII) == "GGUF"
        }
    } catch (_: Exception) {
        false
    }

    companion object {
        private const val BATCH = 512
        private const val TOP_P = 0.95f
    }
}
