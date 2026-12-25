package ai.alal.desktop.images

import ai.alal.imagegen.SdProgressListener

/**
 * The image engine's graphics card build (libalal-sd-vulkan). It is the same code as the CPU
 * build behind [ai.alal.imagegen.SdJni], compiled with its entry points under this class's
 * name, so both can be in the process and an image that fails on the card can be drawn on
 * the processor. Load the library with NativeLibs.loadSdGpu() before calling.
 */
object SdGpuJni {
    external fun nativeCreate(modelPath: String, threads: Int, keepLoaded: Boolean): Long
    external fun nativeGenerate(
        handle: Long, prompt: String, negative: String, width: Int, height: Int, steps: Int, cfg: Float, seed: Long,
        outSize: IntArray, listener: SdProgressListener?,
    ): ByteArray?
    external fun nativeCancel(handle: Long)
    external fun nativeFree(handle: Long)
    external fun nativeLastError(): String
}
