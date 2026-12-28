package ai.alal.app.personal

import ai.alal.app.data.IngestedItemEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CalendarChangesTest {
    private val now = 1_000L
    private val until = 9_000L

    private val other get() = event("cal:9:6000", "Lunch", at = 6_000, id = 9)

    private fun event(key: String, text: String, at: Long = 5_000, id: Long = 0) =
        IngestedItemEntity(id = id, source = "CALENDAR", sourceKey = key, title = text.substringBefore(","), body = CalendarChanges.COMING + text, timestamp = at)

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
        val gone = plan(listOf(other), listOf(row, other))
        assertEquals(listOf(CalendarChanges.Reword(7, "No longer in the calendar: Dentist", true)), gone.reword)
        val back = plan(listOf(event("cal:1:5000", "Dentist")), listOf(row.copy(body = gone.reword.single().body)))
        assertEquals(listOf(CalendarChanges.Reword(7, "Upcoming: Dentist", true)), back.reword)
        assertTrue(back.insert.isEmpty())
    }

    @Test
    fun eventsOutsideTheTimeThatWasReadAreNotCalledGone() {
        val past = event("cal:1:500", "Breakfast", at = 500, id = 1)
        val later = event("cal:2:9500", "Trip", at = 9_500, id = 2)
        assertTrue(plan(listOf(other), listOf(past, later, other)).reword.isEmpty())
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
        assertTrue(plan(listOf(other), listOf(notRead, other)).reword.isEmpty())
    }

    @Test
    fun anEmptyCalendarDoesNotCancelEverything() {
        assertTrue(plan(emptyList(), listOf(event("cal:1:5000", "Dentist", id = 7))).reword.isEmpty())
    }

    @Test
    fun aTimeInsideTheTitleIsPartOfTheTitle() {
        fun named(title: String, id: Long = 0) = event("cal:1:5000", "$title, Mon 28 Dec 09:00\u201310:00", id = id).copy(title = title)
        val p = plan(listOf(named("Swap Tue 29 Dec 11:00\u201312:00")), listOf(named("Swap Tue 29 Dec 13:00\u201314:00", id = 7)))
        assertEquals("stored next to the old one", 1, p.insert.size)
        assertEquals(true, p.reword.single().body.contains("13:00\u201314:00"))
    }

    @Test
    fun anAllDayEventWrittenWithAnotherDayIsTheSameEvent() {
        val old = event("cal:1:5000", "Holiday, Sun 27 Dec (all day)", id = 7)
        val p = plan(listOf(event("cal:1:5000", "Holiday, Mon 28 Dec (all day)")), listOf(old))
        assertTrue(p.insert.isEmpty())
        assertEquals("Upcoming: Holiday, Mon 28 Dec (all day)", p.reword.single().body)
    }
}
