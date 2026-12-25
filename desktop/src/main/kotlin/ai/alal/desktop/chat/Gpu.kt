package ai.alal.desktop.chat

import ai.alal.desktop.nativelib.GpuJni
import ai.alal.desktop.nativelib.NativeLibs
import ai.alal.desktop.nativelib.Stderr
import ai.alal.llama.LlamaJni

/**
 * The graphics card, used only when the person switches it on in Settings. The processor is
 * the default, as in the Android app, and the graphics driver is not touched before that.
 */
object Gpu {
    /** Passed to the engine for "every layer". */
    const val ALL_LAYERS = 999

    private const val MIB = 1024L * 1024

    private var tried = false
    private var problem: String? = null

    /** Starts the graphics backend once. Null when a card is ready, otherwise why it is not. */
    @Synchronized
    fun start(): String? {
        if (!tried) {
            tried = true
            val lib = NativeLibs.gpuBackend()
            problem = when {
                lib == null -> "this copy of Alal was built without graphics card support"
                !quietly { GpuJni.loadBackend(lib.absolutePath) } -> "the graphics driver (Vulkan) is not available on this computer"
                !LlamaJni.gpuAvailable() -> "no graphics card was found"
                else -> null
            }
        }
        return problem
    }

    private fun quietly(work: () -> Boolean): Boolean = try {
        Stderr.quiet(work)
    } catch (_: Throwable) {
        false
    }

    /** Memory left free on the card for the conversation, the engine's working space and the desktop itself. */
    fun reserveBytes(contextTokens: Int): Long = 768 * MIB + contextTokens.toLong() * 48 * 1024

    /**
     * How many of a model's layers fit on a card with [freeBytes] free, keeping [reserveBytes] back.
     * A model has [blocks] blocks plus its output layer. 0 means it is not worth using the card.
     */
    fun layers(fileBytes: Long, blocks: Int, freeBytes: Long, contextTokens: Int): Int {
        val budget = freeBytes - reserveBytes(contextTokens)
        if (fileBytes <= 0 || budget <= 0) return 0
        if (blocks <= 0) return if (fileBytes <= budget) ALL_LAYERS else 0
        val total = blocks + 1
        val perLayer = (fileBytes / total).coerceAtLeast(1)
        val fit = (budget / perLayer).coerceAtMost(total.toLong()).toInt()
        return if (fit >= total) ALL_LAYERS else fit
    }
}
