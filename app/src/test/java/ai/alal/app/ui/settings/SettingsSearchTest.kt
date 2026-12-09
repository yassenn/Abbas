package ai.alal.app.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchTest {
    private fun e(id: String, label: String, kw: List<String> = emptyList(), desc: String = "", system: SettingsSystem = SettingsSystem.MODEL) =
        SettingEntry(id, system, label, desc, kw)

    @Test
    fun summaryControlsAreSearchable() {
        for (q in listOf("tone", "schedule", "run summary now", "reset summary", "exclude")) {
            val hits = SettingsSearch.search(q).filter { it.system == SettingsSystem.SUMMARIES }
            org.junit.Assert.assertTrue("no summaries hit for '$q'", hits.isNotEmpty())
        }
    }

    @org.junit.Test
    fun blankQueryReturnsNothing() {
        assertTrue(SettingsSearch.search("").isEmpty())
        assertTrue(SettingsSearch.search("   ").isEmpty())
    }

    @Test
    fun matchesLabelCaseInsensitively() {
        val r = SettingsSearch.search("SPEECH RATE")
        assertEquals("voice.rate", r.first().id)
    }

    @Test
    fun matchesKeywordsNotInLabel() {
        val r = SettingsSearch.search("temperature")
        assertEquals("model.params", r.first().id)
        assertEquals(SettingsSystem.MODEL, r.first().system)
    }

    @Test
    fun proxyJumpsToPrivacySystem() {
        val r = SettingsSearch.search("proxy")
        assertEquals("privacy.network", r.first().id)
        assertEquals(SettingsSystem.PRIVACY, r.first().system)
    }

    @Test
    fun everyWordMustMatch() {
        assertTrue(SettingsSearch.search("temperature zzzzqq").isEmpty())
    }

    @Test
    fun rankingExactThenPrefixThenWordThenContainsThenKeywordThenDescription() {
        val entries = listOf(
            e("desc", "Zeta", desc = "uses voice somewhere"),
            e("kwContains", "Beta", kw = listOf("my voices")),
            e("kwExact", "Gamma", kw = listOf("voice")),
            e("contains", "Invoiced"),
            e("word", "Read voice aloud"),
            e("prefix", "Voice input"),
            e("exact", "Voice")
        )
        val ids = SettingsSearch.search("voice", entries).map { it.id }
        assertEquals(listOf("exact", "prefix", "word", "contains", "kwExact", "kwContains", "desc"), ids)
    }

    @Test
    fun tiesKeepRegistryOrder() {
        val entries = listOf(e("a", "Voice one"), e("b", "Voice two"), e("c", "Voice three"))
        assertEquals(listOf("a", "b", "c"), SettingsSearch.search("voice", entries).map { it.id })
    }

    @Test
    fun voiceQueryPrefersLabelPrefixOverOthers() {
        val r = SettingsSearch.search("voice")
        assertEquals("voice.input", r.first().id)
        assertTrue(r.any { it.id == "voice.packs" })
    }

    @Test
    fun registryIsConsistent() {
        val ids = SettingsRegistry.entries.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        SettingsSystem.values().forEach { assertTrue("${it.name} has no settings", SettingsRegistry.countFor(it) > 0) }
    }
}
