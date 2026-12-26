package ai.alal.desktop

import ai.alal.desktop.docs.DocumentText
import ai.alal.desktop.mail.MailReader
import ai.alal.desktop.nativelib.NativeLibs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** What the security audit of 0.10.1 found, so that it stays fixed. */
class HardeningTest {
    @Test
    fun `programs Alal starts never look for libraries in the folder it was opened in`() {
        val app = File("/opt/alal/lib")
        assertEquals("/opt/alal/lib", NativeLibs.searchPath("", app))
        assertEquals("/opt/alal/lib", NativeLibs.searchPath(":/opt/alal/lib", app))
        assertEquals("/usr/local/lib:/opt/alal/lib", NativeLibs.searchPath(".:/usr/local/lib::libs:", app))
    }

    @Test
    fun `the database driver runs its native code from the app and has none to unpack`() {
        val file = File(System.getProperty("org.sqlite.lib.path"), System.mapLibraryName("sqlitejdbc"))
        assertTrue(file.isFile)
        assertEquals(null, org.sqlite.SQLiteDataSource::class.java.getResource("/org/sqlite/native/Linux/x86_64/libsqlitejdbc.so"))
    }

    @Test(timeout = 20_000)
    fun `a mail made to keep the reader busy is read at once`() {
        val reader = MailReader()
        assertEquals("", reader.htmlToText("<script>".repeat(60_000)).trim())
        reader.htmlToText("<".repeat(500_000))
        reader.htmlToText("<br".repeat(150_000))
    }

    @Test(timeout = 20_000)
    fun `a Word file made to keep the reader busy is read at once`() {
        DocumentText.docxXmlToText("<w:tab".repeat(400_000))
        DocumentText.docxXmlToText("<".repeat(2_000_000))
    }

    @Test
    fun `text comes out of markup as before`() {
        val text = MailReader().htmlToText("<style>p{}</style><p>Hello&nbsp;<b>Ana</b></p><SCRIPT src=x>evil()</SCRIPT >1 &lt; 2<br/>end")
        assertEquals("Hello Ana 1 < 2 end", text.replace(Regex("\\s+"), " ").trim())
        assertFalse(text.contains("evil"))
        assertEquals("a\tb\nc\n<d>", DocumentText.docxXmlToText("<w:p><w:r><w:t>a</w:t><w:tab/><w:t>b</w:t><w:br w:type=\"x\"/>c</w:r></w:p><w:tabs>&lt;d&gt;</w:tabs>"))
    }
}
