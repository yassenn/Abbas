package ai.alal.app.inference

import android.content.SharedPreferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Last [MAX] model-load events (model name, n_ctx, result, error text), kept in memory and mirrored to
 * the app's encrypted prefs. Contains no chat content or personal data.
 */
object ModelLoadLog {
    data class Event(val ts: Long, val model: String, val nCtx: Int, val ok: Boolean, val detail: String)

    const val MAX = 20
    private const val KEY = "model_load_events"
    private const val FIELD = '\u001f'
    private const val ROW = '\u001e'
    private const val DETAIL_MAX = 600

    private val events = ArrayList<Event>()
    private var prefs: SharedPreferences? = null

    @Synchronized
    fun attach(p: SharedPreferences) {
        if (prefs != null) return
        prefs = p
        val stored = decode(p.getString(KEY, "") ?: "")
        events.addAll(0, stored)
        while (events.size > MAX) events.removeAt(0)
    }

    @Synchronized
    fun record(model: String, nCtx: Int, ok: Boolean, detail: String) {
        events.add(Event(System.currentTimeMillis(), model, nCtx, ok, detail))
        while (events.size > MAX) events.removeAt(0)
        prefs?.edit()?.putString(KEY, encode(events))?.apply()
    }

    @Synchronized
    fun snapshot(): List<Event> = events.toList()

    fun line(e: Event): String {
        val t = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(e.ts))
        return "$t | ${e.model} | nCtx=${e.nCtx} | ${if (e.ok) "OK" else "FAIL"} | ${e.detail}"
    }

    fun report(header: String): String =
        header + "\n" + snapshot().asReversed().joinToString("\n") { line(it) }

    internal fun clean(s: String): String =
        s.replace(FIELD, ' ').replace(ROW, ' ').replace('\n', ' ').replace('\r', ' ').take(DETAIL_MAX)

    internal fun encode(list: List<Event>): String = list.joinToString(ROW.toString()) {
        listOf(it.ts.toString(), clean(it.model), it.nCtx.toString(), if (it.ok) "1" else "0", clean(it.detail))
            .joinToString(FIELD.toString())
    }

    internal fun decode(raw: String): List<Event> {
        if (raw.isBlank()) return emptyList()
        return raw.split(ROW).mapNotNull { row ->
            val f = row.split(FIELD)
            if (f.size < 5) return@mapNotNull null
            val ts = f[0].toLongOrNull() ?: return@mapNotNull null
            Event(ts, f[1], f[2].toIntOrNull() ?: 0, f[3] == "1", f[4])
        }
    }
}
