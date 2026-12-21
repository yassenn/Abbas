package ai.alal.app.agent

import android.content.Context
import ai.alal.app.net.NetworkPrivacy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest

/** The built-in image model download: how far it is, or why it stopped. */
data class ImageDownloadState(
    val running: Boolean = false,
    val bytes: Long = 0,
    val total: Long = ImageModelStore.BUILTIN_BYTES,
    val error: String? = null
) {
    val fraction: Float get() = if (total > 0) (bytes.toDouble() / total).toFloat().coerceIn(0f, 1f) else 0f
}

/**
 * Fetches the one image model Alal offers by itself: SDXS-512 DreamShaper (openrail++ licence),
 * a one-step distilled Stable Diffusion 1.5 model, as a ready-to-run 8-bit GGUF for
 * stable-diffusion.cpp. The URL is pinned to a commit and the file is checked against its
 * SHA-256 before it is used. The download goes through [NetworkPrivacy] like model downloads in
 * the AI Hub. Nothing else touches the network: prompts and images stay on the phone.
 */
object ImageModelStore {
    const val BUILTIN_NAME = "SDXS-512 DreamShaper"
    const val BUILTIN_FILE = "sdxs-512-dreamshaper-q8_0.gguf"
    const val BUILTIN_BYTES = 682_847_200L
    const val BUILTIN_LICENSE = "openrail++"
    private const val BUILTIN_SHA256 = "409ab23582ee074c6b9d5395784fc0741b0599fb9d138686c69087c71678eb6a"
    private const val BUILTIN_URL =
        "https://huggingface.co/concedo/sdxs-512-tinySDdistilled-GGUF/resolve/" +
            "3144d898d61492f8382ffcabec055733fc5b2a0e/sdxs-512-tinySDdistilled_Q8_0.gguf"
    private const val PART = "download.part"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private val _state = MutableStateFlow(ImageDownloadState())
    val state: StateFlow<ImageDownloadState> = _state.asStateFlow()

    /** True when [file] is the model this store downloads (fixed settings: 1 step, guidance 1, 512 px). */
    fun isBuiltin(file: File): Boolean = file.name == BUILTIN_FILE

    @Volatile private var call: okhttp3.Call? = null

    @Synchronized
    fun download(context: Context) {
        if (job?.isActive == true) return
        val app = context.applicationContext
        _state.value = ImageDownloadState(running = true, bytes = File(ImageGenerator.folder(app), PART).length())
        job = scope.launch {
            val error = try {
                fetch(app)
                null
            } catch (e: CancellationException) {
                // The user cancelled: start clean next time.
                File(ImageGenerator.folder(app), PART).delete()
                null
            } catch (e: IOException) {
                e.message ?: STOPPED
            } catch (e: Exception) {
                STOPPED
            }
            _state.value = ImageDownloadState(error = error)
        }
    }

    @Synchronized
    fun cancel() {
        job?.cancel()
        call?.cancel()
    }

    private const val STOPPED = "The download stopped. Tap Download to carry on."

    /**
     * Streams the model into a .part file and renames it once its size and SHA-256 match. A
     * dropped connection keeps the .part file, and the next try continues from there.
     */
    private suspend fun fetch(context: Context) {
        val folder = ImageGenerator.folder(context).apply { mkdirs() }
        val part = File(folder, PART)
        if (part.length() >= BUILTIN_BYTES) part.delete()
        var have = part.length()
        if (folder.usableSpace < BUILTIN_BYTES - have + (300L shl 20)) {
            throw IOException("Not enough free storage. The image model needs about ${BUILTIN_BYTES shr 20} MB.")
        }
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(256 * 1024)
        if (have > 0) {
            // Hash what is already there, so the whole file is still checked at the end.
            part.inputStream().use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer)
                    if (n == -1) break
                    digest.update(buffer, 0, n)
                }
            }
        }
        val request = Request.Builder().url(BUILTIN_URL).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        val c = NetworkPrivacy.client().newCall(request)
        call = c
        try {
            val response = try {
                c.execute()
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                throw IOException("Could not reach the download server. Check the connection and try again.")
            }
            response.use { r ->
                if (!r.isSuccessful) throw IOException("The download server answered with an error (${r.code}). Try again later.")
                val body = r.body ?: throw IOException("The download server sent nothing. Try again later.")
                if (have > 0 && r.code != 206) {
                    // The server sent the whole file again: start over.
                    have = 0
                    digest.reset()
                }
                var read = have
                var mark = read
                body.byteStream().use { input ->
                    FileOutputStream(part, have > 0).use { out ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = try {
                                input.read(buffer)
                            } catch (e: IOException) {
                                currentCoroutineContext().ensureActive()
                                throw IOException("The connection dropped. Tap Download to carry on from ${read shr 20} MB.")
                            }
                            if (n == -1) break
                            out.write(buffer, 0, n)
                            digest.update(buffer, 0, n)
                            read += n
                            if (read > BUILTIN_BYTES) break
                            if (read - mark >= (1L shl 20)) {
                                mark = read
                                _state.value = ImageDownloadState(running = true, bytes = read)
                            }
                        }
                    }
                }
                if (read < BUILTIN_BYTES) throw IOException("The connection dropped. Tap Download to carry on from ${read shr 20} MB.")
                val hex = digest.digest().joinToString("") { "%02x".format(it) }
                if (read != BUILTIN_BYTES || hex != BUILTIN_SHA256) {
                    part.delete()
                    throw IOException("The downloaded file did not pass its check. Tap Download to try again.")
                }
            }
        } finally {
            call = null
        }
        // One image model at a time: this replaces any file the user imported before.
        ImageGenerator.release(context)
        folder.listFiles()?.filter { it != part }?.forEach { it.delete() }
        if (!part.renameTo(File(folder, BUILTIN_FILE))) throw IOException("The model could not be saved.")
    }
}
