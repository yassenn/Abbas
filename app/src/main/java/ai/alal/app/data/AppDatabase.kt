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
    version = DbFileCheck.VERSION,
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
        private val INSTANCE = Once<AppDatabase>()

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

        /** v15 → v16: indexes only. Opening a chat and listing one source read the whole table before. */
        private val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_messages_sessionId_timestamp` ON `messages` (`sessionId`, `timestamp`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_ingested_items_source_timestamp` ON `ingested_items` (`source`, `timestamp`)")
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
         * Looks at the on-disk database before Room opens it with [passphrase].
         *
         * A file that can never be opened with our key (a legacy plaintext database, or one
         * encrypted under a different or lost key), or whose schema is older than the first
         * migration, is *moved aside*, never deleted: Room then creates a fresh encrypted
         * database and the user is told once. A file written by a newer version of the app is
         * not touched at all: this version works in a file of its own until the app is updated.
         * A file that merely could not be opened right now (busy, storage full or not ready)
         * is left alone. The encryption and the key are not touched here.
         *
         * @return the name of the database file Room must open
         */
        private fun checkDatabaseFile(context: Context, passphrase: ByteArray): String {
            val dbFile = context.getDatabasePath(DB_NAME)
            if (!dbFile.exists()) return DB_NAME

            val verdict = try {
                val db = SQLiteDatabase.openDatabase(
                    dbFile.absolutePath,
                    passphrase,
                    null,
                    SQLiteDatabase.OPEN_READONLY,
                    null,  // no hook
                    null   // no error handler
                )
                try {
                    DbFileCheck.forVersion(db.version)
                } finally {
                    db.close()
                }
            } catch (e: Exception) {
                DbFileCheck.afterOpenError(e, DbFileCheck.isPlaintext(dbFile))
            }
            val notices = context.getSharedPreferences(NOTICE_PREFS, Context.MODE_PRIVATE)
            val noted = notices.getString(KEY_NOTICE, null)
            if (verdict == DbFileCheck.Verdict.LEAVE_FOR_NEWER) {
                // Said once, not at every start.
                if (noted != NOTICE_NEWER_SHOWN) notices.edit().putString(KEY_NOTICE, NOTICE_NEWER).apply()
                return DbFileCheck.downgradeName(DB_NAME)
            }
            // Updated again: the next time an older version is installed, it is said again.
            if (noted == NOTICE_NEWER || noted == NOTICE_NEWER_SHOWN) notices.edit().remove(KEY_NOTICE).apply()
            if (verdict == DbFileCheck.Verdict.SET_ASIDE && quarantineDatabase(dbFile)) {
                notices.edit().putString(KEY_NOTICE, NOTICE_SET_ASIDE).apply()
            }
            return DB_NAME
        }

        /** Move an unreadable DB and its sidecar journals aside for recovery. True when the DB itself moved. */
        private fun quarantineDatabase(dbFile: File): Boolean {
            val dir = dbFile.parentFile ?: return false
            var moved = false
            for ((from, to) in DbFileCheck.asideNames(dbFile.name, System.currentTimeMillis())) {
                val source = File(dir, from)
                val target = File(dir, to)
                // Never onto an existing file: renaming would replace (destroy) it.
                val renamed = source.exists() && !target.exists() && source.renameTo(target)
                if (from == dbFile.name) {
                    // The database itself did not move: its journals stay with it.
                    if (!renamed) return false
                    moved = true
                }
            }
            return moved
        }

        private const val NOTICE_PREFS = "alal_notices"
        private const val KEY_NOTICE = "db_notice"
        private const val NOTICE_SET_ASIDE = "set_aside"
        private const val NOTICE_NEWER = "newer"
        private const val NOTICE_NEWER_SHOWN = "newer_shown"

        /** Says, in plain words, what happened to the saved data; null when there is nothing to say. */
        fun pendingNotice(context: Context): String? =
            when (context.getSharedPreferences(NOTICE_PREFS, Context.MODE_PRIVATE).getString(KEY_NOTICE, null)) {
                NOTICE_SET_ASIDE ->
                    "Alal could not open its saved chats and data, so it started with an empty store. " +
                        "The old data was kept on this phone and was not deleted."
                NOTICE_NEWER ->
                    "Your chats and data were saved by a newer version of Alal. They are untouched and " +
                        "will be back when you update. Until then this version starts empty, and what you " +
                        "save in it stays on the phone but is not shown after the update."
                else -> null
            }

        fun noticeShown(context: Context) {
            val notices = context.getSharedPreferences(NOTICE_PREFS, Context.MODE_PRIVATE)
            if (notices.getString(KEY_NOTICE, null) == NOTICE_NEWER) {
                notices.edit().putString(KEY_NOTICE, NOTICE_NEWER_SHOWN).apply()
            } else {
                notices.edit().remove(KEY_NOTICE).apply()
            }
        }

        fun getInstance(context: Context): AppDatabase = INSTANCE.get {
            // Load the SQLCipher native library (required before any DB operation).
            // sqlcipher-android dropped SQLiteDatabase.loadLibs(); it ships a
            // plain libsqlcipher.so instead.
            System.loadLibrary("sqlcipher")

            val passphrase = SecurityUtils.getDatabasePassphrase(context)
            val name = checkDatabaseFile(context, passphrase)

            val factory = SupportOpenHelperFactory(passphrase)
            // No destructive fallback: a schema Room cannot migrate was dealt with above, and
            // anything unforeseen fails loudly instead of silently wiping the user's data.
            Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                name
            )
                .openHelperFactory(factory)
                .addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16)
                .build()
        }
    }
}
