package ai.alal.app.inference

import org.junit.Assert.assertEquals
import org.junit.Test

class CpuTopologyTest {
    private fun freqs(vararg groups: Pair<Int, Long>) = groups.flatMap { (n, f) -> List(n) { f } }

    @Test fun unknownLayoutFallsBackToHalfTheCores() {
        assertEquals(CpuTopology.ThreadPlan(4, 4, 0), CpuTopology.plan(emptyList(), 8))
        assertEquals(CpuTopology.ThreadPlan(2, 2, 0), CpuTopology.plan(List(4) { 0L }, 4))
        assertEquals(CpuTopology.ThreadPlan(1, 1, 0), CpuTopology.plan(emptyList(), 1))
    }

    @Test fun identicalCoresUseHalf() =
        assertEquals(CpuTopology.ThreadPlan(4, 4, 0), CpuTopology.plan(freqs(8 to 2_000_000L), 8))

    @Test fun fourPlusFourUsesTheFastFour() =
        assertEquals(CpuTopology.ThreadPlan(4, 5, 4), CpuTopology.plan(freqs(4 to 1_800_000L, 4 to 2_400_000L), 8))

    @Test fun primeBigLittleCountsBigAndPrime() =
        assertEquals(
            CpuTopology.ThreadPlan(4, 5, 4),
            CpuTopology.plan(freqs(4 to 1_800_000L, 3 to 2_800_000L, 1 to 3_200_000L), 8)
        )

    @Test fun twoLittleSixBigIsCappedAtSix() =
        assertEquals(CpuTopology.ThreadPlan(6, 6, 6), CpuTopology.plan(freqs(2 to 2_200_000L, 6 to 3_500_000L), 8))

    @Test fun sixLittleTwoBigWithCloseClustersUsesFour() =
        assertEquals(CpuTopology.ThreadPlan(4, 5, 2), CpuTopology.plan(freqs(6 to 1_800_000L, 2 to 2_000_000L), 8))

    /** Snapdragon 8 Elite (Galaxy S25): every core is a big core, the two prime ones are 27 % faster. */
    @Test fun sixBigTwoPrimeUsesFour() =
        assertEquals(CpuTopology.ThreadPlan(4, 5, 2), CpuTopology.plan(freqs(6 to 3_532_800L, 2 to 4_473_600L), 8))

    @Test fun sixLittleTwoMuchFasterBigUsesTheTwo() =
        assertEquals(CpuTopology.ThreadPlan(2, 3, 2), CpuTopology.plan(freqs(6 to 1_400_000L, 2 to 2_400_000L), 8))

    @Test fun allBigCoresUseFourToWriteAndSixToRead() =
        assertEquals(CpuTopology.ThreadPlan(4, 6, 2), CpuTopology.plan(freqs(6 to 3_532_800L, 2 to 4_473_600L), 8))
}
