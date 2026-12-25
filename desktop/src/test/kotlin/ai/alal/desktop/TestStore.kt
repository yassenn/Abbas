package ai.alal.desktop

import ai.alal.desktop.data.AlalDatabase
import ai.alal.desktop.data.Keyring
import java.io.File
import java.nio.file.Files
import java.security.SecureRandom

/** A scratch folder for one test, removed when the JVM exits. */
fun tempDir(): File = Files.createTempDirectory("alal-test").toFile().also { dir ->
    Runtime.getRuntime().addShutdownHook(Thread { dir.deleteRecursively() })
}

fun randomKey(): ByteArray = ByteArray(AlalDatabase.KEY_BYTES).also { SecureRandom().nextBytes(it) }

/** A keyring that lives in memory, so tests never touch the real one. */
class FakeKeyring(var reachable: Boolean = true, var isLocked: Boolean = false) : Keyring {
    override fun locked() = isLocked
    val keys = HashMap<String, ByteArray>()
    override fun available() = reachable
    override fun load(database: File) = keys[database.absolutePath]?.copyOf()
    override fun store(database: File, key: ByteArray) { keys[database.absolutePath] = key.copyOf() }
    override fun delete(database: File) { keys.remove(database.absolutePath) }
}
