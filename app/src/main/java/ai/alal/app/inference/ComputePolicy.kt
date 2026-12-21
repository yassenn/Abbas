package ai.alal.app.inference

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class Processor { GPU, CPU }

/**
 * Picks where a model runs. With the graphics chip allowed, each model goes where it was
 * measured to be faster; the main processor is the fallback. Pure.
 */
object ComputePolicy {
    /**
     * Model families that run faster on the graphics chip, measured on a Galaxy S25 (Adreno 830)
     * with app 2.0.1, 96-token replies (dist/bench, docs/perf/s25-gpu-vs-cpu-2.0.1.txt):
     * - Qwen3.5 2B: writes 29-31 tokens/s on the GPU against 26 on the CPU, follow-up replies
     *   29-32 against 24, and the CPU stays free for the voice. Loading is slower (7 s against 2 s).
     * - Gemma 4 E2B: reads the prompt 4x faster on the GPU (310 against 81 tokens/s) but writes at
     *   half the speed (8-10 against 19) and follow-ups drop to 4 tokens/s, so it stays on the CPU.
     * Models not measured stay on the CPU: it loads 2-4x faster and never depends on the driver.
     */
    private val GPU_FASTER_PREFIXES = listOf("qwen3.5-")

    fun gpuIsFaster(modelId: String): Boolean =
        modelId.lowercase().let { id -> GPU_FASTER_PREFIXES.any { id.startsWith(it) } }

    /**
     * A GPU load that never finished means the driver took the app down with it (or the app
     * was closed while loading). After this many in a row the GPU is left alone.
     */
    const val MAX_DEAD_LOADS = 2

    fun firstChoice(
        wantGpu: Boolean, gpuAvailable: Boolean, deadLoads: Int, failedThisRun: Boolean,
        gpuFaster: Boolean = true,
    ): Processor =
        if (wantGpu && gpuFaster && gpuAvailable && !failedThisRun && deadLoads < MAX_DEAD_LOADS) Processor.GPU else Processor.CPU

    /** Why the model is on the main processor, in the user's words; null when it is on the GPU. */
    fun cpuReason(
        wantGpu: Boolean, gpuAvailable: Boolean, deadLoads: Int, failedThisRun: Boolean,
        gpuFaster: Boolean = true,
    ): String? = when {
        !wantGpu -> "You turned the graphics chip off."
        !gpuFaster -> "This model runs faster on the main processor."
        !gpuAvailable -> "This phone's graphics chip is not supported."
        deadLoads >= MAX_DEAD_LOADS -> "The graphics chip crashed while loading, so it was turned off. Switch it off and on to try again."
        failedThisRun -> "The graphics chip could not load this model."
        else -> null
    }
}

/** The processor choice, stored locally. Holds no user content. */
class ComputePrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("compute_prefs", Context.MODE_PRIVATE)

    private val _useGpu = MutableStateFlow(prefs.getBoolean(KEY_USE_GPU, true))
    val useGpu: StateFlow<Boolean> = _useGpu

    /** Flipping the switch also forgets earlier crashes, so the GPU gets a fresh try. */
    fun setUseGpu(v: Boolean) {
        _useGpu.value = v
        prefs.edit().putBoolean(KEY_USE_GPU, v).putInt(KEY_DEAD, 0).commit()
    }

    /** Set only by the speed benchmark to force one processor; null follows the policy. Not stored. */
    @Volatile var forced: Processor? = null

    /** GPU loads that started and never reported back. Written before the load, cleared after. */
    var deadGpuLoads: Int
        get() = prefs.getInt(KEY_DEAD, 0)
        set(v) { prefs.edit().putInt(KEY_DEAD, v).commit() }

    private companion object {
        const val KEY_USE_GPU = "use_gpu"
        const val KEY_DEAD = "dead_gpu_loads"
    }
}
