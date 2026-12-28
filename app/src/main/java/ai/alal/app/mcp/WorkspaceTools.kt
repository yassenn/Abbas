package ai.alal.app.mcp

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Agent tools over the folders the user granted in Workspace. Read tools run freely; every
 * tool that changes a file is WRITE or DESTRUCTIVE, so the runtime stops for the user first
 * and shows [McpTool.preview] (a diff for edits). Nothing here logs paths or content.
 */
object WorkspaceTools {
    fun all(fs: WorkspaceFs, zone: ZoneId = ZoneId.systemDefault()): List<McpTool> = listOf(
        ListDirTool(fs, zone),
        ReadFileTool(fs),
        SearchFilesTool(fs),
        WriteFileTool(fs),
        CreateFileTool(fs),
        EditFileTool(fs),
        MoveFileTool(fs),
        DeleteFileTool(fs),
        CreateReportTool(fs)
    )
}

internal object WsLimits {
    /** Largest file read into memory for reading, editing or diffing. */
    const val READ_BYTES = 1024 * 1024
    const val READ_CHARS_DEFAULT = 2400
    const val READ_CHARS_CAP = 2600
    const val CONTENT_CHARS = 100_000
    const val FIND_CHARS = 4000
    const val LIST_CAP = 100
    const val SEARCH_VISIT_CAP = 2000
    const val SEARCH_SCAN_CAP = 300
    const val SEARCH_FILE_BYTES = 256 * 1024
    const val SEARCH_DEPTH = 6
    const val SEARCH_LINES_PER_FILE = 3
    const val DELETE_COUNT_CAP = 500
    const val CSV_ROWS = 2000
    const val CSV_COLS = 50
    const val PREVIEW_HEAD_LINES = 20
}

// ── Shared helpers ────────────────────────────────────────────────

private fun schema(props: JSONObject, required: List<String> = emptyList()): JSONObject =
    JSONObject().put("type", "object").put("properties", props).put("required", JSONArray(required))
        .put("additionalProperties", false)

private fun p(type: String, description: String): JSONObject = JSONObject().put("type", type).put("description", description)

private const val PATH_HELP = "Path like \"Folder/sub/file.txt\"; the first part is a granted folder."

/** Unlike [McpArgs.optString] this keeps whitespace: file content and search text are used verbatim. */
private fun rawString(args: JSONObject, key: String, maxLen: Int): String? {
    if (!args.has(key) || args.isNull(key)) return null
    val v = args.get(key) as? String ?: throw McpArgException("'$key' must be a string")
    if (v.length > maxLen) throw McpArgException("'$key' is too long (max $maxLen characters)")
    return v
}

private fun optInt(args: JSONObject, key: String, default: Int, min: Int, max: Int): Int {
    if (!args.has(key) || args.isNull(key)) return default
    val v = args.get(key) as? Number ?: throw McpArgException("'$key' must be an integer")
    val d = v.toDouble()
    if (d.isNaN() || d.isInfinite() || d != Math.floor(d)) throw McpArgException("'$key' must be an integer")
    if (d < min) throw McpArgException("'$key' must be at least $min")
    return if (d > max) max else d.toInt()
}

private fun pathArg(args: JSONObject, key: String = "path"): WsPath {
    val path = WsPath.parse(McpArgs.requireString(args, key, WsPath.MAX_PATH_CHARS))
    if (path.isTop) throw McpArgException("'$key' is required")
    return path
}

/** A path to something inside a granted folder (the granted folder itself cannot be changed). */
private fun innerPathArg(args: JSONObject, key: String = "path"): WsPath {
    val path = pathArg(args, key)
    if (path.isRoot) throw McpArgException("'$key' must point inside a granted folder, e.g. \"$path/notes.md\"")
    return path
}

private fun size(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}

private fun head(text: String, lines: Int): String {
    val all = text.split('\n')
    val shown = all.take(lines).joinToString("\n") { "+ " + if (it.length > 200) it.substring(0, 200) + "…" else it }
    return if (all.size > lines) "$shown\n@@ ${all.size - lines} more lines @@" else shown
}

/** The whole text of an existing file, for edits and appends. */
private suspend fun wholeText(fs: WorkspaceFs, path: WsPath): WsText {
    val entry = fs.stat(path) ?: throw WsException("no file at $path")
    if (entry.isDir) throw WsException("$path is a folder, not a file")
    if (WsTextCodec.extension(entry.name) in setOf("pdf", "docx", "doc")) {
        throw WsException("$path is a document, not a plain text file; it can be read but not edited")
    }
    val t = fs.readText(path, WsLimits.READ_BYTES)
    if (t.truncated) throw WsException("$path is too large to change (limit ${size(WsLimits.READ_BYTES.toLong())})")
    if (t.lossy) throw WsException("$path is not saved as UTF-8 text, so changing it would damage it; it can be read but not edited")
    return t
}

private suspend fun requireFolder(fs: WorkspaceFs, path: WsPath) {
    val entry = fs.stat(path) ?: throw WsException("no folder at $path; call list_dir with no path to see the granted folders")
    if (!entry.isDir) throw WsException("$path is a file, not a folder")
}

/** A write target: its granted folder must exist, and nothing but a file may already be there. */
private suspend fun checkTarget(fs: WorkspaceFs, path: WsPath): WsEntry? {
    val root = WsPath.parse(path.segments.first())
    if (fs.stat(root) == null) throw WsException("'${path.segments.first()}' is not a granted folder; call list_dir with no path to see them")
    val existing = fs.stat(path)
    if (existing != null && existing.isDir) throw WsException("$path is a folder")
    return existing
}

/** Turns workspace failures into tool results, and into argument errors for previews. */
abstract class WorkspaceTool(protected val fs: WorkspaceFs) : McpTool {
    protected abstract suspend fun run(args: JSONObject): String

    /** Read-only description of what [run] would change; null for read tools. */
    protected open suspend fun describe(args: JSONObject): String? = null

    final override suspend fun call(args: JSONObject): String = try {
        run(args)
    } catch (e: WsException) {
        "error: " + e.message
    }

    final override suspend fun preview(args: JSONObject): String? = try {
        describe(args)
    } catch (e: WsException) {
        throw McpArgException(e.message ?: "this action is not possible")
    }
}

// ── Read tools ────────────────────────────────────────────────────

class ListDirTool(fs: WorkspaceFs, private val zone: ZoneId) : WorkspaceTool(fs) {
    override val name = "list_dir"
    override val description = "List a workspace folder. With no path, lists the folders the user granted. Paths look like \"Folder/sub\"."
    override val inputSchema: JSONObject = schema(JSONObject().put("path", p("string", PATH_HELP)))

    override suspend fun run(args: JSONObject): String {
        McpArgs.rejectUnknown(args, setOf("path"))
        val path = WsPath.parse(McpArgs.optString(args, "path", WsPath.MAX_PATH_CHARS))
        if (path.isTop) {
            val roots = fs.roots()
            if (roots.isEmpty()) return "error: no folders are granted. Ask the user to add one in Agent Tasks > Workspace."
            return "Granted folders:\n" + roots.joinToString("\n") { "$it/" }
        }
        requireFolder(fs, path)
        val entries = fs.list(path).sortedWith(compareBy<WsEntry>({ !it.isDir }, { it.name.lowercase() }))
        if (entries.isEmpty()) return "$path/ is empty."
        val date = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US).withZone(zone)
        val lines = entries.take(WsLimits.LIST_CAP).map {
            if (it.isDir) "${it.name}/"
            else "${it.name} (${size(it.size)}" + (if (it.modified > 0) ", ${date.format(Instant.ofEpochMilli(it.modified))}" else "") + ")"
        }
        val more = if (entries.size > WsLimits.LIST_CAP) "\n[${entries.size - WsLimits.LIST_CAP} more entries not shown]" else ""
        return "$path/ (${entries.size} entries):\n" + lines.joinToString("\n") + more
    }
}

class ReadFileTool(fs: WorkspaceFs) : WorkspaceTool(fs) {
    override val name = "read_file"
    override val description =
        "Read a workspace file as text (txt, md, csv, json, code, PDF). Long files come in parts: pass offset to continue."
    override val inputSchema: JSONObject = schema(
        JSONObject()
            .put("path", p("string", PATH_HELP))
            .put("offset", p("integer", "Character to start at (default 0).").put("minimum", 0))
            .put("max_chars", p("integer", "Characters to return (default ${WsLimits.READ_CHARS_DEFAULT}, cap ${WsLimits.READ_CHARS_CAP}).").put("minimum", 1)),
        listOf("path")
    )

    override suspend fun run(args: JSONObject): String {
        McpArgs.rejectUnknown(args, setOf("path", "offset", "max_chars"))
        val path = innerPathArg(args)
        val offset = optInt(args, "offset", 0, 0, Int.MAX_VALUE)
        val max = optInt(args, "max_chars", WsLimits.READ_CHARS_DEFAULT, 1, WsLimits.READ_CHARS_CAP)
        val entry = fs.stat(path) ?: throw WsException("no file at $path")
        if (entry.isDir) throw WsException("$path is a folder; use list_dir")
        val t = fs.readText(path, WsLimits.READ_BYTES)
        val total = t.text.length
        if (total == 0) return "$path is empty."
        if (offset >= total) throw WsException("offset $offset is past the end of the file ($total characters)")
        val end = minOf(total, offset + max)
        val sb = StringBuilder("$path, characters $offset-$end of $total")
        if (t.truncated) sb.append(" (only the first ${size(WsLimits.READ_BYTES.toLong())} of the file can be read)")
        if (end < total) sb.append("; continue with offset=$end")
        return sb.append(":\n").append(t.text, offset, end).toString()
    }
}

class SearchFilesTool(fs: WorkspaceFs) : WorkspaceTool(fs) {
    override val name = "search_files"
    override val description =
        "Find workspace files by name and by text inside text files (case-insensitive). Searches one folder and its subfolders, or all granted folders."
    override val inputSchema: JSONObject = schema(
        JSONObject()
            .put("query", p("string", "Text to look for (max ${McpLimits.MAX_QUERY_CHARS} chars)."))
            .put("path", p("string", "Folder to search in (default: all granted folders)."))
            .put("content", p("boolean", "Also search inside text files (default true)."))
            .put("limit", p("integer", "Max results (default ${McpLimits.DEFAULT_LIMIT}, cap ${McpLimits.ITEM_CAP}).").put("minimum", 1)),
        listOf("query")
    )

    override suspend fun run(args: JSONObject): String {
        McpArgs.rejectUnknown(args, setOf("query", "path", "content", "limit"))
        val query = McpArgs.requireString(args, "query").lowercase()
        val start = WsPath.parse(McpArgs.optString(args, "path", WsPath.MAX_PATH_CHARS))
        val inContent = McpArgs.optBoolean(args, "content", true)
        val limit = McpArgs.optLimit(args, McpLimits.DEFAULT_LIMIT, McpLimits.ITEM_CAP)

        val queue = ArrayDeque<WsPath>()
        if (start.isTop) {
            val roots = fs.roots()
            if (roots.isEmpty()) return "error: no folders are granted. Ask the user to add one in Agent Tasks > Workspace."
            roots.forEach { r -> WsPath.parse("").childOrNull(r)?.let { queue += it } }
        } else {
            requireFolder(fs, start)
            queue += start
        }
        val maxDepth = (if (start.isTop) 1 else start.depth) + WsLimits.SEARCH_DEPTH
        val hits = ArrayList<String>()
        var visited = 0
        var scanned = 0
        while (queue.isNotEmpty() && hits.size < limit && visited < WsLimits.SEARCH_VISIT_CAP) {
            currentCoroutineContext().ensureActive()
            val dir = queue.removeFirst()
            val entries = try { fs.list(dir) } catch (e: WsException) { continue }
            for (e in entries) {
                if (hits.size >= limit || visited >= WsLimits.SEARCH_VISIT_CAP) break
                visited++
                val path = dir.childOrNull(e.name) ?: continue
                val nameHit = e.name.lowercase().contains(query)
                if (e.isDir) {
                    if (nameHit) hits += "$path/ (folder name)"
                    if (!e.name.startsWith(".") && path.depth < maxDepth) queue += path
                    continue
                }
                if (nameHit) hits += "$path (file name)"
                val grep = inContent && scanned < WsLimits.SEARCH_SCAN_CAP && WsTextCodec.isTextName(e.name) &&
                    e.size <= WsLimits.SEARCH_FILE_BYTES
                if (!grep) continue
                scanned++
                currentCoroutineContext().ensureActive()
                val text = try { fs.readText(path, WsLimits.SEARCH_FILE_BYTES).text } catch (ex: WsException) { continue }
                var perFile = 0
                var lineNo = 0
                for (line in text.lineSequence()) {
                    lineNo++
                    if (hits.size >= limit || perFile >= WsLimits.SEARCH_LINES_PER_FILE) break
                    if (!line.lowercase().contains(query)) continue
                    val shown = line.trim().let { if (it.length > 160) it.substring(0, 160) + "…" else it }
                    hits += "$path:$lineNo: $shown"
                    perFile++
                }
            }
        }
        val capped = if (visited >= WsLimits.SEARCH_VISIT_CAP) "\n[search stopped after ${WsLimits.SEARCH_VISIT_CAP} files; narrow it with path]" else ""
        if (hits.isEmpty()) return "No matches in $visited files and folders.$capped"
        return "${hits.size} match(es):\n" + hits.joinToString("\n") + capped
    }
}

// ── Write tools ───────────────────────────────────────────────────

class WriteFileTool(fs: WorkspaceFs) : WorkspaceTool(fs) {
    override val name = "write_file"
    override val description =
        "Write text to a workspace file, replacing it or creating it (missing folders are created). append=true adds to the end instead."
    override val risk = ToolRisk.WRITE
    override val inputSchema: JSONObject = schema(
        JSONObject()
            .put("path", p("string", PATH_HELP))
            .put("content", p("string", "The text to write."))
            .put("append", p("boolean", "Add to the end of the file instead of replacing it (default false).")),
        listOf("path", "content")
    )

    /** [old] is null for a new file; [oldShown] is false when the current content cannot be shown as text. */
    private class Plan(val path: WsPath, val old: String?, val new: String, val append: Boolean, val oldShown: Boolean = true, val bom: Boolean = false)

    private suspend fun plan(args: JSONObject): Plan {
        McpArgs.rejectUnknown(args, setOf("path", "content", "append"))
        val path = innerPathArg(args)
        val content = rawString(args, "content", WsLimits.CONTENT_CHARS) ?: throw McpArgException("'content' is required")
        val append = McpArgs.optBoolean(args, "append", false)
        val existing = checkTarget(fs, path)
        if (existing == null) return Plan(path, null, content, append)
        if (!append) {
            // The old text is only for the diff; a file that cannot be read as text is still replaceable.
            val old = try {
                fs.readText(path, WsLimits.READ_BYTES).takeIf { !it.truncated }?.text
            } catch (e: WsException) {
                null
            }
            return Plan(path, old ?: "", content, false, oldShown = old != null)
        }
        val whole = wholeText(fs, path)
        val old = whole.text
        val joined = if (old.isEmpty() || old.endsWith("\n")) old + content else old + "\n" + content
        return Plan(path, old, joined, true, bom = whole.bom)
    }

    override suspend fun describe(args: JSONObject): String {
        val pl = plan(args)
        return when {
            pl.old == null -> "Create ${pl.path} (${pl.new.length} characters)\n" + head(pl.new, WsLimits.PREVIEW_HEAD_LINES)
            pl.append -> "Append to ${pl.path}\n" + TextDiff.unified(pl.old, pl.new)
            !pl.oldShown -> "Replace ${pl.path} (its current content cannot be shown and will be lost)\n" +
                head(pl.new, WsLimits.PREVIEW_HEAD_LINES)
            else -> "Replace ${pl.path}\n" + TextDiff.unified(pl.old, pl.new)
        }
    }

    override suspend fun run(args: JSONObject): String {
        val pl = plan(args)
        val name = fs.write(pl.path, WsTextCodec.encode(pl.new, pl.bom))
        val verb = if (pl.old == null) "Created" else if (pl.append) "Appended to" else "Replaced"
        return "$verb ${pl.path.parent}/$name (${pl.new.length} characters)."
    }
}

class CreateFileTool(fs: WorkspaceFs) : WorkspaceTool(fs) {
    override val name = "create_file"
    override val description = "Create a new workspace file with the given text. Fails if the file already exists (missing folders are created)."
    override val risk = ToolRisk.WRITE
    override val inputSchema: JSONObject = schema(
        JSONObject()
            .put("path", p("string", PATH_HELP))
            .put("content", p("string", "The text of the new file (default: empty).")),
        listOf("path")
    )

    private suspend fun plan(args: JSONObject): Pair<WsPath, String> {
        McpArgs.rejectUnknown(args, setOf("path", "content"))
        val path = innerPathArg(args)
        val content = rawString(args, "content", WsLimits.CONTENT_CHARS).orEmpty()
        if (checkTarget(fs, path) != null) throw WsException("$path already exists; use write_file or edit_file to change it")
        return path to content
    }

    override suspend fun describe(args: JSONObject): String {
        val (path, content) = plan(args)
        return "Create $path (${content.length} characters)" + if (content.isEmpty()) "" else "\n" + head(content, WsLimits.PREVIEW_HEAD_LINES)
    }

    override suspend fun run(args: JSONObject): String {
        val (path, content) = plan(args)
        val name = fs.write(path, content.toByteArray(Charsets.UTF_8))
        return "Created ${path.parent}/$name (${content.length} characters)."
    }
}

class EditFileTool(fs: WorkspaceFs) : WorkspaceTool(fs) {
    override val name = "edit_file"
    override val description =
        "Change a workspace text file by replacing exact text. 'find' must match once, or set replace_all. The user sees the diff first."
    override val risk = ToolRisk.WRITE
    override val inputSchema: JSONObject = schema(
        JSONObject()
            .put("path", p("string", PATH_HELP))
            .put("find", p("string", "Exact text to find (copy it from read_file)."))
            .put("replace", p("string", "Text to put in its place (may be empty to remove it)."))
            .put("replace_all", p("boolean", "Replace every occurrence (default false).")),
        listOf("path", "find", "replace")
    )

    private class Plan(val path: WsPath, val old: String, val new: String, val count: Int, val bom: Boolean)

    private suspend fun plan(args: JSONObject): Plan {
        McpArgs.rejectUnknown(args, setOf("path", "find", "replace", "replace_all"))
        val path = innerPathArg(args)
        var find = rawString(args, "find", WsLimits.FIND_CHARS)
        if (find.isNullOrEmpty()) throw McpArgException("'find' is required")
        var replace = rawString(args, "replace", WsLimits.CONTENT_CHARS) ?: throw McpArgException("'replace' is required")
        val all = McpArgs.optBoolean(args, "replace_all", false)
        val whole = wholeText(fs, path)
        val old = whole.text
        // The model writes "\n"; match files that use Windows line endings too.
        if (!old.contains(find) && old.contains("\r\n")) {
            val crlf = find.replace("\r\n", "\n").replace("\n", "\r\n")
            if (old.contains(crlf)) {
                find = crlf
                replace = replace.replace("\r\n", "\n").replace("\n", "\r\n")
            }
        }
        var count = 0
        var at = old.indexOf(find)
        while (at >= 0) {
            count++
            at = old.indexOf(find, at + find.length)
        }
        if (count == 0) throw WsException("the 'find' text is not in $path; read the file and copy the exact text")
        if (count > 1 && !all) throw WsException("the 'find' text occurs $count times in $path; add surrounding text or set replace_all")
        val new = old.replace(find, replace)
        if (new == old) throw WsException("the edit changes nothing")
        if (new.length > 4 * WsLimits.READ_BYTES) throw WsException("the edited file would be too large")
        return Plan(path, old, new, count, whole.bom)
    }

    override suspend fun describe(args: JSONObject): String {
        val pl = plan(args)
        return "Edit ${pl.path} (${pl.count} replacement${if (pl.count == 1) "" else "s"})\n" + TextDiff.unified(pl.old, pl.new)
    }

    override suspend fun run(args: JSONObject): String {
        val pl = plan(args)
        fs.write(pl.path, WsTextCodec.encode(pl.new, pl.bom))
        return "Edited ${pl.path}: ${pl.count} replacement${if (pl.count == 1) "" else "s"}."
    }
}

class MoveFileTool(fs: WorkspaceFs) : WorkspaceTool(fs) {
    override val name = "move_file"
    override val description =
        "Move or rename a workspace file or folder. 'to' is the full new path including the name; its folder must exist."
    override val risk = ToolRisk.WRITE
    override val inputSchema: JSONObject = schema(
        JSONObject()
            .put("from", p("string", "Current path. $PATH_HELP"))
            .put("to", p("string", "New path including the new name.")),
        listOf("from", "to")
    )

    private suspend fun plan(args: JSONObject): Pair<WsPath, WsPath> {
        McpArgs.rejectUnknown(args, setOf("from", "to"))
        val from = innerPathArg(args, "from")
        val to = innerPathArg(args, "to")
        if (from == to) throw McpArgException("'from' and 'to' are the same")
        val src = fs.stat(from) ?: throw WsException("nothing at $from")
        if (src.isDir && to.segments.size > from.segments.size && to.segments.subList(0, from.segments.size) == from.segments) {
            throw WsException("a folder cannot be moved into itself")
        }
        requireFolder(fs, to.parent)
        if (fs.stat(to) != null) throw WsException("$to already exists")
        return from to to
    }

    override suspend fun describe(args: JSONObject): String {
        val (from, to) = plan(args)
        return (if (from.parent == to.parent) "Rename" else "Move") + "\n- $from\n+ $to"
    }

    override suspend fun run(args: JSONObject): String {
        val (from, to) = plan(args)
        fs.move(from, to)
        return "Moved $from to $to."
    }
}

class DeleteFileTool(fs: WorkspaceFs) : WorkspaceTool(fs) {
    override val name = "delete_file"
    override val description =
        "Permanently delete a workspace file or folder. A folder that is not empty needs recursive=true. Cannot be undone."
    override val risk = ToolRisk.DESTRUCTIVE
    override val inputSchema: JSONObject = schema(
        JSONObject()
            .put("path", p("string", PATH_HELP))
            .put("recursive", p("boolean", "Delete a folder together with everything in it (default false).")),
        listOf("path")
    )

    private class Plan(val path: WsPath, val entry: WsEntry, val inside: Int, val capped: Boolean)

    private suspend fun plan(args: JSONObject): Plan {
        McpArgs.rejectUnknown(args, setOf("path", "recursive"))
        val path = innerPathArg(args)
        val recursive = McpArgs.optBoolean(args, "recursive", false)
        val entry = fs.stat(path) ?: throw WsException("nothing at $path")
        if (!entry.isDir) return Plan(path, entry, 0, false)
        var count = 0
        val queue = ArrayDeque<WsPath>()
        queue += path
        while (queue.isNotEmpty() && count < WsLimits.DELETE_COUNT_CAP) {
            currentCoroutineContext().ensureActive()
            val dir = queue.removeFirst()
            for (e in fs.list(dir)) {
                count++
                if (e.isDir) dir.childOrNull(e.name)?.let { queue += it }
            }
        }
        if (count > 0 && !recursive) throw WsException("$path is a folder that is not empty; set recursive=true to delete it with its contents")
        return Plan(path, entry, count, count >= WsLimits.DELETE_COUNT_CAP)
    }

    override suspend fun describe(args: JSONObject): String {
        val pl = plan(args)
        val what = when {
            !pl.entry.isDir -> "file (${size(pl.entry.size)})"
            pl.inside == 0 -> "empty folder"
            else -> "folder and the ${pl.inside}${if (pl.capped) "+" else ""} items inside it"
        }
        return "Delete permanently: $what\n- ${pl.path}" + if (pl.entry.isDir) "/" else ""
    }

    override suspend fun run(args: JSONObject): String {
        val pl = plan(args)
        fs.delete(pl.path)
        return "Deleted ${pl.path}."
    }
}

class CreateReportTool(fs: WorkspaceFs) : WorkspaceTool(fs) {
    override val name = "create_report"
    override val description =
        "Save a new report file (markdown, csv or html) in a workspace folder. html turns Markdown-style content into a page; csv takes rows."
    override val risk = ToolRisk.WRITE
    override val inputSchema: JSONObject = schema(
        JSONObject()
            .put("folder", p("string", "Folder to save in, e.g. \"Folder/reports\" (created if missing)."))
            .put("name", p("string", "File name, with or without extension."))
            .put("format", p("string", "Report format.").put("enum", JSONArray(listOf("markdown", "csv", "html"))))
            .put("title", p("string", "Report title (markdown and html)."))
            .put("content", p("string", "Report text in Markdown (headings, lists, | tables |). For csv: the CSV text, if rows is not given."))
            .put("rows", p("array", "csv only: rows, each an array of cell values; the first row is the header.")),
        listOf("folder", "name", "format")
    )

    private class Plan(val path: WsPath, val text: String, val kind: ReportFormat.Kind)

    private suspend fun plan(args: JSONObject): Plan {
        McpArgs.rejectUnknown(args, setOf("folder", "name", "format", "title", "content", "rows"))
        val folder = pathArg(args, "folder")
        val rawName = McpArgs.requireString(args, "name", 120)
        val kind = ReportFormat.kind(McpArgs.requireString(args, "format", 20))
            ?: throw McpArgException("'format' must be one of markdown, csv, html")
        val title = McpArgs.optString(args, "title", 200)
        val content = rawString(args, "content", WsLimits.CONTENT_CHARS)
        if (rawName.contains('/')) throw McpArgException("'name' is a file name, not a path; put the folder in 'folder'")
        val base = rawName.removeSuffix("." + WsTextCodec.extension(rawName).takeIf { ReportFormat.kind(it) == kind }.orEmpty())
            .trimEnd('.').ifBlank { throw McpArgException("'name' is required") }

        val text = when (kind) {
            ReportFormat.Kind.MARKDOWN -> ReportFormat.markdown(title, content ?: throw McpArgException("'content' is required"))
            ReportFormat.Kind.HTML -> ReportFormat.html(title ?: base, content ?: throw McpArgException("'content' is required"))
            ReportFormat.Kind.CSV -> {
                val rows = if (args.has("rows") && !args.isNull("rows")) rows(args.get("rows")) else null
                when {
                    rows != null -> ReportFormat.csv(rows)
                    content != null -> content.trimEnd() + "\n"
                    else -> throw McpArgException("csv needs 'rows' or 'content'")
                }
            }
        }

        val existing = fs.stat(folder)
        if (existing != null && !existing.isDir) throw WsException("$folder is a file, not a folder")
        if (fs.stat(WsPath.parse(folder.segments.first())) == null) {
            throw WsException("'${folder.segments.first()}' is not a granted folder; call list_dir with no path to see them")
        }
        // Reports never replace a file: a taken name gets a numbered suffix.
        var path = folder.child("$base.${kind.extension}")
        var n = 2
        while (existing != null && fs.stat(path) != null) {
            if (n > 50) throw WsException("too many reports named $base in $folder; choose another name")
            path = folder.child("$base-$n.${kind.extension}")
            n++
        }
        return Plan(path, text, kind)
    }

    private fun rows(value: Any): List<List<String>> {
        val arr = value as? JSONArray ?: throw McpArgException("'rows' must be an array of arrays")
        if (arr.length() == 0) throw McpArgException("'rows' is empty")
        if (arr.length() > WsLimits.CSV_ROWS) throw McpArgException("'rows' has too many rows (max ${WsLimits.CSV_ROWS})")
        val out = ArrayList<List<String>>(arr.length())
        var chars = 0
        for (i in 0 until arr.length()) {
            val row = arr.opt(i) as? JSONArray ?: throw McpArgException("'rows' must be an array of arrays")
            if (row.length() > WsLimits.CSV_COLS) throw McpArgException("a row has too many cells (max ${WsLimits.CSV_COLS})")
            val cells = ArrayList<String>(row.length())
            for (j in 0 until row.length()) {
                val cell = when (val c = row.opt(j)) {
                    null, JSONObject.NULL -> ""
                    is String -> c
                    is Number, is Boolean -> c.toString()
                    else -> throw McpArgException("cells must be text, numbers or true/false")
                }
                chars += cell.length
                if (chars > WsLimits.CONTENT_CHARS) throw McpArgException("'rows' is too large")
                cells += cell
            }
            out += cells
        }
        return out
    }

    override suspend fun describe(args: JSONObject): String {
        val pl = plan(args)
        val shown = if (pl.kind == ReportFormat.Kind.HTML) "" else "\n" + head(pl.text.trimEnd('\n'), WsLimits.PREVIEW_HEAD_LINES)
        return "Create ${pl.kind.name.lowercase()} report ${pl.path} (${pl.text.length} characters)$shown"
    }

    override suspend fun run(args: JSONObject): String {
        val pl = plan(args)
        val name = fs.write(pl.path, pl.text.toByteArray(Charsets.UTF_8))
        return "Saved ${pl.kind.name.lowercase()} report ${pl.path.parent}/$name (${pl.text.length} characters)."
    }
}
