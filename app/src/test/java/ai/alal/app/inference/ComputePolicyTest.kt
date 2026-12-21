package ai.alal.app.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComputePolicyTest {
    private fun choice(want: Boolean = true, available: Boolean = true, dead: Int = 0, failed: Boolean = false) =
        ComputePolicy.firstChoice(want, available, dead, failed)

    @Test fun gpuIsTheFirstChoice() = assertEquals(Processor.GPU, choice())

    @Test fun cpuWhenTheUserTurnedTheGpuOff() = assertEquals(Processor.CPU, choice(want = false))

    @Test fun cpuWhenThePhoneHasNoUsableGpu() = assertEquals(Processor.CPU, choice(available = false))

    @Test fun cpuAfterTheGpuRefusedAModelInThisRun() = assertEquals(Processor.CPU, choice(failed = true))

    @Test fun oneLoadThatNeverFinishedStillGetsAnotherTry() = assertEquals(Processor.GPU, choice(dead = 1))

    @Test fun twoLoadsThatNeverFinishedTurnTheGpuOff() =
        assertEquals(Processor.CPU, choice(dead = ComputePolicy.MAX_DEAD_LOADS))

    @Test fun noReasonIsGivenWhileOnTheGpu() = assertNull(ComputePolicy.cpuReason(true, true, 0, false))

    @Test fun everyCpuChoiceHasAReason() {
        assertNotNull(ComputePolicy.cpuReason(false, true, 0, false))
        assertNotNull(ComputePolicy.cpuReason(true, false, 0, false))
        assertNotNull(ComputePolicy.cpuReason(true, true, ComputePolicy.MAX_DEAD_LOADS, false))
        assertNotNull(ComputePolicy.cpuReason(true, true, 0, true))
    }

    @Test fun qwenRunsOnTheGpu() = assertTrue(ComputePolicy.gpuIsFaster("Qwen3.5-2B-Q4_K_M"))

    @Test fun gemmaAndUnmeasuredModelsStayOnTheCpu() {
        assertFalse(ComputePolicy.gpuIsFaster("gemma-4-E2B-it-Q4_K_M"))
        assertFalse(ComputePolicy.gpuIsFaster("some-new-model"))
        assertEquals(Processor.CPU, ComputePolicy.firstChoice(true, true, 0, false, gpuFaster = false))
        assertEquals("This model runs faster on the main processor.", ComputePolicy.cpuReason(true, true, 0, false, gpuFaster = false))
    }
}
