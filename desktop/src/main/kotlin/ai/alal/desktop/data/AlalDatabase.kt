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
 * `documents`, `chunks`, `digests` and `summary_links` likewise mirror Room's tables for the
 * Android entities of the same names. `settings`, `chat_options` and `message_sources` are the
 * desktop's own (Android keeps settings in encrypted preferences).
 */
class AlalDatabase private constructor(private val connection: Connection, val file: File) : AutoCloseable {
    val messages = DesktopMessageDao(connection)
    val settings = SettingsDao(connection)
    val knowledge = DesktopKnowledgeDao(connection)
    val summaries = DesktopSummaryStore(connection)
    val images = DesktopImageDao(connection)
    val agent = DesktopAgentDao(connection)
    val mail = DesktopMailDao(connection)

    override fun close() {
        synchronized(connection) { runCatching { connection.close() } }
    }

    companion object {
        const val KEY_BYTES = 32
        private const val SCHEMA_VERSION = 5

        private val SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS `chat_sessions` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, " +
                "`lastMessage` TEXT NOT NULL, `timestamp` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            "CREATE TABLE IF NOT EXISTS `messages` (`id` TEXT NOT NULL, `sessionId` TEXT NOT NULL, " +
                "`text` TEXT NOT NULL, `isUser` INTEGER NOT NULL, `timestamp` INTEGER NOT NULL, `thought` TEXT, " +
                "`thoughtTimeMs` INTEGER, `generationTimeMs` INTEGER, `tokensPerSecond` REAL, `cloudModel` TEXT, " +
                "PRIMARY KEY(`id`))",
            "CREATE INDEX IF NOT EXISTS `index_messages_sessionId` ON `messages` (`sessionId`)",
            "CREATE TABLE IF NOT EXISTS `settings` (`key` TEXT NOT NULL, `value` TEXT NOT NULL, PRIMARY KEY(`key`))",
            "CREATE TABLE IF NOT EXISTS `documents` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `title` TEXT NOT NULL, " +
                "`contentUri` TEXT NOT NULL, `sessionId` TEXT, `addedAt` INTEGER NOT NULL)",
            "CREATE INDEX IF NOT EXISTS `index_documents_sessionId` ON `documents` (`sessionId`)",
            "CREATE TABLE IF NOT EXISTS `chunks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `docId` INTEGER NOT NULL, " +
                "`ordinal` INTEGER NOT NULL, `text` TEXT NOT NULL, " +
                "FOREIGN KEY(`docId`) REFERENCES `documents`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)",
            "CREATE INDEX IF NOT EXISTS `index_chunks_docId` ON `chunks` (`docId`)",
            "CREATE TABLE IF NOT EXISTS `digests` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `createdAt` INTEGER NOT NULL, " +
                "`periodStart` INTEGER NOT NULL, `periodEnd` INTEGER NOT NULL, `itemCount` INTEGER NOT NULL, `summary` TEXT NOT NULL, " +
                "`title` TEXT, `updatedAt` INTEGER NOT NULL DEFAULT 0, `pinned` INTEGER NOT NULL DEFAULT 0, `sourceRef` TEXT, `prompt` TEXT)",
            "CREATE INDEX IF NOT EXISTS `index_digests_createdAt` ON `digests` (`createdAt`)",
            "CREATE TABLE IF NOT EXISTS `summary_links` (`childId` INTEGER NOT NULL, `parentId` INTEGER NOT NULL, " +
                "PRIMARY KEY(`childId`, `parentId`), " +
                "FOREIGN KEY(`childId`) REFERENCES `digests`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE, " +
                "FOREIGN KEY(`parentId`) REFERENCES `digests`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE)",
            "CREATE INDEX IF NOT EXISTS `index_summary_links_parentId` ON `summary_links` (`parentId`)",
            // Generated images, with what they were made from. The picture is the PNG file's bytes.
            "CREATE TABLE IF NOT EXISTS `images` (`id` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `prompt` TEXT NOT NULL, " +
                "`negative` TEXT NOT NULL, `width` INTEGER NOT NULL, `height` INTEGER NOT NULL, `steps` INTEGER NOT NULL, " +
                "`guidance` REAL NOT NULL, `seed` INTEGER NOT NULL, `model` TEXT NOT NULL, `seconds` REAL NOT NULL, " +
                "`png` BLOB NOT NULL, PRIMARY KEY(`id`))",
            // Mail, in the table the Android app keeps collected messages in.
            "CREATE TABLE IF NOT EXISTS `ingested_items` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `source` TEXT NOT NULL, `sourceKey` TEXT NOT NULL, `app` TEXT, `sender` TEXT, `title` TEXT, `body` TEXT NOT NULL, `timestamp` INTEGER NOT NULL, `summarized` INTEGER NOT NULL)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_ingested_items_sourceKey` ON `ingested_items` (`sourceKey`)",
            "CREATE INDEX IF NOT EXISTS `index_ingested_items_timestamp` ON `ingested_items` (`timestamp`)",
            "CREATE INDEX IF NOT EXISTS `index_ingested_items_summarized` ON `ingested_items` (`summarized`)",
            // Whether a conversation answers from the document library.
            // The agent's tables, as the Android app's Room schema has them.
            "CREATE TABLE IF NOT EXISTS `agent_tasks` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `goal` TEXT NOT NULL, `status` TEXT NOT NULL, `approvalMode` INTEGER NOT NULL, `maxSteps` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `result` TEXT, `scheduleId` INTEGER)",
            "CREATE INDEX IF NOT EXISTS `index_agent_tasks_createdAt` ON `agent_tasks` (`createdAt`)",
            "CREATE TABLE IF NOT EXISTS `agent_steps` (`taskId` INTEGER NOT NULL, `stepIndex` INTEGER NOT NULL, `kind` TEXT NOT NULL, `summary` TEXT NOT NULL, `toolName` TEXT, `argsJson` TEXT, `risk` TEXT, `resultSnippet` TEXT, `status` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`taskId`, `stepIndex`))",
            "CREATE TABLE IF NOT EXISTS `agent_schedules` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `goal` TEXT NOT NULL, `kind` TEXT NOT NULL, `hour` INTEGER NOT NULL, `minute` INTEGER NOT NULL, `dayOfWeek` INTEGER NOT NULL, `dayOfMonth` INTEGER NOT NULL, `intervalHours` INTEGER NOT NULL, `onceAt` INTEGER NOT NULL, `enabled` INTEGER NOT NULL, `allowedTools` TEXT NOT NULL, `maxSteps` INTEGER NOT NULL, `minBattery` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `nextRunAt` INTEGER, `lastRunAt` INTEGER, `lastStatus` TEXT, `lastTaskId` INTEGER)",
            "CREATE TABLE IF NOT EXISTS `agent_skills` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `description` TEXT NOT NULL, `instructions` TEXT NOT NULL, `tools` TEXT NOT NULL, `templates` TEXT NOT NULL, `enabled` INTEGER NOT NULL, `builtIn` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_agent_skills_name` ON `agent_skills` (`name`)",
            "CREATE TABLE IF NOT EXISTS `agent_memories` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `kind` TEXT NOT NULL, `text` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)",
            "CREATE INDEX IF NOT EXISTS `index_agent_memories_updatedAt` ON `agent_memories` (`updatedAt`)",
            "CREATE TABLE IF NOT EXISTS `chat_options` (`sessionId` TEXT NOT NULL, `useDocuments` INTEGER NOT NULL, PRIMARY KEY(`sessionId`))",
            // The documents a reply was written from, shown under it.
            "CREATE TABLE IF NOT EXISTS `message_sources` (`messageId` TEXT NOT NULL, `ordinal` INTEGER NOT NULL, " +
                "`title` TEXT NOT NULL, PRIMARY KEY(`messageId`, `ordinal`))",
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
                    // Deleting a document deletes its chunks, as on Android.
                    s.execute("PRAGMA foreign_keys = ON")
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
