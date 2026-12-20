package dev.autom8.ui

import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import dev.autom8.watch.WatchInstall
import dev.autom8.watch.WatchUpdate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where the watch app stands, looked at again every few seconds while a screen shows it. Null until the first look. */
@Composable internal fun rememberWatchApp(app: Autom8App): State<WatchUpdate.Overview?> = produceState<WatchUpdate.Overview?>(null) {
    if (!dev.autom8.Edition.watchInstall) return@produceState   // the Play edition gets its watch app from Play
    while (true) { value = withContext(Dispatchers.IO) { runCatching { WatchUpdate.overview(app) }.getOrNull() } ?: value; delay(5000) }
}

/**
 * The watch's line next to the phone's own update: what's on the watch, and one tap to bring it up to date, whichever
 * way that takes (the watch fetching it itself, or this phone installing it over the watch's wireless debugging).
 */
@Composable internal fun WatchAppRow(app: Autom8App, o: WatchUpdate.Overview, onMessage: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var sheet by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val name = o.watch.ifBlank { "your watch" }; val carried = o.carried
    val st = o.state["state"]?.toString().orEmpty().takeIf { (o.state["version"] as? Number)?.toLong() == carried?.version }
    val failed = st == "failed"
    val (title, text) = when (o.kind) {
        "missing" -> "Autom8 isn't on $name yet" to "Tap to put it on the watch."
        "stuck" -> "Autom8 on $name is out of date" to "It's from before the watch app could update itself. Tap to update it from here."
        "ready" -> "Autom8 ${carried?.name.orEmpty()} is ready for $name" to when (st) {
            "offered" -> "Offered to the watch. It installs by itself in a minute or two."; "fetching" -> "The watch is fetching it…"; "installing" -> "The watch is installing it…"
            "asking" -> "Allow the update on the watch."; "waiting" -> "The watch is waiting (${o.state["detail"]}). Tap to update it now."
            "failed" -> "Updating by itself didn't work (${o.state["detail"]}). Tap to install it another way."
            else -> if (busy) "Sending…" else "Tap to update the watch." }
        "current" -> "Autom8 on $name" to ("Up to date" + (o.haveName.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "") + ".")
        "away" -> "Autom8 on your watch" to "The watch isn't in reach right now."
        else -> "Autom8 on a watch" to "No watch is connected to this phone."
    }
    ListRow(title, text, Icons.Outlined.Watch, Accent.Device, onClick = {
        when {
            o.kind == "missing" || o.kind == "stuck" || (o.kind == "ready" && failed) -> sheet = true
            o.kind == "ready" && !busy -> { busy = true; scope.launch { val m = withContext(Dispatchers.IO) { runCatching { WatchUpdate.check(app, byHand = true) }.getOrElse { it.message ?: "Couldn't" } }; busy = false; onMessage(m) } }
            o.kind == "current" -> onMessage("Your watch has the newest Autom8.")
            else -> onMessage(text)
        }
    })
    if (sheet) WatchInstallSheet(app, o, onMessage) { sheet = false }
}

/** The watch's own "update automatically", beside the phone's. */
@Composable internal fun WatchAutoRow(app: Autom8App) {
    var auto by remember { mutableStateOf(WatchUpdate.auto(app)) }
    ListRow("Update the watch automatically", "When this phone has a newer Autom8 for your watch, the watch fetches and installs it by itself, without you opening anything. It waits while Autom8 is open on the watch or the watch is nearly flat.", Icons.Outlined.Autorenew, Accent.Logic,
        trailing = { Switch(auto, { auto = it; app.db.set("settings", "watch.autoUpdate", it) }) })
}

/** Installing over the watch's wireless debugging: what to do on the watch, the six digits, and the progress. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun WatchInstallSheet(app: Autom8App, o: WatchUpdate.Overview, onMessage: (String) -> Unit, onDismiss: () -> Unit) {
    val name = o.watch.ifBlank { "your watch" }; val fresh = o.kind == "missing" || o.kind == "none"
    // Android 17 asks before an app may talk to things on the Wi-Fi.
    val needsAsking = Build.VERSION.SDK_INT >= 37
    var allowed by remember { mutableStateOf(!needsAsking || app.checkSelfPermission("android.permission.ACCESS_LOCAL_NETWORK") == PackageManager.PERMISSION_GRANTED) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    LaunchedEffect(Unit) { if (!allowed) ask.launch("android.permission.ACCESS_LOCAL_NETWORK") }
    val finder = remember(allowed) { if (allowed) WatchInstall.Finder(app) else null }
    DisposableEffect(finder) { onDispose { finder?.close() } }
    var pairing by remember { mutableStateOf(emptyList<WatchInstall.Found>()) }
    var open by remember { mutableStateOf(emptyList<WatchInstall.Found>()) }
    LaunchedEffect(finder) { while (finder != null) { pairing = finder.pairing(); open = finder.connect(); delay(700) } }
    var code by remember { mutableStateOf("") }
    var byHand by remember { mutableStateOf(false) }
    var pairAddress by remember { mutableStateOf("") }
    var address by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var step by remember { mutableStateOf("") }
    var fraction by remember { mutableFloatStateOf(0f) }
    var problem by remember { mutableStateOf("") }
    var done by remember { mutableStateOf("") }
    val digits = code.filter { it.isDigit() }
    val typedPair = WatchInstall.parse(pairAddress); val typed = WatchInstall.parse(address)
    fun go() {
        busy = true; problem = ""; step = "Starting"; fraction = 0f
        // Not tied to this sheet: closing it mid-way mustn't cut the install off half done.
        Thread({
            val r = runCatching { WatchInstall.run(app, digits, typedPair, typed, finder) { s, f -> step = s; fraction = f } }
            r.onSuccess { done = it; code = "" }.onFailure { problem = it.message ?: "That didn't work." }
            busy = false
        }, "watch-install").start()
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(if (fresh) "Put Autom8 on $name" else "Update Autom8 on $name", style = MaterialTheme.typography.titleLarge)
            if (done.isNotBlank()) {
                Callout(done, icon = Icons.Outlined.CheckCircle, color = Accent.Device)
                Text("From now on the watch fetches newer versions from this phone by itself. Wireless debugging isn't needed for that.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = onDismiss) { Text("Done") }
                return@Column
            }
            Text("Outside the Play Store, a watch only takes an app through its wireless debugging. This phone does that part for you: you switch it on on the watch and type one code. It's needed once; after that the watch keeps itself up to date.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!allowed) Callout("Autom8 needs to be allowed to reach devices on your Wi-Fi to find the watch.", icon = Icons.Outlined.Wifi, color = Accent.Trigger, action = "Allow") { ask.launch("android.permission.ACCESS_LOCAL_NETWORK") }
            FieldGroup("1 · Switch on wireless debugging on the watch", "On the watch: Settings → About watch → Software information, and tap Software version seven times. Go back to Settings → Developer options and switch on ADB debugging, then Wireless debugging. The watch has to be on the same Wi-Fi as this phone.") {
                Text(when { open.isNotEmpty() -> "Found a watch with wireless debugging on, at ${open.first().host}."; finder?.problem != null -> finder.problem!!; else -> "Looking for the watch on the Wi-Fi…" },
                    style = MaterialTheme.typography.bodySmall, color = if (open.isNotEmpty()) Accent.Device else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            FieldGroup("2 · Type the code from the watch", if (WatchInstall.pairedBefore(app)) "If this phone has done this with the watch before, leave the code empty. Otherwise tap Pair new device under Wireless debugging on the watch, and type the six digits it shows while they're on its screen."
                else "Under Wireless debugging on the watch, tap Pair new device. Type the six digits it shows while they're still on its screen.") {
                OutlinedTextField(code, { v -> code = v.filter { it.isDigit() }.take(6) }, label = { Text("Pairing code") }, singleLine = true, enabled = !busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                Text(if (pairing.isNotEmpty()) "The watch is showing a code (at ${pairing.first().host})." else "Waiting for the watch to show a code…",
                    style = MaterialTheme.typography.bodySmall, color = if (pairing.isNotEmpty()) Accent.Device else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (byHand) FieldGroup("The watch's addresses", "Only if the watch isn't found by itself. Both are on the watch: the first on the screen with the code, the second on the Wireless debugging screen (IP address & port).") {
                OutlinedTextField(pairAddress, { pairAddress = it }, label = { Text("Shown with the code, like 192.168.0.20:41234") }, singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(address, { address = it }, label = { Text("Wireless debugging, like 192.168.0.20:37123") }, singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
            } else TextButton(onClick = { byHand = true }, contentPadding = PaddingValues(0.dp)) { Text("The watch isn't found? Type its address") }
            if (busy) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(step + if (step.startsWith("Sending") && fraction > 0f) " · ${(fraction * 100).toInt()}%" else "…", style = MaterialTheme.typography.bodyMedium)
                if (step.startsWith("Sending")) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth()) else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            if (problem.isNotBlank()) Callout(problem, icon = Icons.Outlined.ErrorOutline, color = MaterialTheme.colorScheme.error)
            val ready = allowed && !busy && (digits.length == 6 && (pairing.isNotEmpty() || typedPair != null) || digits.isEmpty() && (open.isNotEmpty() || typed != null))
            Button(onClick = { go() }, enabled = ready, modifier = Modifier.fillMaxWidth()) { Text(if (digits.isNotEmpty()) "Pair and install" else if (fresh) "Install on the watch" else "Update the watch") }
        }
    }
}
