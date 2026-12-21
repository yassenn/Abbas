package ai.alal.app.repository

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap
import ai.alal.app.data.SecurityUtils
import ai.alal.app.mcp.WorkspaceFs
import ai.alal.app.mcp.WsEntry
import ai.alal.app.mcp.WsException
import ai.alal.app.mcp.WsPath
import ai.alal.app.mcp.WsText
import ai.alal.app.mcp.WsTextCodec
import ai.alal.app.personal.PersonalSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.io.InputStream

/** A folder the user granted to the agent. [name] is the first segment of every path inside it. */
data class WorkspaceFolder(val uri: String, val name: String, val accessible: Boolean)

/**
 * The agent's granted folders: Storage Access Framework tree URIs with persisted read and
 * write permission. The list is kept in the encrypted preferences; nothing is logged.
 * All methods do I/O, so call them off the main thread.
 */
class WorkspaceStore private constructor(private val app: Context) {
    private val resolver: ContentResolver get() = app.contentResolver
    private val prefs get() = SecurityUtils.getEncryptedPrefs(app)

    private val _folders = MutableStateFlow<List<WorkspaceFolder>>(emptyList())
    val folders: StateFlow<List<WorkspaceFolder>> = _folders.asStateFlow()

    fun uris(): List<String> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotEmpty() } }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Re-reads the list, the folder names and which grants are still held. */
    @Synchronized
    fun refresh(): List<WorkspaceFolder> {
        val held = try {
            resolver.persistedUriPermissions.filter { it.isReadPermission && it.isWritePermission }.map { it.uri.toString() }.toSet()
        } catch (e: Exception) {
            emptySet()
        }
        val used = HashSet<String>()
        val list = uris().map { uri ->
            val base = displayName(Uri.parse(uri))
            var name = base
            var n = 2
            while (!used.add(name.lowercase())) name = "$base (${n++})"
            WorkspaceFolder(uri, name, uri in held)
        }
        _folders.value = list
        return list
    }

    /** False when the grant could not be kept (the provider offers no persistable permission) or the list is full. */
    @Synchronized
    fun add(uri: Uri): Boolean {
        val current = uris()
        val key = uri.toString()
        if (key !in current && current.size >= MAX_FOLDERS) return false
        try {
            resolver.takePersistableUriPermission(uri, RW)
        } catch (e: Exception) {
            return false
        }
        if (key !in current) save(current + key)
        refresh()
        return true
    }

    @Synchronized
    fun remove(uri: String) {
        // The personal data collector may watch the same folder with its own read grant; keep that one.
        val sharedRead = try { uri in PersonalSettings(app).watchedFolders } catch (e: Exception) { false }
        try {
            resolver.releasePersistableUriPermission(
                Uri.parse(uri),
                if (sharedRead) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else RW
            )
        } catch (e: Exception) {
            // Already gone.
        }
        save(uris() - uri)
        refresh()
    }

    private fun save(list: List<String>) {
        prefs.edit().putString(KEY, JSONArray(list).toString()).apply()
    }

    private fun displayName(tree: Uri): String {
        val fallback = try {
            DocumentsContract.getTreeDocumentId(tree).substringAfterLast(':').substringAfterLast('/')
        } catch (e: Exception) {
            ""
        }
        val queried = try {
            val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            resolver.query(doc, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (e: Exception) {
            null
        }
        // The name becomes a path segment, so it must not contain a separator or control character.
        val clean = (queried ?: fallback).map { if (it == '/' || it == '\\' || it.code < 0x20 || it.code == 0x7f) '_' else it }
            .joinToString("").trim().take(80)
        return clean.ifEmpty { "Folder" }
    }

    companion object {
        const val MAX_FOLDERS = 10
        private const val KEY = "agent_workspace_folders"
        private const val RW = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

        @Volatile private var instance: WorkspaceStore? = null

        fun get(context: Context): WorkspaceStore =
            instance ?: synchronized(this) {
                instance ?: WorkspaceStore(context.applicationContext).also { instance = it }
            }
    }
}

/**
 * [WorkspaceFs] over the Storage Access Framework. A path is resolved only by walking child
 * documents by display name from a granted tree, so nothing outside the granted folders is
 * reachable. Failures become generic [WsException]s: provider messages are never passed on.
 */
class SafWorkspaceFs(private val context: Context, private val store: WorkspaceStore) : WorkspaceFs {
    private val resolver: ContentResolver get() = context.contentResolver

    private class Doc(val tree: Uri, val id: String, val name: String, val mime: String?, val size: Long, val modified: Long) {
        val isDir: Boolean get() = mime == Document.MIME_TYPE_DIR
        val uri: Uri get() = DocumentsContract.buildDocumentUriUsingTree(tree, id)
        fun entry() = WsEntry(name, isDir, size, modified)
    }

    private suspend fun <T> io(what: String, block: () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: WsException) {
            throw e
        } catch (e: SecurityException) {
            throw WsException("access to this folder was lost; ask the user to add it again in Workspace")
        } catch (e: Exception) {
            throw WsException("could not $what")
        }
    }

    override suspend fun roots(): List<String> = store.folders.value.filter { it.accessible }.map { it.name }

    override suspend fun stat(path: WsPath): WsEntry? = io("look up $path") { resolve(path)?.entry() }

    override suspend fun list(path: WsPath): List<WsEntry> = io("list $path") {
        val doc = resolve(path) ?: throw WsException("no folder at $path")
        if (!doc.isDir) throw WsException("$path is a file, not a folder")
        children(doc).map { it.entry() }
    }

    override suspend fun readText(path: WsPath, maxBytes: Int): WsText = io("read $path") {
        val doc = resolve(path) ?: throw WsException("no file at $path")
        if (doc.isDir) throw WsException("$path is a folder, not a file")
        val ext = WsTextCodec.extension(doc.name)
        if (ext == "pdf" || ext == "docx" || ext == "doc" || doc.mime == "application/pdf") {
            val text = try {
                DocumentTextExtractor.extract(context, doc.uri, doc.name, doc.mime)
            } catch (e: DocumentExtractionException) {
                throw WsException("no text could be extracted from $path (scanned or unsupported document)")
            }
            if (text.length > maxBytes) WsText(text.substring(0, maxBytes), true) else WsText(text, false)
        } else {
            val input = resolver.openInputStream(doc.uri) ?: throw WsException("could not open $path")
            val (bytes, truncated) = input.use { readCapped(it, maxBytes) }
            WsTextCodec.decode(bytes, truncated)
        }
    }

    override suspend fun write(path: WsPath, bytes: ByteArray): String = io("write $path") {
        if (path.depth < 2) throw WsException("a file must be inside a granted folder")
        val parent = ensureDirs(path.parent)
        val existing = children(parent).firstOrNull { it.name == path.name }
        if (existing != null && existing.isDir) throw WsException("$path is a folder")
        val target: Uri = existing?.uri
            ?: DocumentsContract.createDocument(resolver, parent.uri, mimeFor(path.name), path.name)
            ?: throw WsException("could not create $path")
        val out = try {
            resolver.openOutputStream(target, "wt")
        } catch (e: Exception) {
            // Not every provider knows the truncate mode.
            resolver.openOutputStream(target, "rwt")
        } ?: throw WsException("could not open $path for writing")
        out.use { it.write(bytes) }
        // The provider may adjust the name (illegal characters, an added extension).
        existing?.name ?: nameOf(target) ?: path.name
    }

    override suspend fun move(from: WsPath, to: WsPath) = io("move $from") {
        if (from.depth < 2 || to.depth < 2) throw WsException("a granted folder itself cannot be moved")
        val srcParent = resolve(from.parent) ?: throw WsException("nothing at $from")
        val src = children(srcParent).firstOrNull { it.name == from.name } ?: throw WsException("nothing at $from")
        val dstParent = resolve(to.parent) ?: throw WsException("no folder at ${to.parent}")
        if (!dstParent.isDir) throw WsException("${to.parent} is a file, not a folder")
        if (children(dstParent).any { it.name == to.name }) throw WsException("$to already exists")

        var moved: Uri = src.uri
        if (from.parent != to.parent) {
            val direct = try {
                DocumentsContract.moveDocument(resolver, src.uri, srcParent.uri, dstParent.uri)
            } catch (e: Exception) {
                null
            }
            if (direct != null) {
                moved = direct
            } else {
                // The provider cannot move (or the folders are on different providers): copy, then remove.
                if (src.isDir) throw WsException("this storage cannot move a folder between these places")
                val copy = DocumentsContract.createDocument(resolver, dstParent.uri, mimeFor(to.name), to.name)
                    ?: throw WsException("could not create $to")
                val input = resolver.openInputStream(src.uri) ?: throw WsException("could not open $from")
                input.use { i ->
                    val out = resolver.openOutputStream(copy, "wt") ?: throw WsException("could not write $to")
                    out.use { o -> i.copyTo(o) }
                }
                if (!DocumentsContract.deleteDocument(resolver, src.uri)) {
                    throw WsException("copied to $to, but the original at $from could not be removed")
                }
                return@io
            }
        }
        if (nameOf(moved) != to.name) {
            DocumentsContract.renameDocument(resolver, moved, to.name) ?: throw WsException("could not rename to ${to.name}")
        }
    }

    override suspend fun delete(path: WsPath) = io("delete $path") {
        if (path.depth < 2) throw WsException("a granted folder itself cannot be deleted; the user removes it in Workspace")
        val doc = resolve(path) ?: throw WsException("nothing at $path")
        if (!DocumentsContract.deleteDocument(resolver, doc.uri)) throw WsException("could not delete $path")
    }

    /** The content URI and type of a file, for handing it to a viewer app when the user taps it. */
    suspend fun locate(path: WsPath): Pair<Uri, String>? = io("open $path") {
        resolve(path)?.takeIf { !it.isDir }?.let { it.uri to (it.mime ?: mimeFor(it.name)) }
    }

    /**
     * Copies a (possibly very large) file out of the workspace into app storage, e.g. an image
     * model the user supplied. [onProgress] gets bytes copied and the total (0 when unknown).
     */
    suspend fun copyOut(path: WsPath, dest: java.io.File, onProgress: (Long, Long) -> Unit) = io("copy $path") {
        val doc = resolve(path)?.takeIf { !it.isDir } ?: throw WsException("no file at $path")
        val input = resolver.openInputStream(doc.uri) ?: throw WsException("could not open $path")
        input.use { src ->
            dest.outputStream().use { out ->
                val buf = ByteArray(1 shl 20)
                var done = 0L
                while (true) {
                    val n = src.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    onProgress(done, doc.size)
                }
            }
        }
    }

    // ── Resolution ────────────────────────────────────────────────

    private fun rootDoc(name: String): Doc? {
        val granted = store.folders.value.filter { it.accessible }
        val folder = granted.firstOrNull { it.name == name } ?: granted.firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: return null
        val tree = Uri.parse(folder.uri)
        return Doc(tree, DocumentsContract.getTreeDocumentId(tree), folder.name, Document.MIME_TYPE_DIR, 0, 0)
    }

    private fun resolve(path: WsPath): Doc? {
        if (path.isTop) return null
        var doc = rootDoc(path.segments.first()) ?: return null
        for (segment in path.segments.drop(1)) {
            if (!doc.isDir) return null
            doc = children(doc).firstOrNull { it.name == segment } ?: return null
        }
        return doc
    }

    private fun children(dir: Doc): List<Doc> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(dir.tree, dir.id)
        val out = ArrayList<Doc>()
        resolver.query(uri, COLUMNS, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                out += Doc(dir.tree, id, name, c.getString(2), if (c.isNull(3)) 0 else c.getLong(3), if (c.isNull(4)) 0 else c.getLong(4))
            }
        }
        return out
    }

    private fun ensureDirs(path: WsPath): Doc {
        var doc = rootDoc(path.segments.first())
            ?: throw WsException("'${path.segments.first()}' is not a granted folder")
        for (segment in path.segments.drop(1)) {
            val next = children(doc).firstOrNull { it.name == segment }
            doc = when {
                next == null -> {
                    val made = DocumentsContract.createDocument(resolver, doc.uri, Document.MIME_TYPE_DIR, segment)
                        ?: throw WsException("could not create the folder $segment")
                    Doc(doc.tree, DocumentsContract.getDocumentId(made), segment, Document.MIME_TYPE_DIR, 0, 0)
                }
                next.isDir -> next
                else -> throw WsException("$segment is a file, so nothing can be created inside it")
            }
        }
        return doc
    }

    private fun nameOf(uri: Uri): String? =
        resolver.query(uri, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    /** A type whose usual extension matches the name, so the provider does not append another one. */
    private fun mimeFor(name: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(WsTextCodec.extension(name)) ?: "application/octet-stream"

    private fun readCapped(input: InputStream, cap: Int): Pair<ByteArray, Boolean> {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (out.size() <= cap) {
            val n = input.read(buf)
            if (n < 0) return out.toByteArray() to false
            out.write(buf, 0, n)
        }
        return out.toByteArray().copyOf(cap) to true
    }

    private companion object {
        val COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED
        )
    }
}
