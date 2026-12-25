package ai.alal.desktop.data

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.freedesktop.secret.simple.SimpleCollection
import java.io.File
import java.nio.CharBuffer
import java.security.SecureRandom
import java.util.Properties

/** A place outside Alal's files that keeps the database key: the desktop keyring. */
interface Keyring {
    /** True when a keyring can be reached right now. */
    fun available(): Boolean

    /** The key stored for [database], or null when there is none. */
    fun load(database: File): ByteArray?

    fun store(database: File, key: ByteArray)

    fun delete(database: File)

    /** The keyring is there but locked: nothing can be read from it until the person unlocks it. */
    fun locked(): Boolean = false
}

/** The keyring could be reached but refused or failed. */
/** No keyring at all: the data is opened with a passphrase. Used by tests, which must never touch the real keyring. */
object NoKeyring : Keyring {
    override fun available() = false
    override fun load(database: File): ByteArray? = null
    override fun store(database: File, key: ByteArray) = throw KeyringException("No keyring is used here.")
    override fun delete(database: File) = Unit
}

open class KeyringException(message: String) : Exception(message)

/** The keyring asked the person to allow something and did not get a yes (or nobody was at the screen). */
class KeyringPermissionException : KeyringException("The keyring asked for your permission to remove Alal's key, and it was not given.")

/**
 * The desktop keyring through the freedesktop Secret Service (GNOME Keyring, KWallet,
 * KeePassXC), over D-Bus. The keyring encrypts the key with the login password.
 * The key is never written to a file and never logged.
 */
class SecretServiceKeyring : Keyring {
    private fun attributes(database: File) = mapOf(
        "application" to "ai.alal.desktop",
        "database" to database.absolutePath,
    )

    override fun available(): Boolean = try {
        SimpleCollection.isAvailable()
    } catch (_: Throwable) {
        false
    }

    override fun locked(): Boolean = try {
        val c = SimpleCollection()
        try {
            c.isLocked
        } finally {
            runCatching { c.close() }
        }
    } catch (_: Throwable) {
        false
    }

    override fun load(database: File): ByteArray? = collection { c ->
        val item = c.getItems(attributes(database))?.firstOrNull() ?: return@collection null
        val secret = c.getSecret(item) ?: return@collection null
        try {
            Hex.decode(secret)
        } finally {
            secret.fill('\u0000')
        }
    }

    override fun store(database: File, key: ByteArray) {
        val secret = Hex.encode(key)
        try {
            collection { c ->
                c.getItems(attributes(database))?.let { if (it.isNotEmpty()) c.deleteItems(it) }
                c.createItem("Alal database key", CharBuffer.wrap(secret), attributes(database))
                    ?: throw KeyringException("The keyring did not save Alal's key.")
            }
        } finally {
            secret.fill('\u0000')
        }
    }

    override fun delete(database: File) {
        collection { c ->
            val items = c.getItems(attributes(database))
            if (!items.isNullOrEmpty()) {
                try {
                    c.deleteItems(items)
                } catch (e: java.security.AccessControlException) {
                    // The keyring asks the person before it removes anything, and nobody said yes.
                    throw KeyringPermissionException()
                }
            }
        }
    }

    private fun <T> collection(block: (SimpleCollection) -> T): T {
        val c = try {
            SimpleCollection()
        } catch (e: Throwable) {
            throw KeyringException("The keyring could not be reached.")
        }
        try {
            return block(c)
        } catch (e: KeyringException) {
            throw e
        } catch (e: Throwable) {
            throw KeyringException("The keyring refused the request.")
        } finally {
            runCatching { c.close() }
        }
    }
}

internal object Hex {
    private const val DIGITS = "0123456789abcdef"

    fun encode(bytes: ByteArray): CharArray {
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val b = bytes[i].toInt() and 0xFF
            out[i * 2] = DIGITS[b ushr 4]
            out[i * 2 + 1] = DIGITS[b and 0x0F]
        }
        return out
    }

    fun decode(chars: CharArray): ByteArray? {
        if (chars.size % 2 != 0) return null
        val out = ByteArray(chars.size / 2)
        for (i in out.indices) {
            val hi = DIGITS.indexOf(chars[i * 2].lowercaseChar())
            val lo = DIGITS.indexOf(chars[i * 2 + 1].lowercaseChar())
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }
}

/**
 * Turns a passphrase into the database key with Argon2id (Bouncy Castle's implementation).
 * Used only when no keyring is available. The salt and cost settings are kept in a small
 * file next to the database; they are not secret. The passphrase and the key are not kept.
 */
class PassphraseKey(private val file: File) {
    val exists: Boolean get() = file.isFile

    /** Makes a new salt and derives the key for a first-time passphrase. */
    fun create(passphrase: CharArray): ByteArray {
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val props = Properties().apply {
            setProperty("kdf", "argon2id")
            setProperty("version", "19")
            setProperty("memory_kib", MEMORY_KIB.toString())
            setProperty("iterations", ITERATIONS.toString())
            setProperty("parallelism", PARALLELISM.toString())
            setProperty("salt", String(Hex.encode(salt)))
        }
        DataDir.ownerOnly(file).outputStream().use { props.store(it, "Alal passphrase settings (not secret)") }
        return derive(passphrase, salt, MEMORY_KIB, ITERATIONS, PARALLELISM)
    }

    /** Derives the key for [passphrase] with the stored salt and cost settings. */
    fun derive(passphrase: CharArray): ByteArray {
        val props = Properties().apply { file.inputStream().use { load(it) } }
        val salt = Hex.decode(props.getProperty("salt", "").toCharArray())
            ?: throw IllegalStateException("Alal's passphrase settings file is damaged.")
        return derive(
            passphrase, salt,
            props.getProperty("memory_kib", "").toIntOrNull() ?: MEMORY_KIB,
            props.getProperty("iterations", "").toIntOrNull() ?: ITERATIONS,
            props.getProperty("parallelism", "").toIntOrNull() ?: PARALLELISM,
        )
    }

    fun discard() {
        file.delete()
    }

    private fun derive(passphrase: CharArray, salt: ByteArray, memoryKib: Int, iterations: Int, parallelism: Int): ByteArray {
        val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withSalt(salt)
            .withMemoryAsKB(memoryKib)
            .withIterations(iterations)
            .withParallelism(parallelism)
            .build()
        val key = ByteArray(AlalDatabase.KEY_BYTES)
        Argon2BytesGenerator().apply { init(params) }.generateBytes(passphrase, key)
        return key
    }

    companion object {
        const val MIN_LENGTH = 10
        private const val SALT_BYTES = 16
        // Well above OWASP's minimum for Argon2id (19 MiB, 2 passes): about a third of a second here.
        private const val MEMORY_KIB = 64 * 1024
        private const val ITERATIONS = 3
        private const val PARALLELISM = 1
    }
}
