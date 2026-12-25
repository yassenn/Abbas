package ai.alal.desktop.chat

import java.io.File

/** How many threads the model uses: [generate] while writing, [batch] while reading the prompt. */
data class ThreadPlan(val generate: Int, val batch: Int)

object Threads {
    private const val MAX_THREADS = 16

    /**
     * Number of physical cores in the text of /proc/cpuinfo, or 0 when it cannot tell.
     * Two hardware threads of one core share its "physical id" and "core id".
     */
    fun physicalCores(cpuinfo: String): Int {
        val cores = HashSet<Pair<String, String>>()
        var physical: String? = null
        var core: String? = null
        fun flush() {
            val c = core
            if (c != null) cores += (physical ?: "0") to c
            physical = null
            core = null
        }
        for (line in cpuinfo.lineSequence()) {
            if (line.isBlank()) { flush(); continue }
            val key = line.substringBefore(':').trim()
            val value = line.substringAfter(':', "").trim()
            when (key) {
                "physical id" -> physical = value
                "core id" -> core = value
            }
        }
        flush()
        return cores.size
    }

    /**
     * One thread per physical core: a second thread on the same core does not make a model
     * faster, and the spare hardware threads keep the window responsive.
     */
    fun plan(logical: Int, physical: Int): ThreadPlan {
        val cores = if (physical > 0) physical else (logical / 2)
        val n = cores.coerceIn(1, MAX_THREADS)
        return ThreadPlan(generate = n, batch = n)
    }

    fun forThisComputer(): ThreadPlan {
        val cpuinfo = try { File("/proc/cpuinfo").readText() } catch (_: Exception) { "" }
        return plan(Runtime.getRuntime().availableProcessors(), physicalCores(cpuinfo))
    }
}
