@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package ai.alal.app.inference

import android.content.Context
import ai.alal.app.BuildConfig
import ai.alal.llama.LlamaEngine
import ai.alal.app.data.ModelConfig
import ai.alal.app.data.GenerationSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

class CorruptedModelException(message: String) : Exception(message)

/**
 * Names of weight folders that no catalogue model claims. Pure (no filesystem/Android),
 * so it can be unit tested — [LlamaEngineManager] just feeds it the disk listing.
 *
 * @param existingDirNames directory names present under the model root
 * @param knownIds ids of every model in the current catalogue (predefined + custom)
 * @param activeId id of the model loaded in the engine, if any — never reported as orphaned
 */
internal fun orphanedModelDirNames(
    existingDirNames: Collection<String>,
    knownIds: Set<String>,
    activeId: String?
): List<String> = existingDirNames.filter { it !in knownIds && it != activeId }

/**
 * Manages llama.cpp model lifecycle: download, verify, load, generate.
 *
 * Replaces the old MLC-based MlcEngineManager. Uses the LlamaEngine
 * (JNI wrapper around llama.cpp) for inference.
 */
class LlamaEngineManager(private val context: Context) {

    companion object {
        @Volatile private var SHARED: LlamaEngineManager? = null

        /**
         * One engine per process. Chat and background summaries share it so a model
         * is never loaded into RAM twice (two copies would OOM most phones).
         */
        fun shared(context: Context): LlamaEngineManager =
            SHARED ?: synchronized(this) {
                SHARED ?: LlamaEngineManager(context.applicationContext).also { SHARED = it }
            }
    }

    /**
     * Serialises everything that touches the native context: loading, unloading
     * and generation. llama.cpp state is not safe to share between two
     * concurrent generations (chat + background summary).
     */
    private val inferenceLock = Mutex()

    /** True while a chat screen is alive; background work leaves the model loaded for it. */
    @Volatile
    var uiAttached: Boolean = false

    val isReady: Boolean
        get() = engineReady && llamaEngine != null

    // ── llama.cpp engine (singleton per manager instance) ───────────

    private var llamaEngine: LlamaEngine? = null
    private var engineReady = false

    private val _currentModel = MutableStateFlow<ModelConfig?>(null)
    val currentModel: StateFlow<ModelConfig?> = _currentModel.asStateFlow()

    // ── Processor: graphics chip first, main processor as the fallback ──

    val computePrefs = ComputePrefs(context)

    /** Name of the graphics chip the loaded model runs on; null on the main processor or when nothing is loaded. */
    private val _gpuInUse = MutableStateFlow<String?>(null)
    val gpuInUse: StateFlow<String?> = _gpuInUse.asStateFlow()

    /** Why the loaded model is on the main processor; null when it is on the GPU. */
    private val _cpuReason = MutableStateFlow<String?>(null)
    val cpuReason: StateFlow<String?> = _cpuReason.asStateFlow()

    /** The GPU refused a model in this run of the app: stop retrying until the next start. */
    @Volatile private var gpuFailedThisRun = false

    /**
     * Reasoning delimiters of the loaded model (from its chat template). Used to
     * route the model's thinking trace to the chat's "Thought" block. Updated on
     * every successful engine load.
     */
    @Volatile
    var thinkingTags: LlamaEngine.ThinkingTags = LlamaEngine.ThinkingTags.NONE
        private set

    // Dedicated single-thread dispatcher for llama.cpp inference.
    // CPU-priority thread prevents native code from saturating all cores.
    private val inferenceDispatcher = Dispatchers.Default.limitedParallelism(1)

    // ── Device capability ──────────────────────────────────────────

    /** Installed RAM. It never changes, so it is read once (it is asked per model card). */
    val totalRamBytes: Long by lazy {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val memoryInfo = android.app.ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memoryInfo)
        memoryInfo.totalMem
    }

    /** False when the model is too big for this phone; the UI then shows it greyed out. */
    fun isDeviceCapable(model: ModelConfig): Boolean =
        ai.alal.app.data.ModelFit.fits(model.estimatedRamBytes, totalRamBytes)

    /** Why [model] is greyed out on this phone. */
    fun tooBigReason(model: ModelConfig): String =
        ai.alal.app.data.ModelFit.reason(model.estimatedRamBytes, totalRamBytes)

    // ── Model file management ──────────────────────────────────────

    fun isModelDownloaded(model: ModelConfig): Boolean {
        val ggufFile = File(context.getExternalFilesDir(null), "model/${model.id}/${model.ggufFile}")
        return isGgufFile(ggufFile)
    }

    fun isModelInAssets(model: ModelConfig): Boolean {
        return try {
            val assets = context.assets.list("model") ?: return false
            assets.contains(model.id)
        } catch (e: IOException) {
            false
        }
    }

    /**
     * Download model weights to disk without loading the engine.
     * Multiple models can be downloaded concurrently.
     */
    suspend fun downloadWeightsOnly(
        model: ModelConfig,
        token: String?,
        onProgress: suspend (Float, String) -> Unit
    ): kotlin.Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val outDir = File(context.getExternalFilesDir(null), "model/${model.id}")
            if (!outDir.exists()) outDir.mkdirs()

            val ggufFile = File(outDir, model.ggufFile)

            if (!isGgufFile(ggufFile)) {
                if (isModelInAssets(model)) {
                    copyModelFromAssets(model.id, model.ggufFile, outDir) { progress ->
                        onProgress(progress, "Extracting model from assets...")
                    }
                } else {
                    val downloadResult = downloadModelDirectly(model, token, onProgress)
                    if (downloadResult.isFailure) {
                        throw downloadResult.exceptionOrNull() ?: IOException("Download failed")
                    }
                }
            }

            onProgress(1f, "Verifying model...")
            verifyGgufIntegrity(ggufFile)
            kotlin.Result.success(Unit)
        } catch (e: CancellationException) {
            kotlin.Result.failure(e)
        } catch (e: CorruptedModelException) {
            kotlin.Result.failure(e)
        } catch (e: Exception) {
            kotlin.Result.failure(e)
        }
    }

    private suspend fun downloadModelDirectly(
        model: ModelConfig,
        token: String?,
        onProgress: suspend (Float, String) -> Unit
    ): kotlin.Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val outDir = File(context.getExternalFilesDir(null), "model/${model.id}")
            if (!outDir.exists()) outDir.mkdirs()

            val downloader = ModelDownloader(token)
            downloader.downloadModel(outDir, model.baseUrl, model.ggufFile).collect { progress ->
                onProgress(progress.progress, progress.status)
            }
            kotlin.Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            kotlin.Result.failure(e)
        }
    }

    /**
     * Checks the file against the catalogue's SHA-256 the first time it is loaded
     * (a few seconds per GB), then remembers the result next to the file. A
     * mismatch means a corrupted or tampered download and the model is refused.
     */
    private suspend fun verifySha256Once(model: ModelConfig, ggufFile: File, onProgress: suspend (Float, String) -> Unit) {
        val expected = model.sha256?.lowercase() ?: return
        val marker = File(ggufFile.parentFile, ggufFile.name + ".verified")
        val stamp = "$expected:${ggufFile.length()}:${ggufFile.lastModified()}"
        if (marker.exists() && marker.readText() == stamp) return

        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val total = ggufFile.length().coerceAtLeast(1)
        var done = 0L
        var lastReport = 0L
        ggufFile.inputStream().buffered(1 shl 20).use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
                done += n
                if (done - lastReport > 64L shl 20) {
                    lastReport = done
                    onProgress(done.toFloat() / total, "Checking download (first load only)…")
                }
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (actual != expected) {
            marker.delete()
            throw CorruptedModelException(
                "This model file doesn't match its published checksum, so it may be corrupted or tampered with. Delete it and download again."
            )
        }
        marker.writeText(stamp)
    }

    private fun verifyGgufIntegrity(ggufFile: File) {
        if (!ggufFile.exists()) {
            throw CorruptedModelException("Model file ${ggufFile.name} is missing.")
        }
        if (ggufFile.length() < MIN_GGUF_BYTES) {
            throw CorruptedModelException("Model file ${ggufFile.name} appears truncated (${ggufFile.length()} bytes).")
        }
        // GGUF files start with magic bytes "GGUF" (0x47 0x47 0x55 0x46)
        try {
            ggufFile.inputStream().use { stream ->
                val magic = ByteArray(4)
                if (stream.read(magic) == 4) {
                    val magicStr = String(magic, Charsets.UTF_8)
                    if (magicStr != "GGUF") {
                        throw CorruptedModelException("File ${ggufFile.name} is not a valid GGUF model (bad magic: $magicStr).")
                    }
                }
            }
        } catch (e: CorruptedModelException) {
            throw e
        } catch (e: Exception) {
            throw CorruptedModelException("Failed to verify model integrity: ${e.message}")
        }
    }

    // ── Engine initialization ──────────────────────────────────────

    /** User-chosen n_ctx (0 = model default); set by ChatViewModel from generation settings. */
    @Volatile var contextOverride: Int = 0

    private fun effectiveContext(model: ModelConfig): Int =
        ai.alal.app.data.ContextWindow.effective(contextOverride, model.contextSize, model.trainedContext, totalRamBytes)

    /** n_ctx of the loaded model, or 4096 when none is loaded. */
    fun activeContext(): Int = _currentModel.value?.let { effectiveContext(it) } ?: 4096

    suspend fun initializeEngine(
        model: ModelConfig,
        token: String? = null,
        onProgress: suspend (Float, String) -> Unit
    ): kotlin.Result<Unit> = withContext(Dispatchers.IO) {
        inferenceLock.withLock { initializeEngineLocked(model, onProgress) }
    }

    /** File + memory facts shown with every load result: exists/readable/size and free RAM vs model size. */
    private fun preflight(model: ModelConfig, nCtx: Int): String = try {
        val f = File(File(context.getExternalFilesDir(null), "model/${model.id}"), model.ggufFile)
        val mi = android.app.ActivityManager.MemoryInfo()
        (context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(mi)
        val mb = 1024L * 1024
        "file=${f.absolutePath} exists=${f.exists()} readable=${f.canRead()} sizeMB=${f.length() / mb}; " +
            "freeRamMB=${mi.availMem / mb} totalRamMB=${mi.totalMem / mb} lowMem=${mi.lowMemory} " +
            "modelEstRamMB=${model.estimatedRamBytes / mb} nCtx=$nCtx"
    } catch (t: Throwable) {
        "preflight failed: ${t.javaClass.name}: ${t.message}"
    }

    private suspend fun initializeEngineLocked(
        model: ModelConfig,
        onProgress: suspend (Float, String) -> Unit
    ): kotlin.Result<Unit> {
        ModelLoadLog.attach(ai.alal.app.data.SecurityUtils.getEncryptedPrefs(context))
        val nCtx = effectiveContext(model)
        val pre = preflight(model, nCtx)
        val result = try {
            initializeEngineCore(model, onProgress, nCtx, pre)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            kotlin.Result.failure(t)
        }
        val err = result.exceptionOrNull()
        ModelLoadLog.record(
            model.name, nCtx, result.isSuccess,
            if (err == null) pre else "${err.javaClass.name}: ${err.message} | $pre"
        )
        return result
    }

    private suspend fun initializeEngineCore(
        model: ModelConfig,
        onProgress: suspend (Float, String) -> Unit,
        nCtx: Int,
        pre: String
    ): kotlin.Result<Unit> {
        return try {
            val outDir = File(context.getExternalFilesDir(null), "model/${model.id}")
            if (!outDir.exists()) outDir.mkdirs()

            val ggufFile = File(outDir, model.ggufFile)

            // LOAD-ONLY: weights must already be present on disk. Downloading is a
            // separate action performed from the AI Hub tab, so initialization never
            // touches the network. The only exception is extracting a model that
            // ships inside the APK assets (local I/O, not a download).
            if (!isGgufFile(ggufFile)) {
                if (isModelInAssets(model)) {
                    copyModelFromAssets(model.id, model.ggufFile, outDir) { progress ->
                        onProgress(progress, "Extracting model from assets...")
                    }
                } else {
                    return kotlin.Result.failure(
                        CorruptedModelException(
                            "Weights for ${model.name} are not downloaded. Open the AI Hub tab to download them first."
                        )
                    )
                }
            }

            onProgress(1f, "Verifying model integrity...")
            verifySha256Once(model, ggufFile, onProgress)
            verifyGgufIntegrity(ggufFile)

            // Initialize engine + load model
            onProgress(1f, "Initializing llama.cpp engine...")
            if (llamaEngine == null) {
                try {
                    val e = LlamaEngine(context)
                    e.init()
                    llamaEngine = e
                } catch (t: Throwable) {
                    // UnsatisfiedLinkError etc. are Errors, not Exceptions: surface them instead of crashing/hiding.
                    llamaEngine = null
                    engineReady = false
                    throw IllegalStateException("Native library alal-llama failed to load: ${t.javaClass.name}: ${t.message} | $pre", t)
                }
            } else {
                // Unload previous model
                llamaEngine?.unload()
            }

            try {
                val engine = checkNotNull(llamaEngine)
                // Threads follow the phone's fast cores instead of a flat "half the cores".
                val threads = CpuTopology.detect()
                fun loadOn(processor: Processor) {
                    engine.loadModel(ggufFile.absolutePath, useGpu = processor == Processor.GPU)
                    engine.createContext(
                        nCtx = nCtx,
                        nThreads = threads.generation,
                        // Batch size makes no measurable difference to prompt speed (64..1024 within
                        // 2 % on the host benchmark); 256 halves the scratch memory and lets Stop
                        // take effect twice as often while a long prompt is being read.
                        nBatch = 256,
                        nThreadsBatch = threads.batch
                    )
                }
                val wantGpu = computePrefs.useGpu.value
                val gpuAvailable = engine.gpuAvailable()
                val deadLoads = computePrefs.deadGpuLoads
                val forced = computePrefs.forced
                val gpuFaster = when (forced) {
                    Processor.GPU -> true
                    Processor.CPU -> false
                    null -> wantGpu || ComputePolicy.gpuIsFaster(model.id)
                }
                val first = ComputePolicy.firstChoice(true, gpuAvailable, deadLoads, gpuFailedThisRun, gpuFaster)
                if (first == Processor.GPU) {
                    onProgress(1f, "Loading model onto the graphics chip...")
                    // A driver crash kills the app without an exception. Count the attempt
                    // before it starts, so the next start can tell and use the CPU instead.
                    computePrefs.deadGpuLoads = deadLoads + 1
                    try {
                        loadOn(Processor.GPU)
                    } catch (t: Throwable) {
                        if (t is OutOfMemoryError) throw t
                        android.util.Log.w("Llama", "GPU load failed, using the CPU: ${t.javaClass.simpleName}")
                        gpuFailedThisRun = true
                        onProgress(1f, "Loading model into memory...")
                        loadOn(Processor.CPU)
                    } finally {
                        computePrefs.deadGpuLoads = 0
                    }
                } else {
                    onProgress(1f, "Loading model into memory...")
                    loadOn(Processor.CPU)
                }
                _gpuInUse.value = engine.gpuInUse()
                _cpuReason.value = if (_gpuInUse.value != null) null
                    else ComputePolicy.cpuReason(true, gpuAvailable, deadLoads, gpuFailedThisRun, gpuFaster)
                if (BuildConfig.DEBUG) android.util.Log.i(
                    "Llama",
                    "Threads: generation=${threads.generation} batch=${threads.batch} fastCores=${threads.performanceCores}"
                )
                engineReady = true
                _currentModel.value = model
                thinkingTags = llamaEngine?.thinkingTags() ?: LlamaEngine.ThinkingTags.NONE
                if (BuildConfig.DEBUG) android.util.Log.i(
                    "Llama",
                    "Thinking tags: supported=${thinkingTags.supported} " +
                        "start='${thinkingTags.start}' ends=${thinkingTags.ends}"
                )
            } catch (t: Throwable) {
                android.util.Log.e("Llama", "Native load failed: ${t.javaClass.simpleName}", t.takeIf { BuildConfig.DEBUG })
                // Free whatever the failed load left behind (a mapped multi-GB model);
                // dropping the reference alone would leak it until the process dies.
                try { llamaEngine?.shutdown() } catch (_: Throwable) {}
                llamaEngine = null
                engineReady = false
                _currentModel.value = null
                if (t is OutOfMemoryError) {
                    throw IllegalStateException("Out of memory loading ${model.name} (try a smaller model or lower context window): $pre", t)
                }
                throw IllegalStateException("Native engine failed to load ${model.name}: ${t.javaClass.name}: ${t.message} | $pre", t)
            }

            kotlin.Result.success(Unit)
        } catch (e: CancellationException) {
            if (BuildConfig.DEBUG) android.util.Log.d("Llama", "Initialization cancelled by user")
            kotlin.Result.failure(e)
        } catch (e: CorruptedModelException) {
            kotlin.Result.failure(e)
        } catch (e: Exception) {
            android.util.Log.e("Llama", "Error initializing engine: ${e.javaClass.simpleName}", e.takeIf { BuildConfig.DEBUG })
            kotlin.Result.failure(Exception("Engine Error (${e.javaClass.name}): ${e.localizedMessage ?: "Unknown initialization failure"}"))
        }
    }

    private suspend fun copyModelFromAssets(
        modelId: String,
        ggufFile: String,
        outDir: File,
        onProgress: suspend (Float) -> Unit
    ) = withContext(Dispatchers.IO) {
        val assetManager = context.assets
        val assetPath = "model/$modelId"
        val files = assetManager.list(assetPath) ?: return@withContext
        val totalFiles = files.size
        var copiedFiles = 0

        for (file in files) {
            assetManager.open("$assetPath/$file").use { input ->
                // Under another name until it is complete, so half a file never passes for a model.
                val part = File(outDir, "$file.part")
                FileOutputStream(part).use { output ->
                    input.copyTo(output)
                }
                if (!part.renameTo(File(outDir, file))) throw IOException("Could not save the model file")
            }
            copiedFiles++
            onProgress(copiedFiles.toFloat() / totalFiles)
        }
    }

    // ── Response generation ────────────────────────────────────────

    /**
     * A simple message representation for llama.cpp chat history.
     * Replaces the MLC-specific OpenAIProtocol.ChatCompletionMessage.
     */
    data class ChatMessage(
        val role: String,   // "user", "assistant", "system"
        val content: String
    )

    /**
     * Generate a response using llama.cpp.
     *
     * @param prompt The user's prompt (the raw user turn)
     * @param messageHistory Previous messages in the conversation
     * @param settings Generation parameters (temperature, top_p, etc.)
     * @param systemPrompt Optional system context (date, search results, local
     *        knowledge). Sent as a system turn so it is never echoed back as
     *        part of the user's question.
     * @param ticket This generation's own Stop (see [stopGeneration]).
     * @return Flow of token strings
     */
    fun generateResponse(
        prompt: String,
        messageHistory: List<ChatMessage>,
        settings: GenerationSettings = GenerationSettings(),
        systemPrompt: String = "",
        ticket: GenerationTicket = GenerationTicket()
    ): Flow<String> = flow {
      // Stopped while it was being prepared: do not even wait for the engine.
      if (ticket.stopped) return@flow
      inferenceLock.withLock {
        val engine = llamaEngine
            ?: throw IllegalStateException("Engine not initialized. Please select a model first.")
        // Stopped while it waited for the engine: it never starts.
        if (!stopGate.begin(ticket)) return@withLock
        try {

        // At most 20 messages, trimmed several at a time so the start of the prompt (and with
        // it the model's cache) stays put for several turns.
        val cappedHistory = PromptLayout.historyWindow(messageHistory)

        // Build the message list: optional system turn, history, then the new user turn.
        val messages = ArrayList<Pair<String, String>>(cappedHistory.size + 2)
        if (systemPrompt.isNotBlank()) {
            messages.add("system" to systemPrompt)
        }
        cappedHistory.forEach { messages.add(it.role to it.content) }
        messages.add("user" to prompt)

        // Configure sampler
        engine.setSamplerParams(
            temperature = settings.temperature,
            topP = settings.topP,
            seed = settings.seed,
            frequencyPenalty = settings.frequencyPenalty,
            presencePenalty = settings.presencePenalty
        )

        if (BuildConfig.DEBUG) android.util.Log.d("Llama", "Generating: ${messages.size} messages, temp=${settings.temperature}")

        // Generate tokens
        engine.chat(messages, maxTokens = settings.maxTokens, enableThinking = settings.enableThinking, keepStop = true).collect { token ->
            emit(token)
        }

        if (BuildConfig.DEBUG) android.util.Log.d("Llama", "Generation complete")
        } finally {
            stopGate.end(ticket)
        }
      }
    }.flowOn(inferenceDispatcher)

    private val stopGate = StopGate(nativeStop = { llamaEngine?.stopGeneration() }, nativeClear = { llamaEngine?.clearStop() })

    /**
     * Stops the generation that was started with [ticket], and only that one: chat, background
     * summaries and agent runs share the engine, and a Stop in one must never cut another.
     */
    fun stopGeneration(ticket: GenerationTicket) = stopGate.stop(ticket)

    /**
     * Reads [systemPrompt] into the model's cache ahead of the first question, so that
     * question only waits for its own words to be read. Skipped when the engine is busy:
     * a real turn always goes first. Safe to call often (an already cached prompt costs
     * a few milliseconds).
     */
    suspend fun warmUp(systemPrompt: String, enableThinking: Boolean) {
        if (systemPrompt.isBlank()) return
        withContext(inferenceDispatcher) {
            if (!inferenceLock.tryLock()) return@withContext
            try {
                val engine = llamaEngine?.takeIf { engineReady } ?: return@withContext
                engine.prefill(listOf("system" to systemPrompt, "user" to "Hi"), enableThinking)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                if (BuildConfig.DEBUG) android.util.Log.w("Llama", "Warm-up skipped: ${t.javaClass.simpleName}")
            } finally {
                inferenceLock.unlock()
            }
        }
    }

    /** Token counts and timings of the last prompt (no content), or null before the first one. */
    val lastSubmitStats: LlamaEngine.SubmitStats?
        get() = llamaEngine?.lastSubmitStats

    // ── Cleanup ────────────────────────────────────────────────────

    fun deleteModelFiles(model: ModelConfig) {
        val outDir = File(context.getExternalFilesDir(null), "model/${model.id}")
        if (outDir.exists()) {
            outDir.deleteRecursively()
        }
    }

    // ── Orphaned weights ───────────────────────────────────────────

    /**
     * Weight folders left behind by a model no longer in the catalogue. The folder of
     * the model currently loaded into the engine is always preserved.
     */
    fun findOrphanedModelDirs(knownIds: Set<String>): List<File> {
        val root = File(context.getExternalFilesDir(null), "model")
        val dirs = root.listFiles()?.filter { it.isDirectory } ?: return emptyList()
        val orphans = orphanedModelDirNames(dirs.map { it.name }, knownIds, _currentModel.value?.id)
        return dirs.filter { it.name in orphans }
    }

    /** Delete every folder from [findOrphanedModelDirs], returning the bytes reclaimed. */
    fun deleteOrphanedModelDirs(knownIds: Set<String>): Long {
        var freed = 0L
        findOrphanedModelDirs(knownIds).forEach { dir ->
            freed += dir.totalBytes()
            dir.deleteRecursively()
        }
        return freed
    }

    private fun File.totalBytes(): Long =
        walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    /**
     * Free the model unless something is generating with it right now (e.g. a
     * background summary). Returns true when the engine was released.
     */
    fun releaseIfIdle(): Boolean {
        if (!inferenceLock.tryLock()) return false
        return try {
            release()
            true
        } finally {
            inferenceLock.unlock()
        }
    }

    fun release() {
        llamaEngine?.shutdown()
        llamaEngine = null
        engineReady = false
        thinkingTags = LlamaEngine.ThinkingTags.NONE
    }
}