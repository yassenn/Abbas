package ai.alal.desktop.agent

import ai.alal.app.mcp.WorkspaceFs
import ai.alal.app.mcp.WsEntry
import ai.alal.app.mcp.WsException
import ai.alal.app.mcp.WsPath
import ai.alal.app.mcp.WsText
import ai.alal.app.mcp.WsTextCodec
import ai.alal.desktop.docs.DocumentException
import ai.alal.desktop.docs.DocumentText
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes

/**
 * The person's own folder, which the agent reaches only while they have switched it on.
 * [read] and [write] are asked at every call, so switching one off ends it at once.
 */
class HomeGrant(val dir: File, val read: () -> Boolean, val write: () -> Boolean)

/**
 * The agent's files on the desktop: one folder that Alal owns, in its data folder, and,
 * only while the person allows it, their home folder ([home]). The agent can reach nothing
 * else. A path is walked down from one of the two one name at a time (the shared WsPath
 * already refuses "..", "." and separators inside a name), a symbolic link is never
 * followed, and the place reached is checked once more against the folder's real location.
 * In the home folder a name that starts with a dot is never reachable: that is where keys,
 * passwords, browser profiles and Alal's own data are.
 */
class DesktopWorkspaceFs(
    val root: File,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val home: HomeGrant? = null,
) : WorkspaceFs {

    /** The same workspace with the person's home folder beside it, for as long as [grant] says. */
    fun withHome(grant: HomeGrant): DesktopWorkspaceFs = DesktopWorkspaceFs(root, io, grant)

    /** The same workspace without the home folder, for runs nobody is watching. */
    fun workspaceOnly(): DesktopWorkspaceFs = if (home == null) this else DesktopWorkspaceFs(root, io, null)

    private fun homeReadable(): Boolean = home != null && home.read()

    private fun homePath(change: Boolean): Path {
        val grant = home ?: throw WsException("'$HOME' is not a granted folder; the workspace folder is $ROOT")
        if (!grant.read()) throw WsException("Reading the user's files is switched off. The user can switch it on in $PERMISSIONS_HINT.")
        if (change && !grant.write()) throw WsException("Changing the user's files is switched off. The user can switch it on in $PERMISSIONS_HINT.")
        val path = grant.dir.toPath().toAbsolutePath().normalize()
        if (!Files.isDirectory(path)) throw WsException("the home folder cannot be used")
        return path
    }

    private fun rootPath(): Path {
        root.mkdirs()
        val path = root.toPath().toAbsolutePath().normalize()
        if (Files.isSymbolicLink(path) || !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) throw WsException("the workspace folder cannot be used")
        return path
    }

    private fun inHome(path: WsPath): Boolean = !path.isTop && path.segments.first() == HOME && home != null

    /** The top folder [path] starts in. [change] is true when the call would write, move or delete. */
    private fun top(path: WsPath, change: Boolean): Path {
        if (path.isTop) throw WsException("name a folder; the workspace folder is $ROOT")
        if (inHome(path)) {
            if (path.segments.drop(1).any { it.startsWith(".") }) throw WsException("hidden files and folders (names that start with a dot) are never reachable")
            return homePath(change)
        }
        if (path.segments.first() != ROOT) throw WsException("'${path.segments.first()}' is not a granted folder; the workspace folder is $ROOT")
        return rootPath()
    }

    /** The file or folder [path] names. Throws when it is outside its top folder or reached through a link. */
    private fun resolve(path: WsPath, change: Boolean = false): Path {
        val top = top(path, change)
        var at = top
        for (name in path.segments.drop(1)) {
            at = at.resolve(name)
            if (at.parent != at.normalize().parent || Files.isSymbolicLink(at)) throw WsException("$path goes through a link, which is not followed")
        }
        if (Files.exists(at, LinkOption.NOFOLLOW_LINKS) && !at.toRealPath().startsWith(top.toRealPath())) {
            throw WsException("$path is outside the granted folder")
        }
        return at
    }

    /** A folder directly inside the home folder (Documents, Pictures…) stays where it is. */
    private fun keepHomeFolders(path: WsPath, at: Path) {
        if (inHome(path) && path.depth == 2 && Files.isDirectory(at, LinkOption.NOFOLLOW_LINKS)) {
            throw WsException("$path is one of the user's main folders; it cannot be moved or deleted")
        }
    }

    private fun entry(path: Path, name: String = path.fileName.toString()): WsEntry {
        val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        return WsEntry(name, attrs.isDirectory, if (attrs.isDirectory) 0 else attrs.size(), attrs.lastModifiedTime().toMillis())
    }

    private suspend fun <T> files(work: () -> T): T = withContext(io) {
        try {
            work()
        } catch (e: IOException) {
            throw WsException("the file could not be reached")
        } catch (e: SecurityException) {
            throw WsException("the file could not be reached")
        }
    }

    override suspend fun roots(): List<String> = if (homeReadable()) listOf(ROOT, HOME) else listOf(ROOT)

    override suspend fun stat(path: WsPath): WsEntry? = files {
        if (path.isTop) return@files null
        if (inHome(path)) {
            if (!homeReadable() || path.segments.drop(1).any { it.startsWith(".") }) return@files null
        } else if (path.segments.first() != ROOT) return@files null
        val at = resolve(path)
        if (!Files.exists(at, LinkOption.NOFOLLOW_LINKS)) null else entry(at, path.name)
    }

    override suspend fun list(path: WsPath): List<WsEntry> = files {
        if (path.isTop) return@files listOf(entry(rootPath(), ROOT)) + (if (homeReadable()) listOf(entry(homePath(false), HOME)) else emptyList())
        val hidden = inHome(path)
        val at = resolve(path)
        if (!Files.isDirectory(at, LinkOption.NOFOLLOW_LINKS)) throw WsException("$path is not a folder")
        Files.newDirectoryStream(at).use { stream ->
            // Links are left out: the agent cannot use them.
            stream.filter { !Files.isSymbolicLink(it) && !(hidden && it.fileName.toString().startsWith(".")) }.map { entry(it) }
        }.sortedWith(compareByDescending<WsEntry> { it.isDir }.thenBy { it.name.lowercase() }).take(MAX_LISTED)
    }

    override suspend fun readText(path: WsPath, maxBytes: Int): WsText = files {
        val at = resolve(path)
        if (!Files.isRegularFile(at, LinkOption.NOFOLLOW_LINKS)) throw WsException("no file at $path")
        // PDF and Word files are read as their text, as on Android.
        if (path.name.substringAfterLast('.', "").lowercase() in EXTRACTED) {
            val text = try {
                DocumentText.extract(at.toFile())
            } catch (e: DocumentException) {
                throw WsException("the text of this file could not be read")
            }
            return@files WsText(text.take(maxBytes), text.length > maxBytes)
        }
        val size = Files.size(at)
        val bytes = Files.newByteChannel(at, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).use { channel ->
            val buffer = java.nio.ByteBuffer.allocate(minOf(size, maxBytes.toLong()).toInt())
            while (buffer.hasRemaining() && channel.read(buffer) >= 0) Unit
            buffer.array().copyOf(buffer.position())
        }
        WsTextCodec.decode(bytes, size > bytes.size)
    }

    override suspend fun write(path: WsPath, bytes: ByteArray): String = files {
        if (path.depth < 2) throw WsException("name a file inside $ROOT")
        val at = resolve(path, change = true)
        if (Files.isDirectory(at, LinkOption.NOFOLLOW_LINKS)) throw WsException("$path is a folder, not a file")
        // Missing folders are made one at a time, each checked like the rest of the path.
        var folder = top(path, change = true)
        for (name in path.segments.drop(1).dropLast(1)) {
            folder = folder.resolve(name)
            if (Files.isSymbolicLink(folder)) throw WsException("$path goes through a link, which is not followed")
            if (!Files.exists(folder, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(folder)
            else if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) throw WsException("${folder.fileName} is a file, not a folder")
        }
        Files.newByteChannel(
            at, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS,
        ).use { channel ->
            val buffer = java.nio.ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) channel.write(buffer)
        }
        path.name
    }

    override suspend fun move(from: WsPath, to: WsPath) = files {
        if (from.depth < 2 || to.depth < 2) throw WsException("the workspace folder itself cannot be moved or replaced")
        val source = resolve(from, change = true)
        val target = resolve(to, change = true)
        if (!Files.exists(source, LinkOption.NOFOLLOW_LINKS)) throw WsException("nothing at $from")
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) throw WsException("$to already exists")
        if (!Files.isDirectory(target.parent, LinkOption.NOFOLLOW_LINKS)) throw WsException("the folder ${to.parent} does not exist")
        if (target.startsWith(source)) throw WsException("a folder cannot be moved into itself")
        keepHomeFolders(from, source)
        Files.move(source, target)
        Unit
    }

    override suspend fun delete(path: WsPath) = files {
        if (path.depth < 2) throw WsException("the workspace folder itself cannot be deleted")
        val at = resolve(path, change = true)
        if (!Files.exists(at, LinkOption.NOFOLLOW_LINKS)) throw WsException("nothing at $path")
        keepHomeFolders(path, at)
        // walkFileTree does not follow links: a link inside is removed, never what it points to.
        Files.walkFileTree(at, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
        Unit
    }

    companion object {
        /** The one folder the agent has: the first part of every path it uses. */
        const val ROOT = "Workspace"

        /** The person's home folder in the agent's paths, there only while they allow it. */
        const val HOME = "Home"
        const val PERMISSIONS_HINT = "Agent > Tools > Permissions"
        private const val MAX_LISTED = 500
        private val EXTRACTED = setOf("pdf", "docx")
    }
}
