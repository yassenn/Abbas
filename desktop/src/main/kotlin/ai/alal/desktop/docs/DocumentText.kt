package ai.alal.desktop.docs

import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException
import org.apache.pdfbox.text.PDFTextStripper
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipFile

/** A file could not be turned into text. The message is written for the person. */
class DocumentException(message: String) : Exception(message)

/**
 * Reads the text out of a file, on this computer: PDF (Apache PDFBox, the JVM library the
 * Android app's extractor is a port of), Word .docx, plain text and Markdown.
 * The text is returned, never logged.
 */
object DocumentText {
    /** Larger files are refused, also as a guard against zip bombs. Same limit as the Android app. */
    const val MAX_BYTES = 32 * 1024 * 1024

    /** File name endings offered in the file dialog. Other text files can be added too. */
    val EXTENSIONS = listOf("pdf", "txt", "md", "markdown", "docx")

    init {
        // PDFBox reports odd fonts and broken files through commons-logging. Nothing is logged.
        System.setProperty("org.apache.commons.logging.Log", "org.apache.commons.logging.impl.NoOpLog")
    }

    fun extract(file: File): String {
        val name = file.name
        if (!file.isFile || !file.canRead()) throw DocumentException("“$name” could not be read.")
        if (file.length() > MAX_BYTES) throw DocumentException("“$name” is larger than 32 MB, which is more than Alal reads from one file.")
        val text = when (name.substringAfterLast('.', "").lowercase()) {
            "pdf" -> pdf(file)
            "docx" -> docx(file)
            "doc" -> throw DocumentException("“$name” is an old Word .doc file, which Alal cannot read. Save it as .docx or PDF and add that.")
            else -> plain(file)
        }.trim()
        if (text.isEmpty()) throw DocumentException("No readable text found in “$name”.")
        return text
    }

    private fun pdf(file: File): String = try {
        Loader.loadPDF(file).use { PDFTextStripper().getText(it) }
    } catch (e: InvalidPasswordException) {
        throw DocumentException("“${file.name}” is protected with a password. Remove the password and add it again.")
    } catch (e: IOException) {
        throw DocumentException("“${file.name}” could not be read as a PDF. The file may be damaged.")
    }

    private fun docx(file: File): String = try {
        ZipFile(file).use { zip ->
            val entry = zip.getEntry("word/document.xml")
                ?: throw DocumentException("“${file.name}” is not a Word document Alal can read.")
            docxXmlToText(String(zip.getInputStream(entry).use { readCapped(it, file.name) }, Charsets.UTF_8))
        }
    } catch (e: IOException) {
        throw DocumentException("“${file.name}” could not be read as a Word document. The file may be damaged.")
    }

    private fun plain(file: File): String {
        val bytes = file.readBytes()
        // A zero byte this early means it is not text (an image, an archive, a program).
        if (bytes.take(8192).any { it == 0.toByte() }) {
            throw DocumentException("“${file.name}” is not a kind of file Alal can read. Add a PDF, text, Markdown or .docx file.")
        }
        return String(bytes, Charsets.UTF_8).removePrefix("\uFEFF")
    }

    private fun readCapped(input: InputStream, name: String): ByteArray {
        val bytes = input.readNBytes(MAX_BYTES + 1)
        if (bytes.size > MAX_BYTES) throw DocumentException("“$name” is larger than 32 MB once unpacked, which is more than Alal reads from one file.")
        return bytes
    }

    /** The text of a Word document's main part. The same steps as the Android app's extractor. */
    internal fun docxXmlToText(xml: String): String = Markup.replaceTags(xml) { tag ->
        when {
            tag == "/w:p" -> "\n"
            tag.startsWith("w:tab") && tag.endsWith("/") -> "\t"
            tag.startsWith("w:br") && tag.endsWith("/") -> "\n"
            else -> ""
        }
    }
        .replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
        .replace(Regex(" {2,}"), " ")
        .replace(Regex("\\n\\s*\\n+"), "\n")
        .trim()
}
