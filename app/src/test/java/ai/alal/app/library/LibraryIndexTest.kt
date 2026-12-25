package ai.alal.app.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryIndexTest {
    private val tasks = listOf(
        TaskFiles(1, "Write the trip report", 100, listOf("Docs/report.md", "/Docs/notes.txt/")),
        TaskFiles(2, "Redo the report", 200, listOf("Docs/report.md", "")),
    )

    @Test
    fun aFileWrittenTwiceIsListedOnceUnderTheNewestTask() {
        val items = LibraryIndex.artifacts(tasks, mapOf(2L to 7L))
        assertEquals(listOf("Docs/report.md", "Docs/notes.txt"), items.map { it.ref })
        val report = items.first()
        assertEquals("report.md", report.title)
        assertEquals(200L, report.date)
        assertEquals(7L, report.projectId)
        assertTrue(report.detail.contains("Redo the report"))
        assertEquals(null, items[1].projectId)
    }

    @Test
    fun longDetailIsCutToOneShortLine() {
        val item = LibraryIndex.artifacts(listOf(TaskFiles(1, "word ".repeat(60) + "\nmore", 1, listOf("a.txt"))), emptyMap()).single()
        assertTrue(item.detail.length <= 80)
        assertFalse(item.detail.contains('\n'))
    }

    private val all = listOf(
        LibraryIndex.image("img1", 300),
        LibraryIndex.chatDocument(4, "Lease.pdf", "Flat hunt", 250, 7),
        LibraryIndex.projectFile(4, "Brief.txt", "Move", 150, 7),
        LibraryIndex.skill(1, "Draft a report", "Writes a report", builtIn = true, enabled = true, createdAt = 10),
        LibraryIndex.skill(2, "My skill", "", builtIn = false, enabled = false, createdAt = 20),
    ) + LibraryIndex.artifacts(tasks, mapOf(2L to 7L))

    @Test
    fun keysAreUniqueEvenWhenRowIdsCollide() {
        assertEquals(all.size, all.map { it.key }.toSet().size)
    }

    @Test
    fun filtersByKindAndProjectAndSortsByDate() {
        assertEquals(all.size, LibraryIndex.filter(all, null, null).size)
        assertEquals(listOf("Lease.pdf", "Brief.txt"), LibraryIndex.filter(all, LibraryKind.DOCUMENT, null).map { it.title })
        assertEquals(listOf("Brief.txt", "Lease.pdf"), LibraryIndex.filter(all, LibraryKind.DOCUMENT, null, newestFirst = false).map { it.title })
        assertEquals(listOf("Lease.pdf", "report.md", "Brief.txt"), LibraryIndex.filter(all, null, 7).map { it.title })
        assertEquals(
            listOf("Generated image", "notes.txt", "My skill", "Draft a report"),
            LibraryIndex.filter(all, null, LibraryIndex.NO_PROJECT).map { it.title }
        )
        assertTrue(LibraryIndex.filter(all, LibraryKind.IMAGE, 7).isEmpty())
    }

    @Test
    fun builtInSkillsCannotBeDeletedAndCountsAddUp() {
        val skills = LibraryIndex.filter(all, LibraryKind.SKILL, null)
        assertEquals(listOf(true, false), skills.map { it.deletable })
        assertTrue(skills.first().detail.startsWith("Off"))
        assertTrue(skills.last().detail.startsWith("Built in"))
        assertEquals(mapOf(LibraryKind.IMAGE to 1, LibraryKind.DOCUMENT to 2, LibraryKind.SKILL to 2, LibraryKind.ARTIFACT to 2), LibraryIndex.counts(all))
    }
}
