package ai.alal.desktop.data

import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

/** Where Alal keeps its data on this computer, readable by its owner only. */
object DataDir {
    private val OWNER_DIR = PosixFilePermissions.fromString("rwx------")
    private val OWNER_FILE = PosixFilePermissions.fromString("rw-------")

    /** `$XDG_DATA_HOME/alal`, or `~/.local/share/alal` when that variable is not set. */
    fun default(env: Map<String, String> = System.getenv()): File {
        val base = env["XDG_DATA_HOME"]?.takeIf { it.startsWith("/") }
            ?: (System.getProperty("user.home") + "/.local/share")
        return File(base, "alal")
    }

    /** Creates [dir] if needed and makes sure only the owner can enter it. */
    fun prepare(dir: File): File {
        Files.createDirectories(dir.toPath())
        runCatching { Files.setPosixFilePermissions(dir.toPath(), OWNER_DIR) }
        return dir
    }

    /** Creates [file] if needed, readable and writable by the owner only. */
    fun ownerOnly(file: File): File {
        if (!file.exists()) {
            runCatching { Files.createFile(file.toPath(), PosixFilePermissions.asFileAttribute(OWNER_FILE)) }
                .onFailure { file.createNewFile() }
        }
        runCatching { Files.setPosixFilePermissions(file.toPath(), OWNER_FILE) }
        return file
    }
}
