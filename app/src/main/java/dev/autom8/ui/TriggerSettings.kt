package dev.autom8.ui

import android.Manifest
import android.content.pm.PackageManager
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import dev.autom8.runtime.TriggerOptions

/** Settings for triggers that need them (interval, time, place, Wi-Fi, Bluetooth…), plus the permissions they rely on. */
@Composable internal fun TriggerSettingsDialog(app: Autom8App, automationId: String, trigger: String, onDone: () -> Unit) {
    val saved = remember { TriggerOptions.get(app, automationId) }
    val o = remember { mutableStateMapOf<String, Any?>().apply { putAll(saved) } }
    fun str(k: String, d: String = "") = o[k]?.toString() ?: d
    val info = triggerInfo(trigger)
    val clipboard = LocalClipboardManager.current
    var message by remember { mutableStateOf<String?>(null) }
    fun has(p: String) = app.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    var permTick by remember { mutableIntStateOf(0) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permTick++ }
    val needs: List<String> = when (trigger) {
        "location.enter", "location.exit" -> listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        "sun.rise", "sun.set", "wifi.connected", "wifi.disconnected" -> listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        "bluetooth.connected", "bluetooth.disconnected", "bluetooth.battery" -> if (android.os.Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_CONNECT) else emptyList()
        "calendar.before", "calendar.start" -> listOf(Manifest.permission.READ_CALENDAR)
        else -> emptyList()
    }
    val background = trigger in setOf("location.enter", "location.exit") && android.os.Build.VERSION.SDK_INT >= 29
    val askBackground = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permTick++ }

    // A chain that would come back round to this automation is refused.
    val chainLoop = if (trigger != "automation.finished" || str("automation").isEmpty()) null else remember(o["automation"]) {
        val self = automationId.substringBefore('#')
        val links = dev.autom8.runtime.Chains.links(app).mapValues { (src, list) -> if (src == TriggerOptions.text(saved, "automation")) list - self else list }
        dev.autom8.runtime.Chains.loop(links, str("automation"), self)?.let { path ->
            val names = app.db.automations().associate { it.id to it.name }
            "That would go round in a loop: " + path.joinToString(" → ") { names[it] ?: "?" } + ". Pick another automation."
        }
    }
    AppDialog(onDismissRequest = onDone, icon = { Icon(info.icon, null) }, title = { Text(info.label) }, text = {
        key(permTick) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(info.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val missing = needs.filterNot { has(it) }
            if (missing.isNotEmpty()) Callout("Needs permission to work.", icon = Icons.Outlined.Shield, color = Accent.Trigger, action = "Allow") { ask.launch(missing.toTypedArray()) }
            else if (background && !has(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) Callout("Choose “Allow all the time” so places work with Autom8 closed.", icon = Icons.Outlined.Shield, color = Accent.Trigger, action = "Allow") { askBackground.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION) }
            when (trigger) {
                "automation.finished" -> {
                    val self = automationId.substringBefore('#')
                    val others = remember { app.db.automations().filter { it.id != self && !dev.autom8.runtime.Modules.isModule(it) }.sortedBy { it.name.lowercase() } }
                    if (others.isEmpty()) Text("There are no other automations yet.", style = MaterialTheme.typography.bodyMedium)
                    else Choice("Runs after", str("automation"), others.map { it.id to it.name }) { id -> o["automation"] = id; o["name"] = others.firstOrNull { it.id == id }?.name }
                    Text("When it", style = MaterialTheme.typography.labelMedium)
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        listOf("success" to "Succeeds", "failure" to "Fails", "either" to "Either").forEachIndexed { i, (k, l) -> SegmentedButton(str("when", "success") == k, { o["when"] = k }, segShape(i, 3)) { Text(l, style = MaterialTheme.typography.labelSmall) } }
                    }
                    chainLoop?.let { Callout(it, icon = Icons.Outlined.Loop, color = MaterialTheme.colorScheme.error) }
                    Text("It starts as a run of its own once the other one has finished. event.result is what that one returned.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                "interval" -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(str("every", "15"), { o["every"] = it.filter { c -> c.isDigit() || c == '.' } }, Modifier.width(110.dp), label = { Text("Every") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                        SingleChoiceSegmentedButtonRow(Modifier.weight(1f).align(androidx.compose.ui.Alignment.CenterVertically)) {
                            listOf("minutes", "hours", "days").forEachIndexed { i, u -> SegmentedButton(str("unit", "minutes") == u, { o["unit"] = u }, segShape(i, 3)) { Text(u.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.labelSmall) } }
                        }
                    }
                    Text("Runs while the background engine is on. Android may delay a run by a few minutes when the phone is idle; the shortest interval is 1 minute.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                "time.daily" -> {
                    OutlinedTextField(str("time", "08:00"), { o["time"] = it.filter { c -> c.isDigit() || c == ':' }.take(5) }, Modifier.width(140.dp), label = { Text("Time (HH:MM)") }, singleLine = true)
                    Text("Days (none selected = every day)", style = MaterialTheme.typography.labelMedium)
                    val days = TriggerOptions.days(o)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        listOf("M", "T", "W", "T", "F", "S", "S").forEachIndexed { i, d ->
                            FilterChip((i + 1) in days, { o["days"] = (if ((i + 1) in days) days - (i + 1) else days + (i + 1)).sorted() }, label = { Text(d) })
                        }
                    }
                }
                "sun.rise", "sun.set" -> OutlinedTextField(str("offset", "0"), { o["offset"] = it.filter { c -> c.isDigit() || c == '-' } }, Modifier.fillMaxWidth(), label = { Text("Minutes after (negative = before)") }, singleLine = true)
                "calendar.before", "calendar.start" -> {
                    if (trigger == "calendar.before") OutlinedTextField(str("minutes", "30"), { o["minutes"] = it.filter { c -> c.isDigit() } }, Modifier.fillMaxWidth(), label = { Text("Minutes before") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(str("match"), { o["match"] = it }, Modifier.fillMaxWidth(), label = { Text("Only events containing (optional)") }, placeholder = { Text("e.g. shift") }, singleLine = true)
                }
                "location.enter", "location.exit" -> {
                    OutlinedTextField(str("place"), { o["place"] = it }, Modifier.fillMaxWidth(), label = { Text("Place name") }, placeholder = { Text("e.g. Work") }, singleLine = true)
                    // A saved place by name follows that place; or pin this trigger to where you are now.
                    val saved = remember { dev.autom8.runtime.Places.all(app) }
                    if (saved.isNotEmpty()) FlowRowChips(saved.map { it.name }) { n -> saved.firstOrNull { it.name == n }?.let { p -> o["place"] = p.name; o["lat"] = p.lat; o["lon"] = p.lon; o["radius"] = p.radius.toInt() } }
                    OutlinedButton(onClick = {
                        message = "Finding where you are…"
                        Thread { val l = TriggerOptions.currentLocation(app)
                            if (l == null) message = "Couldn't get a position: allow Location and switch it on" else { o["lat"] = l.lat; o["lon"] = l.lon; message = "Set to where you are now (accurate to about ${l.accuracy.toInt()} m" + (if (l.ageMs > 5 * 60_000) ", but ${l.ageMs / 60_000} min old" else "") + ")" } }.start()
                    }) { Icon(Icons.Outlined.MyLocation, null); Spacer(Modifier.width(8.dp)); Text("Use where I am now") }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(str("lat"), { o["lat"] = it.toDoubleOrNull() ?: it }, Modifier.weight(1f), label = { Text("Latitude") }, singleLine = true)
                        OutlinedTextField(str("lon"), { o["lon"] = it.toDoubleOrNull() ?: it }, Modifier.weight(1f), label = { Text("Longitude") }, singleLine = true)
                    }
                    OutlinedTextField(str("radius", "150"), { o["radius"] = it.filter { c -> c.isDigit() } }, Modifier.fillMaxWidth(), label = { Text("Radius (metres)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
                "wifi.connected", "wifi.disconnected" -> {
                    OutlinedTextField(str("ssid"), { o["ssid"] = it }, Modifier.fillMaxWidth(), label = { Text("Network name (optional)") }, singleLine = true)
                    OutlinedButton(onClick = {
                        @Suppress("DEPRECATION") val ssid = app.getSystemService(android.net.wifi.WifiManager::class.java).connectionInfo?.ssid?.trim('"')?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
                        if (ssid != null) o["ssid"] = ssid else message = "Couldn't read the current network (needs location permission and Wi-Fi on)"
                    }) { Icon(Icons.Outlined.Wifi, null); Spacer(Modifier.width(8.dp)); Text("Use current Wi-Fi") }
                }
                "bluetooth.connected", "bluetooth.disconnected", "bluetooth.battery" -> {
                    if (trigger == "bluetooth.battery") OutlinedTextField(str("below"), { o["below"] = it.filter { c -> c.isDigit() }.take(3) }, Modifier.fillMaxWidth(), label = { Text("Only when it drops below (percent, optional)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(str("device"), { o["device"] = it }, Modifier.fillMaxWidth(), label = { Text("Device name contains (optional)") }, singleLine = true)
                    val paired = remember(permTick) { runCatching { @Suppress("MissingPermission") app.getSystemService(android.bluetooth.BluetoothManager::class.java).adapter?.bondedDevices?.mapNotNull { it.alias ?: it.name }.orEmpty() }.getOrDefault(emptyList()) }
                    if (paired.isNotEmpty()) FlowRowChips(paired) { o["device"] = it }
                }
                "nfc.tag" -> {
                    OutlinedTextField(str("tag"), { o["tag"] = it.filter { c -> c.isLetterOrDigit() || c == '-' || c == '_' } }, Modifier.fillMaxWidth(), label = { Text("Tag name") }, placeholder = { Text("e.g. desk") }, singleLine = true)
                    val uri = "autom8://tag/${str("tag").ifEmpty { "name" }}"
                    Text("Write this link onto an NFC sticker with any NFC writer app (as a URL/URI record):", style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) { Text(uri, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f)); IconButton(onClick = { clipboard.setText(AnnotatedString(uri)); message = "Copied" }) { Icon(Icons.Outlined.ContentCopy, "Copy") } }
                }
                "app.closed", "app.foreground" -> OutlinedTextField(str("app"), { o["app"] = it.trim() }, Modifier.fillMaxWidth(), label = { Text("App package (optional, e.g. com.whatsapp)") }, singleLine = true)
                "notification.received", "notification.words" -> {
                    OutlinedTextField(str("words"), { o["words"] = it }, Modifier.fillMaxWidth(), label = { Text(if (trigger == "notification.words") "Words to look for" else "Only with these words (optional)") }, placeholder = { Text("delivered, refund, Sam") }, supportingText = { Text("Separate with commas; any one of them is enough. Capitals don't matter.") }, singleLine = true)
                    OutlinedTextField(str("app"), { o["app"] = it }, Modifier.fillMaxWidth(), label = { Text("Only from this app (optional)") }, placeholder = { Text("WhatsApp") }, supportingText = { Text("The app's name (or its package)") }, singleLine = true)
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) { Text("Also ongoing notifications (music, downloads, timers…)", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium); Switch(o["ongoing"] == true, { o["ongoing"] = it }) }
                    Text("To answer it from the automation: notifications.reply({key = event.key, text = \"…\"}) when event.canReply is true.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                "app.used" -> {
                    OutlinedTextField(str("app"), { o["app"] = it }, Modifier.fillMaxWidth(), label = { Text("App") }, placeholder = { Text("Instagram") }, supportingText = { Text("The app's name (or its package)") }, singleLine = true)
                    OutlinedTextField(str("minutes", "20"), { o["minutes"] = it.filter { c -> c.isDigit() } }, Modifier.fillMaxWidth(), label = { Text("Minutes in one go") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    Text("Fires once each time the app has stayed in front that long.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                "screentime.limit" -> {
                    OutlinedTextField(str("minutes", "120"), { o["minutes"] = it.filter { c -> c.isDigit() } }, Modifier.fillMaxWidth(), label = { Text("Minutes a day") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(str("app"), { o["app"] = it }, Modifier.fillMaxWidth(), label = { Text("Only this app (optional: empty = the whole phone)") }, singleLine = true)
                }
                "watch.button" -> {
                    OutlinedTextField(str("button"), { o["button"] = it.take(18) }, Modifier.fillMaxWidth(), label = { Text("Button name") }, placeholder = { Text("e.g. Lights") }, singleLine = true)
                    Text("A button with this name appears in Autom8 on your watch and on its tile. Tapping it runs this.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                "watch.heartRate" -> {
                    OutlinedTextField(str("above"), { o["above"] = it.filter { c -> c.isDigit() } }, Modifier.fillMaxWidth(), label = { Text("Above (beats a minute, optional)") }, placeholder = { Text("e.g. 120") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    OutlinedTextField(str("below"), { o["below"] = it.filter { c -> c.isDigit() } }, Modifier.fillMaxWidth(), label = { Text("Below (optional)") }, placeholder = { Text("e.g. 45") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    Text("The watch takes a reading every few minutes (more often when you're moving), so this isn't instant. It fires when your heart rate crosses the line, and again only after it has gone back. Not a medical alarm.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                "watch.steps" -> OutlinedTextField(str("steps", "8000"), { o["steps"] = it.filter { c -> c.isDigit() } }, Modifier.fillMaxWidth(), label = { Text("Steps") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                "watch.battery" -> OutlinedTextField(str("below", "20"), { o["below"] = it.filter { c -> c.isDigit() } }, Modifier.fillMaxWidth(), label = { Text("Below (percent)") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                "steps.goal" -> {
                    OutlinedTextField(str("steps", "8000"), { o["steps"] = it.filter { c -> c.isDigit() } }, Modifier.fillMaxWidth(), label = { Text("Steps") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    if (!dev.autom8.runtime.PhoneWatch.canCountSteps(app)) Callout("Needs the Physical activity permission.", icon = Icons.Outlined.Shield, color = Accent.Trigger, action = "Allow") { ask.launch(arrayOf(Manifest.permission.ACTIVITY_RECOGNITION)) }
                    Text("Counted by the phone's own step sensor, so only while you carry it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                "car.parked" -> {
                    OutlinedTextField(str("device"), { o["device"] = it }, Modifier.fillMaxWidth(), label = { Text("The car's Bluetooth name contains") }, singleLine = true)
                    val paired = remember(permTick) { runCatching { @Suppress("MissingPermission") app.getSystemService(android.bluetooth.BluetoothManager::class.java).adapter?.bondedDevices?.mapNotNull { it.alias ?: it.name }.orEmpty() }.getOrDefault(emptyList()) }
                    if (paired.isNotEmpty()) FlowRowChips(paired) { o["device"] = it }
                }
                "gesture.drawn" -> {
                    val names = remember(permTick) { dev.autom8.runtime.Gestures.names(app) }
                    var recording by remember { mutableStateOf(false) }
                    if (names.isEmpty()) Text("You haven't recorded a gesture yet.", style = MaterialTheme.typography.bodyMedium)
                    else { Text("Which gesture", style = MaterialTheme.typography.labelMedium); FlowRowChips(names) { o["gesture"] = it }
                        Text(if (str("gesture").isEmpty()) "None picked: any of your gestures runs it (event.gesture says which)." else "Runs when you draw “${str("gesture")}”.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    OutlinedButton(onClick = { recording = true }) { Icon(Icons.Outlined.Gesture, null); Spacer(Modifier.width(8.dp)); Text("Record a new gesture") }
                    if (recording) GestureRecorder(app, onDismiss = { recording = false }) { n -> recording = false; o["gesture"] = n; permTick++; dev.autom8.runtime.Gestures.sync(app) }
                    Text("Draw it on the edge handle, anywhere on the screen or on the gesture pad: choose where in the Gestures add-on (in the Library).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                "qr.scanned", "clipboard.changed" -> {
                    OutlinedTextField(str("contains"), { o["contains"] = it }, Modifier.fillMaxWidth(), label = { Text("Only when it contains (optional)") }, singleLine = true)
                    Text(if (trigger == "qr.scanned") "Scan with the “Scan QR (Autom8)” quick-settings tile, or open autom8://scan. The code's text is in event.text."
                        else "Needs Shizuku: Android hides the clipboard from apps in the background. The copied text is in event.text." + (dev.autom8.runtime.PhoneWatch.clipboardError?.let { "\nLast problem: $it" } ?: ""), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                "fingerprint.swipe" -> {
                    Text("Direction", style = MaterialTheme.typography.labelMedium)
                    FlowRowChips(listOf("any", "up", "down", "left", "right")) { o["direction"] = if (it == "any") "" else it }
                    Text("Picked: ${str("direction").ifEmpty { "any" }}." + if (dev.autom8.system.ScreenAdapter.current?.fingerprintSwipes() == false) " This phone's sensor doesn't report swipes, so this won't fire here." else "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                "screen.text" -> {
                    OutlinedTextField(str("text"), { o["text"] = it }, Modifier.fillMaxWidth(), label = { Text("Text to watch for") }, placeholder = { Text("e.g. Delivered") }, singleLine = true)
                    OutlinedTextField(str("app"), { o["app"] = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Only in this app (package, optional)") }, singleLine = true)
                }
                "android.broadcast" -> {
                    OutlinedTextField(str("action"), { o["action"] = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Broadcast action (several: separate with commas)") }, placeholder = { Text("e.g. android.intent.action.AIRPLANE_MODE") }, singleLine = true)
                    OutlinedTextField(str("data"), { o["data"] = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Only when its data contains (optional)") }, singleLine = true)
                    OutlinedTextField(str("scheme"), { o["scheme"] = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Data scheme some broadcasts need (optional)") }, placeholder = { Text("e.g. package, file") }, singleLine = true)
                }
                "setting.changed" -> {
                    OutlinedTextField(str("name"), { o["name"] = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Setting name") }, placeholder = { Text("e.g. screen_brightness") }, singleLine = true)
                    OutlinedTextField(str("table"), { o["table"] = it.trim().lowercase() }, Modifier.fillMaxWidth(), label = { Text("Where it lives: system, secure or global") }, placeholder = { Text("system") }, singleLine = true)
                    OutlinedTextField(str("value"), { o["value"] = it }, Modifier.fillMaxWidth(), label = { Text("Only when it becomes (optional)") }, singleLine = true)
                }
                "content.changed" -> {
                    OutlinedTextField(str("uri"), { o["uri"] = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Address to watch") }, placeholder = { Text("e.g. content://media/external/images/media") }, singleLine = true)
                }
                "webhook" -> {
                    if (str("topic").isEmpty()) o["topic"] = "autom8-" + java.util.UUID.randomUUID().toString().replace("-", "").take(16)
                    OutlinedTextField(str("topic"), { o["topic"] = it.filter { c -> c.isLetterOrDigit() || c == '-' || c == '_' } }, Modifier.fillMaxWidth(), label = { Text("Private topic name") }, singleLine = true)
                    val url = "https://ntfy.sh/${str("topic")}"
                    Text("Send anything to this address (POST or PUT) to run the automation. The text is in event.text. Keep the topic secret: anyone who knows it can trigger you.", style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) { Text(url, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f)); IconButton(onClick = { clipboard.setText(AnnotatedString(url)); message = "Copied" }) { Icon(Icons.Outlined.ContentCopy, "Copy") } }
                    Text("e.g.  curl -d \"hello\" $url", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                "custom" -> {
                    OutlinedTextField(str("name"), { o["name"] = it.take(60) }, Modifier.fillMaxWidth(), label = { Text("Trigger name") }, placeholder = { Text("e.g. Shift found") }, singleLine = true)
                    Text("Any automation can fire it:", style = MaterialTheme.typography.bodySmall)
                    Text("triggers.fire({name = \"${str("name").ifEmpty { "Shift found" }}\", data = {when = \"9am\"}})", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall)
                    Text("The data is in event.data. Several automations can share one name.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Allow other apps", style = MaterialTheme.typography.bodyMedium)
                            Text("Tasker, MacroDroid or adb can fire it with the broadcast dev.autom8.action.FIRE (extras: name, data).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(o["external"] == true, { o["external"] = it })
                    }
                }
            }
            message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
        }
        }
    }, confirmButton = { TextButton(enabled = chainLoop == null, onClick = { TriggerOptions.set(app, automationId, o.toMap()); onDone() }) { Text("Save") } })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable private fun FlowRowChips(items: List<String>, onPick: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { items.forEach { SuggestionChip({ onPick(it) }, label = { Text(it) }) } }
}
