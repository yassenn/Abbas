package ai.alal.app.library

/** The kinds of thing the Library lists. */
enum class LibraryKind(val label: String) {
    ARTIFACT("Agent files"),
    IMAGE("Images"),
    DOCUMENT("Documents"),
    SKILL("Skills")
}

/**
 * One row of the Library. It points at something that already exists (a workspace file, a gallery
 * image, a database row); the Library keeps no copy of it. [ref] is the workspace path, gallery id
 * or row id, depending on [kind] and [source].
 */
data class LibraryItem(
    val kind: LibraryKind,
    val ref: String,
    val title: String,
    val detail: String,
    val date: Long,
    val projectId: Long? = null,
    /** Narrows a kind: "chat" or "project" for documents, "builtin" for skills that cannot be deleted. */
    val source: String = ""
) {
    val key: String get() = "${kind.name}:$source:$ref"
    val deletable: Boolean get() = !(kind == LibraryKind.SKILL && source == BUILT_IN)

    companion object {
        const val BUILT_IN = "builtin"
        const val FROM_CHAT = "chat"
        const val FROM_PROJECT = "project"
    }
}

/** What one agent task made, as read off its step log. */
data class TaskFiles(val taskId: Long, val goal: String, val date: Long, val paths: List<String>)

object LibraryIndex {
    private const val MAX_DETAIL = 80

    private fun short(text: String): String {
        val one = text.replace(Regex("\\s+"), " ").trim()
        return if (one.length <= MAX_DETAIL) one else one.take(MAX_DETAIL - 1).trimEnd() + "…"
    }

    private fun fileName(path: String): String = path.trim('/').substringAfterLast('/').ifEmpty { path }

    /**
     * Agent files, one row per path. A path written by several tasks is listed once, under the
     * newest task that wrote it.
     */
    fun artifacts(tasks: List<TaskFiles>, taskProject: Map<Long, Long>): List<LibraryItem> {
        val seen = HashSet<String>()
        val out = ArrayList<LibraryItem>()
        for (t in tasks.sortedByDescending { it.date }) {
            for (raw in t.paths) {
                val path = raw.trim('/')
                if (path.isEmpty() || !seen.add(path)) continue
                out += LibraryItem(
                    LibraryKind.ARTIFACT, path, fileName(path), short("$path · ${t.goal}"),
                    t.date, taskProject[t.taskId]
                )
            }
        }
        return out
    }

    fun image(id: String, createdAt: Long) =
        LibraryItem(LibraryKind.IMAGE, id, "Generated image", "Made on this phone", createdAt)

    fun chatDocument(id: Long, title: String, chatTitle: String?, addedAt: Long, projectId: Long?) = LibraryItem(
        LibraryKind.DOCUMENT, id.toString(), title.ifBlank { "Untitled document" },
        short(if (chatTitle.isNullOrBlank()) "Attached to a chat" else "Attached to chat: $chatTitle"),
        addedAt, projectId, LibraryItem.FROM_CHAT
    )

    fun projectFile(id: Long, name: String, projectName: String?, addedAt: Long, projectId: Long) = LibraryItem(
        LibraryKind.DOCUMENT, id.toString(), name.ifBlank { "Untitled file" },
        short(if (projectName.isNullOrBlank()) "Project file" else "Project file: $projectName"),
        addedAt, projectId, LibraryItem.FROM_PROJECT
    )

    fun skill(id: Long, name: String, description: String, builtIn: Boolean, enabled: Boolean, createdAt: Long) = LibraryItem(
        LibraryKind.SKILL, id.toString(), name,
        short(listOfNotNull(if (builtIn) "Built in" else null, if (enabled) null else "Off", description.ifBlank { null }).joinToString(" · ")),
        createdAt, null, if (builtIn) LibraryItem.BUILT_IN else ""
    )

    /**
     * [kind] null means every kind. [projectId] null means every project, [NO_PROJECT] means only
     * things that belong to none. Ties in date keep a steady order by title.
     */
    fun filter(items: List<LibraryItem>, kind: LibraryKind?, projectId: Long?, newestFirst: Boolean = true): List<LibraryItem> {
        val kept = items.filter { item ->
            (kind == null || item.kind == kind) &&
                when (projectId) {
                    null -> true
                    NO_PROJECT -> item.projectId == null
                    else -> item.projectId == projectId
                }
        }
        val byDate = compareBy<LibraryItem> { it.date }
        return kept.sortedWith((if (newestFirst) byDate.reversed() else byDate).thenBy { it.title.lowercase() }.thenBy { it.key })
    }

    fun counts(items: List<LibraryItem>): Map<LibraryKind, Int> = items.groupingBy { it.kind }.eachCount()

    const val NO_PROJECT = -1L
}
