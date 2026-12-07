package ai.abbas.app.ui

import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner
import ai.abbas.app.insights.*
import ai.abbas.app.ui.theme.AbbasBlue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Everything the charts need, precomputed off the main thread. */
data class UsageChartData(
    val dayLabels: List<String>,
    val dayMinutes: List<Float>,
    val topApps: List<Pair<String, Float>>,   // label -> minutes
    val hourMinutes: List<Float>,             // 24 buckets
    val unlocksPerDay: List<Float>?           // null if the OS gave no unlock events
)

/** Pure transform (unit-tested): slices -> chart series for the last [days] local days ending at [nowMs]. */
fun buildUsageChartData(
    slices: List<UsageSlice>, unlocks: List<Long>?, days: Int, nowMs: Long,
    tz: java.util.TimeZone = java.util.TimeZone.getDefault()
): UsageChartData {
    val dayStart = Calendar.getInstance(tz).apply {
        timeInMillis = nowMs
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }
    val starts = (days - 1 downTo 0).map { back ->
        (dayStart.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -back) }.timeInMillis
    }
    val windowStart = starts.first()
    val windowEnd = (dayStart.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 1) }.timeInMillis
    fun dayIdx(ts: Long) = starts.indexOfLast { it <= ts }
    val inWin = slices.filter { it.hourStartMs in windowStart until windowEnd }
    val perDay = FloatArray(days)
    val perHour = FloatArray(24)
    val cal = Calendar.getInstance(tz)
    inWin.forEach {
        perDay[dayIdx(it.hourStartMs)] += it.ms / 60_000f
        cal.timeInMillis = it.hourStartMs
        perHour[cal.get(Calendar.HOUR_OF_DAY)] += it.ms / 60_000f
    }
    val fmt = SimpleDateFormat(if (days <= 7) "EEE" else "d", Locale.getDefault()).apply { timeZone = tz }
    return UsageChartData(
        dayLabels = starts.map { fmt.format(Date(it)) },
        dayMinutes = perDay.toList(),
        topApps = inWin.groupBy { it.label }.mapValues { e -> e.value.sumOf { it.ms } / 60_000f }
            .entries.sortedByDescending { it.value }.take(6).map { it.key to it.value },
        hourMinutes = perHour.toList(),
        unlocksPerDay = unlocks?.let { u ->
            val c = FloatArray(days)
            u.filter { it in windowStart until windowEnd }.forEach { c[dayIdx(it)] += 1f }
            c.toList()
        }
    )
}

@Composable
fun UsageGraphsScreen(repo: InsightsRepository) {
    val context = LocalContext.current
    var days by rememberSaveable { mutableIntStateOf(7) }
    var hasAccess by remember { mutableStateOf(repo.usageSource().hasAccess()) }
    var data by remember { mutableStateOf<UsageChartData?>(null) }
    var loading by remember { mutableStateOf(false) }

    // Re-check permission when returning from system settings.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) hasAccess = repo.usageSource().hasAccess() }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }

    LaunchedEffect(days, hasAccess) {
        if (!hasAccess) { data = null; return@LaunchedEffect }
        loading = true
        data = withContext(Dispatchers.IO) {
            repo.loadUsage(days)?.let { buildUsageChartData(it.slices, it.unlocks, days, System.currentTimeMillis()) }
        }
        loading = false
    }

    UsageGraphsContent(
        hasAccess = hasAccess, days = days, onDays = { days = it }, data = data, loading = loading,
        onGrant = { context.startActivity(repo.usageSource().settingsIntent()) }
    )
}

/** Stateless so it can be rendered in empty / populated previews and tests. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsageGraphsContent(
    hasAccess: Boolean, days: Int, onDays: (Int) -> Unit,
    data: UsageChartData?, loading: Boolean, onGrant: () -> Unit
) {
    if (!hasAccess) {
        Column(
            Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("Usage access needed", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text(
                "To chart your screen time, allow this app under Settings → Usage access. " +
                    "Data is read on-device and never uploaded.",
                style = MaterialTheme.typography.bodyMedium, color = Color.Gray
            )
            Spacer(Modifier.height(16.dp))
            Button(onClick = onGrant) { Text("Grant usage access") }
        }
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = days == 7, onClick = { onDays(7) }, label = { Text("7 days") })
            FilterChip(selected = days == 30, onClick = { onDays(30) }, label = { Text("30 days") })
        }
        if (loading && data == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (data == null || data.dayMinutes.all { it == 0f }) {
            if (!loading) Text("No screen-time data for this period yet.", color = Color.Gray)
            return@Column
        }
        ChartCard("Daily screen time (min)") { BarChart(data.dayMinutes, data.dayLabels) }
        ChartCard("Top apps (min)") { HorizontalBars(data.topApps) }
        ChartCard("Usage by hour of day (min)") {
            BarChart(data.hourMinutes, List(24) { if (it % 6 == 0) "%02d".format(it) else "" })
        }
        data.unlocksPerDay?.let { u -> ChartCard("Unlocks per day") { BarChart(u, data.dayLabels) } }
    }
}

@Composable
private fun ChartCard(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
fun BarChart(values: List<Float>, labels: List<String>, modifier: Modifier = Modifier.fillMaxWidth().height(140.dp)) {
    val max = (values.maxOrNull() ?: 0f).coerceAtLeast(1f)
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    Column {
        Canvas(modifier) {
            val n = values.size.coerceAtLeast(1)
            val slot = size.width / n
            val barW = slot * 0.7f
            values.forEachIndexed { i, v ->
                val h = size.height * (v / max)
                drawRoundRect(
                    AbbasBlue, Offset(i * slot + (slot - barW) / 2, size.height - h),
                    Size(barW, h.coerceAtLeast(if (v > 0) 2f else 0f)), CornerRadius(3f, 3f)
                )
            }
        }
        // Sparse labels as a row of equal-weight cells (no text drawing on Canvas needed).
        Row(Modifier.fillMaxWidth()) {
            val step = if (labels.size > 10) 5 else 1
            labels.forEachIndexed { i, l ->
                Text(
                    if (labels.size > 24 || i % step == 0 || labels.size <= 10) l else "",
                    Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = labelColor,
                    maxLines = 1, softWrap = false
                )
            }
        }
    }
}

@Composable
fun HorizontalBars(items: List<Pair<String, Float>>) {
    val max = (items.maxOfOrNull { it.second } ?: 0f).coerceAtLeast(1f)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items.forEach { (name, v) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, Modifier.width(96.dp), style = MaterialTheme.typography.labelMedium, maxLines = 1)
                Box(Modifier.weight(1f).height(14.dp)) {
                    Canvas(Modifier.fillMaxSize()) {
                        drawRoundRect(AbbasBlue, Offset.Zero, Size(size.width * (v / max), size.height), CornerRadius(4f, 4f))
                    }
                }
                Text(" ${v.toInt()}m", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
