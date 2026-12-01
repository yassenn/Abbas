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

/** Plain-text preview: markdown markers stripped, whitespace collapsed. */
fun summaryPreview(markdown: String): String =
    markdown.replace(Regex("(?m)^\\s*(?:[-*+•]|#{1,6}|\\d+\\.)\\s+"), "")
        .replace(Regex("[*_`>]"), "")
        .replace(Regex("\\s+"), " ")
        .trim()
