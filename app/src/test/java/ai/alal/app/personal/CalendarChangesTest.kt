package ai.alal.app.personal

import ai.alal.app.data.IngestedItemEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarChangesTest {
    private val now = 1_000L
    private val until = 9_000L

    private fun event(key: String, text: String, at: Long = 5_000, id: Long = 0) =
        IngestedItemEntity(id = id, source = "CALENDAR", sourceKey = key, title = text, body = CalendarChanges.COMING + text, timestamp = at)

    private fun plan(read: List<IngestedItemEntity>, stored: List<IngestedItemEntity>) = CalendarChanges.plan(read, stored, now, until)

    @Test
    fun anUnchangedEventIsLeftAlone() {
        val p = plan(listOf(event("cal:1:5000", "Dentist")), listOf(event("cal:1:5000", "Dentist", id = 7)))
        assertTrue(p.insert.isEmpty() && p.reword.isEmpty())
    }

    @Test
    fun aRenamedEventIsStoredAgainAndTheOldNameIsMarked() {
        val old = event("cal:1:5000", "Dentist", id = 7)
        val p = plan(listOf(event("cal:1:5000", "Doctor")), listOf(old))
        assertEquals("Upcoming: Doctor", p.insert.single().body)
        assertTrue(p.insert.single().sourceKey != old.sourceKey)
        assertEquals(listOf(CalendarChanges.Reword(7, "No longer in the calendar: Dentist", true)), p.reword)

        // The next run finds both rows and has nothing to do.
        val stored = listOf(old.copy(body = p.reword.single().body), p.insert.single().copy(id = 8))
        assertEquals(CalendarChanges.Plan(emptyList(), emptyList()), plan(listOf(event("cal:1:5000", "Doctor")), stored))
    }

    @Test
    fun aCancelledOrMovedEventIsMarkedAndComesBack() {
        val row = event("cal:1:5000", "Dentist", id = 7)
        val gone = plan(emptyList(), listOf(row))
        assertEquals(listOf(CalendarChanges.Reword(7, "No longer in the calendar: Dentist", true)), gone.reword)
        val back = plan(listOf(event("cal:1:5000", "Dentist")), listOf(row.copy(body = gone.reword.single().body)))
        assertEquals(listOf(CalendarChanges.Reword(7, "Upcoming: Dentist", true)), back.reword)
        assertTrue(back.insert.isEmpty())
    }

    @Test
    fun eventsOutsideTheTimeThatWasReadAreNotCalledGone() {
        val past = event("cal:1:500", "Breakfast", at = 500, id = 1)
        val later = event("cal:2:9500", "Trip", at = 9_500, id = 2)
        assertTrue(plan(emptyList(), listOf(past, later)).reword.isEmpty())
    }

    @Test
    fun anotherTimeZoneIsNotAnotherEvent() {
        val here = event("cal:1:5000", "Dentist, Mon 28 Dec 23:30\u201300:15 at Rabat", id = 7).copy(summarized = true)
        val there = event("cal:1:5000", "Dentist, Tue 29 Dec 00:30\u201301:15 at Rabat")
        val p = plan(listOf(there), listOf(here))
        assertTrue(p.insert.isEmpty())
        assertEquals("only written differently", listOf(CalendarChanges.Reword(7, there.body, false)), p.reword)
        // A longer appointment is a change.
        assertEquals(1, plan(listOf(event("cal:1:5000", "Dentist, Mon 28 Dec 23:30\u201301:15 at Rabat")), listOf(here)).insert.size)
    }

    @Test
    fun goneIsDecidedByTheStartNotByTheLocalDay() {
        // An all-day event: stored under its local midnight, listed by its midnight in UTC.
        val notRead = event("cal:3:9000", "Holiday (all day)", at = 5_000, id = 3)
        assertTrue(plan(emptyList(), listOf(notRead)).reword.isEmpty())
    }
}
