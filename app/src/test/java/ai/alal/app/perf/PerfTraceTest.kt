package ai.alal.app.perf

import org.junit.Assert.assertEquals
import org.junit.Test

class PerfTraceTest {
    @Test fun stagesMilestonesAndCounts() {
        var now = 0L
        val t = PerfTrace { now }
        now = 5_000_000; t.mark("web")
        now = 12_000_000; t.mark("documents")
        now = 20_000_000; t.mark("web") // repeated stages add up
        t.milestone("first_token")
        now = 30_000_000; t.milestone("first_token") // first occurrence wins
        t.put("prompt_tok", 321)
        t.put("phone_data_chars", 4915)
        assertEquals(13L, t["web"])
        assertEquals(7L, t["documents"])
        assertEquals(20L, t["first_token"])
        assertEquals("web=13ms documents=7ms first_token=20ms prompt_tok=321 phone_data_chars=4915", t.summary())
    }
}
