package ai.alal.app.inference

import java.io.File

/**
 * Picks llama.cpp thread counts from the phone's core layout.
 *
 * Phones mix fast and slow cores. llama.cpp splits each matrix job evenly across its
 * threads, so one thread on a slow core holds every other thread back: running on the
 * fast cores only is usually quicker than running on all of them. Half the cores (the
 * old rule) is right for a 4+4 phone but wrong for 6 slow + 2 fast, 2+6 or 1+3+4 layouts.
 *
 * Pure logic lives in [plan] so it is unit tested without a device.
 */
object CpuTopology {

    data class ThreadPlan(
        /** Threads for token-by-token generation. */
        val generation: Int,
        /** Threads for prompt evaluation (large batches scale a little further). */
        val batch: Int,
        /** Fast cores found, or 0 when the layout could not be read. */
        val performanceCores: Int
    )

    private const val MAX_THREADS = 6
    private const val ALL_BIG_MIN_KHZ = 3_000_000L

    /**
     * @param maxFreqsKhz highest frequency of every core in kHz (0 or missing = unknown)
     * @param cores core count reported by the runtime
     */
    fun plan(maxFreqsKhz: List<Long>, cores: Int): ThreadPlan {
        val n = cores.coerceAtLeast(1)
        val known = maxFreqsKhz.filter { it > 0 }
        val fallback = (n / 2).coerceIn(if (n >= 2) 2 else 1, MAX_THREADS)
        if (known.size < 2) return ThreadPlan(fallback, fallback, 0)

        val slowest = known.minOrNull()!!
        val fastest = known.maxOrNull()!!
        // All cores alike (or within 10 %): no slow cluster to avoid.
        if (fastest <= slowest * 11 / 10) return ThreadPlan(fallback, fallback, 0)

        // Everything above the slowest cluster counts as a fast core.
        val fast = known.count { it > slowest * 11 / 10 }
        // Two fast cores alone are slower than four mixed threads on most 6+2 chips, so
        // never go below 2, and top up to 4 only when the slow cluster is not much slower.
        // 75 %: Snapdragon 8 Elite has six 3.5 GHz and two 4.5 GHz cores (79 %); on a Galaxy S25,
        // 4 threads write twice as fast as the 2 prime cores alone.
        val closeClusters = slowest * 100 >= fastest * 75
        // No efficiency cores at all (Snapdragon 8 Elite: 6 cores at 3.5 GHz + 2 at 4.5 GHz).
        // Efficiency cores top out near 2.4 GHz, so a "slow" cluster at 3 GHz or more is made
        // of big cores. Measured on a Galaxy S25 with a 2B model: 2 threads 12.7 tokens/s,
        // 4 threads 27.4, 6 threads 27.8, 8 threads 16.0; prompt reading is fastest at 6.
        if (slowest >= ALL_BIG_MIN_KHZ) {
            return ThreadPlan(minOf(4, n), minOf(MAX_THREADS, n), fast)
        }
        val generation = when {
            fast >= 4 -> fast.coerceAtMost(MAX_THREADS)
            closeClusters -> minOf(4, n)
            else -> fast.coerceAtLeast(2)
        }
        // Prompt evaluation works on big batches, where an extra thread still helps even
        // on a slow core; one more than generation, within the limits.
        val batch = (generation + if (n > generation) 1 else 0).coerceAtMost(MAX_THREADS)
        return ThreadPlan(generation.coerceAtMost(n), batch.coerceAtMost(n), fast)
    }

    /** Reads each core's top frequency from sysfs. Unreadable cores are reported as 0. */
    fun readMaxFreqsKhz(cores: Int = Runtime.getRuntime().availableProcessors()): List<Long> =
        (0 until cores).map { i ->
            try {
                File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toLong()
            } catch (_: Exception) {
                0L
            }
        }

    /** Set by the on-device speed benchmark to try other thread counts; null in normal use. */
    @Volatile var override: ThreadPlan? = null

    fun detect(): ThreadPlan {
        override?.let { return it }
        val cores = Runtime.getRuntime().availableProcessors()
        return plan(readMaxFreqsKhz(cores), cores)
    }
}
