package dev.autom8.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import dev.autom8.ai.Spend
import dev.autom8.data.Automation
import dev.autom8.data.Database

/** How automations are doing: runs, success rate and time, for everything and per automation. */
@Composable internal fun InsightsScreen(modifier: Modifier, app: Autom8App, flows: List<Automation>, revision: Int, onOpenAutomation: (Automation) -> Unit) {
    var days by remember { mutableIntStateOf(7) }
    val since = System.currentTimeMillis() - days * 86_400_000L
    val stats = remember(days, revision) { app.db.runStats(since) }
    val perDay = remember(days, revision) { app.db.runsPerDay(since) }
    val total = stats.fold(Database.RunStat("", "", 0, 0, 0, 0, 0, 0, 0)) { a, s -> a.copy(runs = a.runs + s.runs, succeeded = a.succeeded + s.succeeded, failed = a.failed + s.failed, cancelled = a.cancelled + s.cancelled, skipped = a.skipped + s.skipped) }
    val fromAddons = addonElements(app, dev.autom8.data.Places.INSIGHTS, mapOf("days" to days), refresh = revision / 30)
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf(1 to "Today", 7 to "7 days", 30 to "30 days").forEachIndexed { i, (d, l) -> SegmentedButton(days == d, { days = d }, segShape(i, 3)) { Text(l) } }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Stat(Modifier.weight(1f), "Runs", total.runs.toString(), Icons.Outlined.PlayCircleOutline, Accent.Trigger)
                val rate = if (total.succeeded + total.failed == 0) "–" else "${total.succeeded * 100 / (total.succeeded + total.failed)}%"
                Stat(Modifier.weight(1f), "Succeeded", rate, Icons.Outlined.CheckCircleOutline, runColor("succeeded"))
                Stat(Modifier.weight(1f), "Failed", total.failed.toString(), Icons.Outlined.ErrorOutline, runColor("failed"))
            }
        }
        if (perDay.size > 1) item { RunsChart(perDay) }
        // Cards that add-ons put here (Places.INSIGHTS).
        if (fromAddons.isNotEmpty()) item { AddonElements(app, fromAddons) }
        if (stats.isEmpty()) item { EmptyState(Icons.Outlined.Insights, "Nothing ran yet", "Insights appear once automations have run.") }
        else {
            // An add-on's scripts count as the add-on; your own automations are listed one by one.
            val addons = dev.autom8.data.UserAddons.all(app.db)
            // Something no longer here (removed, or an add-on script an update replaced) is counted with the add-ons, as one line.
            val gone = app.db.missingAutomations(); val owner = dev.autom8.data.UserAddons.owners(app.db)
            val owned = stats.filter { it.automationId != dev.autom8.ai.GeminiApp.RUNS }.groupBy { s -> owner[s.automationId] ?: if (s.automationId in gone) GONE else null }
            val mine = owned[null].orEmpty().sortedWith(compareByDescending<Database.RunStat> { it.failed }.thenByDescending { it.runs })
            val theirs = owned.filterKeys { it != null }.map { (id, list) -> merge(list, if (id == GONE) "No longer installed" else addons.firstOrNull { it.id == id }?.name ?: id!!) }.sortedWith(compareByDescending<Database.RunStat> { it.failed }.thenByDescending { it.runs })
            if (mine.isNotEmpty()) {
                item { SectionHeader("Your automations") }
                item { RowGroup { mine.forEachIndexed { i, s -> if (i > 0) RowDivider(); StatRow(app, s, since, flows.find { it.id == s.automationId }?.name ?: s.name, flows.find { it.id == s.automationId }?.let { a -> { onOpenAutomation(a) } }) } } }
            }
            if (theirs.isNotEmpty()) item {
                var shown by remember { mutableStateOf(mine.isEmpty()) }
                SectionHeader("Add-ons", action = if (shown) "Hide" else "Show ${theirs.size}", onAction = { shown = !shown })
                if (shown) RowGroup { theirs.forEachIndexed { i, s -> if (i > 0) RowDivider(); StatRow(app, s, since, s.name, null) } }
                else Text("Runs add-ons made in the background, ${theirs.sumOf { it.runs }} in all" + theirs.sumOf { it.failed }.let { if (it > 0) ", $it failed." else "." },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp))
            }
        }
    }
}

private const val GONE = "\u0000gone"

/** Several scripts' numbers as one (an add-on's). */
private fun merge(list: List<Database.RunStat>, name: String): Database.RunStat {
    val runs = list.sumOf { it.runs }
    return Database.RunStat(list.first().automationId, name, runs, list.sumOf { it.succeeded }, list.sumOf { it.failed }, list.sumOf { it.cancelled }, list.sumOf { it.skipped },
        if (runs == 0) 0 else list.sumOf { it.avgMs * it.runs } / runs, list.maxOf { it.last })
}

/** One line per automation: name and how it did, a thin bar, and the usual error when it fails. */
@Composable private fun StatRow(app: Autom8App, s: Database.RunStat, since: Long, name: String, onOpen: (() -> Unit)?) {
    val done = s.succeeded + s.failed
    Column(Modifier.fillMaxWidth().then(if (onOpen != null) Modifier.clickable(onClick = onOpen) else Modifier).padding(horizontal = 14.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(if (done == 0) "–" else "${s.succeeded * 100 / done}%", style = MaterialTheme.typography.labelLarge,
                color = if (s.failed == 0) runColor("succeeded") else if (s.failed * 3 > done) runColor("failed") else Accent.Trigger)
        }
        Text(listOfNotNull("${s.runs} run${if (s.runs == 1) "" else "s"}", if (s.failed > 0) "${s.failed} failed" else null,
            if (s.avgMs > 0) "about ${duration(s.avgMs)}" else null, "last ${relativeTime(s.last)}").joinToString(" · "),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (s.failed > 0) app.db.topErrors(s.automationId, since, 1).firstOrNull()?.let { (e, n) ->
            Text("Usually fails with: ${e.lineSequence().first().take(120)}" + if (n > 1) " ($n times)" else "", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

/** Compact per-automation numbers for the editor's settings sheet. */
@Composable internal fun AutomationInsights(app: Autom8App, id: String) {
    val since = System.currentTimeMillis() - 30 * 86_400_000L
    val s = remember { app.db.runStats(since, id).firstOrNull() }
    val ai = remember { Spend.recent(app, id, 30) }
    val today = remember { Spend.day(app, id) }
    SectionHeader("Last 30 days")
    RowGroup {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (s == null) Text("It hasn't run in the last 30 days.", style = MaterialTheme.typography.bodyMedium)
            else {
                val done = s.succeeded + s.failed
                Text("${s.runs} runs · ${if (done > 0) "${s.succeeded * 100 / done}% succeeded" else "none finished"}" + if (s.avgMs > 0) " · avg ${duration(s.avgMs)}" else "", style = MaterialTheme.typography.bodyLarge)
                if (s.failed > 0) app.db.topErrors(id, since, 2).forEach { (e, n) -> Text("$n× $e".take(160), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, maxLines = 2) }
            }
            Text(if (ai.calls == 0) "No AI used" else "AI: ${ai.calls} calls · ${tokens(ai.input + ai.output)} tokens · ${Spend.usd(ai.usd)} (today ${Spend.usd(today.usd)})", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable private fun Stat(modifier: Modifier, label: String, value: String, icon: ImageVector, tint: Color) {
    Surface(modifier, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(12.dp)) {
            Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = tint, maxLines = 1)
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Runs per day as bars; the failed part of each day in red. */
@Composable private fun RunsChart(days: List<Triple<Long, Int, Int>>) {
    val ok = runColor("succeeded"); val bad = runColor("failed"); val axis = MaterialTheme.colorScheme.outlineVariant
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Text("Runs per day", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            val max = days.maxOf { it.second }.coerceAtLeast(1)
            Canvas(Modifier.fillMaxWidth().height(96.dp).padding(top = 10.dp)) {
                val w = size.width / days.size; val gap = (w * .25f).coerceAtMost(8f)
                days.forEachIndexed { i, (_, runs, failed) ->
                    val h = size.height * runs / max; val fh = size.height * failed / max
                    drawRoundRect(ok, Offset(i * w + gap / 2, size.height - h), Size(w - gap, h), CornerRadius(4f))
                    if (failed > 0) drawRoundRect(bad, Offset(i * w + gap / 2, size.height - fh), Size(w - gap, fh), CornerRadius(4f))
                }
                drawLine(axis, Offset(0f, size.height), Offset(size.width, size.height), 1f)
            }
            Text("Busiest day: $max runs", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

private fun tokens(n: Long) = when { n >= 1_000_000 -> "%.1fM".format(n / 1e6); n >= 1000 -> "%.1fk".format(n / 1e3); else -> n.toString() }
private fun duration(ms: Long) = when { ms >= 60_000 -> "${ms / 60_000} min ${ms % 60_000 / 1000} s"; ms >= 1000 -> "%.1f s".format(ms / 1000.0); else -> "$ms ms" }
