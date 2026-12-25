package ai.alal.app.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import ai.alal.app.data.MessageEntity
import ai.alal.app.data.ChatSessionEntity
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.io.File

@Database(
    entities = [
        DocumentEntity::class, ChunkEntity::class, MessageEntity::class, ChatSessionEntity::class,
        IngestedItemEntity::class, DigestEntity::class, TodoEntity::class, LocationPointEntity::class,
        SummaryLinkEntity::class, SummaryPromptEntity::class, PersonalIndexEntity::class,
        AgentTaskEntity::class, AgentStepEntity::class, AgentScheduleEntity::class, AgentSkillEntity::class, AgentMemoryEntity::class,
        ProjectEntity::class, ProjectChatEntity::class, ProjectTaskEntity::class, ProjectFileEntity::class, ProjectNoteEntity::class,
        PluginEntity::class
    ],
    version = 15,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun knowledgeDao(): KnowledgeDao

    abstract fun messageDao(): MessageDao

    abstract fun personalDao(): PersonalDao

    abstract fun personalIndexDao(): PersonalIndexDao

    abstract fun agentDao(): AgentDao

    abstract fun projectDao(): ProjectDao
    abstract fun pluginDao(): PluginDao

    companion object {
        @Volatile private var INSTANCE: AppDatabase? = null

        /** Database file name (also used as the Room DB name). */
        private const val DB_NAME = "knowledge_database"

        /**
         * v2 → v3: documents gained an owning [DocumentEntity.sessionId] so their chunks
         * are only retrievable inside the chat that attached them. Existing documents are
         * left with a null sessionId (unattached legacy rows) rather than being deleted.
         */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE documents ADD COLUMN sessionId TEXT")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_documents_sessionId ON documents(sessionId)")
            }
        }

        /**
         * v3 → v4: phone-activity tables for the Summaries & To-dos tab. Additive only,
         * so existing chats and documents are untouched. Column types and index names
         * mirror what Room generates for the entities (validated on open).
         */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `ingested_items` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `source` TEXT NOT NULL, " +
                        "`sourceKey` TEXT NOT NULL, `app` TEXT, `sender` TEXT, `title` TEXT, " +
                        "`body` TEXT NOT NULL, `timestamp` INTEGER NOT NULL, `summarized` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_ingested_items_sourceKey` ON `ingested_items` (`sourceKey`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_ingested_items_timestamp` ON `ingested_items` (`timestamp`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_ingested_items_summarized` ON `ingested_items` (`summarized`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `digests` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `createdAt` INTEGER NOT NULL, " +
                        "`periodStart` INTEGER NOT NULL, `periodEnd` INTEGER NOT NULL, " +
                        "`itemCount` INTEGER NOT NULL, `summary` TEXT NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_digests_createdAt` ON `digests` (`createdAt`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `todos` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `text` TEXT NOT NULL, " +
                        "`dueAt` INTEGER, `origin` TEXT, `digestId` INTEGER, " +
                        "`done` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_todos_done` ON `todos` (`done`)")
            }
        }

        /** v4 → v5: raw location fixes for the Location source (places & visits). */
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `location_points` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `latitude` REAL NOT NULL, " +
                        "`longitude` REAL NOT NULL, `accuracy` REAL NOT NULL, `time` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_location_points_time` ON `location_points` (`time`)")
            }
        }

        /** v5 → v6: summaries become independent records with parent links (see [SummaryMigration]). */
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                SummaryMigration.STATEMENTS_5_6.forEach { db.execSQL(it) }
            }
        }

        /** v6 → v7: results of custom prompts keep their instruction; saved prompt presets table. */
        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE digests ADD COLUMN prompt TEXT")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS summary_prompts " +
                        "(id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, prompt TEXT NOT NULL)"
                )
            }
        }

        /** v7 → v8: search index over collected items (additive; backfilled by the indexer). */
        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `personal_index` (`itemId` INTEGER NOT NULL, " +
                        "`source` TEXT NOT NULL, `timestamp` INTEGER NOT NULL, `text` TEXT NOT NULL, " +
                        "PRIMARY KEY(`itemId`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_personal_index_source` ON `personal_index` (`source`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_personal_index_timestamp` ON `personal_index` (`timestamp`)")
            }
        }

        /** v8 → v9: agent task runs and their step logs (additive; nothing existing is touched). */
        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `agent_tasks` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `goal` TEXT NOT NULL, " +
                        "`status` TEXT NOT NULL, `approvalMode` INTEGER NOT NULL, `maxSteps` INTEGER NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL, `result` TEXT)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_agent_tasks_createdAt` ON `agent_tasks` (`createdAt`)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `agent_steps` (" +
                        "`taskId` INTEGER NOT NULL, `stepIndex` INTEGER NOT NULL, `kind` TEXT NOT NULL, " +
                        "`summary` TEXT NOT NULL, `toolName` TEXT, `argsJson` TEXT, `risk` TEXT, " +
                        "`resultSnippet` TEXT, `status` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`taskId`, `stepIndex`))"
                )
            }
        }

        /** v9 → v10: scheduled agent tasks, and which schedule started a run (additive). */
        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `agent_schedules` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `goal` TEXT NOT NULL, `kind` TEXT NOT NULL, " +
                        "`hour` INTEGER NOT NULL, `minute` INTEGER NOT NULL, `dayOfWeek` INTEGER NOT NULL, " +
                        "`dayOfMonth` INTEGER NOT NULL, `intervalHours` INTEGER NOT NULL, `onceAt` INTEGER NOT NULL, " +
                        "`enabled` INTEGER NOT NULL, `allowedTools` TEXT NOT NULL, `maxSteps` INTEGER NOT NULL, " +
                        "`minBattery` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, `nextRunAt` INTEGER, " +
                        "`lastRunAt` INTEGER, `lastStatus` TEXT, `lastTaskId` INTEGER)"
                )
                db.execSQL("ALTER TABLE `agent_tasks` ADD COLUMN `scheduleId` INTEGER")
            }
        }

        /** v10 → v11: installed agent skills (additive). */
        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `agent_skills` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `description` TEXT NOT NULL, " +
                        "`instructions` TEXT NOT NULL, `tools` TEXT NOT NULL, `templates` TEXT NOT NULL, " +
                        "`enabled` INTEGER NOT NULL, `builtIn` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_agent_skills_name` ON `agent_skills` (`name`)")
            }
        }

        /** v11 → v12: the agent's memory of preferences, corrections and facts (additive). */
        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `agent_memories` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `kind` TEXT NOT NULL, `text` TEXT NOT NULL, " +
                        "`createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_agent_memories_updatedAt` ON `agent_memories` (`updatedAt`)")
            }
        }

        /** v12 → v13: replies written by a cloud model are marked with who wrote them (additive). */
        private val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `messages` ADD COLUMN `cloudModel` TEXT")
            }
        }

        /** v13 → v14: projects, with their chats, tasks, files and notes (new tables only). */
        private val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `plugins` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `description` TEXT NOT NULL, `version` TEXT NOT NULL, `content` TEXT NOT NULL, `enabled` INTEGER NOT NULL, `builtIn` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)")
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_plugins_name` ON `plugins` (`name`)")
            }
        }

        private val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `projects` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `name` TEXT NOT NULL, `instructions` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, `updatedAt` INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_projects_updatedAt` ON `projects` (`updatedAt`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `project_chats` (`sessionId` TEXT NOT NULL, `projectId` INTEGER NOT NULL, `addedAt` INTEGER NOT NULL, PRIMARY KEY(`sessionId`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_project_chats_projectId` ON `project_chats` (`projectId`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `project_tasks` (`taskId` INTEGER NOT NULL, `projectId` INTEGER NOT NULL, `addedAt` INTEGER NOT NULL, PRIMARY KEY(`taskId`))")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_project_tasks_projectId` ON `project_tasks` (`projectId`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `project_files` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `projectId` INTEGER NOT NULL, `name` TEXT NOT NULL, `text` TEXT NOT NULL, `addedAt` INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_project_files_projectId` ON `project_files` (`projectId`)")
                db.execSQL("CREATE TABLE IF NOT EXISTS `project_notes` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `projectId` INTEGER NOT NULL, `text` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_project_notes_projectId` ON `project_notes` (`projectId`)")
            }
        }

        /**
         * Ensures the on-disk DB is one SQLCipher can open with [passphrase].
         *
         * If the existing file cannot be opened with our passphrase it is either a
         * legacy plaintext database or one encrypted under a different/lost key.
         * In that case the file (and its journals) is *moved aside* rather than
         * deleted, so no user data is ever destroyed, and Room is then free to
         * create a fresh encrypted database.
         */
        private fun migratePlaintextToEncrypted(context: Context, passphrase: ByteArray) {
            val dbFile = context.getDatabasePath(DB_NAME)
            if (!dbFile.exists()) return

            try {
                // Try opening with SQLCipher and the real passphrase.
                // If it works, the DB is already encrypted — nothing to do.
                val db = SQLiteDatabase.openDatabase(
                    dbFile.absolutePath,
                    passphrase,
                    null,
                    SQLiteDatabase.OPEN_READONLY,
                    null,  // no hook
                    null   // no error handler
                )
                db.close()
            } catch (_: Exception) {
                // Not openable with our passphrase (plaintext legacy DB, or a DB
                // encrypted under a different key). Preserve it — rename, don't delete.
                quarantineDatabase(dbFile)
            }
        }

        /** Move an unreadable DB and its sidecar journals aside for recovery. */
        private fun quarantineDatabase(dbFile: File) {
            val stamped = dbFile.absolutePath + ".unreadable-" + System.currentTimeMillis()
            dbFile.renameTo(File(stamped))
            for (ext in listOf("-wal", "-shm", "-journal")) {
                val sidecar = File(dbFile.absolutePath + ext)
                if (sidecar.exists()) sidecar.renameTo(File(sidecar.absolutePath + ".unreadable"))
            }
        }

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                // Load the SQLCipher native library (required before any DB operation).
                // sqlcipher-android dropped SQLiteDatabase.loadLibs(); it ships a
                // plain libsqlcipher.so instead.
                System.loadLibrary("sqlcipher")

                val passphrase = SecurityUtils.getDatabasePassphrase(context)
                migratePlaintextToEncrypted(context, passphrase)

                val factory = SupportOpenHelperFactory(passphrase)
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    DB_NAME
                )
                    .openHelperFactory(factory)
                    .addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15)
                    .fallbackToDestructiveMigration()
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
