package ai.alal.app.viewmodel

import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import ai.alal.app.agent.GalleryImage
import ai.alal.app.agent.ImageDownloadState
import ai.alal.app.agent.ImageGallery
import ai.alal.app.agent.ImageGenerator
import ai.alal.app.agent.ImageModelStore
import ai.alal.app.agent.ImageProgress
import ai.alal.app.mcp.ImageLimits
import ai.alal.app.mcp.ImageRequest
import ai.alal.app.mcp.McpArgException
import ai.alal.imagegen.SdJni
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ImageTabState(
    val available: Boolean = true,
    val modelName: String? = null,
    val modelBytes: Long = 0,
    val running: Boolean = false,
    val result: Bitmap? = null,
    val resultId: String? = null,
    val seconds: Float? = null,
    val notice: String? = null,
    val gallery: List<GalleryImage> = emptyList()
)

/** The Images tab: download the model, type a prompt, generate. Everything after the download is on-device. */
class ImageViewModel(app: Application) : AndroidViewModel(app) {
    private val _state = MutableStateFlow(ImageTabState())
    val state: StateFlow<ImageTabState> = _state.asStateFlow()
    val progress: StateFlow<ImageProgress?> = ImageGenerator.progress
    val download: StateFlow<ImageDownloadState> = ImageModelStore.state
    private var job: Job? = null
    private val thumbs = HashMap<String, Bitmap>()

    init {
        refresh()
        viewModelScope.launch {
            // A finished download shows up as a ready model.
            var wasRunning = false
            ImageModelStore.state.collect { s ->
                if (wasRunning && !s.running) refresh()
                wasRunning = s.running
            }
        }
    }

    fun refresh() {
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            val file = ImageGenerator.model(ctx)
            val name = file?.let { if (ImageModelStore.isBuiltin(it)) ImageModelStore.BUILTIN_NAME else it.name }
            _state.update {
                it.copy(available = SdJni.available(), modelName = name, modelBytes = file?.length() ?: 0, gallery = ImageGallery.list(ctx))
            }
        }
    }

    fun startDownload() = ImageModelStore.download(getApplication())
    fun cancelDownload() = ImageModelStore.cancel()

    fun generate(prompt: String) {
        val text = prompt.trim()
        if (text.isEmpty() || _state.value.running) return
        val ctx = getApplication<Application>()
        _state.update { it.copy(running = true, notice = null) }
        job = viewModelScope.launch(Dispatchers.Default) {
            try {
                val file = ImageGenerator.model(ctx) ?: throw McpArgException("download the image model first")
                val p = ImageGenerator.preset(file)
                val request = ImageRequest(text, "", p.size, p.size, p.steps, p.guidance, ImageLimits.randomSeed())
                val started = System.nanoTime()
                val image = ImageGenerator.generate(ctx, request, keepOpen = true)
                val seconds = (System.nanoTime() - started) / 1e9f
                val bitmap = ImageGenerator.bitmap(image)
                val saved = withContext(Dispatchers.IO) { ImageGallery.add(ctx, ImageGenerator.png(bitmap)) }
                _state.update {
                    it.copy(running = false, result = bitmap, resultId = saved.id, seconds = seconds, gallery = ImageGallery.list(ctx))
                }
            } catch (e: CancellationException) {
                _state.update { it.copy(running = false) }
            } catch (e: McpArgException) {
                _state.update { it.copy(running = false, notice = (e.message ?: "The image could not be made.").replaceFirstChar { c -> c.uppercase() }) }
            } catch (e: Throwable) {
                _state.update { it.copy(running = false, notice = "The image could not be made.") }
            }
        }
    }

    fun cancel() {
        ImageGenerator.cancel()
        job?.cancel()
    }

    fun show(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val bmp = ImageGallery.bitmap(getApplication(), id) ?: return@launch
            _state.update { it.copy(result = bmp, resultId = id, seconds = null) }
        }
    }

    /** A small copy for the gallery grid, cached. Decodes on the caller's thread. */
    fun thumbnail(id: String): Bitmap? = synchronized(thumbs) { thumbs[id] }
        ?: ImageGallery.bitmap(getApplication(), id, sample = 4)?.also { synchronized(thumbs) { thumbs[id] = it } }

    fun saveToPhotos(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val ok = ImageGallery.saveToPhotos(getApplication(), id)
            _state.update { it.copy(notice = if (ok) "Saved to Photos (Pictures/Alal)." else "Could not save to Photos on this phone.") }
        }
    }

    fun delete(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            ImageGallery.delete(ctx, id)
            synchronized(thumbs) { thumbs.remove(id) }
            _state.update {
                it.copy(
                    gallery = ImageGallery.list(ctx),
                    result = if (it.resultId == id) null else it.result,
                    resultId = if (it.resultId == id) null else it.resultId
                )
            }
        }
    }

    fun removeModel() {
        if (_state.value.running) return
        viewModelScope.launch(Dispatchers.IO) {
            ImageGenerator.removeModel(getApplication())
            refresh()
        }
    }

    /** Leaving the tab: free the image model and bring the chat model back. Outlives this screen. */
    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    fun leave() {
        val ctx = getApplication<Application>()
        GlobalScope.launch(Dispatchers.IO) { ImageGenerator.release(ctx) }
    }

    override fun onCleared() {
        leave()
    }
}
