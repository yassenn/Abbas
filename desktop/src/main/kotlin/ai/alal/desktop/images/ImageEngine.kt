package ai.alal.desktop.images

import ai.alal.app.data.ModelConfig
import ai.alal.app.mcp.ImageLimits
import ai.alal.app.mcp.ImageRequest
import ai.alal.desktop.chat.Threads
import ai.alal.desktop.nativelib.NativeLibs
import ai.alal.imagegen.SdImage
import ai.alal.imagegen.SdJni
import ai.alal.imagegen.SdProgressListener
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO

/** An image could not be made. The message is written for the person. */
open class ImageException(message: String) : Exception(message)

/** The person cancelled. Not a failure. */
class ImageCancelled : ImageException("Image generation was cancelled.")

/** Where a generation is: a label for the person, and the step when it is drawing. */
data class ImageProgress(val label: String, val step: Int = 0, val total: Int = 0) {
    /** Null while there is no step count to show. */
    val fraction: Float? get() = if (total > 0) (step.toFloat() / total).coerceIn(0f, 1f) else null
}

/** The size, steps and guidance a model is made for. */
data class ImagePreset(val size: Int, val steps: Int, val guidance: Float)

/** Draws images from text. The app's own is [SdImageEngine]; tests and the screen check use stand-ins. */
interface ImageEngine {
    /** Null when images can be made on this computer; otherwise why not, in words for the person. */
    fun unavailable(): String?

    /**
     * Draws one image. Blocks until it is done: call it off the UI thread. With [keepLoaded]
     * the model stays in memory for the next image; without, it is freed when this returns.
     * @throws ImageCancelled after [cancel]
     * @throws ImageException when the image could not be made
     */
    fun generate(model: File, request: ImageRequest, keepLoaded: Boolean, onProgress: (ImageProgress) -> Unit): SdImage

    /** Ends the image being drawn. Safe from any thread. */
    fun cancel()

    /** Frees the model's memory. Waits for an image being drawn to end. */
    fun release()
}

/**
 * What Alal knows about image models. As in the Android app, any model file that
 * stable-diffusion.cpp reads can be used (.gguf, .safetensors, .ckpt: SD 1.x and 2.x, SDXL,
 * the Turbo, LCM and SDXS distillations), the steps follow the file's name, and one model
 * is pinned by checksum.
 */
object ImageModels {
    // The Android app's built-in image model (its ImageModelStore): same file, same checksum.
    const val BUILTIN_NAME = "SDXS-512 DreamShaper"
    const val BUILTIN_FILE = "sdxs-512-dreamshaper-q8_0.gguf"
    const val BUILTIN_UPSTREAM_FILE = "sdxs-512-tinySDdistilled_Q8_0.gguf"
    const val BUILTIN_BYTES = 682_847_200L
    private const val BUILTIN_SHA256 = "409ab23582ee074c6b9d5395784fc0741b0599fb9d138686c69087c71678eb6a"

    /** The pinned image model, under both names its file goes by, in the form the checksum check takes. */
    val listed: List<ModelConfig> = listOf(BUILTIN_FILE, BUILTIN_UPSTREAM_FILE).map { file ->
        ModelConfig(
            id = "sdxs-512-dreamshaper", name = BUILTIN_NAME, ggufFile = file, baseUrl = "",
            estimatedRamBytes = MemoryPolicy.imageNeed(BUILTIN_BYTES), sha256 = BUILTIN_SHA256,
        )
    }

    fun isBuiltin(file: File): Boolean = listed.any { it.ggufFile.equals(file.name, ignoreCase = true) }

    fun displayName(file: File): String = if (isBuiltin(file)) BUILTIN_NAME else file.name

    /** The same rule as the Android app's ImageGenerator.preset. */
    fun preset(file: File): ImagePreset {
        val name = file.name.lowercase()
        return when {
            isBuiltin(file) || "sdxs" in name -> ImagePreset(512, 1, 1f)
            "turbo" in name || "lcm" in name -> ImagePreset(512, 4, 1f)
            else -> ImagePreset(ImageLimits.DEFAULT_SIZE, ImageLimits.DEFAULT_STEPS, ImageLimits.DEFAULT_GUIDANCE)
        }
    }

    /** The sizes offered, as in the Android app's image tool. */
    val SIZES = listOf(256, 384, 512, 768)
}

/**
 * Whether the chat model has to leave memory while images are made. One heavy model at a
 * time, unless this computer clearly has room for both. (The Android app always unloads the
 * chat model; a desktop often has the memory to keep it.)
 */
object MemoryPolicy {
    data class Decision(
        /** The chat model is unloaded first, and loaded again when image work ends. */
        val unloadChat: Boolean,
        /** False: even alone, the image model does not fit in the free memory. */
        val fits: Boolean,
    )

    private const val GB = 1L shl 30

    /** Kept free on top of what both models need, before both may stay loaded. */
    const val HEADROOM_BYTES = 4 * GB

    /** About what an image model takes while it draws: its file twice over, and a little. */
    fun imageNeed(imageBytes: Long): Long = imageBytes * 2 + GB

    /**
     * [availableBytes] is the memory free right now, with the chat model (of [chatBytes],
     * 0 when none is loaded) still in it. Zero or less means it is not known.
     */
    fun decide(imageBytes: Long, chatBytes: Long, availableBytes: Long): Decision {
        val chatLoaded = chatBytes > 0
        val need = imageNeed(imageBytes)
        return when {
            availableBytes <= 0 -> Decision(unloadChat = chatLoaded, fits = true)
            need + HEADROOM_BYTES <= availableBytes -> Decision(unloadChat = false, fits = true)
            need <= availableBytes + chatBytes -> Decision(unloadChat = chatLoaded, fits = true)
            else -> Decision(unloadChat = chatLoaded, fits = false)
        }
    }
}

/** The image engine is compiled for processors with these features (see native/sd/CMakeLists.txt). */
object ImageCpu {
    private val NEEDED = listOf("avx2", "fma", "f16c", "bmi2")

    fun supported(cpuinfo: String): Boolean {
        val flags = cpuinfo.lineSequence().firstOrNull { it.startsWith("flags") }?.substringAfter(':')?.trim()?.split(' ')?.toSet()
            ?: return false
        return flags.containsAll(NEEDED)
    }

    fun supported(): Boolean = try {
        supported(File("/proc/cpuinfo").readText())
    } catch (_: Exception) {
        false
    }
}

/** Turns the engine's pixels into a PNG, in memory. */
object Png {
    init {
        // Without this the JDK may put a scratch file in the temp folder while it writes.
        ImageIO.setUseCache(false)
    }

    fun encode(image: SdImage): ByteArray {
        val pixels = IntArray(image.width * image.height)
        val rgb = image.rgb
        var j = 0
        for (i in pixels.indices) {
            pixels[i] = ((rgb[j].toInt() and 0xFF) shl 16) or ((rgb[j + 1].toInt() and 0xFF) shl 8) or (rgb[j + 2].toInt() and 0xFF)
            j += 3
        }
        val picture = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB)
        picture.setRGB(0, 0, image.width, image.height, pixels, 0, image.width)
        val out = ByteArrayOutputStream()
        check(ImageIO.write(picture, "png", out)) { "This computer's Java has no PNG writer." }
        return out.toByteArray()
    }
}

/**
 * The image engine: the vendored stable-diffusion.cpp through the Android app's JNI class
 * (SdJni), from the library bundled inside the app. CPU only.
 */
class SdImageEngine : ImageEngine {
    private var handle = 0L
    private var path: String? = null

    @Volatile
    private var drawing = 0L

    override fun unavailable(): String? = when {
        !ImageCpu.supported() -> "Images cannot be made on this computer: its processor lacks AVX2, which the image engine needs."
        !NativeLibs.loadSd() -> "The image engine is missing from this copy of Alal. Install Alal again."
        else -> null
    }

    @Synchronized
    override fun generate(model: File, request: ImageRequest, keepLoaded: Boolean, onProgress: (ImageProgress) -> Unit): SdImage {
        unavailable()?.let { throw ImageException(it) }
        if (handle == 0L || path != model.absolutePath) {
            release()
            onProgress(ImageProgress("Loading the image model"))
            handle = SdJni.create(model.absolutePath, Threads.forThisComputer().generate, keepLoaded)
            if (handle == 0L) throw ImageException("The image model could not be opened. It may be damaged, or of a kind this version does not support.")
            path = model.absolutePath
        }
        val h = handle
        drawing = h
        try {
            val listener = object : SdProgressListener {
                override fun onProgress(stage: String, completed: Long, total: Long) {
                    onProgress(
                        when (stage) {
                            "sampling" -> if (total > 0) ImageProgress("Drawing: step $completed of $total", completed.toInt(), total.toInt()) else ImageProgress("Drawing")
                            "loading" -> ImageProgress("Loading the image model")
                            else -> ImageProgress("Working")
                        }
                    )
                }
            }
            return SdJni.generate(
                h, request.prompt, request.negative, request.width, request.height, request.steps, request.guidance, request.seed, listener,
            ) ?: throw when (SdJni.lastError()) {
                "cancelled" -> ImageCancelled()
                "out of memory" -> ImageException("This computer ran out of memory making the image. Try a smaller size.")
                else -> ImageException("The image could not be made. The model may be of a kind this version does not support.")
            }
        } finally {
            drawing = 0L
            if (!keepLoaded) release()
        }
    }

    override fun cancel() {
        SdJni.cancel(drawing)
    }

    @Synchronized
    override fun release() {
        if (handle != 0L) SdJni.free(handle)
        handle = 0L
        path = null
    }
}
