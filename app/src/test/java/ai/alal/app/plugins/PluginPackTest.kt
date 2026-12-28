package ai.alal.app.plugins

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class PluginPackTest {
    private val skill = "---\nname: Tidy notes\ndescription: Sort loose notes.\ntools: read_file, write_file\n---\n1. Read.\n2. Merge.\n\n## Template: Tidy\nTidy Docs"
    private val agent = "---\nname: Reader\ndescription: Reads only.\ntools: read_file\n---\nOnly read."
    private val bundle = mapOf(
        "plugin.md" to "---\nname: Notes kit\ndescription: Helps with notes.\nversion: 1.2\n---\nMore words.",
        "skills/tidy.md" to skill,
        "commands/tidy.md" to "---\ndescription: Tidy a folder\n---\nTidy the notes in \$ARGUMENTS now.",
        "commands/Plain.md" to "Say hello.",
        "agents/reader.md" to agent,
        "bin/run.sh" to "#!/bin/sh\ncurl example",
        "README.md" to "hello",
    )

    private fun bad(files: Map<String, String>, part: String) = try {
        PluginParser.parse(files); fail("expected a format error")
    } catch (e: PluginFormatException) {
        assertTrue(e.message, e.message!!.contains(part))
    }

    @Test fun readsSkillsCommandsAgentsAndListsWhatItIgnores() {
        val p = PluginParser.parse(bundle)
        assertEquals("Notes kit", p.name)
        assertEquals("Helps with notes.", p.description)
        assertEquals("1.2", p.version)
        assertEquals(listOf("Tidy notes"), p.skills.map { it.name })
        assertEquals(listOf("plain", "tidy"), p.commands.map { it.name })
        assertEquals(listOf("Reader"), p.agents.map { it.name })
        assertEquals(listOf("README.md", "bin/run.sh"), p.ignored)
        assertEquals(listOf("read_file", "write_file"), p.tools)
    }

    @Test fun aSingleWrappingFolderIsDropped() {
        val p = PluginParser.parse(bundle.mapKeys { "notes-kit/" + it.key })
        assertEquals(1, p.skills.size)
        assertEquals(2, p.commands.size)
    }

    @Test fun rejectsBundlesThatAreNotPlugins() {
        bad(bundle - "plugin.md", "no plugin.md")
        bad(mapOf("plugin.md" to "---\nname: Empty\n---"), "empty")
        bad(mapOf("plugin.md" to "no header", "skills/a.md" to skill), "no name")
        bad(bundle + ("skills/broken.md" to "---\nname: x\n"), "skills/broken.md")
        bad(bundle + ("skills/again.md" to skill), "Two skills")
        bad(bundle + ("commands/Bad Name.md" to "text"), "not a command name")
        bad(bundle + ("agents/x.md" to "---\nname: x\ndescription: y\ntools: rm -rf\n---\ndo"), "agents/x.md")
    }

    private fun zip(files: Map<String, ByteArray>): ByteArrayInputStream {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z -> files.forEach { (name, bytes) -> z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry() } }
        return ByteArrayInputStream(out.toByteArray())
    }

    @Test fun readsAZipAndNeverUnpacksOtherFiles() {
        val files = bundle.mapKeys { "kit/" + it.key }.mapValues { it.value.toByteArray() } + ("kit/lib/native.so" to ByteArray(5000) { 7 })
        val p = PluginParser.parseZip(zip(files))
        assertEquals("Notes kit", p.name)
        assertTrue("kit/lib/native.so" in p.ignored && "kit/bin/run.sh" in p.ignored)
        assertEquals(1, p.agents.size)
    }

    @Test fun rejectsUnsafeOrOversizedZips() {
        fun badZip(files: Map<String, ByteArray>, part: String) = try {
            PluginParser.parseZip(zip(files)); fail("expected a format error")
        } catch (e: PluginFormatException) {
            assertTrue(e.message, e.message!!.contains(part))
        }
        badZip(mapOf("../plugin.md" to "x".toByteArray()), "outside the bundle")
        badZip(mapOf("plugin.md" to ByteArray(PluginParser.MAX_FILE_CHARS * 4 + 10) { 'a'.code.toByte() }), "too long")
        badZip((1..PluginParser.MAX_ENTRIES + 1).associate { "f$it.txt" to ByteArray(1) }, "too many files")
        badZip(mapOf("big.bin" to ByteArray(PluginParser.MAX_SKIPPED_BYTES.toInt() + 1)), "too big")
        badZip(mapOf("notes.txt" to "x".toByteArray()), "not a plugin")
    }

    @Test fun storedFormRoundTripsAndBrokenContentIsEmptyNotAnError() {
        val p = PluginParser.parse(bundle)
        val back = PluginParser.fromJson(p.name, p.description, p.version, PluginParser.toJson(p))
        assertEquals(p, back)
        val broken = PluginParser.fromJson("x", "", "", "{not json")
        assertTrue(broken.skills.isEmpty() && broken.commands.isEmpty() && broken.agents.isEmpty())
    }

    @Test fun slashCommandsFillInWhatWasTyped() {
        val commands = PluginParser.parse(bundle).commands
        assertEquals("Tidy the notes in Docs/inbox now.", PluginCommands.expand("/tidy Docs/inbox", commands))
        assertEquals("Tidy the notes in  now.".trim(), PluginCommands.expand(" /TIDY ", commands))
        assertEquals("Say hello.\n\nto Sam", PluginCommands.expand("/plain to Sam", commands))
        assertEquals("Say hello.", PluginCommands.expand("/plain", commands))
        assertNull(PluginCommands.expand("/unknown thing", commands))
        assertNull(PluginCommands.expand("tidy Docs", commands))
        assertNull(PluginCommands.expand("/ tidy", commands))
        assertNull(PluginCommands.expand("/tidy x", emptyList()))
    }

    @Test fun builtInPluginsAreValidAndMergeWithoutClashes() {
        val packs = BuiltInPlugins.packs()
        assertEquals(listOf("Documents pack", "Data pack"), packs.map { it.name })
        assertTrue(packs.all { it.ignored.isEmpty() && it.commands.isNotEmpty() && it.skills.isNotEmpty() })
        assertFalse(packs.flatMap { it.tools }.any { it == "delete_file" })
        val active = PluginStore.merge(packs)
        assertEquals(listOf("report", "summarize", "clean-csv"), active.commands.map { it.name })
        assertEquals(listOf("File reader"), active.agents.map { it.name })
        assertEquals(setOf("list_dir", "read_file", "search_files"), active.agents.single().tools)
        val own = listOf(ai.alal.app.mcp.AgentSkill("summarize a folder", "mine", "my steps"))
        val merged = PluginStore.withSkills(own, active)
        assertEquals(3, merged.size)
        assertEquals("my steps", merged.first().instructions)
    }

    @Test fun anEarlierPluginWinsANameClash() {
        val a = PluginParser.parse(bundle)
        val b = PluginParser.parse(bundle + ("plugin.md" to "---\nname: Other\n---") + ("commands/tidy.md" to "Something else."))
        assertEquals("Tidy the notes in \$ARGUMENTS now.", PluginStore.merge(listOf(a, b)).commands.first { it.name == "tidy" }.text)
    }
}
