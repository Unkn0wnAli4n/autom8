@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.autom8.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import dev.autom8.data.Automation
import dev.autom8.runtime.LuaEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Runs [a] for real, pausing before each line: Step, Continue (until breakpoint() or the end) or Stop. */
@Composable internal fun DebuggerSheet(app: Autom8App, a: Automation, onDismiss: () -> Unit) {
    val lines = remember { dev.autom8.workflow.LuaDialect.translate(a.source).lines() }
    val original = remember { a.source.lines() }
    var line by remember { mutableIntStateOf(0) }
    var locals by remember { mutableStateOf<Map<String, Any?>>(emptyMap()) }
    var paused by remember { mutableStateOf(false) }
    var finished by remember { mutableStateOf<String?>(null) }
    var logs by remember { mutableStateOf(emptyList<String>()) }
    val commands = remember { LinkedBlockingQueue<String>() }
    val stop = remember { AtomicBoolean(false) }
    val run = remember { UUID.randomUUID().toString() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        scope.launch(Dispatchers.IO) {
            val debugger = object : LuaEngine.Debugger {
                override fun pause(line: Int, locals: Map<String, Any?>): String {
                    scope.launch(Dispatchers.Main) { setState(line, locals); paused = true }
                    while (true) {
                        if (stop.get()) error("Stopped in the debugger")
                        val c = commands.poll(200, TimeUnit.MILLISECONDS) ?: continue
                        scope.launch(Dispatchers.Main) { paused = false }
                        return c
                    }
                }
                private fun setState(l: Int, v: Map<String, Any?>) { line = l; locals = v }
            }
            app.db.start(a, run); app.db.log(run, "INFO", "Debug run")
            finished = try {
                LuaEngine(app, app.db, app.refreshRegistry(), app.secrets).execute(a, run, mapOf("type" to mapOf("__symbol" to "events.types.Manual"), "debug" to true), { stop.get() }, 60 * 60_000L, debugger)
                app.db.finish(run, "succeeded"); "Finished"
            } catch (e: Exception) {
                val m = dev.autom8.runtime.friendlyError(app.secrets.redact(e.message ?: "failed")); app.db.log(run, "ERROR", m); app.db.finish(run, if (stop.get()) "cancelled" else "failed", m); m
            }
        }
    }
    LaunchedEffect(run) { while (true) { logs = app.db.logs(run).map { it.level + " " + it.message }.takeLast(40); delay(500) } }

    ModalBottomSheet(onDismissRequest = { stop.set(true); onDismiss() }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.BugReport, null, tint = Accent.Lua); Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text("Debugging ${a.name}", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(finished ?: if (paused) "Paused before line $line" else "Running…", style = MaterialTheme.typography.labelMedium,
                        color = if (finished != null && finished != "Finished") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            // The code around the current line
            Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState()).padding(vertical = 6.dp)) {
                    val from = (line - 4).coerceAtLeast(1); val to = (line + 6).coerceAtMost(original.size).coerceAtLeast(from)
                    for (n in (if (line == 0) 1 else from)..(if (line == 0) minOf(10, original.size) else to)) {
                        val current = n == line
                        Row(Modifier.background(if (current) Accent.Lua.copy(alpha = .25f) else androidx.compose.ui.graphics.Color.Transparent).padding(horizontal = 8.dp, vertical = 1.dp)) {
                            Text("${n}".padStart(3), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(10.dp))
                            Text(original.getOrElse(n - 1) { "" }, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, fontWeight = if (current) FontWeight.Bold else FontWeight.Normal)
                        }
                    }
                }
            }
            if (locals.isNotEmpty()) {
                Text("Variables", style = MaterialTheme.typography.labelLarge)
                Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.fillMaxWidth().heightIn(max = 160.dp).verticalScroll(rememberScrollState()).padding(10.dp)) {
                        locals.toSortedMap().forEach { (k, v) -> Text("$k = $v", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
            if (logs.isNotEmpty()) Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                Column(Modifier.fillMaxWidth().heightIn(max = 110.dp).verticalScroll(rememberScrollState()).padding(10.dp)) { logs.takeLast(12).forEach { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis) } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (finished == null) {
                    Button(onClick = { commands.offer("step") }, enabled = paused, modifier = Modifier.weight(1f)) { Icon(Icons.Outlined.Redo, null); Spacer(Modifier.width(6.dp)); Text("Step") }
                    FilledTonalButton(onClick = { commands.offer("continue") }, enabled = paused, modifier = Modifier.weight(1f)) { Icon(Icons.Outlined.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text("Continue") }
                    OutlinedButton(onClick = { stop.set(true) }, modifier = Modifier.weight(1f), colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Icon(Icons.Outlined.Stop, null); Spacer(Modifier.width(6.dp)); Text("Stop") }
                } else Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("Close") }
            }
            Text("Continue runs until a breakpoint() line in your script, or the end.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
