package ai.alal.app.personal

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.provider.CalendarContract
import android.provider.ContactsContract
import ai.alal.app.BuildConfig
import ai.alal.app.data.AppDatabase
import ai.alal.app.data.IngestedItemEntity
import ai.alal.app.data.PersonalSource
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

    /** [insert] are new rows, [reword] the new text of stored ones by id. */
    data class Plan(val insert: List<IngestedItemEntity>, val reword: Map<Long, String>)

    private fun event(body: String) = body.removePrefix(COMING).removePrefix(GONE)

    /**
     * [read] is what the calendar holds now, [stored] the calendar rows around that time. Only
     * rows between [now] and [until] can be called gone: outside it the calendar was not read.
     */
    fun plan(read: List<IngestedItemEntity>, stored: List<IngestedItemEntity>, now: Long, until: Long): Plan {
        val byKey = stored.associateBy { it.sourceKey }
        val insert = mutableListOf<IngestedItemEntity>()
        val reword = LinkedHashMap<Long, String>()
        val current = HashSet<String>()
        for (item in read) {
            val first = byKey[item.sourceKey]
            // The first version keeps the plain key, which older versions of the app also used.
            val key = if (first == null || event(first.body) == event(item.body)) item.sourceKey
            else "${item.sourceKey}:${Integer.toHexString(event(item.body).hashCode())}"
            if (!current.add(key)) continue
            val row = byKey[key]
            if (row == null) insert += item.copy(sourceKey = key)
            else if (row.body != item.body) reword[row.id] = item.body // it is back in the calendar
        }
        for (row in stored) {
            if (row.timestamp > now && row.timestamp < until && row.sourceKey !in current && row.body.startsWith(COMING)) {
                reword[row.id] = GONE + event(row.body)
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
        val until = if (out.size < MAX_EVENTS) now + WINDOW_MS else out.maxOf { it.timestamp }
        val db = AppDatabase.getInstance(context)
        val stored = db.personalDao().queryItems(
            "%", PersonalSource.CALENDAR.name, now - 2 * DAY_MS, now + WINDOW_MS + 2 * DAY_MS, 2_000
        )
        val plan = CalendarChanges.plan(out, stored, now, until)
        for ((id, body) in plan.reword) db.personalDao().rewordItem(id, body)
        // Their search text is made again from the new words.
        if (plan.reword.isNotEmpty()) {
            db.personalIndexDao().deleteFor(plan.reword.keys.toList())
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
