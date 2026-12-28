package ai.alal.app.service

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * At most one running download per model. A cancelled download needs a moment to stop and delete
 * its partial file; a new download of the same model waits for that, and the old one can no
 * longer touch the entry of the new one. Pure Kotlin, unit tested.
 */
internal class DownloadSlots(private val scope: CoroutineScope) {
    private val running = ConcurrentHashMap<String, Job>()
    private val stopping = ConcurrentHashMap<String, Job>()

    val isEmpty: Boolean get() = running.isEmpty()

    fun isRunning(id: String): Boolean = running.containsKey(id)

    /**
     * Runs [block] for [id], or returns false when that model is already downloading. The function
     * given to [block] tells whether it still owns the slot: false once it has been cancelled.
     * [onEnd] runs after the slot is free again, but not after a cancel.
     */
    @Synchronized
    fun start(id: String, onEnd: () -> Unit, block: suspend (owns: () -> Boolean) -> Unit): Boolean {
        if (running.containsKey(id)) return false
        val previous = stopping[id]
        // Lazy: the job must be in the map before its first line runs.
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                previous?.join()
                block { running[id] === job }
            } finally {
                if (running.remove(id, job)) onEnd()
            }
        }
        running[id] = job
        job.start()
        return true
    }

    /** Stops the download of [id]; false when there is none. */
    @Synchronized
    fun cancel(id: String): Boolean {
        val job = running.remove(id) ?: return false
        // Started twice and cancelled twice: the newest one waits for the one before it.
        val before = stopping[id]
        val done = scope.launch { before?.join(); job.join() }
        stopping[id] = done
        done.invokeOnCompletion { stopping.remove(id, done) }
        job.cancel()
        return true
    }

    /** Stops everything and returns the ids that were running. */
    @Synchronized
    fun cancelAll(): List<String> = running.keys.toList().filter { cancel(it) }
}
