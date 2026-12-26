package ai.alal.desktop.images

import ai.alal.app.data.ModelConfig
import ai.alal.app.mcp.ImageBackend
import ai.alal.app.mcp.ImageLimits
import ai.alal.app.mcp.ImageRequest
import ai.alal.app.mcp.McpArgException
import ai.alal.desktop.data.DesktopImageDao
import ai.alal.desktop.data.SettingsDao
import ai.alal.desktop.data.StoredImage
import ai.alal.desktop.models.ImportCheck
import ai.alal.desktop.models.Memory
import ai.alal.desktop.models.ModelFiles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** The chat model, as image generation sees it: something heavy that may have to make room. */
interface ChatSlot {
    /** The size of the loaded chat model, 0 when none is loaded. */
    val loadedBytes: Long

    /** A reply or a task is running, or a model is loading. */
    val busy: Boolean

    /** Frees the chat model's memory. Returns what [reload] needs to bring it back, or null when none was loaded. */
    suspend fun unload(): String?

    fun reload(token: String)
}

/** The image model in use. Its file stays where the person keeps it. */
data class ImageModel(
    val path: String,
    val name: String,
    val sizeBytes: Long,
    /** Its checksum matched the pinned one. False: it is not a model Alal has a checksum for. */
    val checked: Boolean,
    val preset: ImagePreset,
)

data class ImagesState(
    /** Why images cannot be made on this computer, or null. */
    val unavailable: String? = null,
    val model: ImageModel? = null,
    /** A model file is being checked. */
    val checking: Boolean = false,
    val running: Boolean = false,
    val progress: ImageProgress? = null,
    val notice: String? = null,
    /** Newest first. */
    val gallery: List<StoredImage> = emptyList(),
    /** The image shown large. */
    val shownId: String? = null,
) {
    val shown: StoredImage? get() = gallery.firstOrNull { it.id == shownId }
    val canGenerate: Boolean get() = unavailable == null && model != null && !running && !checking
}

/**
 * Everything the Images screen does, without any UI: the model, drawing an image with
 * progress and cancel, the encrypted gallery, export. Prompts and pictures go to the
 * encrypted database and nowhere else; nothing here logs.
 */
class ImageController(
    private val engine: ImageEngine,
    private val dao: DesktopImageDao,
    private val settings: SettingsDao,
    private val chat: ChatSlot,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Free memory right now, in bytes; 0 when it is not known. */
    private val availableMemory: () -> Long = Memory::availableBytes,
    /** Compares a model file with the pinned checksum. The app passes one that remembers checksums. */
    private val checker: (File, List<ModelConfig>) -> ImportCheck = ModelFiles::check,
    private val now: () -> Long = System::currentTimeMillis,
) : ImageBackend {
    private val _state = MutableStateFlow(ImagesState())
    val state: StateFlow<ImagesState> = _state.asStateFlow()

    /** One image at a time, whoever asks for it. */
    private val busy = Mutex()

    /** The chat model that was unloaded to make room, to load again when image work ends. */
    private var parkedChat: String? = null
    private var left = true

    init {
        scope.launch {
            val reason = withContext(io) { engine.unavailable() }
            val gallery = withContext(io) { dao.list() }
            val saved = withContext(io) { settings.all()[KEY_MODEL].orEmpty() }
            _state.update { it.copy(unavailable = reason, gallery = gallery, shownId = gallery.firstOrNull()?.id) }
            if (saved.isNotEmpty() && File(saved).isFile) useModel(File(saved), save = false)
        }
    }

    /** Uses the model file at [file]. A file with a pinned model's name must have its checksum. */
    fun setModel(file: File) {
        val s = _state.value
        if (s.running || s.checking) return
        _state.update { it.copy(checking = true, notice = null) }
        scope.launch { useModel(file, save = true) }
    }

    private suspend fun useModel(file: File, save: Boolean) {
        var checked = false
        val problem = withContext(io) {
            when {
                file.extension.lowercase() !in ImageLimits.MODEL_EXTENSIONS -> "That is not an image model file (.gguf, .safetensors or .ckpt)."
                !file.isFile || !file.canRead() -> "That file could not be read."
                else -> when (val found = checker(file, ImageModels.listed)) {
                    is ImportCheck.Mismatch ->
                        "This file has the name of ${found.entry.name}, but its contents are different. " +
                            "It may be damaged, cut short or changed. Get the file again."
                    is ImportCheck.Verified -> null.also { checked = true }
                    ImportCheck.NotListed -> null
                }
            }
        }
        if (problem != null) {
            _state.update { it.copy(checking = false, notice = if (save) problem else it.notice) }
            return
        }
        if (save) withContext(io) {
            engine.release()
            settings.put(KEY_MODEL, file.absolutePath)
        }
        val model = ImageModel(file.absolutePath, ImageModels.displayName(file), file.length(), checked, ImageModels.preset(file))
        _state.update { it.copy(checking = false, model = model) }
    }

    /** Stops using the image model. Its file is left where it is. */
    fun removeModel() {
        if (_state.value.running) return
        _state.update { it.copy(model = null) }
        scope.launch {
            withContext(io) {
                settings.put(KEY_MODEL, "")
                engine.release()
            }
            bringChatBack()
        }
    }

    /** Draws an image and puts it in the gallery. [seed] null means a random one. */
    fun generate(prompt: String, negative: String, size: Int, steps: Int, seed: Long?) {
        val s = _state.value
        if (!s.canGenerate) return
        val model = s.model ?: return
        val request = ImageRequest(
            prompt = prompt.trim(), negative = negative.trim(), width = size, height = size, steps = steps,
            guidance = model.preset.guidance, seed = seed ?: ImageLimits.randomSeed(),
        )
        problem(request)?.let { reason ->
            _state.update { it.copy(notice = reason) }
            return
        }
        left = false
        _state.update { it.copy(running = true, notice = null, progress = ImageProgress("Getting ready")) }
        scope.launch {
            var notice: String? = null
            try {
                val made = draw(request)
                val png = withContext(io) { Png.encode(made.image) }
                val stored = StoredImage(
                    id = UUID.randomUUID().toString(), createdAt = now(), prompt = made.request.prompt, negative = made.request.negative,
                    width = made.image.width, height = made.image.height, steps = made.request.steps, guidance = made.request.guidance,
                    seed = made.request.seed, model = File(model.path).name, seconds = made.seconds,
                )
                val gallery = withContext(io) {
                    dao.add(stored, png)
                    dao.list()
                }
                _state.update { it.copy(gallery = gallery, shownId = stored.id) }
            } catch (e: ImageCancelled) {
                // The person asked for it: nothing to say.
            } catch (e: CancellationException) {
                throw e
            } catch (e: ImageException) {
                notice = e.message
            } catch (e: Throwable) {
                notice = "The image could not be made."
            } finally {
                val said = notice ?: withContext(NonCancellable + io) { engine.takeNotice() }
                _state.update { it.copy(running = false, progress = null, notice = said) }
                if (left) withContext(NonCancellable) { close() }
            }
        }
    }

    /** Ends the image being drawn. */
    fun cancel() {
        if (_state.value.running) engine.cancel()
    }

    /**
     * Image work is over for now (the person left the Images screen): the image model leaves
     * memory, and a chat model that was unloaded for it is loaded again. While an image is
     * being drawn this waits for it to end.
     */
    fun leave() {
        left = true
        if (_state.value.running) return
        scope.launch { close() }
    }

    fun show(id: String) = _state.update { it.copy(shownId = id) }

    /** The picture of a gallery image as PNG bytes, read from the encrypted database. */
    suspend fun png(id: String): ByteArray? = withContext(io) { dao.png(id) }

    /** Writes the image as a PNG file where the person chose. The only way a picture leaves the database. */
    fun export(id: String, target: File) {
        scope.launch {
            val ok = withContext(io) {
                try {
                    val bytes = dao.png(id) ?: return@withContext false
                    target.writeBytes(bytes)
                    true
                } catch (e: Exception) {
                    false
                }
            }
            _state.update { it.copy(notice = if (ok) "Exported to ${target.path}" else "The image could not be written to ${target.path}.") }
        }
    }

    fun delete(id: String) {
        scope.launch {
            val gallery = withContext(io) {
                dao.delete(id)
                dao.list()
            }
            _state.update { it.copy(gallery = gallery, shownId = if (it.shownId == id) gallery.firstOrNull()?.id else it.shownId) }
        }
    }

    fun dismissNotice() = _state.update { it.copy(notice = null) }

    // For the agent's image tool (the shared GenerateImageTool), which saves the PNG itself.

    override fun unavailable(): String? = when {
        _state.value.unavailable != null -> "image generation is not available on this computer"
        _state.value.model == null -> "no image model is set up. The user can import one on the Models screen."
        else -> null
    }

    override suspend fun generatePng(request: ImageRequest): ByteArray {
        unavailable()?.let { throw McpArgException(it) }
        ImageLimits.problem(request)?.let { throw McpArgException(it) }
        try {
            val made = draw(request)
            return withContext(io) { Png.encode(made.image) }
        } catch (e: ImageException) {
            throw McpArgException(e.message.orEmpty().replaceFirstChar { it.lowercase() }.trimEnd('.'))
        } finally {
            _state.update { it.copy(progress = null) }
            if (left) withContext(NonCancellable) { close() }
        }
    }

    private class Made(val image: ai.alal.imagegen.SdImage, val request: ImageRequest, val seconds: Float)

    private suspend fun draw(asked: ImageRequest): Made {
        val model = _state.value.model ?: throw ImageException("No image model is set up.")
        if (!busy.tryLock()) throw ImageException("Another image is being made. Wait for it to finish.")
        try {
            val file = File(model.path)
            if (!file.isFile) throw ImageException("The image model file is no longer there. Import it again on the Models screen.")
            // One-step models are made for exactly one step and no guidance, as on Android.
            val request = if (model.preset.steps == 1) asked.copy(steps = 1, guidance = 1f) else asked
            val decision = MemoryPolicy.decide(file.length(), chat.loadedBytes, availableMemory())
            if (decision.unloadChat) {
                if (chat.busy) throw ImageException("The chat model is busy. Try again when it has finished.")
                _state.update { it.copy(progress = ImageProgress("Unloading the chat model to make room")) }
                chat.unload()?.let { parkedChat = it }
            }
            // Asked again after the chat model has left, so the freed memory counts.
            if (!decision.fits && MemoryPolicy.imageNeed(file.length()) > availableMemory().takeIf { it > 0 } ?: Long.MAX_VALUE) {
                throw ImageException("There is not enough free memory for this image model. Close other apps, or use a smaller model.")
            }
            val started = System.nanoTime()
            val image = withContext(io) {
                engine.generate(file, request, keepLoaded = true) { p -> _state.update { it.copy(progress = p) } }
            }
            return Made(image, request, (System.nanoTime() - started) / 1e9f)
        } finally {
            busy.unlock()
        }
    }

    private suspend fun close() {
        busy.lock()
        try {
            withContext(io) { engine.release() }
        } finally {
            busy.unlock()
        }
        bringChatBack()
    }

    private fun bringChatBack() {
        val token = parkedChat ?: return
        parkedChat = null
        if (chat.loadedBytes == 0L && !chat.busy) chat.reload(token)
    }

    private fun problem(r: ImageRequest): String? = when {
        r.prompt.isBlank() -> "Write what the image should show."
        r.prompt.length > ImageLimits.MAX_PROMPT || r.negative.length > ImageLimits.MAX_PROMPT ->
            "The prompt is too long. Keep it under ${ImageLimits.MAX_PROMPT} characters."
        else -> ImageLimits.problem(r)?.replaceFirstChar { it.uppercase() }?.plus(".")
    }

    private companion object {
        const val KEY_MODEL = "image_model_path"
    }
}
