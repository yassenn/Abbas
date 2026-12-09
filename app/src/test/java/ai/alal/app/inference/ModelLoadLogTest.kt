package ai.alal.app.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelLoadLogTest {
    @Test fun roundTripsAndSanitises() {
        val e = ModelLoadLog.Event(1L, "Gemma", 4096, false, "boom\nline2 \u001f x")
        val back = ModelLoadLog.decode(ModelLoadLog.encode(listOf(e, e.copy(ok = true))))
        assertEquals(2, back.size)
        assertEquals("Gemma", back[0].model)
        assertTrue(!back[0].ok && back[1].ok)
        assertTrue('\n' !in back[0].detail)
    }

    @Test fun ignoresGarbage() {
        assertTrue(ModelLoadLog.decode("").isEmpty())
        assertTrue(ModelLoadLog.decode("nonsense").isEmpty())
    }
}
