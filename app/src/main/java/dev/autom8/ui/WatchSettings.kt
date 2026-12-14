package dev.autom8.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import dev.autom8.watch.Watch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Settings → Watch: whether the watch app is reachable, what it last reported, and a way to try each thing. */
@Composable internal fun WatchSettings(modifier: Modifier, app: Autom8App, onMessage: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<Map<String, Any?>?>(null) }
    var busy by remember { mutableStateOf("") }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(tick) { status = withContext(Dispatchers.IO) { runCatching { Watch.status(app) }.getOrNull() } }
    // Everything here talks to the watch, so nothing runs on the screen's own thread.
    fun act(label: String, work: () -> String) { busy = label; scope.launch { val m = withContext(Dispatchers.IO) { runCatching(work).getOrElse { it.message ?: "That didn't work" } }; busy = ""; onMessage(m); tick++ } }
    val s = status; val on = s?.get("connected") == true
    Page(modifier) {
        Text("Autom8 on your Wear OS watch: run automations from a list or a tile, and use the watch as a trigger and as somewhere to send things.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        when {
            s == null -> Callout("Looking for your watch…", icon = Icons.Outlined.Watch)
            on -> Callout(listOfNotNull("Connected", s["battery"]?.let { "battery ${(it as? Number)?.toInt() ?: it}%" + if (s["charging"] == true) " (charging)" else "" }, s["onWrist"]?.let { if (it == true) "on your wrist" else "off your wrist" },
                s["heartRate"]?.let { "last heart rate ${(it as? Number)?.toInt() ?: it} bpm" }, s["steps"]?.let { "${(it as? Number)?.toInt() ?: it} steps today" }).joinToString(" · "), icon = Icons.Outlined.Watch, color = Accent.Device, action = "Refresh") { tick++ }
            else -> Callout("No watch with Autom8 on it is in reach. Autom8 has to be installed on the watch as well (it's a separate small app), and the watch has to be on and connected to this phone.", icon = Icons.Outlined.WatchOff, color = Accent.Trigger, action = "Check again") { tick++ }
        }
        if (on) {
            SectionHeader("Try it")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val enabled = busy.isEmpty()
                OutlinedButton(enabled = enabled, onClick = { act("buzz") { Watch.vibrate(app, emptyMap<String, Any?>()); "Buzzed" } }) { Text("Buzz") }
                OutlinedButton(enabled = enabled, onClick = { act("show") { Watch.notify(app, mapOf("title" to "Autom8", "text" to "Hello from your phone")); "Shown on the watch" } }) { Text("Show a message") }
                OutlinedButton(enabled = enabled, onClick = { act("speak") { Watch.speak(app, "Hello from your phone"); "The watch is speaking" } }) { Text("Speak") }
                OutlinedButton(enabled = enabled, onClick = { act("ask") { Watch.ask(app, mapOf("prompt" to "Is this working?", "choices" to listOf("Yes", "No"), "timeout" to 30)) {}.let { if (it["choice"] == null) "No answer on the watch" else "You tapped ${it["choice"]}" } } }) { Text("Ask a question") }
                OutlinedButton(enabled = enabled, onClick = { act("heart") { "Heart rate: ${Watch.heartRate(app) {}["bpm"]} bpm" } }) { Text("Measure heart rate") }
                OutlinedButton(enabled = enabled, onClick = { act("find") { Watch.find(app); "The watch is buzzing: tap it to stop" } }) { Text("Find my watch") }
                OutlinedButton(enabled = enabled, onClick = { act("sync") { Watch.sync(app, force = true); "Sent your automations and buttons to the watch" } }) { Text("Send automations again") }
            }
            if (busy.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text(if (busy == "heart") "Measuring (up to 30 seconds; keep the watch on your wrist)…" else if (busy == "ask") "Waiting for you to tap an answer on the watch…" else "Sending…", style = MaterialTheme.typography.bodySmall) }
        }
        // The watch app: which one is on the watch, which one this app carries, and keeping them in step.
        SectionHeader("The watch app")
        var auto by remember { mutableStateOf(dev.autom8.watch.WatchUpdate.auto(app)) }
        var updateNote by remember { mutableStateOf("") }
        val carried = remember { dev.autom8.watch.WatchUpdate.carried(app) }
        val have = remember(tick, updateNote) { dev.autom8.watch.WatchUpdate.watchVersion(app) }
        val last = remember(tick, updateNote) { dev.autom8.watch.WatchUpdate.state(app) }
        ToggleRow("Update the watch app by itself", "When your watch connects and this phone carries a newer Autom8 for it, the watch fetches and installs it. It waits while Autom8 is open on the watch or the watch is nearly flat.", auto, Icons.Outlined.SystemUpdate, Accent.Device) { auto = it; app.db.set("settings", "watch.autoUpdate", it) }
        Text(when {
            carried == null -> "This build of Autom8 doesn't carry a watch app."
            (app.db.get("engine", "watch.status") as? Map<*, *>).isNullOrEmpty() -> "No watch has connected yet."
            !dev.autom8.watch.WatchUpdate.canUpdate(app) -> "The app on your watch is from before it could update itself. Install the newest watch app once (autom8-watch.zip on the releases page); after that it updates from here."
            have >= carried.version -> "Your watch has the newest watch app."
            else -> "A newer watch app is ready" + (last["state"]?.toString()?.takeIf { it.isNotBlank() && (last["version"] as? Number)?.toLong() == carried.version }?.let { st -> ": " + when (st) { "offered" -> "offered to the watch"; "fetching" -> "the watch is fetching it"; "installing" -> "the watch is installing it"; "asking" -> "allow it on the watch"; "waiting" -> "waiting (" + last["detail"] + ")"; "failed" -> "it failed (" + last["detail"] + ")"; else -> st } } ?: "") + "."
        } + (updateNote.takeIf { it.isNotBlank() }?.let { " $it" } ?: ""), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (carried != null && have < carried.version && dev.autom8.watch.WatchUpdate.canUpdate(app)) OutlinedButton(onClick = { scope.launch { updateNote = withContext(Dispatchers.IO) { runCatching { dev.autom8.watch.WatchUpdate.check(app, byHand = true) }.getOrElse { it.message ?: "Couldn't" } } } }) { Text("Update the watch now") }
        SectionHeader("Buttons on the watch")
        val buttons = remember(tick) { Watch.buttons(app) }
        Text(if (buttons.isEmpty()) "None yet. Give an automation the “Watch button” trigger and name the button: it appears in Autom8 on the watch and on its tile."
            else "On the watch now: ${buttons.joinToString()}. Each comes from an automation with the “Watch button” trigger.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SectionHeader("What you can do with it")
        Text("On the watch\n• Automations: run any of them from the list.\n• Buttons you named, in the app and on the Autom8 tile, one swipe from the watch face.\n\n" +
            "As triggers (pick them in an automation, under Watch)\n• A watch button · watch put on / taken off · heart rate above or below a number · a wrist shake · step goal · battery low · on / off charge · connected / out of reach\n\n" +
            "From automations\n• watch.vibrate, watch.notify, watch.ask (buttons to tap), watch.speak, watch.heartRate, watch.find, watch.status, watch.tapTime\n\n" +
            "The watch only keeps the sensors on that one of your automations uses, so it costs no battery until you use it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
