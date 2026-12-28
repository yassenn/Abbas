package ai.alal.app.data

import ai.alal.app.data.DbFileCheck.Verdict
import android.database.sqlite.SQLiteDatabaseCorruptException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class DbFileCheckTest {
    private class OtherSqliteError(message: String) : RuntimeException(message)

    // ── Could not open ──────────────────────────────────────────────

    @Test fun aPlaintextDatabaseIsSetAside() {
        assertEquals(Verdict.SET_ASIDE, DbFileCheck.afterOpenError(RuntimeException("open failed"), plaintext = true))
    }

    @Test fun aDatabaseUnderAnotherKeyIsSetAside() {
        assertEquals(Verdict.SET_ASIDE, DbFileCheck.afterOpenError(SQLiteDatabaseCorruptException(), plaintext = false))
        assertEquals(
            Verdict.SET_ASIDE,
            DbFileCheck.afterOpenError(OtherSqliteError("file is not a database (code 26)"), plaintext = false)
        )
        assertEquals(
            Verdict.SET_ASIDE,
            DbFileCheck.afterOpenError(RuntimeException("wrapped", SQLiteDatabaseCorruptException()), plaintext = false)
        )
    }

    @Test fun aPassingErrorLeavesTheFileAlone() {
        for (error in listOf(
            OtherSqliteError("unable to open database file (code 14)"),
            OtherSqliteError("database is locked (code 5)"),
            OtherSqliteError("disk I/O error (code 10)"),
            OtherSqliteError("database or disk is full (code 13)"),
            IOException("storage not ready"),
            RuntimeException(),
            OutOfMemoryError()
        )) {
            assertEquals(error.toString(), Verdict.KEEP, DbFileCheck.afterOpenError(error, plaintext = false))
        }
    }

    // ── Opened, but which version ───────────────────────────────────

    @Test fun theCurrentAndEveryMigratableVersionIsKept() {
        for (v in DbFileCheck.OLDEST_MIGRATABLE..DbFileCheck.VERSION) assertEquals("v$v", Verdict.KEEP, DbFileCheck.forVersion(v))
    }

    @Test fun anEmptyFileIsKept() = assertEquals(Verdict.KEEP, DbFileCheck.forVersion(0))

    @Test fun aNewerDatabaseIsLeftUntouchedForTheNewerApp() {
        assertEquals(Verdict.LEAVE_FOR_NEWER, DbFileCheck.forVersion(DbFileCheck.VERSION + 1))
        // This version works in a file of its own, which is not the newer one or a set-aside one.
        val own = DbFileCheck.downgradeName("db")
        assertFalse(own == "db")
        assertFalse(DbFileCheck.asideNames("db", 1L).any { it.first == own || it.second == own })
    }

    @Test fun aVersionWithNoMigrationIsSetAsideNotWiped() {
        assertEquals(Verdict.SET_ASIDE, DbFileCheck.forVersion(1))
    }

    // ── Setting aside ───────────────────────────────────────────────

    @Test fun settingAsideTwiceNeverOverwritesTheFirst() {
        val first = DbFileCheck.asideNames("db", 1L).map { it.second }
        val second = DbFileCheck.asideNames("db", 2L).map { it.second }
        assertTrue("names must differ: $first / $second", first.intersect(second.toSet()).isEmpty())
        assertEquals(listOf("db", "db-wal", "db-shm", "db-journal"), DbFileCheck.asideNames("db", 1L).map { it.first })
        assertEquals(4, first.toSet().size)
    }

    @Test fun plaintextIsRecognisedByItsHeader() {
        val dir = File.createTempFile("dbcheck", "").apply { delete(); mkdirs() }
        try {
            val plain = File(dir, "plain").apply { writeBytes("SQLite format 3\u0000rest of the page".toByteArray(Charsets.US_ASCII)) }
            val encrypted = File(dir, "enc").apply { writeBytes(ByteArray(64) { (it * 37 + 11).toByte() }) }
            val short = File(dir, "short").apply { writeBytes("SQLite".toByteArray()) }
            assertTrue(DbFileCheck.isPlaintext(plain))
            assertFalse(DbFileCheck.isPlaintext(encrypted))
            assertFalse(DbFileCheck.isPlaintext(short))
            assertFalse(DbFileCheck.isPlaintext(File(dir, "missing")))
        } finally {
            dir.deleteRecursively()
        }
    }

    // ── One instance ────────────────────────────────────────────────

    @Test fun manyThreadsAskingAtOnceGetTheSameInstance() {
        val once = Once<Any>()
        val made = AtomicInteger()
        val go = CountDownLatch(1)
        val got = java.util.Collections.synchronizedList(ArrayList<Any>())
        val threads = List(12) {
            thread {
                go.await()
                got += once.get {
                    made.incrementAndGet()
                    Thread.sleep(40) // opening the database is slow: the others queue on the lock meanwhile
                    Any()
                }
            }
        }
        go.countDown()
        threads.forEach { it.join() }
        assertEquals("the database must be built once", 1, made.get())
        got.forEach { assertSame(got[0], it) }
    }

    @Test fun aFailedBuildIsTriedAgain() {
        val once = Once<String>()
        try { once.get { throw IllegalStateException("not yet") } } catch (_: IllegalStateException) { }
        assertEquals("ok", once.get { "ok" })
    }
}
