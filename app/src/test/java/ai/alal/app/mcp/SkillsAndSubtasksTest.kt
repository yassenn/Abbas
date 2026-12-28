package ai.alal.app.mcp

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SkillsAndSubtasksTest {

    // ── Skill files ───────────────────────────────────────────────

    private val file = """
        |---
        |name: Tidy notes
        |description: "Sort loose notes into one file."
        |tools: read_file, write_file
        |---
        |1. Read the notes.
        |2. Merge them.
        |
        |## Template: Tidy a folder
        |Tidy the notes in Docs
        |
        |## Template: Empty one
        |
    """.trimMargin()

    @Test fun parsesHeaderInstructionsAndTemplates() {
        val p = SkillParser.parse(file)
        assertEquals("Tidy notes", p.name)
        assertEquals("Sort loose notes into one file.", p.description)
        assertEquals(listOf("read_file", "write_file"), p.tools)
        assertEquals("1. Read the notes.\n2. Merge them.", p.instructions)
        assertEquals(listOf(SkillTemplate("Tidy a folder", "Tidy the notes in Docs")), p.templates)
        assertEquals(p.templates, SkillParser.templatesFromJson(SkillParser.templatesToJson(p.templates)))
    }

    @Test fun headerlessFileUsesHeadingAndFirstParagraph() {
        val p = SkillParser.parse("# Quick skill\nDoes one thing well.\n\nStep one.")
        assertEquals("Quick skill", p.name)
        assertEquals("Does one thing well.", p.description)
        assertTrue(p.tools.isEmpty())
    }

    @Test fun rejectsBadFiles() {
        fun bad(text: String) = try { SkillParser.parse(text); fail("expected a format error") } catch (e: SkillFormatException) { }
        bad("---\nname: x\n")                                        // header never closed
        bad("---\nname: x\ndescription: y\n---\n")                   // no instructions
        bad("---\ndescription: y\n---\njust text")                   // no name
        bad("---\nname: x\ndescription: y\ntools: rm -rf\n---\ndo") // not a tool name
        bad("---\nname: x\ndescription: y\n---\n" + "a".repeat(SkillParser.MAX_INSTRUCTIONS + 1))
    }

    @Test fun builtInSkillsAreValid() {
        val packs = BuiltInSkills.packs()
        assertEquals(listOf("Summarize a folder", "Draft a report", "Clean up a CSV"), packs.map { it.name })
        assertTrue(packs.all { it.templates.isNotEmpty() && it.tools.isNotEmpty() && "delete_file" !in it.tools })
    }

    // ── Runtime ───────────────────────────────────────────────────

    private class Echo(override val name: String, override val risk: ToolRisk = ToolRisk.READ) : McpTool {
        var calls = 0
        override val description = "echo"
        override val inputSchema: JSONObject = JSONObject().put("type", "object").put("properties", JSONObject())
        override suspend fun call(args: JSONObject): String { calls++; return "$name ok" }
    }

    private class Host(private val replies: MutableList<String>) : AgentHost {
        val steps = LinkedHashMap<Int, AgentStep>()
        val systems = ArrayList<String>()
        val approvals = ArrayList<String>()
        override fun generate(prompt: String, history: List<AgentTurn>, system: String): Flow<String> {
            systems += system
            return flowOf(replies.removeAt(0))
        }
        override suspend fun onStep(step: AgentStep) { steps[step.index] = step }
        override suspend fun awaitApproval(step: AgentStep): ApprovalDecision { approvals += step.toolName.orEmpty(); return ApprovalDecision.Approve }
        override fun takeRedirects(): List<String> = emptyList()
    }

    private fun call(name: String, args: JSONObject = JSONObject()) =
        "<tool_call>" + JSONObject().put("name", name).put("arguments", args) + "</tool_call>"

    private val alpha = Echo("alpha")
    private val beta = Echo("beta")
    private val writer = Echo("writer", ToolRisk.WRITE)
    private val registry = McpToolRegistry(listOf(alpha, beta, writer))
    private val skill = AgentSkill("Only Alpha", "Use for alpha jobs", "Always call alpha first.", setOf("alpha", "not_a_tool"))

    @Test fun skillsAreListedLoadedAndLimitTools() = runBlocking {
        val host = Host(mutableListOf(call("use_skill", JSONObject().put("name", "only alpha")), call("beta"), call("alpha"), "done"))
        val result = AgentRuntime(registry, listOf(skill)).run("goal", AgentConfig(), host)
        assertEquals(AgentOutcome.COMPLETED, result.outcome)
        assertTrue(host.systems[0].contains("use_skill(name)") && host.systems[0].contains("Only Alpha: Use for alpha jobs"))
        assertFalse(host.systems[0].contains("Always call alpha first."))
        assertTrue(host.systems[1].contains("Always call alpha first."))
        assertEquals(0, beta.calls)
        assertEquals(1, alpha.calls)
        val log = host.steps.values.toList()
        assertEquals(AgentStepStatus.DONE, log[0].status)
        assertTrue(log[1].resultSnippet!!.startsWith("error: the active skill does not allow"))
    }

    @Test fun pinnedSkillIsActiveFromTheFirstStep() = runBlocking {
        val host = Host(mutableListOf("done"))
        AgentRuntime(registry, listOf(skill)).run("goal", AgentConfig(skill = "Only Alpha"), host)
        assertTrue(host.systems[0].contains("Always call alpha first."))
    }

    @Test fun unknownSkillIsAnError() = runBlocking {
        val host = Host(mutableListOf(call("use_skill", JSONObject().put("name", "nope")), "done"))
        AgentRuntime(registry, listOf(skill)).run("goal", AgentConfig(), host)
        assertEquals(AgentStepStatus.FAILED, host.steps.values.first().status)
        assertFalse(host.systems[1].contains("Active skill"))
    }

    @Test fun subAgentAddsItsInstructionsAndOnlyNarrowsTools() = runBlocking {
        val reader = AgentSkill("Alpha Reader", "Reads with alpha", "Only ever read. Never write.", setOf("alpha"))
        val spawn = call("spawn_subtask", JSONObject().put("goal", "read it").put("agent", "alpha reader"))
        val host = Host(mutableListOf(spawn, call("beta"), call("alpha"), "sub done", "all done"))
        val result = AgentRuntime(registry, emptyList(), subtasks = true, agents = listOf(reader)).run("goal", AgentConfig(), host)
        assertEquals(AgentOutcome.COMPLETED, result.outcome)
        assertTrue(host.systems[0].contains("agent?") && host.systems[0].contains("Alpha Reader: Reads with alpha"))
        assertFalse(host.systems[0].contains("Only ever read."))
        assertTrue(host.systems[1].contains("sub-agent \"Alpha Reader\"") && host.systems[1].contains("Only ever read."))
        assertEquals(0, beta.calls)
        assertEquals(1, alpha.calls)
    }

    @Test fun unknownSubAgentIsAnError() = runBlocking {
        val spawn = call("spawn_subtask", JSONObject().put("goal", "read it").put("agent", "nobody"))
        val host = Host(mutableListOf(spawn, "done"))
        AgentRuntime(registry, emptyList(), subtasks = true).run("goal", AgentConfig(), host)
        assertEquals(AgentStepStatus.FAILED, host.steps.values.first().status)
        assertTrue(host.steps.values.first().resultSnippet!!.contains("no such agent"))
    }

    @Test fun subtaskRunsWithItsOwnToolsAndFoldsBack() = runBlocking {
        val spawn = call("spawn_subtask", JSONObject().put("goal", "do the alpha part").put("tools", JSONArray().put("alpha")))
        // parent: spawn → sub: beta (not offered), alpha, answer → parent: final
        val host = Host(mutableListOf(spawn, call("beta"), call("alpha"), "alpha part done", "all done"))
        val result = AgentRuntime(registry, subtasks = true).run("big goal", AgentConfig(), host)
        assertEquals("all done", result.answer)
        assertTrue(host.systems[0].contains("spawn_subtask(goal, tools?, max_steps?)"))
        val subSystem = host.systems[1]
        assertTrue(subSystem.contains("Task goal: do the alpha part") && subSystem.contains("- alpha("))
        assertFalse(subSystem.contains("- beta(") || subSystem.contains("spawn_subtask"))
        assertEquals(0, beta.calls)
        assertEquals(1, alpha.calls)
        val log = host.steps.values.toList()
        assertEquals(listOf(AgentStepKind.SUBTASK, AgentStepKind.TOOL, AgentStepKind.TOOL, AgentStepKind.FINAL), log.map { it.kind })
        assertEquals("alpha part done", log[0].resultSnippet)
        assertEquals(AgentStepStatus.DONE, log[0].status)
        assertTrue(log[1].summary.startsWith(AgentRuntime.SUB_TAG) && log[1].resultSnippet == "error: unknown tool")
        assertEquals(1, log.count { it.kind == AgentStepKind.FINAL })
    }

    @Test fun subtaskWritesStillNeedApprovalAndCannotNest() = runBlocking {
        val spawn = call("spawn_subtask", JSONObject().put("goal", "write it"))
        val host = Host(mutableListOf(spawn, call("writer"), call("spawn_subtask", JSONObject().put("goal", "deeper")), "sub done", "done"))
        AgentRuntime(registry, subtasks = true).run("goal", AgentConfig(), host)
        assertEquals(listOf("writer"), host.approvals)
        assertEquals(1, writer.calls)
        assertEquals(1, host.steps.values.count { it.kind == AgentStepKind.SUBTASK })
    }

    @Test fun withoutSkillsOrSubtasksTheControlCallsAreUnknownTools() = runBlocking {
        val host = Host(mutableListOf(call("use_skill", JSONObject().put("name", "x")), call("spawn_subtask", JSONObject().put("goal", "g")), "done"))
        AgentRuntime(registry).run("goal", AgentConfig(), host)
        assertFalse(host.systems[0].contains("use_skill") || host.systems[0].contains("spawn_subtask"))
        assertTrue(host.steps.values.filter { it.kind == AgentStepKind.TOOL }.all { it.resultSnippet == "error: unknown tool" })
    }

    @Test fun onlyMalformedCallsInARowEndTheTask() = runBlocking {
        val broken = "<tool_call>{not json}</tool_call>"
        val host = Host(mutableListOf(broken, call("alpha"), broken, call("alpha"), "done"))
        val result = AgentRuntime(registry, emptyList()).run("goal", AgentConfig(), host)
        assertEquals(AgentOutcome.COMPLETED, result.outcome)
        assertEquals("done", result.answer)

        val stuck = Host(mutableListOf(broken, broken, "never asked"))
        assertEquals(AgentOutcome.FAILED, AgentRuntime(registry, emptyList()).run("goal", AgentConfig(), stuck).outcome)
    }
}
