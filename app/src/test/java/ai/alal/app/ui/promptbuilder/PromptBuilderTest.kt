package ai.alal.app.ui.promptbuilder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptBuilderTest {
    private fun pick(vararg ids: String) = PromptBuilder.resolve(ids.toList())

    @Test
    fun emptySelectionReturnsDraftUnchanged() {
        assertEquals("  hello  ", PromptBuilder.buildPrompt("  hello  ", emptyList()))
        assertEquals("", PromptBuilder.buildPrompt("", emptyList()))
    }

    @Test
    fun selectingConflictingBlockDeselectsOther() {
        var sel = PromptBuilder.toggle(emptySet(), "len_short")
        sel = PromptBuilder.toggle(sel, "len_detailed")
        assertEquals(setOf("len_detailed"), sel)
        sel = PromptBuilder.toggle(sel, "role_expert")
        sel = PromptBuilder.toggle(sel, "role_critic")
        assertEquals(setOf("len_detailed", "role_critic"), sel)
    }

    @Test
    fun conflictsAreSymmetricAndReferenceKnownIds() {
        val ids = PromptBuilder.catalogue.map { it.id }.toSet()
        PromptBuilder.catalogue.forEach { a ->
            assertTrue(ids.containsAll(a.conflictsWith))
            a.conflictsWith.forEach { other ->
                assertTrue(a.id in PromptBuilder.block(other)!!.conflictsWith)
            }
        }
    }

    @Test
    fun toggleTwiceDeselects() {
        val on = PromptBuilder.toggle(emptySet(), "tone_simple")
        assertEquals(emptySet<String>(), PromptBuilder.toggle(on, "tone_simple"))
    }

    @Test
    fun orderingIsRoleTaskRulesThenOutput() {
        // Passed in scrambled order on purpose.
        val out = PromptBuilder.buildPrompt(
            "Summarise my mail",
            pick("len_short", "fmt_bullets", "ground_quote", "role_expert", "q_check")
        )
        val role = out.indexOf("You are")
        val task = out.indexOf("Task: Summarise my mail")
        val rules = out.indexOf("Rules:")
        val output = out.indexOf("Output:")
        assertTrue(role == 0)
        assertTrue(task > role)
        assertTrue(rules > task)
        assertTrue(output > rules)
        // Format before length inside Output.
        assertTrue(out.indexOf("Use a bullet list.") < out.indexOf("Keep it short."))
    }

    @Test
    fun noDuplicateLines() {
        val blk = PromptBuilder.block("tone_simple")!!
        val out = PromptBuilder.buildPrompt("x", listOf(blk, blk, pick("q_check").first(), pick("q_check").first()))
        val lines = out.lines().filter { it.isNotBlank() }
        assertEquals(lines.size, lines.map { it.lowercase() }.toSet().size)
    }

    @Test
    fun blankDraftUsesPlaceholder() {
        val out = PromptBuilder.buildPrompt("  ", pick("tone_blunt"))
        assertTrue(out.contains(PromptBuilder.DRAFT_PLACEHOLDER))
    }

    @Test
    fun noRoleMeansTaskIsFirst() {
        val out = PromptBuilder.buildPrompt("hi", pick("len_short"))
        assertTrue(out.startsWith("Task: hi"))
        assertFalse(out.contains("Rules:"))
    }

    @Test
    fun presetsRoundTrip() {
        val list = PromptBuilder.upsertPreset(emptyList(), "My\tmix", listOf("len_short", "bogus", "tone_blunt"))
        assertEquals(1, list.size)
        val decoded = PromptBuilder.decodePresets(PromptBuilder.encodePresets(list))
        assertEquals(list, decoded)
        assertEquals(listOf("tone_blunt", "len_short"), decoded[0].blockIds.sortedBy { it }.reversed())
        assertTrue(PromptBuilder.upsertPreset(list, "", listOf("len_short")) == list)
    }
}
