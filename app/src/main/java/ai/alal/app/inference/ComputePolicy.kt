package ai.alal.app.inference

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class Processor { GPU, CPU }

/**
 * Picks where a model runs: each model where it was measured faster (the main processor unless
 * listed), or the graphics chip for every model when the user asks; the main processor is always
 * the fallback. Pure.
 */
object ComputePolicy {
    /**
     * Model families that run faster on the graphics chip, so they go there without the
     * "Always use the graphics chip" switch. Measured on a Galaxy S25 (Adreno 830) with app 2.0.1
     * (docs/perf/s25-gpu-vs-cpu-2.0.1.txt), none qualifies yet:
     * - Qwen3.5 2B writes 12-20 % faster on the GPU but reads prompts at 61 against 140 tokens/s,
     *   takes 3.7 s against 1.7 s to the first reply and 7 s against 2 s to load.
     * - Gemma 4 E2B reads prompts 4x faster on the GPU but writes at half the speed.
     * llama.cpp's OpenCL backend cannot read the prompt on the GPU and write on the CPU, so a
     * model is on one chip or the other. Models not listed run on the CPU.
     */
    private val GPU_FASTER_PREFIXES = emptyList<String>()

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
        !wantGpu || !gpuFaster -> "This model runs faster on the main processor."
        !gpuAvailable -> "This phone's graphics chip is not supported."
        deadLoads >= MAX_DEAD_LOADS -> "The graphics chip crashed while loading, so it was turned off. Switch it off and on to try again."
        failedThisRun -> "The graphics chip could not load this model."
        else -> null
    }
}

/** The processor choice, stored locally. Holds no user content. */
class ComputePrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("compute_prefs", Context.MODE_PRIVATE)

    /** "Always use the graphics chip": off means each model runs where it is fastest. */
    private val _useGpu = MutableStateFlow(prefs.getBoolean(KEY_USE_GPU, false))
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
        // New key in 2.0.2: the old "use_gpu" was on by default and meant GPU first for every model.
        const val KEY_USE_GPU = "always_gpu"
        const val KEY_DEAD = "dead_gpu_loads"
    }
}
