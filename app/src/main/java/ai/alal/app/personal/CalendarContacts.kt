package ai.alal.app.personal

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.provider.CalendarContract
import android.provider.ContactsContract
import androidx.room.withTransaction
import ai.alal.app.BuildConfig
import ai.alal.app.data.AppDatabase
import ai.alal.app.data.IngestedItemEntity
import ai.alal.app.data.PersonalSource
import ai.alal.app.data.textKey
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * What to store after reading the calendar again. An event that was changed gets a row of its own,
 * and the row of one that was changed, moved or cancelled says so. No row is ever deleted. Pure.
 */
internal object CalendarChanges {
    const val COMING = "Upcoming: "
    const val GONE = "No longer in the calendar: "

    /** New text for the stored row [id]. [news]: the event itself changed, not only how it is written. */
    data class Reword(val id: Long, val body: String, val news: Boolean)

    data class Plan(val insert: List<IngestedItemEntity>, val reword: List<Reword>)

    private val time = Regex(
        "[A-Z][a-z]{2} \\d{1,2} [A-Z][a-z]{2} (?:(\\d{2}):(\\d{2})\u2013(\\d{2}):(\\d{2})|\\(all day\\))"
    )

    private fun words(body: String) = body.removePrefix(COMING).removePrefix(GONE)

    /**
     * The event without the time zone its hours were written in: only how long it takes. When it
     * starts is part of the key. Else every event would look changed after a flight.
     */
    private fun event(item: IngestedItemEntity): String {
        val text = words(item.body)
        // Only the time after the title: a title can have a time in it, which is the user's text.
        val m = time.find(text, if (text.startsWith(item.title.orEmpty())) item.title.orEmpty().length else 0) ?: return text
        val (h1, m1, h2, m2) = m.destructured
        val length = if (h1.isEmpty()) "all day"
        else "${((h2.toInt() * 60 + m2.toInt()) - (h1.toInt() * 60 + m1.toInt()) + 1440) % 1440} min"
        return text.replaceRange(m.range, length)
    }

    /** The start in a key ("cal:id:start" or "cal:id:start:version"), or null. */
    private fun startOf(key: String): Long? = key.split(':').getOrNull(2)?.toLongOrNull()

    /**
     * [read] is what the calendar holds now, [stored] the calendar rows around that time. Only
     * events that start between [now] and [until] can be gone: outside it the calendar was not read.
     */
    fun plan(read: List<IngestedItemEntity>, stored: List<IngestedItemEntity>, now: Long, until: Long): Plan {
        val byKey = stored.associateBy { it.sourceKey }
        val insert = mutableListOf<IngestedItemEntity>()
        val reword = mutableListOf<Reword>()
        val current = HashSet<String>()
        for (item in read) {
            val first = byKey[item.sourceKey]
            // The first version keeps the plain key, which older versions of the app also used.
            val key = if (first == null || event(first) == event(item)) item.sourceKey
            else "${item.sourceKey}:${textKey(event(item))}"
            if (!current.add(key)) continue
            val row = byKey[key]
            if (row == null) insert += item.copy(sourceKey = key)
            // It is back in the calendar, or the phone is in another time zone.
            else if (row.body != item.body) reword += Reword(row.id, item.body, news = row.body.startsWith(GONE))
        }
        // Nothing at all is more often a calendar that is still syncing than a week of cancellations.
        if (read.isEmpty()) return Plan(insert, reword)
        for (row in stored) {
            val start = startOf(row.sourceKey) ?: continue
            if (start > now && start < until && row.sourceKey !in current && row.body.startsWith(COMING)) {
                reword += Reword(row.id, GONE + words(row.body), news = true)
            }
        }
        return Plan(insert, reword)
    }
}

/** Upcoming calendar events (next 7 days); each version of an event is stored once. */
object CalendarCollector {

    private const val DAY_MS = 24L * 60 * 60 * 1000
    private const val WINDOW_MS = 7 * DAY_MS
    private const val MAX_EVENTS = 100

    /**
     * The event's time as text, and the moment it starts on this phone. The calendar stores an
     * all-day event as midnight UTC, which in local time can be the day before.
     */
    internal fun whenOf(begin: Long, end: Long, allDay: Boolean, zone: TimeZone = TimeZone.getDefault()): Pair<String, Long> {
        fun format(pattern: String, at: Long, z: TimeZone) =
            SimpleDateFormat(pattern, Locale.US).apply { timeZone = z }.format(Date(at))
        if (!allDay) return "${format("EEE d MMM HH:mm", begin, zone)}–${format("HH:mm", end, zone)}" to begin
        val utc = TimeZone.getTimeZone("UTC")
        val day = Calendar.getInstance(utc).apply { timeInMillis = begin }
        val local = Calendar.getInstance(zone).apply {
            clear()
            set(day.get(Calendar.YEAR), day.get(Calendar.MONTH), day.get(Calendar.DAY_OF_MONTH))
        }
        return "${format("EEE d MMM", begin, utc)} (all day)" to local.timeInMillis
    }

    suspend fun collect(context: Context, settings: PersonalSettings): List<IngestedItemEntity> {
        if (!settings.calendarEnabled || !settings.hasPermission(Manifest.permission.READ_CALENDAR)) return emptyList()
        val now = System.currentTimeMillis()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, now)
            ContentUris.appendId(it, now + WINDOW_MS)
        }.build()
        val out = mutableListOf<IngestedItemEntity>()
        var complete = false
        var lastStart = now
        try {
            context.contentResolver.query(
                uri,
                arrayOf(
                    CalendarContract.Instances.EVENT_ID,
                    CalendarContract.Instances.TITLE,
                    CalendarContract.Instances.BEGIN,
                    CalendarContract.Instances.END,
                    CalendarContract.Instances.EVENT_LOCATION,
                    CalendarContract.Instances.ALL_DAY
                ),
                null, null, "${CalendarContract.Instances.BEGIN} ASC"
            )?.use { c ->
                while (c.moveToNext() && out.size < MAX_EVENTS) {
                    val id = c.getLong(0)
                    val title = c.getString(1)?.takeIf { it.isNotBlank() } ?: "(no title)"
                    val begin = c.getLong(2)
                    lastStart = begin
                    val end = c.getLong(3)
                    val place = c.getString(4)?.takeIf { it.isNotBlank() }
                    val allDay = c.getInt(5) == 1
                    val (whenText, at) = whenOf(begin, end, allDay)
                    out += IngestedItemEntity(
                        source = PersonalSource.CALENDAR.name,
                        sourceKey = "cal:$id:$begin",
                        title = title,
                        body = CalendarChanges.COMING + "$title, $whenText" + (place?.let { " at $it" } ?: ""),
                        timestamp = at
                    )
                }
                complete = true
            }
        } catch (e: Exception) {
            if (BuildConfig.DEBUG) android.util.Log.w("Personal", "Calendar read failed", e)
        }
        // A calendar that could not be read says nothing about which events are gone.
        if (!complete) return emptyList()
        val until = if (out.size < MAX_EVENTS) now + WINDOW_MS else lastStart
        val db = AppDatabase.getInstance(context)
        val stored = db.personalDao().queryItems(
            "%", PersonalSource.CALENDAR.name, now - 2 * DAY_MS, now + WINDOW_MS + 2 * DAY_MS, 2_000
        )
        val plan = CalendarChanges.plan(out, stored, now, until)
        if (plan.reword.isNotEmpty()) {
            // Together: their search text is made again from the new words.
            db.withTransaction {
                for (r in plan.reword) db.personalDao().rewordItem(r.id, r.body, r.news)
                db.personalIndexDao().deleteFor(plan.reword.map { it.id })
            }
            ai.alal.app.personal.index.PersonalIndexWorker.enqueue(context.applicationContext)
        }
        return plan.insert
    }
}

data class ContactMatch(val name: String, val phones: List<String>, val emails: List<String>)

/** Looks people up by name, for chat answers and for resolving message recipients. */
object ContactsDirectory {

    fun canRead(context: Context) = PersonalSettings(context).hasPermission(Manifest.permission.READ_CONTACTS)

    /** Contacts whose display name contains [query] (case-insensitive), best matches first. */
    fun find(context: Context, query: String, limit: Int = 5): List<ContactMatch> {
        val q = query.trim()
        if (q.length < 2 || !canRead(context)) return emptyList()
        val found = ArrayList<Pair<Long, String>>()
        try {
            context.contentResolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME_PRIMARY),
                "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} LIKE ?",
                arrayOf("%$q%"),
                // Android no longer counts how often someone is contacted: that order was random.
                "${ContactsContract.Contacts.STARRED} DESC, ${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} ASC"
            )?.use { c ->
                while (c.moveToNext()) found += c.getLong(0) to c.getString(1).orEmpty()
            }
        } catch (e: Exception) {
            if (BuildConfig.DEBUG) android.util.Log.w("Personal", "Contacts read failed", e)
            return emptyList()
        }
        return bestFirst(found, q, limit)
            .map { (id, name) -> ContactMatch(name, phones(context, id), emails(context, id)) }
    }

    /**
     * The [limit] best of [found]: exact names first ("Mom" before "Mom's dentist"), then names
     * with [q] as a whole word, then the rest ("Tom" in "Tomlinson"). Equal ones keep their order.
     */
    internal fun bestFirst(found: List<Pair<Long, String>>, q: String, limit: Int): List<Pair<Long, String>> =
        found.distinctBy { it.first }.sortedBy { (_, name) ->
            when {
                name.equals(q, ignoreCase = true) -> 0
                " ${name.lowercase()} ".contains(" ${q.lowercase()} ") -> 1
                else -> 2
            }
        }.take(limit)

    private fun phones(context: Context, id: Long): List<String> = values(
        context, ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
        ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.CONTACT_ID, id
    )

    private fun emails(context: Context, id: Long): List<String> = values(
        context, ContactsContract.CommonDataKinds.Email.CONTENT_URI,
        ContactsContract.CommonDataKinds.Email.ADDRESS, ContactsContract.CommonDataKinds.Email.CONTACT_ID, id
    )

    private fun values(context: Context, uri: android.net.Uri, column: String, idColumn: String, id: Long): List<String> =
        try {
            context.contentResolver.query(uri, arrayOf(column), "$idColumn = ?", arrayOf(id.toString()), null)
                ?.use { c -> buildList { while (c.moveToNext()) c.getString(0)?.let { add(it) } } }
                .orEmpty().distinct()
        } catch (_: Exception) {
            emptyList()
        }
}
