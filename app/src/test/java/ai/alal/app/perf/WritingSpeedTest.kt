package ai.alal.app.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WritingSpeedTest {
    private var now = 0L
    private fun speed() = WritingSpeed { now }
    private fun ms(n: Long) { now += n * 1_000_000 }

    @Test fun waitBeforeTheFirstTokenIsNotCounted() {
        val s = speed()
        ms(40_000)                       // reading a long prompt
        repeat(24) { s.token(); ms(50) } // 20 tokens a second
        assertEquals(20f, s.tokensPerSecond()!!, 0.01f)
    }

    @Test fun roundsAddUpWithoutTheGapBetweenThem() {
        val s = speed()
        repeat(11) { s.token(); ms(100) }
        s.endRound()
        ms(30_000)                       // a tool lookup and a second prompt read
        repeat(11) { s.token(); ms(100) }
        assertEquals(10f, s.tokensPerSecond()!!, 0.01f)
    }

    @Test fun tooFewTokensGiveNoSpeed() {
        val s = speed()
        assertNull(s.tokensPerSecond())
        s.token()
        assertNull(s.tokensPerSecond())
    }
}
