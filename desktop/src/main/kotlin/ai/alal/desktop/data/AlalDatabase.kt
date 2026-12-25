package ai.alal.desktop.data

import org.sqlite.mc.SQLiteMCSqlCipherConfig
import java.io.File
import java.sql.Connection
import java.sql.SQLException

/** The key did not open the database (wrong key, or the file is not an Alal database). */
class WrongKeyException : Exception("The database could not be opened with this key.")

/**
 * Alal's database on the desktop: one SQLite file, every page encrypted in the SQLCipher 4
 * format with a 256-bit key. Nothing is written to it, or next to it, in plaintext.
 *
 * `chat_sessions` and `messages` have the tables and columns Room creates for the Android
 * app's ChatSessionEntity and MessageEntity, so data can later move between the two.
 * `settings` is the desktop's own (Android keeps settings in encrypted preferences).
 */
class AlalDatabase private constructor(private val connection: Connection, val file: File) : AutoCloseable {
    val messages = DesktopMessageDao(connection)
    val settings = SettingsDao(connection)

    override fun close() {
        synchronized(connection) { runCatching { connection.close() } }
    }

    companion object {
        const val KEY_BYTES = 32
        private const val SCHEMA_VERSION = 1

        private val SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS `chat_sessions` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, " +
                "`lastMessage` TEXT NOT NULL, `timestamp` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `messages` (`id` TEXT NOT NULL, `sessionId` TEXT NOT NULL, " +
                "`text` TEXT NOT NULL, `isUser` INTEGER NOT NULL, `timestamp` INTEGER NOT NULL, `thought` TEXT, " +
                "`thoughtTimeMs` INTEGER, `generationTimeMs` INTEGER, `tokensPerSecond` REAL, `cloudModel` TEXT, " +
                "PRIMARY KEY(`id`))",
            "CREATE INDEX IF NOT EXISTS `index_messages_sessionId` ON `messages` (`sessionId`)",
            "CREATE TABLE IF NOT EXISTS `settings` (`key` TEXT NOT NULL, `value` TEXT NOT NULL, PRIMARY KEY(`key`))",
        )

        /**
         * Opens the database at [file], creating it when it does not exist.
         * [key] is the raw 256-bit key; it is not kept by this class.
         * @throws WrongKeyException when [key] does not open an existing database
         */
        fun open(file: File, key: ByteArray): AlalDatabase {
            require(key.size == KEY_BYTES) { "The database key must be $KEY_BYTES bytes." }
            DataDir.prepare(file.absoluteFile.parentFile)
            DataDir.ownerOnly(file)
            // With the wrong key the driver already fails here, on its own first read.
            val connection = try {
                SQLiteMCSqlCipherConfig.getV4Defaults()
                    .withRawUnsaltedKey(key)
                    .build()
                    .createConnection("jdbc:sqlite:" + file.absolutePath)
            } catch (e: SQLException) {
                throw WrongKeyException()
            }
            try {
                connection.createStatement().use { s ->
                    // The first real read: fails here when the key is wrong.
                    s.executeQuery("SELECT count(*) FROM sqlite_master").use { it.next() }
                    // Sorting and temporary tables stay in memory, never in a plaintext temp file.
                    s.execute("PRAGMA temp_store = MEMORY")
                    s.execute("PRAGMA secure_delete = ON")
                    SCHEMA.forEach(s::execute)
                    s.execute("PRAGMA user_version = $SCHEMA_VERSION")
                }
            } catch (e: SQLException) {
                runCatching { connection.close() }
                throw WrongKeyException()
            }
            return AlalDatabase(connection, file)
        }
    }
}
