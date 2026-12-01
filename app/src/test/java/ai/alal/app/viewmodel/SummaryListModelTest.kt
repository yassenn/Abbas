package ai.alal.app.viewmodel

import ai.alal.app.data.DigestEntity
import ai.alal.app.data.SummaryLinkEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SummaryListModelTest {
    private fun d(id: Long, title: String?, text: String = "text $id", at: Long = id * 1000, pinned: Boolean = false) =
        DigestEntity(id = id, createdAt = at, periodStart = 0, periodEnd = 0, itemCount = 1, summary = text, title = title, pinned = pinned)

    private val titleOf: (DigestEntity) -> String = { it.title ?: "stamp-${it.id}" }

    // 1 original, 2 original, 3 branch of 1, 4 joint of 1+2, 5 original (pinned)
    private val digests = listOf(
        d(1, "Zebra notes", "groceries and errands"),
        d(2, "apple day", "meeting with Sam"),
        d(3, "Branch one", "short"),
        d(4, "Joint one", "combined"),
        d(5, null, "pinned text", pinned = true)
    )
    private val links = listOf(
        SummaryLinkEntity(3, 1), SummaryLinkEntity(4, 1), SummaryLinkEntity(4, 2)
    )
    private val info = deriveSummaryInfo(digests, links)

    private fun query(q: String = "", f: SummaryFilter = SummaryFilter.ALL, s: SummarySort = SummarySort.NEWEST) =
        applySummaryQuery(digests, info, q, f, s, titleOf).map { it.id }

    @Test fun kindOriginalHasNoParents() {
        assertEquals(SummaryKind.ORIGINAL, info[1]!!.kind)
        assertEquals(0, info[1]!!.parentCount)
        assertNull(info[1]!!.parentId)
    }

    @Test fun kindBranchHasExactlyOneParent() {
        assertEquals(SummaryKind.BRANCH, info[3]!!.kind)
        assertEquals(1, info[3]!!.parentCount)
        assertEquals(1L, info[3]!!.parentId)
    }

    @Test fun kindJointHasTwoOrMoreParents() {
        assertEquals(SummaryKind.JOINT, info[4]!!.kind)
        assertEquals(2, info[4]!!.parentCount)
        assertNull(info[4]!!.parentId)
    }

    @Test fun duplicateLinksCountOnce() {
        val i = deriveSummaryInfo(digests, links + SummaryLinkEntity(3, 1))
        assertEquals(SummaryKind.BRANCH, i[3]!!.kind)
    }

    @Test fun searchMatchesTitleCaseInsensitive() = assertEquals(listOf(2L), query("APPLE"))

    @Test fun searchMatchesText() = assertEquals(listOf(1L), query("errands"))

    @Test fun searchMatchesFallbackTitle() = assertEquals(listOf(5L), query("stamp-5"))

    @Test fun searchWithNoMatchIsEmpty() = assertEquals(emptyList<Long>(), query("nothing here"))

    @Test fun blankSearchKeepsAll() = assertEquals(5, query("   ").size)

    @Test fun filterAll() = assertEquals(setOf(1L, 2L, 3L, 4L, 5L), query().toSet())

    @Test fun filterPinned() = assertEquals(listOf(5L), query(f = SummaryFilter.PINNED))

    @Test fun filterJoint() = assertEquals(listOf(4L), query(f = SummaryFilter.JOINT))

    @Test fun filterBranches() = assertEquals(listOf(3L), query(f = SummaryFilter.BRANCHES))

    @Test fun filterAndSearchCombine() = assertEquals(emptyList<Long>(), query("apple", SummaryFilter.JOINT))

    @Test fun sortNewest() = assertEquals(listOf(5L, 4L, 3L, 2L, 1L), query(s = SummarySort.NEWEST))

    @Test fun sortOldest() = assertEquals(listOf(1L, 2L, 3L, 4L, 5L), query(s = SummarySort.OLDEST))

    @Test fun sortTitleIgnoresCase() = assertEquals(listOf(2L, 3L, 4L, 5L, 1L), query(s = SummarySort.TITLE))

    @Test fun previewStripsMarkdown() =
        assertEquals("First point x second", summaryPreview("- First point **x**\n- second"))
}
