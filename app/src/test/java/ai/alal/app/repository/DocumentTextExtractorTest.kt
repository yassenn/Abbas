package ai.alal.app.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Pure-logic tests for the DOCX text extraction helper (no Android deps). */
class DocumentTextExtractorTest {

    @Test
    fun `paragraphs become newlines and tags are stripped`() {
        val xml = "<w:body><w:p><w:r><w:t>Hello</w:t></w:r></w:p>" +
            "<w:p><w:r><w:t>World</w:t></w:r></w:p></w:body>"
        assertEquals("Hello\nWorld", DocumentTextExtractor.docxXmlToText(xml))
    }

    @Test
    fun `tabs and breaks are preserved`() {
        val xml = "<w:p><w:r><w:t>A</w:t></w:r><w:tab/><w:r><w:t>B</w:t></w:r><w:br/></w:p>"
        assertEquals("A\tB", DocumentTextExtractor.docxXmlToText(xml))
    }

    @Test
    fun `entities are decoded`() {
        val xml = "<w:p><w:r><w:t>a &amp; b &lt;x&gt;</w:t></w:r></w:p>"
        assertEquals("a & b <x>", DocumentTextExtractor.docxXmlToText(xml))
    }

    @Test
    fun `output never contains markup`() {
        val xml = "<w:p><w:r><w:t>keep</w:t></w:r></w:p>"
        assertFalse(DocumentTextExtractor.docxXmlToText(xml).contains("<"))
    }

    @Test
    fun `numeric entities are decoded and nothing is decoded twice`() {
        fun text(s: String) = DocumentTextExtractor.docxXmlToText("<w:p><w:t>$s</w:t></w:p>")
        assertEquals("caf\u00E9 \u2019 \uD83D\uDE00", text("caf&#233; &#x2019; &#x1F600;"))
        assertEquals("\"a\" 'b'", text("&quot;a&quot; &apos;b&apos;"))
        // The author typed "&lt;b&gt;" in the document.
        assertEquals("&lt;b&gt; &#65;", text("&amp;lt;b&amp;gt; &amp;#65;"))
        assertEquals("&#0; &#xD800; &#9999999;", text("&#0; &#xD800; &#9999999;"))
    }
}
