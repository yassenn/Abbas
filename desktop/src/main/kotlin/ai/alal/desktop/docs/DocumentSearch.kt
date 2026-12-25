package ai.alal.desktop.docs

import ai.alal.app.data.DocumentEntity
import ai.alal.app.repository.Bm25
import ai.alal.app.repository.TextChunker
import ai.alal.desktop.chat.Excerpt
import ai.alal.desktop.chat.KnowledgeSource
import ai.alal.desktop.data.DesktopKnowledgeDao
import java.io.File

/** Adds a file to the library: read its text, cut it into chunks, save both encrypted. */
object DocumentImport {
    /**
     * @return the new document's id
     * @throws DocumentException when the file has no text Alal can read
     */
    fun add(dao: DesktopKnowledgeDao, file: File, now: Long): Long {
        val text = DocumentText.extract(file)
        // The shared chunker: the Rust core when it is loaded, the same logic in Kotlin otherwise.
        val parts = TextChunker.chunk(text)
        if (parts.isEmpty()) throw DocumentException("No readable text found in “${file.name}”.")
        return dao.add(DocumentEntity(title = file.name, contentUri = file.toURI().toString(), sessionId = null, addedAt = now), parts)
    }
}

/**
 * Finds the parts of the library that fit a question, with the Android app's ranking
 * (shared BM25) and its ordering: best matches, then put back in reading order.
 */
class DocumentSearch(private val dao: DesktopKnowledgeDao) : KnowledgeSource {
    override suspend fun search(query: String, topK: Int): List<Excerpt> {
        val chunks = dao.allChunks()
        if (chunks.isEmpty() || query.isBlank()) return emptyList()
        val byId = chunks.associateBy { it.id }
        return Bm25.rank(query, chunks.map { Bm25.Doc(it.id, it.text, it.title) }, topK)
            .mapNotNull { byId[it.key] }
            .sortedWith(compareBy({ it.docId }, { it.ordinal }))
            .map { Excerpt(it.title, it.text) }
    }
}
