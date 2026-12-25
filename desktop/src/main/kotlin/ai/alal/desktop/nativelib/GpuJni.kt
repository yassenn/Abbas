package ai.alal.desktop.nativelib

/**
 * Desktop-only calls into the chat engine's library (native/gpu.cpp): starting the graphics
 * backend on request, and deciding how much of a model goes to the graphics card.
 * [NativeLibs.loadLlama] must have run first.
 */
object GpuJni {
    /** Loads the graphics backend library at [path]. False when the driver is not there. */
    external fun loadBackend(path: String): Boolean

    /** Layers of the next model to put on the graphics card; a negative number means the engine's default. */
    external fun setLayers(layers: Int)

    /** The graphics card the engine would use, by the name its driver gives, or empty. */
    external fun deviceName(): String

    /** That card's number in the driver's list, or -1. */
    external fun deviceIndex(): Int

    /** Free and total bytes on the graphics card the engine would use, or two zeros. */
    external fun memory(): LongArray

    /** Number of blocks the model file says it has, or 0 when that cannot be read. */
    external fun blockCount(path: String): Int
}
