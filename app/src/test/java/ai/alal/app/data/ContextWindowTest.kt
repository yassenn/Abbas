package ai.alal.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextWindowTest {
    @Test fun optionsCappedByTrainedContext() {
        assertEquals(ContextWindow.STEPS, ContextWindow.options(0))
        assertEquals(listOf(2048, 4096, 8192), ContextWindow.options(8192))
        assertEquals(listOf(2048), ContextWindow.options(1000))
    }

    @Test fun snapAndEffective() {
        assertEquals(8192, ContextWindow.snap(9000))
        assertEquals(8192, ContextWindow.effective(0, 8192, 0))
        assertEquals(4096, ContextWindow.effective(0, 4096, 0))
        assertEquals(16384, ContextWindow.effective(16384, 8192, 0))
        assertEquals(8192, ContextWindow.effective(32768, 4096, 8192))
    }

    @Test fun effectiveIsAlwaysSane() {
        assertEquals(4096, ContextWindow.effective(0, 0, 0))
        assertEquals(4096, ContextWindow.effective(-5, -1, 0))
        assertEquals(8192, ContextWindow.effective(0, 16384, 8192))
        assertEquals(512, ContextWindow.effective(0, 100, 0))
    }

    @Test fun kvWarningUsesQuarterOfRam() {
        val ram = 8L * 1024 * 1024 * 1024
        assertFalse(ContextWindow.kvExceedsRamShare(8192, ram))
        assertTrue(ContextWindow.kvExceedsRamShare(32768, 2L * 1024 * 1024 * 1024))
        assertFalse(ContextWindow.kvExceedsRamShare(32768, 0))
    }

    @Test fun lowRamPhonesGetASmallerDefaultButKeepTheUsersChoice() {
        val fourGb = 3_700_000_000L
        val twelveGb = 11_500_000_000L
        assertEquals(4096, ContextWindow.effective(0, 8192, 32768, fourGb))
        assertEquals(8192, ContextWindow.effective(0, 8192, 32768, twelveGb))
        assertEquals(8192, ContextWindow.effective(0, 8192, 32768, 0))
        assertEquals(8192, ContextWindow.effective(8192, 8192, 32768, fourGb))
        assertEquals(2048, ContextWindow.effective(0, 2048, 32768, fourGb))
    }
}
