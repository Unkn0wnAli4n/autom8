package dev.autom8.wear

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Autom8 on the wrist: the buttons you named on the phone, then your automations. Tapping one runs it on the phone
 * and says how it went. Opened from the tile it does what was tapped there straight away.
 */
class MainActivity : ComponentActivity() {
    private val asked = mutableStateOf<Pair<String, String>?>(null)
    private fun read(i: Intent?) { i ?: return
        i.getStringExtra("button")?.takeIf { it.isNotBlank() }?.let { asked.value = "button" to it }
        i.getStringExtra("run")?.takeIf { it.isNotBlank() }?.let { asked.value = "run" to it }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); read(intent) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        read(intent)
        val app = applicationContext
        // Tell the phone the watch app is here (it sends the automations and what to watch for) and pick the sensors back up.
        Thread { Link.pull(app); Link.send(app, "hello", Status.now(app)); SensorService.sync(app); PassiveService.sync(app) }.start()
        setContent {
            val scope = rememberCoroutineScope(); val list = rememberScalingLazyListState()
            var automations by remember { mutableStateOf(Link.automations(app)) }
            var buttons by remember { mutableStateOf(Link.buttons(app)) }
            // An assistant add-on on the phone that can talk from here (its name), or "" when there's none.
            var talkTo by remember { mutableStateOf(Link.config(app).optString("live")) }
            var running by remember { mutableStateOf<String?>(null) }
            var result by remember { mutableStateOf<String?>(null) }
            var reachable by remember { mutableStateOf<Boolean?>(null) }
            DisposableEffect(Unit) { val l = Link.watchChanges(app) { automations = Link.automations(app); buttons = Link.buttons(app); talkTo = Link.config(app).optString("live") }; onDispose { Link.unwatch(app, l) } }
            LaunchedEffect(Unit) { reachable = withContext(Dispatchers.IO) { Link.phone(app) != null } }
            // Heart rate, steps and notifications need the wearer's say-so; asked once, when the phone wants them.
            val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { SensorService.sync(app); PassiveService.sync(app) }
            LaunchedEffect(Unit) {
                val cfg = Link.config(app)
                val want = buildList {
                    add(android.Manifest.permission.POST_NOTIFICATIONS)
                    if (cfg.optBoolean("heartRate")) { add("android.permission.health.READ_HEART_RATE"); add(android.Manifest.permission.BODY_SENSORS) }
                    if (cfg.optBoolean("steps")) add(android.Manifest.permission.ACTIVITY_RECOGNITION)
                }.filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
                if (want.isNotEmpty()) runCatching { permissions.launch(want.toTypedArray()) }
            }
            fun done(text: String) { running = null; result = text; PhoneListener.buzz(app, JSONObject().put("ms", 40)); scope.launch { list.animateScrollToItem(0) } }
            fun run(id: String, label: String) {
                if (running != null) return
                running = id; result = null
                scope.launch { val r = withContext(Dispatchers.IO) { Link.ask(app, "run", JSONObject().put("automation", id), 40) }
                    done(r?.optString("text")?.takeIf { it.isNotBlank() } ?: "$label: the phone didn't answer") }
            }
            fun press(label: String) {
                if (running != null) return
                running = "button:$label"; result = null
                scope.launch { val ok = withContext(Dispatchers.IO) { Link.send(app, "event", JSONObject().put("type", "button").put("button", label)) }
                    done(if (ok) "$label: sent" else "The phone isn't reachable") }
            }
            fun stop() {
                if (running != null) return
                running = "stop"; result = null
                scope.launch { val r = withContext(Dispatchers.IO) { Link.ask(app, "stop", JSONObject(), 12) }; done(r?.optString("text")?.takeIf { it.isNotBlank() } ?: "The phone isn't reachable") }
            }
            // Opened from the tile with something to do.
            LaunchedEffect(asked.value) { val a = asked.value ?: return@LaunchedEffect; asked.value = null
                if (a.first == "button") press(a.second) else run(a.second, automations.firstOrNull { it.id == a.second }?.name ?: "Automation") }

            val plain = ChipDefaults.gradientBackgroundChipColors(startBackgroundColor = Color(0xFF24262E), endBackgroundColor = Color(0xFF2E3039))
            val strong = ChipDefaults.gradientBackgroundChipColors(startBackgroundColor = Color(0xFF2B4A8C), endBackgroundColor = Color(0xFF3A63B8))
            MaterialTheme {
                ScalingLazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxSize()) {
                    item { Text("Autom8", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = Color(0xFF9FB8FF)) }
                    if (talkTo.isNotBlank()) item { Chip(onClick = { TalkActivity.open(app) }, modifier = Modifier.fillMaxWidth(), colors = ChipDefaults.gradientBackgroundChipColors(startBackgroundColor = Color(0xFF3B2A6E), endBackgroundColor = Color(0xFF2B4A8C)),
                        label = { Text("Talk to $talkTo", Modifier.fillMaxWidth(), textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold) }) }
                    val note = result ?: when { running != null -> "Working…"; reachable == false -> "The phone isn't reachable"; else -> null }
                    if (note != null) item { Text(note, Modifier.fillMaxWidth().padding(horizontal = 14.dp), textAlign = TextAlign.Center, fontSize = 13.sp, lineHeight = 16.sp, color = Color.White, maxLines = 6, overflow = TextOverflow.Ellipsis) }
                    items(buttons.size) { i -> val b = buttons[i]
                        Chip(onClick = { press(b) }, enabled = running == null, modifier = Modifier.fillMaxWidth(), colors = strong,
                            label = { Text(b, Modifier.fillMaxWidth(), textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold) }) }
                    val shown = automations.filter { it.enabled }
                    if (shown.isEmpty() && buttons.isEmpty()) item { Text("Nothing here yet. Add an automation in Autom8 on your phone.", Modifier.fillMaxWidth().padding(horizontal = 16.dp), textAlign = TextAlign.Center, fontSize = 13.sp, color = Color(0xFFB8BDCC)) }
                    items(shown.size) { i -> val a = shown[i]
                        Chip(onClick = { run(a.id, a.name) }, enabled = running == null, modifier = Modifier.fillMaxWidth(), colors = plain,
                            label = { Text(a.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            secondaryLabel = if (a.last == "failed") ({ Text("Failed last time", color = Color(0xFFFF9B8A), maxLines = 1) }) else null) }
                    item { Chip(onClick = { stop() }, enabled = running == null, modifier = Modifier.fillMaxWidth(), colors = ChipDefaults.gradientBackgroundChipColors(startBackgroundColor = Color(0xFF3A1E1E), endBackgroundColor = Color(0xFF4A2424)),
                        label = { Text("Stop everything", Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }) }
                }
            }
        }
    }
}
