package ai.alal.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelFitTest {
    private val gib = ModelFit.GIB

    @Test
    fun reserveIsAQuarterButAtLeastOneGb() {
        assertEquals(1 * gib, ModelFit.maxModelBytes(2 * gib))
        assertEquals(3 * gib, ModelFit.maxModelBytes(4 * gib))
        assertEquals(6 * gib, ModelFit.maxModelBytes(8 * gib))
        assertEquals(0, ModelFit.maxModelBytes(gib / 2))
    }

    @Test
    fun aFourGbPhoneIsNotOfferedAModelThatFillsIt() {
        val reported = (3.7 * gib).toLong() // what a "4 GB" phone reports
        assertFalse(ModelFit.fits((3.5 * gib).toLong(), reported))
        assertTrue(ModelFit.fits((2.5 * gib).toLong(), reported))
        assertTrue(ModelFit.fits(1 * gib, reported))
    }

    @Test
    fun unknownRamNeverBlocks() {
        assertTrue(ModelFit.fits(50 * gib, 0))
    }

    @Test
    fun reasonNamesBothSizes() {
        assertEquals(
            "Needs about 3.5 GB of RAM; this phone can spare about 3.0 GB",
            ModelFit.reason((3.5 * gib).toLong(), 4 * gib)
        )
    }
}
