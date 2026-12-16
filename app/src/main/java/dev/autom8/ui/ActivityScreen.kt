@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
package dev.autom8.ui

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.autom8.Autom8App
import dev.autom8.data.*
import dev.autom8.runtime.Scheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.*

@Composable internal fun ActivityScreen(modifier: Modifier, app: Autom8App, runs: List<Run>, flows: List<Automation>, onChanged: () -> Unit, onOpenAutomation: (String) -> Unit) {
    var selected by remember { mutableStateOf<String?>(null) }
    var clearing by remember { mutableStateOf<String?>(null) }
    var state by rememberSaveable { mutableIntStateOf(0) }
    var automation by rememberSaveable { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    val states = listOf("All", "Failed", "Running", "Succeeded")
    // Autom8's own work (such as asking the Gemini app) stays out of your automations' history unless asked for.
    var assistant by rememberSaveable { mutableStateOf(false) }
    val assistantRuns = runs.count { it.automationId == dev.autom8.ai.GeminiApp.RUNS }
    val shown = runs.filter { r ->
        (assistant || r.automationId != dev.autom8.ai.GeminiApp.RUNS || automation == r.automationId) && (automation == null || r.automationId == automation) && when (state) {
            1 -> r.state in setOf("failed", "interrupted", "cancelled"); 2 -> r.state in setOf("running", "queued"); 3 -> r.state == "succeeded"; else -> true
        }
    }
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).horizontalScrollSafe(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    states.forEachIndexed { i, s -> FilterChip(state == i, { state = i }, label = { Text(s) }) }
                    if (assistantRuns > 0) FilterChip(assistant, { assistant = !assistant }, label = { Text("Autom8's own · $assistantRuns") })
                }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "Activity options") }
                    AppMenu(menu, { menu = false }) {
                        AppMenuItem("Clear all logs", Icons.Outlined.DeleteSweep, onClick = { menu = false; clearing = "logs" })
                        AppMenuItem("Clear history", Icons.Outlined.History, onClick = { menu = false; clearing = "history" })
                    }
                }
            }
            if (flows.isNotEmpty()) Box(Modifier.padding(top = 4.dp)) {
                Choice("Automation", automation ?: "", listOf("" to "All automations") + flows.map { it.id to it.name }) { automation = it.ifBlank { null } }
            }
        }
        if (shown.isEmpty()) item {
            EmptyState(Icons.Outlined.History, if (runs.isEmpty()) "No runs yet" else "No matching runs", if (runs.isEmpty()) "Each time an automation runs, its result and log messages appear here." else "Try a different filter.")
        }
        var lastDay = ""
        shown.forEach { r ->
            val day = dayLabel(r.started)
            if (day != lastDay) { lastDay = day; item(key = "day-$day-${r.id}") { Text(day, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 10.dp, start = 4.dp)) } }
            item(key = r.id) { RunCard(app, r, Modifier.animateItem(), onOpen = { selected = r.id }, onChanged = onChanged, onOpenAutomation = onOpenAutomation) }
        }
    }
    clearing?.let { kind ->
        ConfirmDialog(if (kind == "logs") "Clear all log entries?" else "Clear completed history?",
            if (kind == "logs") "Run summaries stay. Running automations may write new entries." else "Completed runs and their logs are removed. Running executions stay.",
            "Clear", onDismiss = { clearing = null }) { if (kind == "logs") app.db.clearLogs() else app.db.clearHistory(); clearing = null; onChanged() }
    }
    selected?.let { id -> RunDetails(app, id, onClose = { selected = null }, onChanged = onChanged, onOpenAutomation = { selected = null; onOpenAutomation(it) }) }
}

@Composable private fun Modifier.horizontalScrollSafe() = this.then(Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()))

private fun dayLabel(t: Long): String {
    val c = Calendar.getInstance(); val today = c.get(Calendar.DAY_OF_YEAR) to c.get(Calendar.YEAR)
    c.add(Calendar.DAY_OF_YEAR, -1); val yesterday = c.get(Calendar.DAY_OF_YEAR) to c.get(Calendar.YEAR)
    c.timeInMillis = t; val day = c.get(Calendar.DAY_OF_YEAR) to c.get(Calendar.YEAR)
    return when (day) { today -> "Today"; yesterday -> "Yesterday"; else -> SimpleDateFormat("EEEE, d MMM", Locale.getDefault()).format(Date(t)) }
}

@Composable private fun RunCard(app: Autom8App, r: Run, modifier: Modifier, onOpen: () -> Unit, onChanged: () -> Unit, onOpenAutomation: (String) -> Unit) {
    val color = runColor(r.state)
    var menu by remember { mutableStateOf(false) }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val automation = remember(r.automationId) { app.db.automation(r.automationId) }
    Box { ActionMenu(menu, { menu = false }, listOfNotNull(
        MenuAction("View log", Icons.Outlined.ReceiptLong, onClick = onOpen),
        automation?.let { MenuAction("Open automation", Icons.Outlined.Edit) { onOpenAutomation(it.id) } },
        automation?.let { MenuAction("Run again", Icons.Outlined.Replay) { Scheduler.enqueue(app, it); onChanged() } },
        if (r.state != "running") MenuAction("Delete run", Icons.Outlined.Delete, destructive = true) { app.db.deleteRun(r.id); onChanged() } else MenuAction("Cancel run", Icons.Outlined.Stop, destructive = true) { Scheduler.cancel(app, r.automationId) },
    )) }
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer, modifier = modifier.fillMaxWidth().pressScale().clip(MaterialTheme.shapes.medium)
        .combinedClickable(onClick = onOpen, onLongClick = { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); menu = true })) {
        Row(Modifier.padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBadge(when (r.state) { "succeeded" -> Icons.Outlined.CheckCircle; "running", "queued" -> Icons.Outlined.PlayCircle; "cancelled" -> Icons.Outlined.Cancel; else -> Icons.Outlined.ErrorOutline }, color, 36)
            val sentence = remember(r.id, r.state, r.story) { RunStory.of(r) }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                if (sentence != null) {
                    Text(sentence, style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text(listOf(r.name, SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(r.started)), duration(r.started, r.ended)).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                } else {
                    Text(r.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(listOf(runLabel(r.state), SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(r.started)), duration(r.started, r.ended)).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (r.error.isNotBlank()) Text(r.error.lineSequence().first(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            // A run that didn't make it offers what you'd want next: another go. The rest can be cleared away.
            if (automation != null && r.state !in setOf("running", "queued", "succeeded", "cancelled")) IconButton(onClick = { Scheduler.enqueue(app, automation); onChanged() }) { Icon(Icons.Outlined.Replay, "Run ${r.name} again", tint = MaterialTheme.colorScheme.primary) }
            else if (r.state != "running") IconButton(onClick = { app.db.deleteRun(r.id); onChanged() }) { Icon(Icons.Outlined.Delete, "Delete run ${r.name}", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** Full-screen view of one run and its log stream; refreshes while open. */
@Composable internal fun RunDetails(app: Autom8App, id: String, onClose: () -> Unit, onChanged: () -> Unit, onOpenAutomation: ((String) -> Unit)? = null) {
    var logs by remember { mutableStateOf(app.db.logs(id)) }
    var run by remember { mutableStateOf(app.db.runs().find { it.id == id }) }
    LaunchedEffect(id) { while (true) { delay(600); logs = app.db.logs(id); run = app.db.runs().find { it.id == id } } }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(topBar = {
            TopAppBar(title = { Column { Text(run?.name ?: "Run", style = MaterialTheme.typography.titleMedium); run?.let { StatusPill(runLabel(it.state), runColor(it.state)) } } },
                navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, "Close execution") } },
                actions = {
                    if (onOpenAutomation != null && run != null && app.db.automation(run!!.automationId) != null) IconButton(onClick = { onOpenAutomation(run!!.automationId) }) { Icon(Icons.Outlined.Edit, "Open automation") }
                    IconButton(onClick = { app.db.clearLogs(id); logs = emptyList(); onChanged() }) { Icon(Icons.Outlined.DeleteSweep, "Clear this run's logs") }
                })
        }) { padding -> RunLog(app, run, logs, Modifier.padding(padding), onDeleted = { logs = app.db.logs(id); onChanged() }) }
    }
}

/** Shared log list used by the Activity details page and the editor's run sheet. */
@Composable internal fun RunLog(app: Autom8App, run: Run?, logs: List<Entry>, modifier: Modifier = Modifier, onDeleted: (() -> Unit)? = null) {
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        run?.let { r ->
            val shots = dev.autom8.system.ScreenOcr.stepShots(app, r.id)
            if (shots.isNotEmpty()) item { RunReplay(shots, logs) }
            item {
                RunStory.of(r)?.let { Text(it, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 6.dp)) }
                Text("Started ${date(r.started)}${duration(r.started, r.ended).let { if (it.isBlank()) "" else " · took $it" }}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (r.state == "running" || r.state == "queued") OutlinedButton(onClick = { Scheduler.cancel(app, r.automationId) }, modifier = Modifier.padding(top = 8.dp)) { Icon(Icons.Outlined.Stop, null); Spacer(Modifier.width(6.dp)); Text("Cancel execution") }
                if (r.error.isNotBlank()) Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.small, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    SelectionContainer { Text(r.error, color = MaterialTheme.colorScheme.onErrorContainer, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp)) }
                }
                if (r.state == "failed" && r.error.isNotBlank()) RunFix(app, r, logs)
            }
        }
        if (logs.isEmpty()) item { Text("No log entries yet. Use “Write to log” blocks or log.info() to record values.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 12.dp)) }
        items(logs, key = { it.id }) { e ->
            val color = when (e.level) { "ERROR" -> MaterialTheme.colorScheme.error; "WARN" -> runColor("cancelled"); "DEBUG" -> MaterialTheme.colorScheme.onSurfaceVariant; else -> MaterialTheme.colorScheme.primary }
            Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(e.level, style = MaterialTheme.typography.labelSmall, color = color)
                        Text(" · " + SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date(e.time)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        if (onDeleted != null) IconButton(onClick = { app.db.deleteLog(e.id); onDeleted() }, modifier = Modifier.size(36.dp)) { Icon(Icons.Outlined.Close, "Delete log entry ${e.id}", Modifier.size(16.dp)) }
                        else Spacer(Modifier.height(30.dp))
                    }
                    SelectionContainer { Text(e.message, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}

/** The screen agent's run, step by step: a screenshot of each step with what it decided. Tap one to step through full size. */
@Composable private fun RunReplay(shots: List<java.io.File>, logs: List<Entry>) {
    var open by remember { mutableStateOf<Int?>(null) }
    fun caption(f: java.io.File): String { val n = f.nameWithoutExtension.toIntOrNull() ?: 0; return logs.firstOrNull { it.message.startsWith("Step $n:") }?.message ?: "Step $n" }
    Column {
        Text("Replay · ${shots.size} steps", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(bottom = 6.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(shots) { i, f ->
                val bmp = remember(f) { android.graphics.BitmapFactory.decodeFile(f.path)?.asImageBitmap() }
                Column(Modifier.width(96.dp).clickable { open = i }) {
                    bmp?.let { androidx.compose.foundation.Image(it, null, Modifier.fillMaxWidth().height(170.dp).clip(MaterialTheme.shapes.small), contentScale = androidx.compose.ui.layout.ContentScale.Crop) }
                    Text(caption(f).removePrefix("Step ").take(40), style = MaterialTheme.typography.labelSmall, maxLines = 2)
                }
            }
        }
    }
    open?.let { start ->
        var i by remember { mutableIntStateOf(start) }
        var playing by remember { mutableStateOf(false) }
        LaunchedEffect(playing, i) { if (playing) { delay(1400); if (i < shots.lastIndex) i++ else playing = false } }
        Dialog(onDismissRequest = { open = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    val bmp = remember(i) { android.graphics.BitmapFactory.decodeFile(shots[i].path)?.asImageBitmap() }
                    Text("Step ${i + 1} of ${shots.size}", style = MaterialTheme.typography.titleMedium)
                    bmp?.let { androidx.compose.foundation.Image(it, null, Modifier.weight(1f).padding(vertical = 12.dp), contentScale = androidx.compose.ui.layout.ContentScale.Fit) }
                    Text(caption(shots[i]), style = MaterialTheme.typography.bodyMedium)
                    Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(enabled = i > 0, onClick = { i-- }) { Text("Back") }
                        Button(onClick = { playing = !playing }) { Text(if (playing) "Pause" else "Play") }
                        OutlinedButton(enabled = i < shots.lastIndex, onClick = { i++ }) { Text("Next") }
                        TextButton(onClick = { open = null }) { Text("Close") }
                    }
                }
            }
        }
    }
}


/** A failed run, explained: what went wrong in plain words, and (when the script is at fault) a corrected script to apply and try. */
@Composable private fun RunFix(app: Autom8App, r: Run, logs: List<Entry>) {
    val automation = remember(r.automationId) { app.db.automation(r.automationId) } ?: return
    var busy by remember(r.id) { mutableStateOf(false) }
    var fix by remember(r.id) { mutableStateOf<dev.autom8.ai.AutomationComposer.Fix?>(null) }
    var problem by remember(r.id) { mutableStateOf<String?>(null) }
    var applied by remember(r.id) { mutableStateOf(false) }
    var showScript by remember(r.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // Common causes that need no AI.
    val known = when {
        r.error.contains("Permission required:") -> "This automation isn't allowed to use “${r.error.substringAfter("Permission required:").trim().substringBefore('.')}” yet. Open it, tap its settings, and switch that access on."
        r.error.contains("Shizuku") -> "This step needs Shizuku, which isn't running or hasn't been authorised (Settings → Permissions → Shizuku)."
        r.error.contains("Autom8 UI automation") || r.error.contains("Accessibility") -> "This step needs Autom8 UI automation switched on (Settings → Permissions → Accessibility)."
        r.error.contains("Notification access") -> "This step needs Notification access (Settings → Permissions)."
        r.error.contains("Execution timeout") -> "It ran out of time. Open the automation's settings and give it a longer time limit, or make it do less in one run."
        else -> null
    }
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Outlined.Build, null, tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(8.dp)); Text("Why it failed", style = MaterialTheme.typography.titleSmall) }
            known?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            fix?.let { f ->
                Text(f.why, style = MaterialTheme.typography.bodyMedium)
                if (f.changed.isNotBlank()) Text((if (f.source != null) "The fix: " else "What to do: ") + f.changed, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                f.source?.let { src ->
                    TextButton(onClick = { showScript = !showScript }, contentPadding = PaddingValues(0.dp)) { Text(if (showScript) "Hide the corrected script" else "Show the corrected script") }
                    if (showScript) Surface(color = MaterialTheme.colorScheme.surfaceContainerLowest, shape = MaterialTheme.shapes.small) { SelectionContainer { Text(src, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp)) } }
                    if (!applied) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            // The current script goes into version history first, so this can be undone from the editor.
                            Versions.record(app, automation.id, automation.source, force = true)
                            val next = (app.db.automation(automation.id) ?: automation).copy(source = src); app.db.save(next); Versions.record(app, automation.id, src)
                            applied = true; Scheduler.enqueue(app, next)
                        }) { Text("Apply and run again") }
                    } else Text("Applied (the old script is in the automation's version history). It's running again: check Activity.", style = MaterialTheme.typography.bodySmall, color = runColor("succeeded"))
                }
            }
            problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            if (fix == null) OutlinedButton(enabled = !busy, onClick = {
                busy = true; problem = null
                scope.launch { runCatching { withContext(Dispatchers.IO) { dev.autom8.ai.AutomationComposer.fix(app, automation, r.error, logs.map { "${it.level}: ${it.message}" }) } }.onSuccess { fix = it }.onFailure { problem = app.secrets.redact(it.message ?: "The AI couldn't look at it") }; busy = false }
            }) { if (busy) { CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("Looking at it…") } else { Icon(Icons.Outlined.AutoFixHigh, null); Spacer(Modifier.width(8.dp)); Text(if (known != null) "Ask AI anyway" else "Explain and fix with AI") } }
        }
    }
}
