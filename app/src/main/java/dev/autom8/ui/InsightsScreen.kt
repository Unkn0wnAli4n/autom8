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

/** How automations are doing: runs, success rate, time, data and AI cost, for everything and per automation. */
@Composable internal fun InsightsScreen(modifier: Modifier, app: Autom8App, flows: List<Automation>, revision: Int, onOpenAutomation: (Automation) -> Unit) {
    var days by remember { mutableIntStateOf(7) }
    val since = System.currentTimeMillis() - days * 86_400_000L
    val stats = remember(days, revision) { app.db.runStats(since) }
    val perDay = remember(days, revision) { app.db.runsPerDay(since) }
    val spend = remember(days, revision) { Spend.owners(app, days).toMap() }
    val names = flows.associate { it.id to it.name } + mapOf(Spend.APP to "Autom8 itself", dev.autom8.ai.GeminiApp.RUNS to "Autom8 itself")
    val total = stats.fold(Database.RunStat("", "", 0, 0, 0, 0, 0, 0, 0)) { a, s -> a.copy(runs = a.runs + s.runs, succeeded = a.succeeded + s.succeeded, failed = a.failed + s.failed, cancelled = a.cancelled + s.cancelled, skipped = a.skipped + s.skipped) }
    val cost = spend.values.sumOf { it.usd }
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf(1 to "Today", 7 to "7 days", 30 to "30 days").forEachIndexed { i, (d, l) -> SegmentedButton(days == d, { days = d }, SegmentedButtonDefaults.itemShape(i, 3)) { Text(l) } }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Stat(Modifier.weight(1f), "Runs", total.runs.toString(), Icons.Outlined.PlayCircleOutline, Accent.Trigger)
                val rate = if (total.succeeded + total.failed == 0) "–" else "${total.succeeded * 100 / (total.succeeded + total.failed)}%"
                Stat(Modifier.weight(1f), "Succeeded", rate, Icons.Outlined.CheckCircleOutline, runColor("succeeded"))
                Stat(Modifier.weight(1f), "AI cost", Spend.usd(cost), Icons.Outlined.Payments, Accent.Ai)
            }
        }
        if (perDay.size > 1) item { RunsChart(perDay) }
        if (spend.isNotEmpty()) item {
            SectionHeader("AI spending")
            RowGroup {
                spend.entries.sortedByDescending { it.value.usd }.take(8).forEachIndexed { i, (owner, t) ->
                    if (i > 0) RowDivider()
                    ListRow(names[owner] ?: "Deleted automation", "${t.calls} calls · ${tokens(t.input + t.output)} tokens", if (owner == Spend.APP) Icons.Outlined.AutoAwesome else Icons.Outlined.AccountTree, Accent.Ai,
                        onClick = flows.find { it.id == owner }?.let { a -> { onOpenAutomation(a) } }, trailing = { Text(Spend.usd(t.usd), fontWeight = FontWeight.SemiBold) })
                }
            }
            Text("Estimated from list prices. On-device models and the Gemini app are free. Set budgets per automation in its settings.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
        }
        if (stats.isEmpty()) item { EmptyState(Icons.Outlined.Insights, "Nothing ran yet", "Insights appear once automations have run.") }
        else {
            item { SectionHeader("Automations") }
            items(stats.filter { it.automationId != dev.autom8.ai.GeminiApp.RUNS }, key = { it.automationId }) { s ->
                val a = flows.find { it.id == s.automationId }
                val done = s.succeeded + s.failed
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).clickable(enabled = a != null) { a?.let(onOpenAutomation) }) {
                    Column(Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(a?.name ?: s.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            if (done > 0) StatusPill("${s.succeeded * 100 / done}% ok", if (s.failed == 0) runColor("succeeded") else if (s.failed * 3 > done) runColor("failed") else Accent.Trigger)
                        }
                        Text(listOfNotNull("${s.runs} runs", if (s.failed > 0) "${s.failed} failed" else null, if (s.skipped > 0) "${s.skipped} skipped" else null,
                            if (s.avgMs > 0) "avg ${duration(s.avgMs)}" else null, spend[s.automationId]?.takeIf { it.calls > 0 }?.let { "AI ${Spend.usd(it.usd)}" }, "last ${relativeTime(s.last)}").joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (done > 0) Box(Modifier.padding(top = 8.dp).fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(runColor("failed").copy(alpha = .35f))) {
                            Box(Modifier.fillMaxWidth(s.succeeded.toFloat() / done).fillMaxHeight().clip(RoundedCornerShape(3.dp)).background(runColor("succeeded")))
                        }
                        if (s.failed > 0) app.db.topErrors(s.automationId, since, 1).firstOrNull()?.let { (e, n) ->
                            Text("Most common error ($n×): ${e.take(140)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                }
            }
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
            IconBadge(icon, tint, 32)
            Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp), maxLines = 1)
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
