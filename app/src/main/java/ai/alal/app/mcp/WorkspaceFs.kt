package ai.alal.app.mcp

/**
 * Workspace model for the agent's file tools: the user grants folders, and every path the
 * model uses is "<granted folder name>/<sub path>". Nothing here touches Android, the network
 * or a log; the Storage Access Framework implementation lives in the repository layer.
 */

/** A failure that is safe to show to the model and the user (never carries file content). */
class WsException(message: String) : Exception(message)

data class WsEntry(val name: String, val isDir: Boolean, val size: Long, val modified: Long)

data class WsText(
    val text: String,
    val truncated: Boolean,
    /** True when some bytes were not UTF-8: writing [text] back would destroy them. */
    val lossy: Boolean = false,
    /** True when the file starts with a byte order mark, which [text] leaves out. */
    val bom: Boolean = false
)

/**
 * A validated workspace path. Segments can never be empty, "." or "..", so a path cannot
 * climb out of the granted folder it starts in. The empty path is the list of granted folders.
 */
class WsPath private constructor(val segments: List<String>) {
    val isTop: Boolean get() = segments.isEmpty()
    /** A granted folder itself (it can be listed, never renamed, moved or deleted). */
    val isRoot: Boolean get() = segments.size == 1
    val name: String get() = segments.last()
    val parent: WsPath get() = WsPath(segments.dropLast(1))
    val depth: Int get() = segments.size

    fun child(name: String): WsPath = WsPath(segments + checkSegment(name))

    /** For names that come from the file system: null when the name is not addressable. */
    fun childOrNull(name: String): WsPath? = if (segmentProblem(name) == null) WsPath(segments + name) else null

    override fun toString(): String = segments.joinToString("/")
    override fun equals(other: Any?): Boolean = other is WsPath && other.segments == segments
    override fun hashCode(): Int = segments.hashCode()

    companion object {
        const val MAX_PATH_CHARS = 500
        private const val MAX_SEGMENT_CHARS = 200
        private const val MAX_DEPTH = 16

        /** Null, blank or "/" is the top level. Throws [McpArgException] for anything unsafe. */
        fun parse(raw: String?): WsPath {
            val t = raw?.trim().orEmpty()
            if (t.length > MAX_PATH_CHARS) throw McpArgException("path is too long")
            if (t.contains('\\')) throw McpArgException("use '/' to separate folders in a path")
            val parts = t.trim('/').split('/').filter { it.isNotEmpty() }
            if (parts.size > MAX_DEPTH) throw McpArgException("path is too deep")
            return WsPath(parts.map { checkSegment(it) })
        }

        private fun checkSegment(s: String): String {
            segmentProblem(s)?.let { throw McpArgException(it) }
            return s
        }

        private fun segmentProblem(s: String): String? = when {
            s.isEmpty() || s.isBlank() -> "a path segment is empty"
            s == "." || s == ".." -> "'.' and '..' are not allowed in a path"
            s.length > MAX_SEGMENT_CHARS -> "a file or folder name is too long"
            s.any { it == '/' || it == '\\' || it.code < 0x20 || it.code == 0x7f } -> "a file or folder name has an invalid character"
            s != s.trim() -> "a file or folder name must not start or end with a space"
            else -> null
        }
    }
}

/**
 * File access limited to the folders the user granted. Implementations resolve a path only by
 * walking down from a granted folder, one child name at a time.
 */
interface WorkspaceFs {
    /** Names of the granted folders; each is the first segment of every valid path. */
    suspend fun roots(): List<String>

    /** Null when nothing exists at [path]. */
    suspend fun stat(path: WsPath): WsEntry?

    suspend fun list(path: WsPath): List<WsEntry>

    /** Text of a file (PDF and .docx are extracted), cut to roughly [maxBytes]. Throws for binary files. */
    suspend fun readText(path: WsPath, maxBytes: Int): WsText

    /** Creates or replaces a file, creating missing parent folders. Returns the name actually used. */
    suspend fun write(path: WsPath, bytes: ByteArray): String

    /** Moves and/or renames. The destination must not exist; its parent folder must. */
    suspend fun move(from: WsPath, to: WsPath)

    /** Deletes a file, or a folder with everything in it. */
    suspend fun delete(path: WsPath)
}

object WsTextCodec {
    /** UTF-8 text, or a [WsException] when the bytes look binary. */
    fun decode(bytes: ByteArray, truncated: Boolean): WsText {
        val probe = minOf(bytes.size, 4096)
        for (i in 0 until probe) if (bytes[i].toInt() == 0) throw WsException("this is a binary file, not text")
        var text = String(bytes, Charsets.UTF_8)
        val lossy = !truncated && !text.toByteArray(Charsets.UTF_8).contentEquals(bytes)
        val bom = text.startsWith('\uFEFF')
        if (bom) text = text.substring(1)
        // A cut in the middle of a multi-byte character decodes to one replacement char.
        if (truncated && text.endsWith('�')) text = text.dropLast(1)
        return WsText(text, truncated, lossy, bom)
    }

    /** The bytes of a changed file, with the byte order mark it had before. */
    fun encode(text: String, bom: Boolean): ByteArray =
        (if (bom) "\uFEFF$text" else text).toByteArray(Charsets.UTF_8)

    private val TEXT_EXTENSIONS = setOf(
        "txt", "md", "markdown", "csv", "tsv", "json", "jsonl", "xml", "html", "htm", "yaml", "yml", "toml", "ini",
        "cfg", "conf", "log", "kt", "kts", "java", "py", "js", "ts", "tsx", "jsx", "c", "h", "cpp", "hpp", "cc", "cs",
        "rs", "go", "rb", "php", "sh", "bat", "sql", "css", "scss", "gradle", "properties", "swift", "dart", "lua",
        "tex", "srt", "vtt", "rst", "org", "env", "gitignore"
    )

    fun extension(name: String): String = name.substringAfterLast('.', "").lowercase()

    /** Plain-text file types that are cheap to grep (documents needing extraction are excluded). */
    fun isTextName(name: String): Boolean = extension(name) in TEXT_EXTENSIONS
}

/** Line diff for approval prompts: "+ " added, "- " removed, "  " context, "@@" hunk markers. */
object TextDiff {
    private const val MAX_CELLS = 250_000
    private const val MAX_LINE = 200

    fun unified(old: String, new: String, context: Int = 2, maxLines: Int = 80): String {
        if (old == new) return "(no changes)"
        val a = old.split('\n').map { it.trimEnd('\r') }
        val b = new.split('\n').map { it.trimEnd('\r') }
        var p = 0
        while (p < a.size && p < b.size && a[p] == b[p]) p++
        var s = 0
        while (s < a.size - p && s < b.size - p && a[a.size - 1 - s] == b[b.size - 1 - s]) s++
        if (p == a.size && p == b.size) return "(only line endings change)"

        val ops = ArrayList<Pair<Char, String>>()
        val lead = minOf(context, p)
        for (i in p - lead until p) ops += ' ' to a[i]
        middle(a.subList(p, a.size - s), b.subList(p, b.size - s), ops)
        for (i in 0 until minOf(context, s)) ops += ' ' to a[a.size - s + i]
        // The empty "line" after a final newline is not worth a row.
        if (ops.isNotEmpty() && ops.last().first == ' ' && ops.last().second.isEmpty()) ops.removeAt(ops.size - 1)

        val out = ArrayList<String>()
        out += "@@ line ${p - lead + 1} @@"
        var i = 0
        while (i < ops.size) {
            if (ops[i].first != ' ') {
                out += "${ops[i].first} ${clip(ops[i].second)}"
                i++
                continue
            }
            var j = i
            while (j < ops.size && ops[j].first == ' ') j++
            val run = j - i
            val interior = i > 0 && j < ops.size
            if (interior && run > 2 * context + 1) {
                for (k in i until i + context) out += "  ${clip(ops[k].second)}"
                out += "@@ ${run - 2 * context} unchanged lines @@"
                for (k in j - context until j) out += "  ${clip(ops[k].second)}"
            } else {
                for (k in i until j) out += "  ${clip(ops[k].second)}"
            }
            i = j
        }
        if (out.size <= maxLines) return out.joinToString("\n")
        return out.take(maxLines).joinToString("\n") + "\n@@ ${out.size - maxLines} more diff lines not shown @@"
    }

    private fun middle(a: List<String>, b: List<String>, ops: MutableList<Pair<Char, String>>) {
        val n = a.size
        val m = b.size
        if (n == 0 || m == 0 || n.toLong() * m > MAX_CELLS) {
            a.forEach { ops += '-' to it }
            b.forEach { ops += '+' to it }
            return
        }
        // Longest common subsequence, filled from the end so the walk below runs forward.
        val w = m + 1
        val lcs = IntArray((n + 1) * w)
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                lcs[i * w + j] = if (a[i] == b[j]) lcs[(i + 1) * w + j + 1] + 1
                else maxOf(lcs[(i + 1) * w + j], lcs[i * w + j + 1])
            }
        }
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                a[i] == b[j] -> { ops += ' ' to a[i]; i++; j++ }
                lcs[(i + 1) * w + j] >= lcs[i * w + j + 1] -> { ops += '-' to a[i]; i++ }
                else -> { ops += '+' to b[j]; j++ }
            }
        }
        while (i < n) ops += '-' to a[i++]
        while (j < m) ops += '+' to b[j++]
    }

    private fun clip(line: String): String = if (line.length <= MAX_LINE) line else line.substring(0, MAX_LINE) + "…"
}

/** Builders for the report files the agent can generate. Pure text in, text out. */
object ReportFormat {
    enum class Kind(val extension: String) { MARKDOWN("md"), CSV("csv"), HTML("html") }

    fun kind(raw: String): Kind? = when (raw.lowercase()) {
        "markdown", "md" -> Kind.MARKDOWN
        "csv" -> Kind.CSV
        "html", "htm" -> Kind.HTML
        else -> null
    }

    fun markdown(title: String?, content: String): String {
        val body = content.trim()
        if (title.isNullOrBlank() || body.startsWith("# ")) return body + "\n"
        return "# ${title.trim()}\n\n$body\n"
    }

    fun csv(rows: List<List<String>>): String = rows.joinToString("") { row -> row.joinToString(",") { csvCell(it) } + "\n" }

    private fun csvCell(raw: String): String {
        var v = raw
        // A spreadsheet would run a cell starting with these as a formula; a leading quote makes it text.
        val formula = v.isNotEmpty() && (v[0] == '=' || v[0] == '+' || v[0] == '@' || v[0] == '\t' || v[0] == '\r' ||
            (v[0] == '-' && v.toDoubleOrNull() == null))
        if (formula) v = "'$v"
        val quote = v.any { it == ',' || it == '"' || it == '\n' || it == '\r' } || v != v.trim()
        return if (quote) "\"" + v.replace("\"", "\"\"") + "\"" else v
    }

    /**
     * A self-contained page from Markdown-like text (headings, lists, tables, paragraphs, bold,
     * inline code). All text is escaped, there is no script, and the content policy blocks every
     * network load, so opening the report never contacts anything.
     */
    fun html(title: String, content: String): String {
        val sb = StringBuilder()
        sb.append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n")
        sb.append("<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; style-src 'unsafe-inline'\">\n")
        sb.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n")
        sb.append("<title>").append(escape(title)).append("</title>\n<style>\n").append(CSS).append("</style>\n</head>\n<body>\n")
        sb.append("<h1>").append(inline(title)).append("</h1>\n")

        var block = ""          // "", "p", "ul", "ol", "table"
        var tableRows = 0
        fun close() {
            when (block) {
                "p" -> sb.append("</p>\n")
                "ul" -> sb.append("</ul>\n")
                "ol" -> sb.append("</ol>\n")
                "table" -> sb.append("</table>\n")
            }
            block = ""
        }
        fun open(kind: String) {
            if (block == kind) return
            close()
            block = kind
            if (kind == "table") tableRows = 0
            sb.append(if (kind == "p") "<p>" else "<$kind>\n")
        }

        for (raw in content.split('\n')) {
            val line = raw.trimEnd('\r').trim()
            val heading = HEADING.matchEntire(line)
            val bullet = BULLET.matchEntire(line)
            val numbered = NUMBERED.matchEntire(line)
            when {
                line.isEmpty() -> close()
                heading != null -> {
                    close()
                    val level = minOf(heading.groupValues[1].length + 1, 4)
                    sb.append("<h$level>").append(inline(heading.groupValues[2])).append("</h$level>\n")
                }
                bullet != null -> { open("ul"); sb.append("<li>").append(inline(bullet.groupValues[1])).append("</li>\n") }
                numbered != null -> { open("ol"); sb.append("<li>").append(inline(numbered.groupValues[1])).append("</li>\n") }
                line.startsWith("|") -> {
                    val cells = line.trim('|').split('|').map { it.trim() }
                    if (cells.all { c -> c.isNotEmpty() && c.all { it == '-' || it == ':' } }) continue
                    open("table")
                    val tag = if (tableRows == 0) "th" else "td"
                    sb.append("<tr>")
                    for (c in cells) sb.append("<$tag>").append(inline(c)).append("</$tag>")
                    sb.append("</tr>\n")
                    tableRows++
                }
                else -> {
                    if (block == "p") sb.append("<br>\n") else open("p")
                    sb.append(inline(line))
                }
            }
        }
        close()
        sb.append("</body>\n</html>\n")
        return sb.toString()
    }

    fun escape(text: String): String {
        val sb = StringBuilder(text.length + 16)
        for (c in text) {
            when (c) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&#39;")
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    /** Escapes first, so the only tags in the result are the ones added here. */
    private fun inline(text: String): String =
        CODE.replace(BOLD.replace(escape(text), "<strong>$1</strong>"), "<code>$1</code>")

    private val HEADING = Regex("^(#{1,3})\\s+(.+)$")
    private val BULLET = Regex("^[-*]\\s+(.+)$")
    private val NUMBERED = Regex("^\\d{1,3}[.)]\\s+(.+)$")
    private val BOLD = Regex("\\*\\*([^*]+)\\*\\*")
    private val CODE = Regex("`([^`]+)`")

    private const val CSS =
        "body{font-family:system-ui,sans-serif;line-height:1.5;max-width:46rem;margin:2rem auto;padding:0 1rem;color:#1c1c1e;background:#fff}\n" +
            "h1,h2,h3,h4{line-height:1.25}\n" +
            "table{border-collapse:collapse;width:100%;margin:1rem 0}\n" +
            "th,td{border:1px solid #d0d0d8;padding:.4rem .6rem;text-align:left;vertical-align:top}\n" +
            "th{background:#f0f0fa}\n" +
            "code{font-family:ui-monospace,monospace;background:#f4f4f4;padding:0 .25rem;border-radius:3px}\n" +
            "@media (prefers-color-scheme:dark){body{color:#e6e6ea;background:#121212}th{background:#2c2c30}" +
            "th,td{border-color:#3a3a40}code{background:#1c1c1e}}\n"
}
