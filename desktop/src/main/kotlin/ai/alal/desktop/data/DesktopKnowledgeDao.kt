package ai.alal.desktop.data

import ai.alal.app.data.ChunkEntity
import ai.alal.app.data.ChunkWithTitle
import ai.alal.app.data.DocumentEntity
import ai.alal.app.data.DocumentWithChunkCount
import ai.alal.app.data.KnowledgeDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import java.sql.Connection
import java.sql.ResultSet
import java.sql.Types

/**
 * The Android app's [KnowledgeDao] over JDBC, with the SQL Room generates from its
 * annotations: documents and the pieces of text ("chunks") they were cut into for search.
 * On the desktop a document belongs to the library (no chat owns it), so `sessionId` is null.
 */
class DesktopKnowledgeDao internal constructor(connection: Connection) : KnowledgeDao {
    private val sql = Sql(connection)

    /** Goes up after every change to documents or chunks. */
    val revision: StateFlow<Long> get() = sql.revision

    fun documents(): List<DocumentWithChunkCount> = sql.query(
        "SELECT d.id AS id, d.title AS title, d.contentUri AS contentUri, " +
            "d.sessionId AS sessionId, s.title AS sessionTitle, " +
            "d.addedAt AS addedAt, COUNT(c.id) AS chunkCount " +
            "FROM documents d LEFT JOIN chunks c ON c.docId = d.id " +
            "LEFT JOIN chat_sessions s ON s.id = d.sessionId " +
            "GROUP BY d.id ORDER BY d.addedAt DESC, d.id DESC"
    ) {
        DocumentWithChunkCount(
            id = it.getLong("id"), title = it.getString("title"), contentUri = it.getString("contentUri"),
            sessionId = it.getString("sessionId"), sessionTitle = it.getString("sessionTitle"),
            addedAt = it.getLong("addedAt"), chunkCount = it.getInt("chunkCount"),
        )
    }

    /** Every chunk of every document, for search. */
    fun allChunks(): List<ChunkWithTitle> = sql.query(
        "SELECT c.id AS id, c.docId AS docId, c.ordinal AS ordinal, c.text AS text, d.title AS title " +
            "FROM chunks c JOIN documents d ON c.docId = d.id"
    ) { it.chunkWithTitle() }

    /** Saves a document and its chunks together, and returns the document's id. */
    fun add(document: DocumentEntity, parts: List<String>): Long = sql.transaction {
        val id = insert(INSERT_DOCUMENT) { bind(document) }
        parts.forEachIndexed { i, text ->
            insert("INSERT INTO chunks (docId, ordinal, text) VALUES (?, ?, ?)") {
                setLong(1, id); setInt(2, i); setString(3, text)
            }
        }
        id
    }

    fun rename(docId: Long, title: String) {
        sql.update("UPDATE documents SET title = ? WHERE id = ?") { setString(1, title); setLong(2, docId) }
    }

    override suspend fun insertDocument(document: DocumentEntity): Long = sql.insert(INSERT_DOCUMENT) { bind(document) }

    override suspend fun getDocument(docId: Long): DocumentEntity? =
        sql.query("SELECT * FROM documents WHERE id = ?", { setLong(1, docId) }) {
            DocumentEntity(
                id = it.getLong("id"), title = it.getString("title"), contentUri = it.getString("contentUri"),
                sessionId = it.getString("sessionId"), addedAt = it.getLong("addedAt"),
            )
        }.firstOrNull()

    override fun getDocumentsWithChunkCounts(): Flow<List<DocumentWithChunkCount>> = sql.revision.map { documents() }

    override suspend fun getChunkIdsForDoc(docId: Long): List<Long> =
        sql.query("SELECT id FROM chunks WHERE docId = ?", { setLong(1, docId) }) { it.getLong(1) }

    override suspend fun getChunkIdsForSession(sessionId: String): List<Long> = sql.query(
        "SELECT c.id FROM chunks c INNER JOIN documents d ON c.docId = d.id WHERE d.sessionId = ?",
        { setString(1, sessionId) },
    ) { it.getLong(1) }

    override suspend fun getChunksForDocOnce(docId: Long): List<ChunkEntity> =
        sql.query("SELECT * FROM chunks WHERE docId = ? ORDER BY ordinal", { setLong(1, docId) }) { it.chunk() }

    override suspend fun deleteDocumentById(docId: Long) {
        sql.update("DELETE FROM documents WHERE id = ?") { setLong(1, docId) }
    }

    override suspend fun deleteDocumentsForSession(sessionId: String) {
        sql.update("DELETE FROM documents WHERE sessionId = ?") { setString(1, sessionId) }
    }

    override suspend fun deleteAllDocuments() {
        sql.update("DELETE FROM documents")
    }

    override suspend fun insertChunk(chunk: ChunkEntity): Long =
        sql.insert("INSERT OR REPLACE INTO chunks (id, docId, ordinal, text) VALUES (nullif(?, 0), ?, ?, ?)") {
            setLong(1, chunk.id); setLong(2, chunk.docId); setInt(3, chunk.ordinal); setString(4, chunk.text)
        }

    override suspend fun insertChunks(chunks: List<ChunkEntity>) {
        sql.transaction {
            chunks.forEach { chunk ->
                insert("INSERT INTO chunks (id, docId, ordinal, text) VALUES (nullif(?, 0), ?, ?, ?)") {
                    setLong(1, chunk.id); setLong(2, chunk.docId); setInt(3, chunk.ordinal); setString(4, chunk.text)
                }
            }
        }
    }

    override suspend fun getChunksForSession(sessionId: String): List<ChunkWithTitle> = sql.query(
        "SELECT c.id AS id, c.docId AS docId, c.ordinal AS ordinal, c.text AS text, d.title AS title " +
            "FROM chunks c JOIN documents d ON c.docId = d.id WHERE d.sessionId = ?",
        { setString(1, sessionId) },
    ) { it.chunkWithTitle() }

    override suspend fun getChunksByIds(ids: List<Long>): List<ChunkEntity> {
        if (ids.isEmpty()) return emptyList()
        val marks = ids.joinToString(",") { "?" }
        return sql.query("SELECT * FROM chunks WHERE id IN ($marks)", { ids.forEachIndexed { i, id -> setLong(i + 1, id) } }) { it.chunk() }
    }

    override suspend fun deleteDocument(document: DocumentEntity) = deleteDocumentById(document.id)

    private fun java.sql.PreparedStatement.bind(document: DocumentEntity) {
        setString(1, document.title)
        setString(2, document.contentUri)
        setObject(3, document.sessionId, Types.VARCHAR)
        setLong(4, document.addedAt)
    }

    private fun ResultSet.chunk() =
        ChunkEntity(id = getLong("id"), docId = getLong("docId"), ordinal = getInt("ordinal"), text = getString("text"))

    private fun ResultSet.chunkWithTitle() = ChunkWithTitle(
        id = getLong("id"), docId = getLong("docId"), ordinal = getInt("ordinal"),
        text = getString("text"), title = getString("title"),
    )

    private companion object {
        const val INSERT_DOCUMENT = "INSERT OR IGNORE INTO documents (title, contentUri, sessionId, addedAt) VALUES (?, ?, ?, ?)"
    }
}
