package ai.alal.app.plugins

import ai.alal.app.data.PluginDao
import ai.alal.app.data.PluginEntity
import ai.alal.app.mcp.AgentSkill
import ai.alal.app.mcp.BuiltInSkills

/** Installed plugins in the encrypted database: two built-in ones plus what the user imported. */
object PluginStore {

    /** What the enabled plugins add to an agent run and to slash commands. */
    class Active(val skills: List<AgentSkill>, val agents: List<AgentSkill>, val commands: List<PluginCommand>)

    fun PluginEntity.pack(): PluginPack = PluginParser.fromJson(name, description, version, content)

    private fun PluginPack.toEntity(builtIn: Boolean, enabled: Boolean, now: Long) =
        PluginEntity(0, name, description, version, PluginParser.toJson(this), enabled, builtIn, now)

    /** Adds the built-in plugins that are missing and refreshes their text; the on/off choice is kept. */
    suspend fun ensureBuiltIns(dao: PluginDao, now: Long = System.currentTimeMillis()) {
        val existing = dao.allPlugins()
        for (pack in BuiltInPlugins.packs()) {
            val row = existing.firstOrNull { it.name.equals(pack.name, ignoreCase = true) }
            when {
                row == null -> dao.insertPlugin(pack.toEntity(builtIn = true, enabled = true, now = now))
                row.builtIn -> dao.updatePlugin(pack.toEntity(true, row.enabled, row.createdAt).copy(id = row.id))
            }
        }
    }

    /**
     * Installs or replaces a user plugin. A new plugin starts switched off, so the user can read
     * what is in it before it can affect anything. Returns its name.
     */
    suspend fun install(dao: PluginDao, pack: PluginPack, now: Long = System.currentTimeMillis()): String {
        val row = dao.allPlugins().firstOrNull { it.name.equals(pack.name, ignoreCase = true) }
        when {
            row == null -> dao.insertPlugin(pack.toEntity(builtIn = false, enabled = false, now = now))
            row.builtIn -> throw PluginFormatException("\"${pack.name}\" is a built-in plugin. Give your plugin another name.")
            else -> dao.updatePlugin(pack.toEntity(false, enabled = false, now = row.createdAt).copy(id = row.id))
        }
        return pack.name
    }

    suspend fun active(dao: PluginDao): Active =
        merge(dao.allPlugins().filter { it.enabled }.map { it.pack() }).also { commands = it.commands }

    /** The enabled plugins' slash commands, kept in memory so typing "/name" needs no database read. */
    @Volatile
    private var commands: List<PluginCommand> = emptyList()

    /** [input] with a slash command filled in, or [input] itself when it is not one. */
    fun expandCommand(input: String): String =
        if (input.trimStart().startsWith("/")) PluginCommands.expand(input, commands) ?: input else input

    /** Earlier plugins win a name clash, so a later plugin cannot quietly replace a skill or command. */
    fun merge(packs: List<PluginPack>): Active {
        val skills = packs.flatMap { p -> p.skills.map { AgentSkill(it.name, it.description, it.instructions, it.tools.toSet()) } }
        val agents = packs.flatMap { p -> p.agents.map { AgentSkill(it.name, it.description, it.instructions, it.tools.toSet()) } }
        return Active(
            skills.distinctBy { it.name.lowercase() }, agents.distinctBy { it.name.lowercase() },
            packs.flatMap { it.commands }.distinctBy { it.name.lowercase() }
        )
    }

    /** The user's own skills come first and win a name clash with a plugin's skill. */
    fun withSkills(own: List<AgentSkill>, active: Active): List<AgentSkill> =
        (own + active.skills).distinctBy { it.name.lowercase() }
}

/**
 * The two plugins that ship with the app. They are built from the app's built-in skills and add
 * slash commands and a read-only sub-agent on top; they are written in the format users import.
 */
object BuiltInPlugins {
    private fun skillFile(name: String): String =
        BuiltInSkills.FILES.first { it.contains("name: $name") }.trim()

    private val READER = """
---
name: File reader
description: Reads and searches files and reports what it found. It cannot change anything.
tools: list_dir, read_file, search_files
---
1. Look only at the files or folder named in your goal.
2. Read what is needed and nothing more. For a long file read the first part.
3. Answer with the facts you found and name the file each one came from. Say what you could not read.
    """.trim()

    private fun bundles(): List<Map<String, String>> = listOf(
        mapOf(
            "plugin.md" to "---\nname: Documents pack\ndescription: Summarise folders and draft reports from your files, with slash commands.\nversion: 1.0\n---",
            "skills/summarize-a-folder.md" to skillFile("Summarize a folder"),
            "skills/draft-a-report.md" to skillFile("Draft a report"),
            "commands/summarize.md" to "---\ndescription: Summarise a folder, e.g. /summarize Documents\n---\nSummarize the folder \$ARGUMENTS and tell me what is in it.",
            "commands/report.md" to "---\ndescription: Draft a report, e.g. /report the March invoices in Documents\n---\nDraft a report about \$ARGUMENTS and save it in the same folder.",
            "agents/file-reader.md" to READER
        ),
        mapOf(
            "plugin.md" to "---\nname: Data pack\ndescription: Clean up CSV files, with a slash command.\nversion: 1.0\n---",
            "skills/clean-up-a-csv.md" to skillFile("Clean up a CSV"),
            "commands/clean-csv.md" to "---\ndescription: Clean a CSV file, e.g. /clean-csv Documents/data.csv\n---\nClean up the CSV file \$ARGUMENTS and tell me what you changed."
        )
    )

    fun packs(): List<PluginPack> = bundles().map { PluginParser.parse(it) }
}
