package ai.alal.app.agent

import ai.alal.app.data.AgentDao
import ai.alal.app.data.AgentSkillEntity
import ai.alal.app.mcp.AgentSkill
import ai.alal.app.mcp.BuiltInSkills
import ai.alal.app.mcp.SkillFormatException
import ai.alal.app.mcp.SkillPack
import ai.alal.app.mcp.SkillParser

/** Installed skills in the encrypted database: the built-in ones plus what the user imported. */
object SkillStore {

    /** Adds the built-in skills that are missing and refreshes their text; the user's on/off choice is kept. */
    suspend fun ensureBuiltIns(dao: AgentDao) {
        val existing = dao.allSkills()
        for (pack in BuiltInSkills.packs()) {
            val row = existing.firstOrNull { it.name.equals(pack.name, ignoreCase = true) }
            when {
                row == null -> dao.insertSkill(pack.toEntity(builtIn = true))
                row.builtIn -> dao.updateSkill(pack.toEntity(builtIn = true).copy(id = row.id, enabled = row.enabled, createdAt = row.createdAt))
            }
        }
    }

    /** Installs or replaces a user skill from the text of a skill file. Returns its name. */
    suspend fun import(dao: AgentDao, fileText: String): String {
        val pack = SkillParser.parse(fileText)
        val row = dao.allSkills().firstOrNull { it.name.equals(pack.name, ignoreCase = true) }
        when {
            row == null -> dao.insertSkill(pack.toEntity(builtIn = false))
            row.builtIn -> throw SkillFormatException("\"${pack.name}\" is a built-in skill. Give your skill another name.")
            else -> dao.updateSkill(pack.toEntity(builtIn = false).copy(id = row.id, enabled = row.enabled, createdAt = row.createdAt))
        }
        return pack.name
    }

    /** The enabled skills, in the form the agent runtime takes. */
    suspend fun enabled(dao: AgentDao): List<AgentSkill> = dao.allSkills().filter { it.enabled }.map {
        AgentSkill(it.name, it.description, it.instructions, SkillParser.toolsFromString(it.tools))
    }

    private fun SkillPack.toEntity(builtIn: Boolean) = AgentSkillEntity(
        name = name, description = description, instructions = instructions,
        tools = SkillParser.toolsToString(tools), templates = SkillParser.templatesToJson(templates),
        enabled = true, builtIn = builtIn, createdAt = System.currentTimeMillis()
    )
}
