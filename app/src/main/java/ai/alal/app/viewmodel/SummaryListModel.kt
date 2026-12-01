package ai.alal.app.viewmodel

import ai.alal.app.data.DigestEntity
import ai.alal.app.data.SummaryLinkEntity

/** Original = no parents, Joint = 2+ parents, Branch = exactly 1 parent. Derived from summary_links. */
enum class SummaryKind { ORIGINAL, JOINT, BRANCH }

/** [parentId] is the single parent of a Branch (the UI resolves its title). */
data class SummaryInfo(val kind: SummaryKind, val parentCount: Int, val parentId: Long? = null)

enum class SummaryFilter(val label: String) { ALL("All"), PINNED("Pinned"), JOINT("Joint"), BRANCHES("Branches") }

enum class SummarySort(val label: String) { NEWEST("Newest"), OLDEST("Oldest"), TITLE("Title A–Z") }

/** Title shown for a summary: its name, or [fallback] (the formatted date) when unnamed. */
fun summaryTitle(d: DigestEntity, fallback: (DigestEntity) -> String): String =
    d.title?.takeIf { it.isNotBlank() } ?: fallback(d)

fun kindFor(parentCount: Int): SummaryKind = when {
    parentCount >= 2 -> SummaryKind.JOINT
    parentCount == 1 -> SummaryKind.BRANCH
    else -> SummaryKind.ORIGINAL
}

/** Derives kind, parent count and (for branches) the parent id for every summary, in memory. */
fun deriveSummaryInfo(
    digests: List<DigestEntity>,
    links: List<SummaryLinkEntity>
): Map<Long, SummaryInfo> {
    val parentsByChild = links.groupBy({ it.childId }, { it.parentId })
    return digests.associate { d ->
        val parents = parentsByChild[d.id].orEmpty().distinct()
        val kind = kindFor(parents.size)
        d.id to SummaryInfo(kind, parents.size, if (kind == SummaryKind.BRANCH) parents.first() else null)
    }
}

/** Search (title + text, case-insensitive), then filter, then sort. Pinned grouping is done by the UI. */
fun applySummaryQuery(
    digests: List<DigestEntity>,
    info: Map<Long, SummaryInfo>,
    query: String,
    filter: SummaryFilter,
    sort: SummarySort,
    titleOf: (DigestEntity) -> String
): List<DigestEntity> {
    val q = query.trim()
    val matched = digests.filter { d ->
        val kind = info[d.id]?.kind ?: SummaryKind.ORIGINAL
        val passesFilter = when (filter) {
            SummaryFilter.ALL -> true
            SummaryFilter.PINNED -> d.pinned
            SummaryFilter.JOINT -> kind == SummaryKind.JOINT
            SummaryFilter.BRANCHES -> kind == SummaryKind.BRANCH
        }
        passesFilter && (q.isEmpty() ||
            titleOf(d).contains(q, ignoreCase = true) || d.summary.contains(q, ignoreCase = true))
    }
    return when (sort) {
        SummarySort.NEWEST -> matched.sortedByDescending { it.createdAt }
        SummarySort.OLDEST -> matched.sortedBy { it.createdAt }
        SummarySort.TITLE -> matched.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { titleOf(it) })
    }
}

// ── Lineage (parents / branches), pure so it can be unit-tested ──

/** One row of the flattened branch tree: a summary at [depth] (1 = direct child), or a "+N more" marker. */
sealed interface BranchRow {
    data class Node(val id: Long, val depth: Int) : BranchRow
    data class More(val count: Int, val depth: Int) : BranchRow
}

const val MAX_BRANCH_DEPTH = 3

/** Ids [id] was made from (its parents), without duplicates. */
fun parentIdsOf(id: Long, links: List<SummaryLinkEntity>): List<Long> =
    links.filter { it.childId == id }.map { it.parentId }.distinct()

/**
 * Children of [rootId], then their children, depth-first, down to [maxDepth] levels. Anything deeper
 * collapses into a "+N more" row. A summary already on the current path (a cycle) is never followed.
 */
fun buildBranchRows(rootId: Long, links: List<SummaryLinkEntity>, maxDepth: Int = MAX_BRANCH_DEPTH): List<BranchRow> {
    val children = links.groupBy({ it.parentId }, { it.childId }).mapValues { (_, v) -> v.distinct().sorted() }
    val rows = mutableListOf<BranchRow>()

    fun hiddenBelow(id: Long, path: Set<Long>): Int {
        val seen = mutableSetOf<Long>()
        fun visit(n: Long, p: Set<Long>) {
            for (c in children[n].orEmpty()) if (c !in p && seen.add(c)) visit(c, p + c)
        }
        visit(id, path)
        return seen.size
    }

    fun walk(id: Long, depth: Int, path: Set<Long>) {
        for (child in children[id].orEmpty()) {
            if (child in path) continue
            rows += BranchRow.Node(child, depth)
            val next = path + child
            if (depth < maxDepth) walk(child, depth + 1, next)
            else hiddenBelow(child, next).takeIf { it > 0 }?.let { rows += BranchRow.More(it, depth + 1) }
        }
    }
    walk(rootId, 1, setOf(rootId))
    return rows
}

/** Other summaries a user can join with [selfId], filtered by search (title + text), newest first. */
fun joinCandidates(
    digests: List<DigestEntity>, selfId: Long, query: String, titleOf: (DigestEntity) -> String
): List<DigestEntity> =
    applySummaryQuery(digests.filter { it.id != selfId }, emptyMap(), query, SummaryFilter.ALL, SummarySort.NEWEST, titleOf)

/** Badge text: "Original", "Joint · from N" or "Branch · of <parent title>". */
fun summaryBadge(info: SummaryInfo?, parentTitle: String?): String = when (info?.kind ?: SummaryKind.ORIGINAL) {
    SummaryKind.ORIGINAL -> "Original"
    SummaryKind.JOINT -> "Joint · from ${info?.parentCount ?: 0}"
    SummaryKind.BRANCH -> "Branch · of ${parentTitle ?: "deleted summary"}"
}

/** Plain-text preview: markdown markers stripped, whitespace collapsed. */
fun summaryPreview(markdown: String): String =
    markdown.replace(Regex("(?m)^\\s*(?:[-*+•]|#{1,6}|\\d+\\.)\\s+"), "")
        .replace(Regex("[*_`>]"), "")
        .replace(Regex("\\s+"), " ")
        .trim()
