package ai.alal.app.agent

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import ai.alal.app.inference.LlamaEngineManager
import ai.alal.app.mcp.ImageBackend
import ai.alal.app.mcp.ImageLimits
import ai.alal.app.mcp.ImageRequest
import ai.alal.app.mcp.McpArgException
import ai.alal.app.mcp.WsPath
import ai.alal.app.repository.SafWorkspaceFs
import ai.alal.imagegen.SdImage
import ai.alal.imagegen.SdJni
import ai.alal.imagegen.SdProgressListener
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

/** Where a generation is: a short label and, when known, how far along it is (0..1). */
data class ImageProgress(val label: String, val fraction: Float?)

/** Settings that suit a model: one-step models ignore guidance and need exactly 1 step. */
data class ImagePreset(val size: Int, val steps: Int, val guidance: Float)

/**
 * On-device image generation with stable-diffusion.cpp. The model is either the one
 * [ImageModelStore] downloads or a file the user copied in from a workspace folder. The chat
 * model is unloaded while an image is made, because both do not fit in memory together. Prompts
 * and images are never logged.
 *
 * The Images tab keeps the image model open between pictures and loads the chat model again
 * only when the user leaves the tab ([release]); an agent's generate_image call frees both
 * right after its picture.
 */
object ImageGenerator {
    private const val DIR = "imagegen"
    private const val KEEP_LOADED_MAX = 1500L shl 20
    private val busy = Mutex()
    @Volatile private var handle = 0L
    /** The open image model (Images tab only), and the file it came from. */
    private var openHandle = 0L
    private var openPath: String? = null
    /** The chat model to load again once the image model is released. */
    private var parkedChat: ai.alal.app.data.ModelConfig? = null

    private val _progress = MutableStateFlow<ImageProgress?>(null)
    val progress: StateFlow<ImageProgress?> = _progress.asStateFlow()

    private fun dir(context: Context): File = File(context.applicationContext.filesDir, DIR)

    /** Where the image model lives. Only image-model files go here. */
    fun folder(context: Context): File = dir(context)

    /** Good settings for [file]: the built-in and other SDXS / Turbo models need few steps and no guidance. */
    fun preset(file: File): ImagePreset {
        val name = file.name.lowercase()
        return when {
            ImageModelStore.isBuiltin(file) || "sdxs" in name -> ImagePreset(512, 1, 1f)
            "turbo" in name || "lcm" in name -> ImagePreset(512, 4, 1f)
            else -> ImagePreset(ImageLimits.DEFAULT_SIZE, ImageLimits.DEFAULT_STEPS, ImageLimits.DEFAULT_GUIDANCE)
        }
    }

    /** The imported model file, if any. There is at most one. */
    fun model(context: Context): File? =
        dir(context).listFiles()?.firstOrNull { it.isFile && it.extension.lowercase() in ImageLimits.MODEL_EXTENSIONS }

    suspend fun removeModel(context: Context) {
        release(context)
        dir(context).listFiles()?.forEach { it.delete() }
    }

    /**
     * Copies a model file from the workspace into app storage, replacing the previous one.
     * Returns null on success or a short reason.
     */
    suspend fun importModel(context: Context, fs: SafWorkspaceFs, path: WsPath, onProgress: (Float) -> Unit): String? =
        withContext(Dispatchers.IO) {
            val ext = path.name.substringAfterLast('.', "").lowercase()
            if (ext !in ImageLimits.MODEL_EXTENSIONS) return@withContext "That is not a model file (.gguf, .safetensors or .ckpt)."
            val size = try {
                fs.stat(path)?.size ?: return@withContext "That file is no longer there."
            } catch (e: Exception) {
                return@withContext "That file could not be read."
            }
            release(context)
            val folder = dir(context).apply { mkdirs() }
            if (size > 0 && folder.usableSpace < size + (200L shl 20)) return@withContext "Not enough free storage to copy this model."
            val part = File(folder, "model.part")
            try {
                fs.copyOut(path, part) { done, total -> if (total > 0) onProgress((done.toDouble() / total).toFloat().coerceIn(0f, 1f)) }
                folder.listFiles()?.filter { it != part }?.forEach { it.delete() }
                val safe = path.name.replace(Regex("[^A-Za-z0-9._-]"), "_").takeLast(80)
                if (!part.renameTo(File(folder, safe))) return@withContext "The model could not be saved."
                null
            } catch (e: kotlinx.coroutines.CancellationException) {
                part.delete()
                throw e
            } catch (e: Exception) {
                part.delete()
                "The model could not be copied."
            }
        }

    /** Why no image can be generated right now, or null. */
    fun unavailable(context: Context): String? = when {
        !SdJni.available() -> "image generation is not available in this build of Alal"
        model(context) == null -> "no image model is set up. The user can download one in the Images tab."
        else -> null
    }

    fun cancel() {
        SdJni.cancel(handle)
    }

    /**
     * Generates one image. Throws [McpArgException] with a short reason on failure or cancel.
     * With [keepOpen] (the Images tab) the image model stays loaded and the chat model stays
     * unloaded until [release]; otherwise both go back to how they were.
     */
    suspend fun generate(context: Context, request: ImageRequest, keepOpen: Boolean = false): SdImage {
        val app = context.applicationContext
        unavailable(app)?.let { throw McpArgException(it) }
        ImageLimits.problem(request)?.let { throw McpArgException(it) }
        if (!busy.tryLock()) throw McpArgException("another image is being generated; wait for it to finish")
        try {
            val file = model(app) ?: throw McpArgException("no image model is set up")
            val engine = LlamaEngineManager.shared(app)
            // Both models do not fit in memory together.
            val chatModel = engine.currentModel.value.takeIf { engine.isReady }
            if (!engine.releaseIfIdle()) throw McpArgException("the chat model is busy; try again when it has finished")
            if (chatModel != null) parkedChat = chatModel
            try {
                // One-step models (SDXS) give noise with more steps or guidance, whatever the caller asked.
                val fixed = if (preset(file).steps == 1) request.copy(steps = 1, guidance = 1f) else request
                return withContext(Dispatchers.Default) { run(app, file, fixed, keepOpen) }
            } finally {
                _progress.value = null
                if (!keepOpen) withContext(NonCancellable) { releaseLocked(app) }
            }
        } finally {
            busy.unlock()
        }
    }

    /** Frees the image model and loads the chat model the user had, if one was unloaded for images. */
    suspend fun release(context: Context) {
        busy.lock()
        try {
            withContext(NonCancellable) { releaseLocked(context.applicationContext) }
        } finally {
            busy.unlock()
        }
    }

    private suspend fun releaseLocked(app: Context) {
        if (openHandle != 0L) {
            SdJni.free(openHandle)
            openHandle = 0L
            openPath = null
        }
        val chat = parkedChat ?: return
        parkedChat = null
        val engine = LlamaEngineManager.shared(app)
        if (engine.isReady) return
        _progress.value = ImageProgress("Loading the chat model again", null)
        try {
            engine.initializeEngine(chat) { _, _ -> }
        } catch (e: Exception) {
            // The user can load it again from the model picker.
        }
        _progress.value = null
    }

    private suspend fun run(app: Context, file: File, request: ImageRequest, keepOpen: Boolean): SdImage = coroutineScope {
        val h = if (openHandle != 0L && openPath == file.absolutePath) {
            openHandle
        } else {
            if (openHandle != 0L) SdJni.free(openHandle)
            openHandle = 0L
            openPath = null
            val memory = ActivityManager.MemoryInfo().also { (app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(it) }
            if (file.length() > memory.availMem) throw McpArgException("this phone does not have enough free memory for the image model")
            _progress.value = ImageProgress("Loading the image model", null)
            val threads = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(2, 6)
            // Small models stay in memory between pictures in the Images tab; big ones free each part after use.
            SdJni.create(file.absolutePath, threads, keepLoaded = keepOpen && file.length() < KEEP_LOADED_MAX).also {
                if (it == 0L) throw McpArgException("the image model could not be opened. It may be damaged or of an unsupported kind.")
                openHandle = it
                openPath = file.absolutePath
            }
        }
        handle = h
        // Stopping the task or pressing Cancel ends the native call.
        // Started at once: a watcher still waiting for its turn when the task is cancelled never runs.
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                SdJni.cancel(h)
            }
        }
        try {
            val listener = object : SdProgressListener {
                override fun onProgress(stage: String, completed: Long, total: Long) {
                    val label = when (stage) {
                        "sampling" -> if (total > 0) "Drawing: step $completed of $total" else "Drawing"
                        "loading" -> "Loading the image model"
                        else -> "Working"
                    }
                    _progress.value = ImageProgress(label, if (stage == "sampling" && total > 0) completed.toFloat() / total else null)
                }
            }
            // Cancelled while the model was loading: the native call would start with a clean flag and
            // draw the whole picture for nobody.
            ensureActive()
            val image = SdJni.generate(
                h, request.prompt, request.negative, request.width, request.height, request.steps, request.guidance, request.seed, listener
            )
            if (image == null) {
                throw McpArgException(
                    when (SdJni.lastError()) {
                        "cancelled" -> "image generation was cancelled"
                        "out of memory" -> "this phone ran out of memory making the image. Try a smaller size."
                        else -> "the image could not be generated. The model may be of an unsupported kind."
                    }
                )
            }
            image
        } finally {
            watcher.cancel()
            handle = 0L
        }
    }

    fun bitmap(image: SdImage): Bitmap {
        val pixels = IntArray(image.width * image.height)
        val rgb = image.rgb
        var j = 0
        for (i in pixels.indices) {
            pixels[i] = (0xFF shl 24) or ((rgb[j].toInt() and 0xFF) shl 16) or ((rgb[j + 1].toInt() and 0xFF) shl 8) or (rgb[j + 2].toInt() and 0xFF)
            j += 3
        }
        return Bitmap.createBitmap(pixels, image.width, image.height, Bitmap.Config.ARGB_8888)
    }

    fun png(bitmap: Bitmap): ByteArray = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
}

/** [ImageBackend] for the agent's generate_image tool. */
class LocalImageBackend(context: Context) : ImageBackend {
    private val app = context.applicationContext
    override fun unavailable(): String? = ImageGenerator.unavailable(app)
    override suspend fun generatePng(request: ImageRequest): ByteArray = ImageGenerator.png(ImageGenerator.bitmap(ImageGenerator.generate(app, request)))
}
