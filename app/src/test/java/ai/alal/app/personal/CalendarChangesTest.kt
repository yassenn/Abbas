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
        assertEquals(mapOf(7L to "No longer in the calendar: Dentist"), p.reword)

        // The next run finds both rows and has nothing to do.
        val stored = listOf(old.copy(body = p.reword.getValue(7)), p.insert.single().copy(id = 8))
        assertEquals(CalendarChanges.Plan(emptyList(), emptyMap()), plan(listOf(event("cal:1:5000", "Doctor")), stored))
    }

    @Test
    fun aCancelledOrMovedEventIsMarkedAndComesBack() {
        val row = event("cal:1:5000", "Dentist", id = 7)
        val gone = plan(emptyList(), listOf(row))
        assertEquals(mapOf(7L to "No longer in the calendar: Dentist"), gone.reword)
        val back = plan(listOf(event("cal:1:5000", "Dentist")), listOf(row.copy(body = gone.reword.getValue(7))))
        assertEquals(mapOf(7L to "Upcoming: Dentist"), back.reword)
        assertTrue(back.insert.isEmpty())
    }

    @Test
    fun eventsOutsideTheTimeThatWasReadAreNotCalledGone() {
        val past = event("cal:1:500", "Breakfast", at = 500, id = 1)
        val later = event("cal:2:9500", "Trip", at = 9_500, id = 2)
        assertTrue(plan(emptyList(), listOf(past, later)).reword.isEmpty())
    }
}
