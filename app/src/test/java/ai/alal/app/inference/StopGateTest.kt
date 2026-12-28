package ai.alal.app.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StopGateTest {
    private var stops = 0
    private var clears = 0
    private val gate = StopGate(nativeStop = { stops++ }, nativeClear = { clears++ })

    @Test fun stoppingTheChatDoesNotStopABackgroundSummary() {
        val summary = GenerationTicket()
        val chat = GenerationTicket()
        assertTrue(gate.begin(summary))
        gate.stop(chat) // New chat, another chat or Stop while the summary holds the engine
        assertEquals("the running summary must not be cut", 0, stops)
        assertFalse(summary.stopped)
        assertTrue(chat.stopped)
    }

    @Test fun stoppingTheRunningGenerationStopsIt() {
        val chat = GenerationTicket()
        assertTrue(gate.begin(chat))
        gate.stop(chat)
        assertEquals(1, stops)
        assertTrue(chat.stopped)
    }

    @Test fun stopAfterTheEndTouchesNothing() {
        val chat = GenerationTicket()
        assertTrue(gate.begin(chat))
        gate.end(chat)
        val summary = GenerationTicket()
        assertTrue(gate.begin(summary))
        gate.stop(chat) // a late Stop for a reply that already finished
        assertEquals(0, stops)
    }
}
