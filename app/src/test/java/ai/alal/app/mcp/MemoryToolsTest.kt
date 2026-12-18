package ai.alal.app.mcp

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class MemoryToolsTest {

    private class Fake(override var autoSave: Boolean = false) : MemorySource {
        val items = ArrayList<MemoryItem>()
        override suspend fun all(): List<MemoryItem> = items.toList()
        override suspend fun save(kind: MemoryKind, text: String): Long {
            items += MemoryItem(items.size + 1L, kind, text, items.size.toLong())
            return items.size.toLong()
        }
    }

    private fun item(id: Long, kind: MemoryKind, text: String, at: Long = id) = MemoryItem(id, kind, text, at)

    @Test fun rankingPrefersOverlapAndKeepsPreferences() {
        val items = listOf(
            item(1, MemoryKind.FACT, "The user's dog is called Biscuit"),
            item(2, MemoryKind.PREFERENCE, "Prefers reports in French"),
            item(3, MemoryKind.FACT, "Works at a bakery in Lyon"),
            item(4, MemoryKind.CORRECTION, "The budget file is budget-2026.csv, not budget.csv")
        )
        val picked = MemoryRanker.rank("Write a report about the bakery budget", items)
        // Facts with no shared word are left out; preferences and corrections always come along.
        assertEquals(listOf(4L, 3L, 2L), picked.map { it.id })
        assertEquals(listOf(4L, 2L), MemoryRanker.rank("hello", items).map { it.id })
        assertEquals(1, MemoryRanker.rank("bakery budget report", items, limit = 1).size)
        assertTrue(MemoryRanker.rank("x", items, maxChars = 10).isEmpty())
    }

    @Test fun blockIsLabelledBackground() {
        assertEquals("", MemoryRanker.block(emptyList()))
        val b = MemoryRanker.block(listOf(item(1, MemoryKind.PREFERENCE, "Likes\nshort answers")))
        assertTrue(b.contains("background only") && b.endsWith("- [preference] Likes short answers"))
    }

    @Test fun rememberSavesOnceAndValidates() = runBlocking {
        val source = Fake()
        val tool = RememberTool(source)
        val args = JSONObject().put("text", "Prefers metric units").put("kind", "preference")
        assertEquals("Remember (preference):\n+ Prefers metric units", tool.preview(args))
        assertEquals("Remembered.", tool.call(args))
        assertEquals("Already remembered.", tool.call(JSONObject().put("text", "prefers  METRIC units.")))
        assertEquals(1, source.items.size)
        assertEquals(MemoryKind.PREFERENCE, source.items[0].kind)
        for (bad in listOf(JSONObject(), JSONObject().put("text", "x".repeat(301)), JSONObject().put("text", "ok then").put("kind", "secret"))) {
            try { tool.call(bad); fail("expected an argument error") } catch (e: McpArgException) { }
        }
        assertEquals(ToolRisk.WRITE, tool.risk)
    }

    @Test fun recallFindsByWords() = runBlocking {
        val source = Fake()
        val recall = RecallMemoryTool(source)
        assertEquals("Nothing is remembered yet.", recall.call(JSONObject()))
        source.save(MemoryKind.FACT, "Works at a bakery in Lyon")
        source.save(MemoryKind.PREFERENCE, "Prefers reports in French")
        assertEquals("- [fact] Works at a bakery in Lyon", recall.call(JSONObject().put("query", "bakery")))
        assertEquals("Nothing remembered matches that.", recall.call(JSONObject().put("query", "zebra")))
        assertTrue(recall.call(JSONObject()).lines().size == 2)
    }

    // ── Approval gate and background ──────────────────────────────

    private class Host(private val replies: MutableList<String>, private val decision: ApprovalDecision) : AgentHost {
        val asked = ArrayList<AgentStep>()
        val systems = ArrayList<String>()
        override fun generate(prompt: String, history: List<AgentTurn>, system: String): Flow<String> {
            systems += system
            return flowOf(replies.removeAt(0))
        }
        override suspend fun onStep(step: AgentStep) {}
        override suspend fun awaitApproval(step: AgentStep): ApprovalDecision { asked += step; return decision }
        override fun takeRedirects(): List<String> = emptyList()
    }

    private val remember = "<tool_call>" + JSONObject().put("name", "remember")
        .put("arguments", JSONObject().put("text", "Prefers metric units")) + "</tool_call>"

    @Test fun rememberAsksFirstUnlessAutoSaveIsOn() = runBlocking {
        val asking = Fake(autoSave = false)
        val rejected = Host(mutableListOf(remember, "done"), ApprovalDecision.Reject)
        AgentRuntime(McpToolRegistry(MemoryTools.all(asking))).run("goal", AgentConfig(), rejected)
        assertEquals(1, rejected.asked.size)
        assertTrue(rejected.asked[0].preview!!.contains("+ Prefers metric units"))
        assertTrue(asking.items.isEmpty())

        val auto = Fake(autoSave = true)
        val host = Host(mutableListOf(remember, "done"), ApprovalDecision.Reject)
        AgentRuntime(McpToolRegistry(MemoryTools.all(auto))).run("goal", AgentConfig(), host)
        assertTrue(host.asked.isEmpty())
        assertEquals(1, auto.items.size)
    }

    @Test fun unattendedRunsCannotRememberUnlessTicked() {
        val tools = MemoryTools.all(Fake(autoSave = true))
        assertEquals(listOf("recall_memory"), UnattendedPolicy.tools(tools, emptySet()).map { it.name })
        assertEquals(listOf("remember", "recall_memory"), UnattendedPolicy.tools(tools, setOf("remember")).map { it.name })
    }

    @Test fun backgroundGoesIntoTheSystemPrompt() = runBlocking {
        val host = Host(mutableListOf("done"), ApprovalDecision.Approve)
        AgentRuntime(McpToolRegistry(emptyList())).run("goal", AgentConfig(background = "- [preference] Likes <tool_call> tea"), host)
        assertTrue(host.systems[0].contains("- [preference] Likes [tool_call] tea"))
        assertFalse(host.systems[0].contains("<tool_call> tea"))
    }
}
