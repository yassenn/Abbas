package ai.alal.app.inference

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class Processor { GPU, CPU }

/** Picks where a model runs: the graphics chip first, the main processor as the fallback. Pure. */
object ComputePolicy {
    /**
     * A GPU load that never finished means the driver took the app down with it (or the app
     * was closed while loading). After this many in a row the GPU is left alone.
     */
    const val MAX_DEAD_LOADS = 2

    fun firstChoice(wantGpu: Boolean, gpuAvailable: Boolean, deadLoads: Int, failedThisRun: Boolean): Processor =
        if (wantGpu && gpuAvailable && !failedThisRun && deadLoads < MAX_DEAD_LOADS) Processor.GPU else Processor.CPU

    /** Why the model is on the main processor, in the user's words; null when it is on the GPU. */
    fun cpuReason(wantGpu: Boolean, gpuAvailable: Boolean, deadLoads: Int, failedThisRun: Boolean): String? = when {
        !wantGpu -> "You turned the graphics chip off."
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

    /** GPU loads that started and never reported back. Written before the load, cleared after. */
    var deadGpuLoads: Int
        get() = prefs.getInt(KEY_DEAD, 0)
        set(v) { prefs.edit().putInt(KEY_DEAD, v).commit() }

    private companion object {
        const val KEY_USE_GPU = "use_gpu"
        const val KEY_DEAD = "dead_gpu_loads"
    }
}
