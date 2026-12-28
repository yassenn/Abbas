package ai.alal.app.data

import android.database.sqlite.SQLiteDatabaseCorruptException
import java.io.File

/**
 * Decides what happens to the database file before Room opens it. Pure rules (no database
 * is opened here), so they can be unit tested. Nothing here ever deletes a file.
 */
internal object DbFileCheck {
    /** The schema version Room is built with. */
    const val VERSION = 15

    /** The oldest version a chain of migrations leads from. */
    const val OLDEST_MIGRATABLE = 2

    /**
     * KEEP: open it. SET_ASIDE: rename it (never delete) and start fresh. LEAVE_FOR_NEWER: do
     * not touch it at all and work in another file, so the newer app finds its data again.
     */
    enum class Verdict { KEEP, SET_ASIDE, LEAVE_FOR_NEWER }

    private val PLAINTEXT_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    /** True when [file] is an ordinary, unencrypted SQLite database (one written before encryption). */
    fun isPlaintext(file: File): Boolean = try {
        file.inputStream().use { input ->
            val head = ByteArray(PLAINTEXT_HEADER.size)
            input.read(head) == head.size && head.contentEquals(PLAINTEXT_HEADER)
        }
    } catch (_: Exception) {
        false
    }

    /**
     * The file could not be opened with the key. It is set aside only when it can never be
     * opened with it: a plaintext database, or one encrypted with another key (SQLite reports
     * both as "not a database"). Anything else (the file is busy, storage is full or not
     * ready, memory ran out) may pass, so the file is left exactly where it is.
     */
    fun afterOpenError(error: Throwable, plaintext: Boolean): Verdict {
        if (plaintext) return Verdict.SET_ASIDE
        val notADatabase = generateSequence(error) { it.cause }.take(8).any {
            it is SQLiteDatabaseCorruptException || it.message?.contains("not a database", ignoreCase = true) == true
        }
        return if (notADatabase) Verdict.SET_ASIDE else Verdict.KEEP
    }

    /**
     * The file opened and holds schema [found]. Room cannot open a newer one (an older app
     * installed over newer data): it is left exactly as it is for the newer app to come back
     * to. One older than the first migration cannot be brought up to [current]: it is set
     * aside. Neither is ever wiped.
     */
    fun forVersion(found: Int, current: Int = VERSION, oldestMigratable: Int = OLDEST_MIGRATABLE): Verdict = when {
        found <= 0 -> Verdict.KEEP // a new, empty file: Room creates the tables
        found > current -> Verdict.LEAVE_FOR_NEWER
        found < oldestMigratable -> Verdict.SET_ASIDE
        else -> Verdict.KEEP
    }

    /**
     * Where the database [name] and its journals go when set aside: old name to new name.
     * Every name carries [stamp], so a file set aside earlier is never overwritten.
     */
    /** The file this version works in while a newer version's database [name] is left untouched. */
    fun downgradeName(name: String, current: Int = VERSION): String = "${name}_v$current"

    fun asideNames(name: String, stamp: Long): List<Pair<String, String>> =
        listOf("", "-wal", "-shm", "-journal").map { "$name$it" to "$name.unreadable-$stamp$it" }
}

/** Holds one lazily made value: [get] makes it at most once, however many threads ask at the same time. */
internal class Once<T : Any> {
    @Volatile
    private var value: T? = null

    fun get(make: () -> T): T = value ?: synchronized(this) {
        // Checked again inside the lock: another thread may have made it while this one waited.
        value ?: make().also { value = it }
    }
}
