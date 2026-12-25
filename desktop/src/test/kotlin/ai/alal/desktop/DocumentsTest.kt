package ai.alal.desktop

import ai.alal.desktop.data.AlalDatabase
import ai.alal.desktop.docs.DocumentException
import ai.alal.desktop.docs.DocumentImport
import ai.alal.desktop.docs.DocumentSearch
import ai.alal.desktop.docs.DocumentText
import kotlinx.coroutines.runBlocking
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Reading text out of files, keeping it encrypted, and finding the right part again. */
class DocumentsTest {
    private val dir = tempDir()

    private fun refused(file: File): String = try {
        DocumentText.extract(file)
        fail("${file.name} should have been refused")
        ""
    } catch (e: DocumentException) {
        e.message.orEmpty()
    }

    private fun pdf(name: String, vararg lines: String) = File(dir, name).also { file ->
        PDDocument().use { document ->
            val page = PDPage()
            document.addPage(page)
            PDPageContentStream(document, page).use { content ->
                content.beginText()
                content.setFont(PDType1Font(Standard14Fonts.FontName.HELVETICA), 12f)
                content.newLineAtOffset(72f, 700f)
                lines.forEach { line -> content.showText(line); content.newLineAtOffset(0f, -18f) }
                content.endText()
            }
            document.save(file)
        }
    }

    private fun docx(name: String, xml: String) = File(dir, name).also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("[Content_Types].xml")); zip.write("<Types/>".toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry("word/document.xml")); zip.write(xml.toByteArray()); zip.closeEntry()
        }
    }

    @Test
    fun `plain text is read as it is`() {
        val file = File(dir, "notes.txt").apply { writeText("\uFEFFFirst line\nSecond line with ünïcode\n") }
        assertEquals("First line\nSecond line with ünïcode", DocumentText.extract(file))
    }

    @Test
    fun `markdown is read as text`() {
        val file = File(dir, "plan.md").apply { writeText("# Plan\n\n- water the plants\n- fix the door\n") }
        assertEquals("# Plan\n\n- water the plants\n- fix the door", DocumentText.extract(file))
    }

    @Test
    fun `text is read out of a PDF`() {
        val text = DocumentText.extract(pdf("report.pdf", "Quarterly report", "The harbour crane lifted 412 containers."))
        assertTrue(text.contains("Quarterly report"))
        assertTrue(text.contains("The harbour crane lifted 412 containers."))
    }

    @Test
    fun `text is read out of a Word document`() {
        val xml = "<w:document><w:body>" +
            "<w:p><w:r><w:t>Meeting notes</w:t></w:r></w:p>" +
            "<w:p><w:r><w:t>Tea &amp; coffee</w:t><w:tab/><w:t>at 10</w:t><w:br/><w:t>Room &lt;B&gt;</w:t></w:r></w:p>" +
            "</w:body></w:document>"
        assertEquals("Meeting notes\nTea & coffee\tat 10\nRoom <B>", DocumentText.extract(docx("notes.docx", xml)))
    }

    @Test
    fun `files without readable text are refused with a reason`() {
        assertTrue(refused(File(dir, "empty.txt").apply { writeText("  \n ") }).contains("No readable text"))
        assertTrue(refused(File(dir, "old.doc").apply { writeText("x") }).contains(".docx or PDF"))
        assertTrue(refused(File(dir, "photo.jpg").apply { writeBytes(byteArrayOf(1, 0, 2, 0, 3)) }).contains("not a kind of file"))
        assertTrue(refused(File(dir, "broken.pdf").apply { writeText("this is not a pdf") }).contains("could not be read as a PDF"))
        assertTrue(refused(File(dir, "broken.docx").apply { writeText("this is not a zip") }).contains("Word document"))
        assertTrue(refused(File(dir, "missing.txt")).contains("could not be read"))
    }

    @Test
    fun `a document and its chunks are stored encrypted, listed, renamed and deleted`() = runBlocking {
        val marker = "PLAINTEXTMARKER" + "QZX"
        val body = (1..400).joinToString(" ") { "word$it" } + " $marker " + (1..200).joinToString(" ") { "tail$it" }
        val source = File(dir, "long.txt").apply { writeText(body) }
        val dbFile = File(dir, "docs.db")
        val key = randomKey()
        AlalDatabase.open(dbFile, key).use { db ->
            val id = DocumentImport.add(db.knowledge, source, now = 5L)
            val listed = db.knowledge.documents().single()
            assertEquals("long.txt", listed.title)
            assertEquals(5L, listed.addedAt)
            assertTrue("a long text is cut into several chunks", listed.chunkCount > 1)
            val chunks = db.knowledge.getChunksForDocOnce(id)
            assertEquals(listed.chunkCount, chunks.size)
            assertEquals(chunks.indices.toList(), chunks.map { it.ordinal })
            assertTrue(chunks.any { marker in it.text })

            db.knowledge.rename(id, "Long text")
            assertEquals("Long text", db.knowledge.getDocument(id)?.title)
        }
        // Nothing of the text, the file name or the title is readable in the file on disk.
        val onDisk = String(dbFile.readBytes(), Charsets.ISO_8859_1)
        assertFalse(onDisk.contains(marker))
        assertFalse(onDisk.contains("word17"))
        assertFalse(onDisk.contains("long.txt"))
        assertFalse(onDisk.contains("SQLite format 3"))
        assertEquals(listOf(dbFile.name), dir.listFiles { f -> f.name.startsWith("docs.db") }!!.map { it.name })

        // Still there after a restart, and deleting the document removes its chunks.
        AlalDatabase.open(dbFile, key).use { db ->
            val id = db.knowledge.documents().single().id
            assertTrue(db.knowledge.allChunks().isNotEmpty())
            db.knowledge.deleteDocumentById(id)
            assertTrue(db.knowledge.documents().isEmpty())
            assertTrue(db.knowledge.allChunks().isEmpty())
        }
    }

    @Test
    fun `search returns the chunk that answers the question, with its document's name`() = runBlocking {
        fun filler(topic: String) = (1..60).joinToString(" ") { "The $topic section number $it describes ordinary $topic matters in general terms." }
        val garden = File(dir, "garden.txt").apply {
            writeText(filler("garden") + " The greenhouse heater must be serviced every October by a certified technician. " + filler("orchard"))
        }
        val boat = File(dir, "boat.txt").apply { writeText(filler("boat") + " The anchor chain is forty metres long. " + filler("sail")) }
        AlalDatabase.open(File(dir, "search.db"), randomKey()).use { db ->
            DocumentImport.add(db.knowledge, garden, 1L)
            DocumentImport.add(db.knowledge, boat, 2L)
            val search = DocumentSearch(db.knowledge)

            val heater = search.search("When must the greenhouse heater be serviced?", topK = 2)
            assertTrue(heater.isNotEmpty())
            assertTrue(heater.any { it.title == "garden.txt" && "serviced every October" in it.text })
            assertTrue(heater.none { it.title == "boat.txt" })

            val anchor = search.search("How long is the anchor chain?", topK = 1).single()
            assertEquals("boat.txt", anchor.title)
            assertTrue("forty metres" in anchor.text)

            assertTrue(search.search("   ", topK = 3).isEmpty())
        }
    }
}
