package ai.alal.app.agent

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** When a saved agent task runs. Pure date math, no Android. */
enum class ScheduleKind(val label: String) {
    ONCE("Once"), DAILY("Daily"), WEEKLY("Weekly"), MONTHLY("Monthly"), CUSTOM("Every few hours")
}

/**
 * [dayOfWeek] is 1 (Monday) to 7 (Sunday). [dayOfMonth] above the month's length means its
 * last day. [intervalHours] is for [ScheduleKind.CUSTOM], [onceAt] (epoch ms) for ONCE.
 */
data class ScheduleSpec(
    val kind: ScheduleKind,
    val hour: Int = 9,
    val minute: Int = 0,
    val dayOfWeek: Int = 1,
    val dayOfMonth: Int = 1,
    val intervalHours: Int = 6,
    val onceAt: Long = 0
)

object ScheduleMath {
    const val MAX_INTERVAL_HOURS = 24 * 14

    /** The first run strictly after [afterMs], or null when there is none (a one-off in the past). */
    fun nextRun(spec: ScheduleSpec, afterMs: Long, zone: ZoneId): Long? {
        val after = Instant.ofEpochMilli(afterMs).atZone(zone)
        val time = LocalTime.of(spec.hour.coerceIn(0, 23), spec.minute.coerceIn(0, 59))
        return when (spec.kind) {
            ScheduleKind.ONCE -> spec.onceAt.takeIf { it > afterMs }
            ScheduleKind.CUSTOM -> afterMs + spec.intervalHours.coerceIn(1, MAX_INTERVAL_HOURS) * 3_600_000L
            ScheduleKind.DAILY -> firstAfter(after) { day -> at(after.toLocalDate().plusDays(day.toLong()), time, zone) }
            ScheduleKind.WEEKLY -> {
                val target = DayOfWeek.of(spec.dayOfWeek.coerceIn(1, 7))
                firstAfter(after) { day ->
                    val date = after.toLocalDate().plusDays(day.toLong())
                    if (date.dayOfWeek == target) at(date, time, zone) else null
                }
            }
            ScheduleKind.MONTHLY -> {
                val wanted = spec.dayOfMonth.coerceIn(1, 31)
                firstAfter(after) { day ->
                    val date = after.toLocalDate().plusDays(day.toLong())
                    if (date.dayOfMonth == minOf(wanted, date.lengthOfMonth())) at(date, time, zone) else null
                }
            }
        }
    }

    /** Walks forward day by day; every repeating kind has a match within two months. */
    private fun firstAfter(after: ZonedDateTime, candidate: (Int) -> ZonedDateTime?): Long? {
        for (day in 0..62) {
            val c = candidate(day) ?: continue
            if (c.isAfter(after)) return c.toInstant().toEpochMilli()
        }
        return null
    }

    private fun at(date: LocalDate, time: LocalTime, zone: ZoneId): ZonedDateTime = ZonedDateTime.of(date, time, zone)

    fun describe(spec: ScheduleSpec, zone: ZoneId): String {
        val time = String.format(Locale.US, "%02d:%02d", spec.hour.coerceIn(0, 23), spec.minute.coerceIn(0, 59))
        return when (spec.kind) {
            ScheduleKind.ONCE -> "Once, " + formatTime(spec.onceAt, zone)
            ScheduleKind.DAILY -> "Daily at $time"
            ScheduleKind.WEEKLY ->
                "Every " + DayOfWeek.of(spec.dayOfWeek.coerceIn(1, 7)).getDisplayName(TextStyle.FULL, Locale.US) + " at $time"
            ScheduleKind.MONTHLY -> "Monthly on day ${spec.dayOfMonth.coerceIn(1, 31)} at $time"
            ScheduleKind.CUSTOM -> spec.intervalHours.coerceIn(1, MAX_INTERVAL_HOURS).let { if (it == 1) "Every hour" else "Every $it hours" }
        }
    }

    fun formatTime(ms: Long, zone: ZoneId): String =
        DateTimeFormatter.ofPattern("EEE d MMM yyyy, HH:mm", Locale.US).withZone(zone).format(Instant.ofEpochMilli(ms))
}
