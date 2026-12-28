package ai.alal.app.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class DownloadSlotsTest {
    private val slots = DownloadSlots(CoroutineScope(SupervisorJob() + Dispatchers.Default))

    @Test fun aRestartWaitsForTheCancelledDownloadToCleanUp() = runBlocking {
        val ended = AtomicInteger()
        val running = CompletableDeferred<Unit>()
        val cleanUp = CompletableDeferred<Unit>()
        val oldOwnsAfterCancel = CompletableDeferred<Boolean>()
        assertTrue(slots.start("m", { ended.incrementAndGet() }) { owns ->
            try {
                running.complete(Unit)
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { cleanUp.await() }
                oldOwnsAfterCancel.complete(owns())
            }
        })
        withTimeout(5_000) { running.await() }
        assertTrue(slots.cancel("m"))

        val secondStarted = CompletableDeferred<Unit>()
        val finishSecond = CompletableDeferred<Unit>()
        val secondEnded = CompletableDeferred<Unit>()
        assertTrue(slots.start("m", { secondEnded.complete(Unit) }) { owns ->
            assertTrue(owns())
            secondStarted.complete(Unit)
            finishSecond.await()
        })
        Thread.sleep(50)
        assertFalse("the old download is still deleting its partial file", secondStarted.isCompleted)

        cleanUp.complete(Unit)
        withTimeout(5_000) { secondStarted.await() }
        assertFalse(withTimeout(5_000) { oldOwnsAfterCancel.await() })
        // The old one ending did not free the slot of the new one.
        assertTrue(slots.isRunning("m"))
        assertEquals(0, ended.get())

        finishSecond.complete(Unit)
        withTimeout(5_000) { secondEnded.await() }
        assertTrue(slots.isEmpty)
    }

    @Test fun aModelIsDownloadedOnceAtATime() = runBlocking {
        val started = CompletableDeferred<Unit>()
        assertTrue(slots.start("m", {}) { started.complete(Unit); awaitCancellation() })
        withTimeout(5_000) { started.await() }
        assertFalse(slots.start("m", {}) { })
        assertEquals(listOf("m"), slots.cancelAll())
        assertTrue(slots.isEmpty)
        assertFalse(slots.cancel("m"))
    }
}
