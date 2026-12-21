package ai.alal.app.mcp

import org.json.JSONArray
import org.json.JSONObject

/** A ready-made goal a skill offers, e.g. "Summarize the folder Docs/reports". */
data class SkillTemplate(val name: String, val text: String)

/**
 * A skill as written in a SKILL.md-style file: a header (name, description, optional tool
 * allowlist), the instructions, and optional "## Template: <name>" sections.
 */
data class SkillPack(
    val name: String,
    val description: String,
    val tools: List<String>,
    val instructions: String,
    val templates: List<SkillTemplate>
)

class SkillFormatException(message: String) : Exception(message)

/**
 * Reads skill files. Pure text handling: a skill is only ever text that is shown to the model,
 * and an allowlist that narrows the tools of a run. Nothing in a skill is executed.
 *
 * ```
 * ---
 * name: Clean up a CSV
 * description: Fix headers, blank rows and duplicates in a CSV file.
 * tools: read_file, create_report
 * ---
 * 1. Read the file ...
 *
 * ## Template: Clean a file
 * Clean up the CSV file Folder/data.csv
 * ```
 */
object SkillParser {
    const val MAX_FILE_CHARS = 20_000
    const val MAX_NAME = 60
    const val MAX_DESCRIPTION = 200
    const val MAX_INSTRUCTIONS = 3_000
    const val MAX_TEMPLATES = 5
    const val MAX_TEMPLATE_CHARS = 1_000
    const val MAX_TOOLS = 30

    private val TEMPLATE = Regex("^##\\s*Template:\\s*(.+)$", RegexOption.IGNORE_CASE)
    private val TOOL_NAME = Regex("^[a-z][a-z0-9_]{1,40}$")

    fun parse(raw: String): SkillPack {
        if (raw.length > MAX_FILE_CHARS) throw SkillFormatException("The skill file is too long (max $MAX_FILE_CHARS characters).")
        val lines = raw.replace("\r\n", "\n").trim('﻿', ' ', '\n', '\t').split('\n')
        val header = HashMap<String, String>()
        var bodyStart = 0
        if (lines.firstOrNull()?.trim() == "---") {
            val end = (1 until lines.size).firstOrNull { lines[it].trim() == "---" }
                ?: throw SkillFormatException("The header that starts with --- is never closed.")
            for (i in 1 until end) {
                val line = lines[i]
                val colon = line.indexOf(':')
                if (line.isBlank() || colon <= 0) continue
                header[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim().trim('"', '\'')
            }
            bodyStart = end + 1
        }

        val body = StringBuilder()
        val templates = ArrayList<SkillTemplate>()
        var templateName: String? = null
        val templateText = StringBuilder()
        fun closeTemplate() {
            val n = templateName ?: return
            val text = templateText.toString().trim()
            if (text.isNotEmpty()) templates += SkillTemplate(n.take(MAX_NAME), text.take(MAX_TEMPLATE_CHARS))
            templateName = null
            templateText.setLength(0)
        }
        for (i in bodyStart until lines.size) {
            val m = TEMPLATE.matchEntire(lines[i].trim())
            when {
                m != null -> { closeTemplate(); templateName = m.groupValues[1].trim() }
                templateName != null -> templateText.append(lines[i]).append('\n')
                else -> body.append(lines[i]).append('\n')
            }
        }
        closeTemplate()

        var instructions = body.toString().trim()
        // Without a header, the first heading names the skill and the first paragraph describes it.
        var name = header["name"].orEmpty()
        if (name.isEmpty()) {
            val heading = instructions.lineSequence().firstOrNull { it.startsWith("#") }
            name = heading?.trimStart('#')?.trim().orEmpty()
        }
        var description = header["description"].orEmpty()
        if (description.isEmpty()) {
            description = instructions.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }.orEmpty()
        }
        name = clean(name)
        description = clean(description)
        if (name.isEmpty()) throw SkillFormatException("The skill has no name. Add a header line like \"name: My skill\".")
        if (name.length > MAX_NAME) throw SkillFormatException("The skill name is too long (max $MAX_NAME characters).")
        if (description.isEmpty()) throw SkillFormatException("The skill has no description. Add a header line like \"description: What it is for\".")
        if (instructions.isEmpty()) throw SkillFormatException("The skill has no instructions under its header.")
        if (instructions.length > MAX_INSTRUCTIONS) {
            throw SkillFormatException("The instructions are too long for the on-device model (max $MAX_INSTRUCTIONS characters).")
        }
        if (templates.size > MAX_TEMPLATES) throw SkillFormatException("Too many templates (max $MAX_TEMPLATES).")

        val tools = header["tools"].orEmpty().trim('[', ']').split(',').map { it.trim().trim('"', '\'') }.filter { it.isNotEmpty() }
        if (tools.size > MAX_TOOLS) throw SkillFormatException("Too many tools listed (max $MAX_TOOLS).")
        tools.firstOrNull { !TOOL_NAME.matches(it) }?.let { throw SkillFormatException("\"${it.take(40)}\" is not a tool name.") }
        return SkillPack(name, description.take(MAX_DESCRIPTION), tools.distinct(), instructions, templates)
    }

    private fun clean(s: String): String = s.map { if (it.code < 0x20) ' ' else it }.joinToString("").trim()

    fun templatesToJson(templates: List<SkillTemplate>): String =
        JSONArray().apply { templates.forEach { put(JSONObject().put("name", it.name).put("text", it.text)) } }.toString()

    fun templatesFromJson(json: String): List<SkillTemplate> = try {
        val arr = JSONArray(json)
        (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { o -> SkillTemplate(o.optString("name"), o.optString("text")) }
        }.filter { it.name.isNotEmpty() && it.text.isNotEmpty() }
    } catch (e: Exception) {
        emptyList()
    }

    fun toolsToString(tools: Collection<String>): String = tools.joinToString(",")
    fun toolsFromString(stored: String): Set<String> = stored.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
}

/** The three skills that ship with the app, written in the same format users import. */
object BuiltInSkills {
    val FILES: List<String> = listOf(
        """
---
name: Summarize a folder
description: Read the files in a workspace folder and write a short summary of what is in it.
tools: list_dir, read_file, search_files, create_report
---
1. Call list_dir on the folder to see what is in it. If no folder was named, call list_dir with no path and ask in your final answer which folder to use.
2. Read the most relevant text files with read_file (at most 5 files; skip images, archives and other binary files). For a long file read only the first part.
3. Note for each file: what it is about, key facts, dates and numbers.
4. If the user asked for a saved summary, call create_report (format markdown) in the same folder with one section per file and a short overview at the top.
5. Finish with the overview as your final answer. Say which files you did not read.

## Template: Summarize a folder
Summarize the folder Documents and tell me what is in it.

## Template: Save a summary
Summarize the folder Documents and save the summary as a markdown report in that folder.
        """.trim(),
        """
---
name: Draft a report
description: Turn notes or data files from the workspace into a structured report file (markdown or HTML).
tools: list_dir, read_file, search_files, create_report
---
1. Find the source material: use search_files or list_dir, then read_file on the files that matter.
2. Plan the report: a title, a one-paragraph summary, then 3 to 5 sections with headings, and a short "Next steps" list.
3. Use only facts from the files. Where something is missing, write "Not stated in the sources" instead of guessing.
4. Write the content in Markdown (headings with ##, lists with -, tables with | a | b |).
5. Save it with create_report: format html for a page to share, markdown otherwise. Use a clear file name.
6. Final answer: where the report was saved and a three-line summary of it.

## Template: Report from notes
Draft a report from the notes in the folder Documents and save it as HTML.
        """.trim(),
        """
---
name: Clean up a CSV
description: Fix a messy CSV file (headers, blank rows, stray spaces, duplicates) and save a clean copy.
tools: list_dir, read_file, search_files, create_report
---
1. Read the CSV with read_file. If it is long, read it in parts with offset.
2. Work out the columns from the header row. If there is no header row, name the columns from their content.
3. Clean the rows: trim spaces, drop fully empty rows, drop exact duplicate rows, keep the original column order, and make dates and numbers consistent only when the right value is obvious.
4. Never invent or change values you are unsure about. Count what you changed.
5. Save the result with create_report (format csv, rows = the cleaned rows with the header first) in the same folder, named after the original file with "-clean" added. Do not overwrite the original.
6. Final answer: the new file's path and what was fixed (rows removed, duplicates, cells trimmed).

## Template: Clean a CSV file
Clean up the CSV file Documents/data.csv and save a clean copy next to it.
        """.trim()
    )

    fun packs(): List<SkillPack> = FILES.map { SkillParser.parse(it) }
}
