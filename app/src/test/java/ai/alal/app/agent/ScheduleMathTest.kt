package ai.alal.app.agent

import ai.alal.app.mcp.AgentStep
import ai.alal.app.mcp.AgentStepKind
import ai.alal.app.mcp.ApprovalDecision
import ai.alal.app.mcp.McpTool
import ai.alal.app.mcp.ToolRisk
import ai.alal.app.mcp.UnattendedPolicy
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class ScheduleMathTest {
    private val utc: ZoneId = ZoneOffset.UTC
    private fun ms(y: Int, mo: Int, d: Int, h: Int, mi: Int) = LocalDateTime.of(y, mo, d, h, mi).toInstant(ZoneOffset.UTC).toEpochMilli()
    private fun next(spec: ScheduleSpec, after: Long) = ScheduleMath.nextRun(spec, after, utc)

    @Test fun once() {
        val at = ms(2026, 12, 20, 8, 0)
        assertEquals(at, next(ScheduleSpec(ScheduleKind.ONCE, onceAt = at), at - 1))
        assertNull(next(ScheduleSpec(ScheduleKind.ONCE, onceAt = at), at))
    }

    @Test fun daily() {
        val spec = ScheduleSpec(ScheduleKind.DAILY, hour = 9, minute = 30)
        assertEquals(ms(2026, 12, 18, 9, 30), next(spec, ms(2026, 12, 18, 9, 29)))
        assertEquals(ms(2026, 12, 19, 9, 30), next(spec, ms(2026, 12, 18, 9, 30)))
        assertEquals(ms(2027, 1, 1, 9, 30), next(spec, ms(2026, 12, 31, 23, 0)))
    }

    @Test fun weekly() {
        // 2026-12-18 is a Friday.
        val friday = ScheduleSpec(ScheduleKind.WEEKLY, hour = 7, minute = 0, dayOfWeek = 5)
        assertEquals(ms(2026, 12, 18, 7, 0), next(friday, ms(2026, 12, 18, 6, 0)))
        assertEquals(ms(2026, 12, 25, 7, 0), next(friday, ms(2026, 12, 18, 7, 0)))
        val monday = friday.copy(dayOfWeek = 1)
        assertEquals(ms(2026, 12, 21, 7, 0), next(monday, ms(2026, 12, 18, 12, 0)))
    }

    @Test fun monthlyClampsToMonthLength() {
        val spec = ScheduleSpec(ScheduleKind.MONTHLY, hour = 6, minute = 0, dayOfMonth = 31)
        assertEquals(ms(2027, 1, 31, 6, 0), next(spec, ms(2027, 1, 15, 0, 0)))
        assertEquals(ms(2027, 2, 28, 6, 0), next(spec, ms(2027, 1, 31, 6, 0)))
        assertEquals(ms(2028, 2, 29, 6, 0), next(spec, ms(2028, 2, 1, 0, 0)))
        assertEquals(ms(2027, 1, 5, 6, 0), next(spec.copy(dayOfMonth = 5), ms(2026, 12, 5, 6, 0)))
    }

    @Test fun customInterval() {
        val after = ms(2026, 12, 18, 10, 0)
        assertEquals(after + 6 * 3_600_000L, next(ScheduleSpec(ScheduleKind.CUSTOM, intervalHours = 6), after))
        assertEquals(after + 3_600_000L, next(ScheduleSpec(ScheduleKind.CUSTOM, intervalHours = 0), after))
    }

    @Test fun describe() {
        assertEquals("Daily at 09:05", ScheduleMath.describe(ScheduleSpec(ScheduleKind.DAILY, 9, 5), utc))
        assertEquals("Every Friday at 07:00", ScheduleMath.describe(ScheduleSpec(ScheduleKind.WEEKLY, 7, 0, dayOfWeek = 5), utc))
        assertEquals("Every 6 hours", ScheduleMath.describe(ScheduleSpec(ScheduleKind.CUSTOM), utc))
    }

    // ── Unattended policy ─────────────────────────────────────────

    private class Fake(override val name: String, override val risk: ToolRisk) : McpTool {
        override val description = ""
        override val inputSchema = JSONObject()
        override suspend fun call(args: JSONObject) = ""
    }

    private val all = listOf(Fake("read_file", ToolRisk.READ), Fake("write_file", ToolRisk.WRITE), Fake("edit_file", ToolRisk.WRITE), Fake("delete_file", ToolRisk.DESTRUCTIVE))

    @Test fun unattendedRunsOnlyGetReadAndPreApprovedWriteTools() {
        assertEquals(listOf("read_file"), UnattendedPolicy.tools(all, emptySet()).map { it.name })
        assertEquals(listOf("read_file", "write_file"), UnattendedPolicy.tools(all, setOf("write_file")).map { it.name })
        // Destructive tools never run unattended, even if a stored list names one.
        assertEquals(listOf("read_file"), UnattendedPolicy.tools(all, setOf("delete_file")).map { it.name })
        assertEquals(listOf("write_file", "edit_file"), UnattendedPolicy.preApprovable(all).map { it.name })
        assertEquals(setOf("a", "b"), UnattendedPolicy.parse(" a, b,,"))
    }

    @Test fun unattendedGateRejectsWhatWasNotPreApproved() {
        fun step(tool: String, risk: ToolRisk) = AgentStep(0, AgentStepKind.TOOL, "", tool, "{}", risk)
        val allowed = setOf("write_file", "delete_file")
        assertTrue(UnattendedPolicy.decide(step("write_file", ToolRisk.WRITE), allowed) is ApprovalDecision.Approve)
        assertTrue(UnattendedPolicy.decide(step("edit_file", ToolRisk.WRITE), allowed) is ApprovalDecision.Reject)
        assertTrue(UnattendedPolicy.decide(step("delete_file", ToolRisk.DESTRUCTIVE), allowed) is ApprovalDecision.Reject)
        assertTrue(UnattendedPolicy.decide(AgentStep(0, AgentStepKind.PLAN, "plan"), allowed) is ApprovalDecision.Reject)
    }
}
