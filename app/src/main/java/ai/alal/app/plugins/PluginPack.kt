package ai.alal.app.plugins

import ai.alal.app.mcp.SkillFormatException
import ai.alal.app.mcp.SkillPack
import ai.alal.app.mcp.SkillParser
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.util.zip.ZipInputStream

/** A slash command: typing "/name some words" becomes [text] with the words filled in. */
data class PluginCommand(val name: String, val description: String, val text: String)

/** A sub-agent definition: instructions and a tool allowlist for a focused sub-task. */
data class PluginAgent(val name: String, val description: String, val tools: List<String>, val instructions: String)

/**
 * A plugin as read from its bundle. It is only text: skills, command templates and sub-agent
 * definitions. [ignored] lists the bundle files that were not used (anything that is not one of
 * those text files, e.g. code or binaries), so the user sees them before turning the plugin on.
 */
data class PluginPack(
    val name: String,
    val description: String,
    val version: String,
    val skills: List<SkillPack>,
    val commands: List<PluginCommand>,
    val agents: List<PluginAgent>,
    val ignored: List<String> = emptyList()
) {
    /** Every tool the plugin's skills and sub-agents name. They can only narrow a run's tools. */
    val tools: List<String> get() = (skills.flatMap { it.tools } + agents.flatMap { it.tools }).distinct().sorted()
}

class PluginFormatException(message: String) : Exception(message)

/**
 * Reads plugin bundles. A bundle is a folder or a zip of that folder:
 *
 * ```
 * plugin.md            header: name, description, version
 * skills/<any>.md      skill files, same format as an imported skill
 * commands/<name>.md   optional header (description); the body is the prompt, $ARGUMENTS is what the user typed
 * agents/<any>.md      header: name, description, tools; the body is the sub-agent's instructions
 * ```
 *
 * Nothing in a bundle is executed and a plugin has no network access. Other files are ignored.
 */
object PluginParser {
    const val MANIFEST = "plugin.md"
    const val MAX_ZIP_BYTES = 2_000_000L
    const val MAX_ENTRIES = 80
    /** Unpacked size of the files that are skipped: going past one still means unpacking it. */
    const val MAX_SKIPPED_BYTES = 20_000_000L
    const val MAX_FILE_CHARS = SkillParser.MAX_FILE_CHARS
    const val MAX_TOTAL_CHARS = 400_000
    const val MAX_SKILLS = 12
    const val MAX_COMMANDS = 20
    const val MAX_AGENTS = 8
    const val MAX_COMMAND_CHARS = 4_000
    const val MAX_IGNORED_LISTED = 20
    const val ARGUMENTS = "\$ARGUMENTS"

    private val COMMAND_NAME = Regex("^[a-z0-9][a-z0-9-]{0,30}$")

    /** [files]: path inside the bundle (forward slashes) to text. */
    fun parse(files: Map<String, String>, alsoIgnored: List<String> = emptyList()): PluginPack {
        val clean = normalise(files)
        val manifest = clean[MANIFEST] ?: throw PluginFormatException("This is not a plugin: there is no $MANIFEST at the top of the bundle.")
        val (head, about) = header(manifest)
        val name = oneLine(head["name"].orEmpty())
        if (name.isEmpty()) throw PluginFormatException("The plugin has no name. Add a header line like \"name: My plugin\" to $MANIFEST.")
        if (name.length > SkillParser.MAX_NAME) throw PluginFormatException("The plugin name is too long (max ${SkillParser.MAX_NAME} characters).")
        val description = oneLine(head["description"].orEmpty().ifEmpty { about.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }.orEmpty() })
            .take(SkillParser.MAX_DESCRIPTION)

        val skills = ArrayList<SkillPack>()
        val commands = ArrayList<PluginCommand>()
        val agents = ArrayList<PluginAgent>()
        val ignored = ArrayList(alsoIgnored)
        for ((path, text) in clean.toSortedMap()) {
            if (path == MANIFEST) continue
            val dir = path.substringBefore('/', "")
            val file = path.substringAfterLast('/')
            if (!file.endsWith(".md") || path.count { it == '/' } > 2) { ignored += path; continue }
            try {
                when (dir) {
                    "skills" -> skills += SkillParser.parse(text)
                    "commands" -> commands += command(file.removeSuffix(".md"), text)
                    "agents" -> agents += agent(text)
                    else -> ignored += path
                }
            } catch (e: SkillFormatException) {
                throw PluginFormatException("$path: ${e.message}")
            }
        }
        if (skills.isEmpty() && commands.isEmpty() && agents.isEmpty()) {
            throw PluginFormatException("The plugin is empty: it has no skills, commands or agents.")
        }
        if (skills.size > MAX_SKILLS) throw PluginFormatException("Too many skills in one plugin (max $MAX_SKILLS).")
        if (commands.size > MAX_COMMANDS) throw PluginFormatException("Too many commands in one plugin (max $MAX_COMMANDS).")
        if (agents.size > MAX_AGENTS) throw PluginFormatException("Too many agents in one plugin (max $MAX_AGENTS).")
        dupe(skills.map { it.name })?.let { throw PluginFormatException("Two skills are called \"$it\".") }
        dupe(commands.map { it.name })?.let { throw PluginFormatException("Two commands are called \"/$it\".") }
        dupe(agents.map { it.name })?.let { throw PluginFormatException("Two agents are called \"$it\".") }
        return PluginPack(name, description, oneLine(head["version"].orEmpty()).take(20), skills, commands, agents, ignored.sorted())
    }

    /**
     * Reads a zip. Only the text files the format knows are read; everything else is listed as
     * ignored and never unpacked. Sizes are counted while reading, so a zip that claims to be small
     * cannot fill memory.
     */
    fun parseZip(input: InputStream): PluginPack {
        val files = HashMap<String, String>()
        val ignored = ArrayList<String>()
        var entries = 0
        var total = 0
        var skipped = 0L
        val buf = ByteArray(8192)
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                if (++entries > MAX_ENTRIES) throw PluginFormatException("The plugin has too many files (max $MAX_ENTRIES).")
                val path = entry.name.replace('\\', '/').trimStart('/')
                if (path.split('/').any { it == ".." }) throw PluginFormatException("The plugin has a file path that points outside the bundle.")
                if (!path.endsWith(".md")) {
                    ignored += path.take(120)
                    while (true) {
                        val n = zip.read(buf)
                        if (n < 0) break
                        skipped += n
                        if (skipped > MAX_SKIPPED_BYTES) throw PluginFormatException("The plugin is too big.")
                    }
                    continue
                }
                val bytes = java.io.ByteArrayOutputStream()
                while (true) {
                    val n = zip.read(buf)
                    if (n < 0) break
                    bytes.write(buf, 0, n)
                    if (bytes.size() > MAX_FILE_CHARS * 4) throw PluginFormatException("${path.take(80)} is too long.")
                }
                val text = bytes.toString("UTF-8")
                total += text.length
                if (total > MAX_TOTAL_CHARS) throw PluginFormatException("The plugin is too big.")
                files[path] = text
            }
        }
        if (files.isEmpty()) throw PluginFormatException("This is not a plugin: the zip has no $MANIFEST.")
        return parse(files, ignored)
    }

    /** Drops a single wrapping folder ("my-plugin/plugin.md"), as zips of a folder usually have. */
    private fun normalise(files: Map<String, String>): Map<String, String> {
        val paths = files.mapKeys { it.key.replace('\\', '/').trim('/') }
        if (MANIFEST in paths) return paths
        val tops = paths.keys.map { it.substringBefore('/') }.toSet()
        val top = tops.singleOrNull() ?: return paths
        return if ("$top/$MANIFEST" in paths) paths.mapKeys { it.key.removePrefix("$top/") } else paths
    }

    private fun header(raw: String): Pair<Map<String, String>, String> {
        if (raw.length > MAX_FILE_CHARS) throw SkillFormatException("the file is too long (max $MAX_FILE_CHARS characters).")
        val lines = raw.replace("\r\n", "\n").trim('\uFEFF', ' ', '\n', '\t').split('\n')
        val head = HashMap<String, String>()
        if (lines.firstOrNull()?.trim() != "---") return head to lines.joinToString("\n").trim()
        val end = (1 until lines.size).firstOrNull { lines[it].trim() == "---" }
            ?: throw SkillFormatException("the header that starts with --- is never closed.")
        for (i in 1 until end) {
            val colon = lines[i].indexOf(':')
            if (colon > 0) head[lines[i].substring(0, colon).trim().lowercase()] = lines[i].substring(colon + 1).trim().trim('"', '\'')
        }
        return head to lines.drop(end + 1).joinToString("\n").trim()
    }

    private fun command(fileName: String, raw: String): PluginCommand {
        val (head, body) = header(raw)
        val name = (head["name"] ?: fileName).trim().trimStart('/').lowercase()
        if (!COMMAND_NAME.matches(name)) throw SkillFormatException("\"${name.take(40)}\" is not a command name. Use lower-case letters, digits and dashes.")
        if (body.isEmpty()) throw SkillFormatException("the command has no text.")
        if (body.length > MAX_COMMAND_CHARS) throw SkillFormatException("the command text is too long (max $MAX_COMMAND_CHARS characters).")
        return PluginCommand(name, oneLine(head["description"].orEmpty()).take(SkillParser.MAX_DESCRIPTION), body)
    }

    /** A sub-agent file has the shape of a skill file, so the same checks apply. */
    private fun agent(raw: String): PluginAgent {
        val s = SkillParser.parse(raw)
        return PluginAgent(s.name, s.description, s.tools, s.instructions)
    }

    private fun oneLine(s: String): String = s.map { if (it.code < 0x20) ' ' else it }.joinToString("").trim()

    private fun dupe(names: List<String>): String? = names.groupBy { it.lowercase() }.values.firstOrNull { it.size > 1 }?.first()

    // ── Storage form ──────────────────────────────────────────────

    fun toJson(p: PluginPack): String = JSONObject()
        .put("skills", JSONArray().apply {
            p.skills.forEach {
                put(
                    JSONObject().put("name", it.name).put("description", it.description).put("tools", JSONArray(it.tools))
                        .put("instructions", it.instructions).put("templates", JSONArray(SkillParser.templatesToJson(it.templates)))
                )
            }
        })
        .put("commands", JSONArray().apply {
            p.commands.forEach { put(JSONObject().put("name", it.name).put("description", it.description).put("text", it.text)) }
        })
        .put("agents", JSONArray().apply {
            p.agents.forEach {
                put(JSONObject().put("name", it.name).put("description", it.description).put("tools", JSONArray(it.tools)).put("instructions", it.instructions))
            }
        })
        .put("ignored", JSONArray(p.ignored.take(MAX_IGNORED_LISTED)))
        .toString()

    /** A stored plugin whose content no longer reads comes back with nothing in it, never as an error. */
    fun fromJson(name: String, description: String, version: String, json: String): PluginPack = try {
        val o = JSONObject(json)
        fun strings(a: JSONArray?): List<String> = if (a == null) emptyList() else (0 until a.length()).map { a.optString(it) }.filter { it.isNotEmpty() }
        fun <T> objects(key: String, make: (JSONObject) -> T): List<T> {
            val a = o.optJSONArray(key) ?: return emptyList()
            return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map(make)
        }
        PluginPack(
            name, description, version,
            objects("skills") {
                SkillPack(
                    it.optString("name"), it.optString("description"), strings(it.optJSONArray("tools")), it.optString("instructions"),
                    SkillParser.templatesFromJson(it.optJSONArray("templates")?.toString() ?: "[]")
                )
            },
            objects("commands") { PluginCommand(it.optString("name"), it.optString("description"), it.optString("text")) },
            objects("agents") { PluginAgent(it.optString("name"), it.optString("description"), strings(it.optJSONArray("tools")), it.optString("instructions")) },
            strings(o.optJSONArray("ignored"))
        )
    } catch (e: Exception) {
        PluginPack(name, description, version, emptyList(), emptyList(), emptyList())
    }
}

/** Turns "/name words" into the command's text. Pure text; nothing is run. */
object PluginCommands {
    private val CALL = Regex("^/([A-Za-z0-9][A-Za-z0-9-]{0,30})(?:\\s+([\\s\\S]*))?$")

    /** The expanded text, or null when [input] is not one of [commands]. */
    fun expand(input: String, commands: List<PluginCommand>): String? {
        val m = CALL.matchEntire(input.trim()) ?: return null
        val command = commands.firstOrNull { it.name.equals(m.groupValues[1], ignoreCase = true) } ?: return null
        val args = m.groupValues[2].trim()
        return if (PluginParser.ARGUMENTS in command.text) command.text.replace(PluginParser.ARGUMENTS, args).trim()
        else if (args.isEmpty()) command.text else command.text + "\n\n" + args
    }
}
