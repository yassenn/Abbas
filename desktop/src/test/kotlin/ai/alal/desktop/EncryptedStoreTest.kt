package ai.alal.desktop

import ai.alal.app.data.ChatSessionEntity
import ai.alal.app.data.MessageEntity
import ai.alal.desktop.data.AlalDatabase
import ai.alal.desktop.data.AppSettings
import ai.alal.desktop.data.KeyPlace
import ai.alal.desktop.data.LockState
import ai.alal.desktop.data.SettingsRepository
import ai.alal.desktop.data.ThemeChoice
import ai.alal.desktop.data.Vault
import ai.alal.desktop.data.WrongKeyException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

class EncryptedStoreTest {
    private val secret = "The heron lands at seven by the old pier"

    private fun write(db: AlalDatabase) = runBlocking {
        db.messages.insertSession(ChatSessionEntity("s1", "Birds", secret, 10))
        db.messages.insertMessage(MessageEntity(id = "m1", sessionId = "s1", text = secret, isUser = true, timestamp = 10))
        db.messages.insertMessage(
            MessageEntity(id = "m2", sessionId = "s1", text = "Noted.", isUser = false, timestamp = 11, thought = "A plan", tokensPerSecond = 7.5)
        )
    }

    @Test
    fun `conversations and messages come back after closing and reopening`() {
        val file = File(tempDir(), "alal.db")
        val key = randomKey()
        AlalDatabase.open(file, key).use(::write)
        AlalDatabase.open(file, key).use { db ->
            assertEquals(listOf("Birds"), db.messages.sessions().map { it.title })
            val rows = db.messages.messages("s1")
            assertEquals(listOf("m1", "m2"), rows.map { it.id })
            assertEquals(secret, rows[0].text)
            assertTrue(rows[0].isUser)
            assertNull(rows[0].thought)
            assertNull(rows[0].tokensPerSecond)
            assertEquals("A plan", rows[1].thought)
            assertEquals(7.5, rows[1].tokensPerSecond!!, 0.0)
        }
    }

    @Test
    fun `the wrong key does not open the database`() {
        val file = File(tempDir(), "alal.db")
        AlalDatabase.open(file, randomKey()).use(::write)
        assertThrows(WrongKeyException::class.java) { AlalDatabase.open(file, randomKey()) }
    }

    @Test
    fun `nothing written is readable in the files on disk`() {
        val dir = tempDir()
        val file = File(dir, "alal.db")
        AlalDatabase.open(file, randomKey()).use { db ->
            write(db)
            SettingsRepository(db.settings).update { it.copy(systemPrompt = secret) }
        }
        val files = dir.walkTopDown().filter { it.isFile }.toList()
        assertTrue(files.isNotEmpty())
        for (f in files) {
            val text = String(f.readBytes(), Charsets.ISO_8859_1)
            for (needle in listOf(secret, "heron", "Birds", "chat_sessions", "SQLite format 3")) {
                assertFalse("${f.name} contains \"$needle\" in plaintext", text.contains(needle))
            }
        }
    }

    @Test
    fun `the database is readable by its owner only`() {
        val dir = File(tempDir(), "alal")
        val file = File(dir, "alal.db")
        AlalDatabase.open(file, randomKey()).close()
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file.toPath())))
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(dir.toPath())))
    }

    @Test
    fun `settings are kept across a restart`() {
        val file = File(tempDir(), "alal.db")
        val key = randomKey()
        AlalDatabase.open(file, key).use { db ->
            SettingsRepository(db.settings).update {
                it.copy(
                    theme = ThemeChoice.Dark, threads = 6, contextTokens = 16384, temperature = 0.3f,
                    systemPrompt = "Answer briefly.", defaultModelPath = "/models/tiny.gguf",
                )
            }
        }
        AlalDatabase.open(file, key).use { db ->
            assertEquals(
                AppSettings(ThemeChoice.Dark, 6, 16384, 0.3f, "Answer briefly.", "/models/tiny.gguf"),
                SettingsRepository(db.settings).settings.value,
            )
        }
    }

    @Test
    fun `settings outside what the engine accepts are corrected`() {
        val fixed = AppSettings(threads = 500, contextTokens = 5000, temperature = 9f).normalized()
        assertEquals(AppSettings.MAX_THREADS, fixed.threads)
        assertEquals(4096, fixed.contextTokens)
        assertEquals(2.0f, fixed.temperature)
    }

    @Test
    fun `with a keyring the key is made once and reused`() {
        val dir = tempDir()
        val keyring = FakeKeyring()
        val first = Vault(dir, keyring).start() as LockState.Open
        assertEquals(KeyPlace.Keyring, first.keyKeptIn)
        first.database.use(::write)
        assertEquals(1, keyring.keys.size)
        val key = keyring.keys.values.single().copyOf()

        val second = Vault(dir, keyring).start() as LockState.Open
        second.database.use { assertEquals(secret, it.messages.messages("s1").first().text) }
        assertTrue(key.contentEquals(keyring.keys.values.single()))
        // The key is in the keyring only: no file in the data folder holds it.
        val hex = key.joinToString("") { "%02x".format(it) }
        dir.walkTopDown().filter { it.isFile }.forEach { f ->
            val bytes = f.readBytes()
            assertFalse(String(bytes, Charsets.ISO_8859_1).contains(hex))
            assertFalse(String(bytes, Charsets.ISO_8859_1).contains(String(key, Charsets.ISO_8859_1)))
        }
    }

    @Test
    fun `a database whose key left the keyring is not replaced`() {
        val dir = tempDir()
        val keyring = FakeKeyring()
        (Vault(dir, keyring).start() as LockState.Open).database.use(::write)
        keyring.keys.clear()
        assertTrue(Vault(dir, keyring).start() is LockState.Failed)
        assertTrue(keyring.keys.isEmpty())
    }

    @Test
    fun `without a keyring a passphrase locks and unlocks the data`() {
        val dir = tempDir()
        val keyring = FakeKeyring(reachable = false)
        val vault = Vault(dir, keyring)
        assertEquals(LockState.NeedsPassphrase(create = true), vault.start())

        val short = vault.unlock("short".toCharArray()) as LockState.NeedsPassphrase
        assertTrue(short.create && short.error != null)

        val created = vault.unlock("correct horse battery".toCharArray()) as LockState.Open
        assertEquals(KeyPlace.Passphrase, created.keyKeptIn)
        created.database.use(::write)

        val restarted = Vault(dir, keyring)
        assertEquals(LockState.NeedsPassphrase(create = false), restarted.start())
        val wrong = restarted.unlock("incorrect horse battery".toCharArray()) as LockState.NeedsPassphrase
        assertEquals("That passphrase is not right.", wrong.error)
        val opened = restarted.unlock("correct horse battery".toCharArray()) as LockState.Open
        opened.database.use { assertEquals(secret, it.messages.messages("s1").first().text) }

        // The passphrase itself is nowhere on disk.
        dir.walkTopDown().filter { it.isFile }.forEach { f ->
            assertFalse(String(f.readBytes(), Charsets.ISO_8859_1).contains("correct horse battery"))
        }
    }
}
