package ai.abbas.app.insights

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.Process
import android.provider.Settings

/**
 * Reads on-device screen-time events from the OS UsageStatsManager (needs the user-granted
 * "Usage access" special permission). Nothing is persisted by the app and nothing leaves the device;
 * the OS itself only retains roughly the last 7-10 days of events, so a 30-day view may be partial.
 */
class UsageStatsSource(private val context: Context) {

    fun hasAccess(): Boolean {
        val ops = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        @Suppress("DEPRECATION")
        val mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun settingsIntent(): Intent =
        Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    data class Result(val slices: List<UsageSlice>, val unlocks: List<Long>)

    /** Blocking; call from Dispatchers.IO. */
    fun load(startMs: Long, endMs: Long): Result {
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val events = usm.queryEvents(startMs, endMs)
        val ev = UsageEvents.Event()
        val openSince = HashMap<String, Long>()
        val acc = HashMap<Pair<String, Long>, Long>() // (pkg, hourStart) -> ms
        val unlocks = ArrayList<Long>()

        fun close(pkg: String, from: Long, to: Long) {
            var t = from
            while (t < to) {
                val hourStart = t - t % HOUR
                val sliceEnd = minOf(to, hourStart + HOUR)
                acc.merge(pkg to hourStart, sliceEnd - t, Long::plus)
                t = sliceEnd
            }
        }

        while (events.hasNextEvent()) {
            events.getNextEvent(ev)
            val pkg = ev.packageName ?: continue
            when (ev.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> openSince.putIfAbsent(pkg, ev.timeStamp)
                UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED ->
                    openSince.remove(pkg)?.let { close(pkg, it, ev.timeStamp) }
                KEYGUARD_HIDDEN -> unlocks += ev.timeStamp
            }
        }
        openSince.forEach { (pkg, from) -> close(pkg, from, endMs) } // still in foreground

        val pm = context.packageManager
        val meta = HashMap<String, Pair<String, String>>()
        val slices = acc.map { (k, ms) ->
            val (label, cat) = meta.getOrPut(k.first) {
                runCatching {
                    val ai = pm.getApplicationInfo(k.first, 0)
                    pm.getApplicationLabel(ai).toString() to categoryName(ai.category)
                }.getOrDefault(k.first to "Other")
            }
            UsageSlice(k.first, label, cat, k.second, ms)
        }
        return Result(slices, unlocks)
    }

    private fun categoryName(c: Int) = when (c) {
        ApplicationInfo.CATEGORY_GAME -> "Games"
        ApplicationInfo.CATEGORY_AUDIO, ApplicationInfo.CATEGORY_VIDEO -> "Media"
        ApplicationInfo.CATEGORY_SOCIAL -> "Social"
        ApplicationInfo.CATEGORY_NEWS -> "News"
        ApplicationInfo.CATEGORY_MAPS -> "Maps"
        ApplicationInfo.CATEGORY_PRODUCTIVITY -> "Productivity"
        ApplicationInfo.CATEGORY_IMAGE -> "Photos"
        else -> "Other"
    }

    private companion object {
        const val HOUR = 3_600_000L
        const val KEYGUARD_HIDDEN = 18 // UsageEvents.Event.KEYGUARD_HIDDEN (API 28 constant; value used for minSdk 26)
    }
}
