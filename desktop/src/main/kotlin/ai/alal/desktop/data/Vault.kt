package ai.alal.desktop.data

import java.io.File
import java.security.SecureRandom

/** Where opening Alal's data stands. */
sealed interface LockState {
    /** A passphrase is needed. [create] is true the first time, when one is being chosen. */
    data class NeedsPassphrase(val create: Boolean, val error: String? = null) : LockState

    /** The data cannot be opened, and a passphrase would not help. */
    data class Failed(val reason: String) : LockState

    /** The desktop keyring is locked. With [hasData] the key for Alal's data is in it; without, nothing is stored yet. */
    data class KeyringLocked(val hasData: Boolean) : LockState

    data class Open(val database: AlalDatabase, val keyKeptIn: KeyPlace) : LockState
}

enum class KeyPlace { Keyring, Passphrase }

/**
 * Opens the encrypted database in [dir].
 *
 * The key is 32 random bytes kept in the desktop keyring. When no keyring can be reached
 * the first time Alal runs, the key comes from a passphrase instead (Argon2id), and the
 * person types it at every start. The key is never written to disk and never logged.
 */
class Vault(val dir: File, private val keyring: Keyring) {
    val databaseFile = File(dir, "alal.db")
    private val passphraseKey = PassphraseKey(File(dir, "alal.kdf"))

    private val databaseExists: Boolean get() = databaseFile.isFile && databaseFile.length() > 0

    /** Opens with the keyring when it can; otherwise says a passphrase is needed. */
    fun start(): LockState {
        DataDir.prepare(dir)
        if (passphraseKey.exists) return LockState.NeedsPassphrase(create = false)
        if (!keyring.available()) {
            return if (databaseExists) {
                LockState.Failed(
                    "Alal's data is locked with a key in your keyring, and the keyring cannot be reached. " +
                        "Unlock or start your keyring, then open Alal again."
                )
            } else {
                LockState.NeedsPassphrase(create = true)
            }
        }
        if (keyring.locked()) return LockState.KeyringLocked(databaseExists)
        return try {
            var key = keyring.load(databaseFile)
            if (key == null) {
                if (databaseExists) {
                    return LockState.Failed(
                        "The key for Alal's data is no longer in your keyring, so the data cannot be opened. " +
                            "To start over, move ${databaseFile.absolutePath} away and open Alal again."
                    )
                }
                key = ByteArray(AlalDatabase.KEY_BYTES).also { SecureRandom().nextBytes(it) }
                keyring.store(databaseFile, key)
            }
            open(key, KeyPlace.Keyring)
                ?: LockState.Failed("The key in your keyring does not open Alal's data. The database file may be damaged.")
        } catch (e: KeyringException) {
            if (databaseExists) LockState.Failed("${e.message} Alal's data stays locked until the keyring answers.")
            else LockState.NeedsPassphrase(create = true)
        }
    }

    /** Opens with [passphrase], or creates the database with it the first time. */
    /** With a locked keyring and nothing stored yet, the person may choose a passphrase instead. */
    fun choosePassphrase(): LockState =
        if (databaseExists && !passphraseKey.exists) LockState.KeyringLocked(true) else LockState.NeedsPassphrase(create = !passphraseKey.exists)

    fun unlock(passphrase: CharArray): LockState {
        val creating = !passphraseKey.exists
        if (creating && passphrase.size < PassphraseKey.MIN_LENGTH) {
            return LockState.NeedsPassphrase(true, "Use at least ${PassphraseKey.MIN_LENGTH} characters.")
        }
        return try {
            val key = if (creating) passphraseKey.create(passphrase) else passphraseKey.derive(passphrase)
            open(key, KeyPlace.Passphrase) ?: run {
                if (creating) passphraseKey.discard()
                LockState.NeedsPassphrase(creating, if (creating) "The database could not be created." else "That passphrase is not right.")
            }
        } catch (e: IllegalStateException) {
            LockState.Failed(e.message ?: "Alal's data could not be opened.")
        } finally {
            passphrase.fill('\u0000')
        }
    }

    private fun open(key: ByteArray, place: KeyPlace): LockState.Open? = try {
        LockState.Open(AlalDatabase.open(databaseFile, key), place)
    } catch (_: WrongKeyException) {
        null
    } finally {
        key.fill(0)
    }
}
