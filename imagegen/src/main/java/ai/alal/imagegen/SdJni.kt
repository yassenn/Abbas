package ai.alal.imagegen

/** Progress from the native library: a stage name ("loading", "sampling", ...) and a count. */
interface SdProgressListener {
    fun onProgress(stage: String, completed: Long, total: Long)
}

/** An RGB image, 3 bytes per pixel, row by row. */
class SdImage(val width: Int, val height: Int, val rgb: ByteArray)

/**
 * Thin binding to stable-diffusion.cpp (libalal-sd.so). The library is loaded on first use, so
 * the app starts normally on devices or builds where it is missing. Calls block; run them off
 * the main thread, one generation at a time.
 */
object SdJni {
    @Volatile private var loaded: Boolean? = null

    /** False when this build or device has no image-generation library. */
    fun available(): Boolean {
        loaded?.let { return it }
        return synchronized(this) {
            loaded ?: try {
                System.loadLibrary("alal-sd")
                true
            } catch (e: UnsatisfiedLinkError) {
                false
            }.also { loaded = it }
        }
    }

    /**
     * Opens a model file. Returns 0 on failure; see [lastError]. With [keepLoaded] the weights stay
     * in memory between pictures (faster, for small models); without it each part is freed after use.
     */
    fun create(modelPath: String, threads: Int, keepLoaded: Boolean = false): Long =
        if (available()) nativeCreate(modelPath, threads, keepLoaded) else 0L

    fun generate(
        handle: Long, prompt: String, negative: String, width: Int, height: Int, steps: Int, cfg: Float, seed: Long,
        listener: SdProgressListener?
    ): SdImage? {
        if (handle == 0L) return null
        val size = IntArray(2)
        val rgb = nativeGenerate(handle, prompt, negative, width, height, steps, cfg, seed, size, listener) ?: return null
        if (size[0] <= 0 || size[1] <= 0 || rgb.size != size[0] * size[1] * 3) return null
        return SdImage(size[0], size[1], rgb)
    }

    /** Safe to call from another thread while [generate] runs. */
    fun cancel(handle: Long) {
        if (handle != 0L) nativeCancel(handle)
    }

    fun free(handle: Long) {
        if (handle != 0L) nativeFree(handle)
    }

    fun lastError(): String = if (available()) nativeLastError() else "image generation is not available in this build"

    private external fun nativeCreate(modelPath: String, threads: Int, keepLoaded: Boolean): Long
    private external fun nativeGenerate(
        handle: Long, prompt: String, negative: String, width: Int, height: Int, steps: Int, cfg: Float, seed: Long,
        outSize: IntArray, listener: SdProgressListener?
    ): ByteArray?
    private external fun nativeCancel(handle: Long)
    private external fun nativeFree(handle: Long)
    private external fun nativeLastError(): String
}
