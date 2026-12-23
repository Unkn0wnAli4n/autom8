package dev.autom8.ui

import android.Manifest
import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import dev.autom8.data.Automation
import dev.autom8.data.UserAddon
import dev.autom8.data.UserAddons
import dev.autom8.runtime.Modules
import dev.autom8.runtime.RuntimeService
import dev.autom8.runtime.Scheduler
import dev.autom8.runtime.TriggerSlots
import dev.autom8.system.ScreenAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Getting something working the first time: one sheet that switches an automation or add-on on and then walks through
 * each thing the phone has to allow for it, one at a time, moving on by itself as each is allowed.
 */
internal object Setup {
    /** What to set up: some automations, one add-on, or (neither) the app's own basics on first launch. */
    class Request(val title: String, val automations: List<String> = emptyList(), val addon: String? = null)

    /** Waiting to be shown, first in first out. */
    val queue = mutableStateListOf<Request>()
    /** A Settings page the sheet asked to open ("watch", "permissions"). */
    val goTo = mutableStateOf<String?>(null)

    /**
     * One thing to allow. [ask]: Android asks in a popup. [open]: buttons that open the right settings page.
     * [run]: done from here with one tap. [done] is checked off the main thread.
     */
    class Step(val id: String, val title: String, val why: String, val icon: ImageVector, val done: () -> Boolean, val how: String? = null,
        val ask: List<String> = emptyList(), val open: List<Pair<String, Intent>> = emptyList(), val run: Pair<String, () -> Unit>? = null, val optional: Boolean = false)

    private fun calls(source: String, name: String) = Regex("(^|[^\\w.])" + Regex.escape(name) + "\\.\\w+(?![\\w.])(?!\\s*=[^=])").containsMatchIn(source)

    /** The code plus the code of every add-on it leans on, so what those need is counted too. */
    fun whole(app: Autom8App, source: String, requires: List<String> = emptyList()): String = buildString {
        append(source)
        val seen = HashSet<String>()
        fun add(a: UserAddon) { if (!seen.add(a.id)) return; val code = UserAddons.library(app.db, a)?.source.orEmpty(); append('\n').append(code); a.requires.mapNotNull { UserAddons.get(app.db, it) }.forEach(::add) }
        UserAddons.all(app.db).filter { it.id in requires || calls(source, it.id) }.forEach(::add)
    }

    /** Whether Android is holding back "restricted settings" for this app (installed from a file on Android 13 and later). */
    private fun restricted(app: Autom8App): Boolean = Build.VERSION.SDK_INT >= 33 && runCatching {
        app.getSystemService(AppOpsManager::class.java).unsafeCheckOpNoThrow("android:access_restricted_settings", android.os.Process.myUid(), app.packageName) != AppOpsManager.MODE_ALLOWED
    }.getOrDefault(true)

    fun steps(app: Autom8App, grants: Set<String>, triggers: Collection<String>, source: String): List<Step> {
        fun has(vararg p: String) = p.all { app.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        val pkg = Uri.parse("package:${app.packageName}")
        fun page(action: String, uri: Uri? = null) = Intent(action, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val info = "Open App info" to page(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
        val unlock = if (restricted(app)) "\n\nIf Android says the setting is restricted: tap Open App info, then the ⋮ menu at the top right, then “Allow restricted settings”. Come back and try again." else ""
        val background = triggers.any { it != "manual" && it != Modules.TRIGGER }
        val out = ArrayList<Step>()
        val nm = app.getSystemService(NotificationManager::class.java)
        if ("notifications" in grants || background) out += Step("notify", "Notifications", "Lets Autom8 show you notifications.", Icons.Outlined.Notifications, { nm.areNotificationsEnabled() },
            ask = if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList(),
            open = listOf("Open notification settings" to page(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName)))
        if (triggers.any { it in EngineTriggers }) out += Step("engine", "Run in the background", "Lets Autom8 notice things as they happen, even when the app is closed. A small notification stays while it is running.",
            Icons.Outlined.PlayCircle, { RuntimeService.running }, run = "Turn on" to { RuntimeService.start(app); Unit })
        if (grants.any { it == "notificationEvents" || it == "messagesRead" } || triggers.any { it.startsWith("notification.") || it == "messages.received" })
            out += Step("listener", "Notification access", "Lets it see the notifications other apps show.", Icons.Outlined.NotificationsActive,
                { androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(app).contains(app.packageName) }, "Switch on “Allow notification access” for Autom8.$unlock",
                open = listOfNotNull("Open notification access" to (if (Build.VERSION.SDK_INT >= 30) page(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, ComponentName(app, dev.autom8.runtime.NotificationEvents::class.java).flattenToString()) else page(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)), info.takeIf { unlock.isNotEmpty() }))
        val screen = "uiControl" in grants || triggers.any { it == "screen.text" || it == "fingerprint.swipe" }
        if (screen) out += Step("screen", "Screen control", "Lets it read what is on screen, tap for you and draw over other apps.", Icons.Outlined.Accessibility, { ScreenAdapter.current != null },
            "Under Installed apps (or Downloaded apps), open “Autom8 UI automation” and switch it on.$unlock",
            open = listOfNotNull("Open Accessibility" to page(Settings.ACTION_ACCESSIBILITY_SETTINGS), info.takeIf { unlock.isNotEmpty() }))
        else if (calls(source, "overlay") || calls(source, "android") || calls(source, "nfc")) out += Step("overlay", "Show on top of other apps", "Lets it draw on the screen while you use other apps.", Icons.Outlined.Layers,
            { Settings.canDrawOverlays(app) || ScreenAdapter.current != null }, "Switch on “Allow display over other apps” for Autom8.", open = listOf("Open the setting" to page(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg)))
        if (triggers.any { it.startsWith("location.") || it == "car.parked" } || calls(source, "location") || uses(source, "bluetooth.scan")) {
            out += Step("location", "Location", "Lets it know where the phone is.", Icons.Outlined.Place, { has(Manifest.permission.ACCESS_FINE_LOCATION) }, "Choose “While using the app” and keep “Precise” on.", ask = listOf(Manifest.permission.ACCESS_FINE_LOCATION), open = listOf(info))
            if (Build.VERSION.SDK_INT >= 29 && (triggers.any { it.startsWith("location.") || it == "car.parked" } || background)) out += Step("locationAlways", "Location all the time", "Lets it notice places, and where things happened, while the app is closed.", Icons.Outlined.MyLocation,
                { has(Manifest.permission.ACCESS_BACKGROUND_LOCATION) }, "Choose “Allow all the time”.", ask = listOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), open = listOf(info))
        }
        if (triggers.any { it.startsWith("call.") }) out += Step("phoneState", "Phone", "Lets it notice incoming and finished calls.", Icons.Outlined.PhoneInTalk, { has(Manifest.permission.READ_PHONE_STATE) }, ask = listOf(Manifest.permission.READ_PHONE_STATE), open = listOf(info))
        if (dev.autom8.Edition.callLog && "call.ended" in triggers && Regex("event\\.(number|name)\\b").containsMatchIn(source)) out += Step("callLog", "Call log", "Lets it see who called, so it knows who to reply to.", Icons.Outlined.History, { has(Manifest.permission.READ_CALL_LOG) }, ask = listOf(Manifest.permission.READ_CALL_LOG), open = listOf(info))
        if ("phoneCalls" in grants) out += Step("calls", "Phone calls", "Lets it call, answer and hang up.", Icons.Outlined.Call, { has(Manifest.permission.CALL_PHONE, Manifest.permission.ANSWER_PHONE_CALLS) }, ask = listOf(Manifest.permission.CALL_PHONE, Manifest.permission.ANSWER_PHONE_CALLS), open = listOf(info))
        if ("microphone" in grants || triggers.any { it == dev.autom8.system.Sound.TRIGGER }) out += Step("mic", "Microphone", "Lets it listen for the sounds it reacts to. Nothing is recorded.", Icons.Outlined.Mic, { has(Manifest.permission.RECORD_AUDIO) }, ask = listOf(Manifest.permission.RECORD_AUDIO), open = listOf(info))
        if ("calendar" in grants || triggers.any { it.startsWith("calendar.") }) out += Step("calendar", "Calendar", "Lets it read and add calendar events.", Icons.Outlined.CalendarMonth, { has(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR) }, ask = listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR), open = listOf(info))
        if ("health" in grants || calls(source, "health")) out += if (dev.autom8.health.PhoneHealth.available(app)) Step("health", "Health Connect", "Lets it read your steps, heart rate and sleep. It only reads, and the data stays on your phone.", Icons.Outlined.MonitorHeart,
                { dev.autom8.health.PhoneHealth.ready(app) }, open = listOf("Open Health Connect" to page(androidx.health.connect.client.HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS)), how = "Choose what to share, then tap Allow. If your watch uses Samsung Health, open Samsung Health → Settings → Health Connect and let it share too.")
            else Step("healthInstall", "Health Connect", "Lets it read your steps, heart rate and sleep. Install or update Health Connect from the Play Store first.", Icons.Outlined.MonitorHeart, { dev.autom8.health.PhoneHealth.ready(app) },
                open = listOf("Open the Play Store" to page(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.apps.healthdata"))))
        // Texting: sms.* directly, or messages.sendTo, which texts people who have a phone number.
        val texts = calls(source, "sms") || Regex("(^|[^\\w.])messages\\.sendTo\\s*\\(").containsMatchIn(source) || triggers.any { it == "sms.received" }
        if (texts && dev.autom8.Edition.sms) {
            val reads = Regex("(^|[^\\w.])sms\\.read\\s*\\(").containsMatchIn(source) || triggers.any { it == "sms.received" }
            val need = listOf(Manifest.permission.SEND_SMS) + if (reads) listOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS) else emptyList()
            out += Step("sms", "Text messages", if (reads) "Lets it send and read texts (SMS). Your carrier may charge for texts it sends." else "Lets it send texts (SMS) from your number. Your carrier may charge for them.",
                Icons.Outlined.Sms, { has(*need.toTypedArray()) }, "Tap Allow.${unlock.ifEmpty { "" }}", ask = need, open = listOf(info))
        }
        if ("contacts" in grants) out += Step("contacts", "Contacts", "Lets it find people by name.", Icons.Outlined.Contacts, { has(Manifest.permission.READ_CONTACTS) }, ask = listOf(Manifest.permission.READ_CONTACTS), open = listOf(info))
        if (Build.VERSION.SDK_INT >= 29 && triggers.any { it == "steps.goal" }) out += Step("activity", "Physical activity", "Lets it count your steps.", Icons.Outlined.DirectionsWalk, { has(Manifest.permission.ACTIVITY_RECOGNITION) }, ask = listOf(Manifest.permission.ACTIVITY_RECOGNITION), open = listOf(info))
        if (Build.VERSION.SDK_INT >= 31 && (triggers.any { it.startsWith("bluetooth.") } || "devices" in grants || calls(source, "bluetooth"))) out += Step("nearby", "Nearby devices", "Lets it find and connect to Bluetooth devices.", Icons.Outlined.Bluetooth, { has(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN) }, ask = listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN), open = listOf(info))
        // Android 17 and later only let apps reach the home network (TVs, speakers, plugs) once allowed.
        if (calls(source, "net") && runCatching { app.packageManager.getPermissionInfo("android.permission.ACCESS_LOCAL_NETWORK", 0).protection == android.content.pm.PermissionInfo.PROTECTION_DANGEROUS }.getOrDefault(false))
            out += Step("localNetwork", "Local network", "Lets it talk to devices on your Wi-Fi, like TVs, speakers and smart plugs.", Icons.Outlined.Router, { has("android.permission.ACCESS_LOCAL_NETWORK") }, ask = listOf("android.permission.ACCESS_LOCAL_NETWORK"), open = listOf(info))
        if (calls(source, "qr")) out += Step("camera", "Camera", "Lets it scan codes.", Icons.Outlined.PhotoCamera, { has(Manifest.permission.CAMERA) }, ask = listOf(Manifest.permission.CAMERA), open = listOf(info))
        if ("settings" in grants) out += Step("write", "Change system settings", "Lets it change brightness, rotation and screen timeout.", Icons.Outlined.Tune, { Settings.System.canWrite(app) }, "Switch on “Allow modifying system settings”.", open = listOf("Open the setting" to page(Settings.ACTION_MANAGE_WRITE_SETTINGS, pkg)))
        if (triggers.any { it.startsWith("app.") }) out += Step("usage", "Usage access", "Lets it notice which app is open.", Icons.Outlined.QueryStats,
            { app.getSystemService(AppOpsManager::class.java).unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), app.packageName) == AppOpsManager.MODE_ALLOWED },
            "Find Autom8 in the list and switch on “Permit usage access”.", open = listOf("Open usage access" to page(Settings.ACTION_USAGE_ACCESS_SETTINGS)))
        if (calls(source, "watch") || triggers.any { it.startsWith("watch.") }) out += Step("watch", "Your watch", "This works with the Autom8 app on your watch.", Icons.Outlined.Watch,
            { runCatching { dev.autom8.watch.Watch.connected(app) }.getOrDefault(false) }, "Keep the watch on your wrist and connected, then install the watch app from the Watch page.", run = "Open the Watch page" to { goTo.value = "watch" })
        if ("shizuku" in grants) out += Step("shizuku", "Shizuku", "A helper app it uses for system switches such as Wi-Fi and Bluetooth.", Icons.Outlined.AdminPanelSettings,
            { dev.autom8.system.ShizukuClient.status()["authorized"] == true }, "Start Shizuku, then authorise Autom8 on the Permissions page.", run = "Open Permissions" to { goTo.value = "permissions" }, optional = true)
        if (background) out += Step("battery", "Keep it running", "Stops Android closing Autom8 to save battery.", Icons.Outlined.BatterySaver,
            { app.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(app.packageName) }, open = listOf("Allow" to page(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg)), optional = true)
        return out
    }

    /** Everything known about a request right now: what it will be allowed to use, whether it is on, and the steps. */
    class Plan(val on: Boolean, val access: Set<String>, val steps: List<Step>, val imported: Boolean, val blocked: String?)

    private fun grantsOf(app: Autom8App, x: Automation): Set<String> = TriggerSlots.types(app, x).flatMap { requiredGrants(app.registry, x.source, it) }.toSet()

    fun plan(app: Autom8App, r: Request): Plan {
        val addon = r.addon?.let { UserAddons.get(app.db, it) }
        if (addon != null) {
            val parts = listOfNotNull(UserAddons.library(app.db, addon)) + addon.automations.mapNotNull { app.db.automation(it) }
            val access = parts.flatMap { grantsOf(app, it) }.toSet() + addon.access
            val code = whole(app, parts.joinToString("\n") { it.source }, addon.requires)
            val missing = UserAddons.missing(app.db, addon)
            return Plan(addon.on, access, steps(app, access + grantsOf(app, Automation(source = code, trigger = "manual")), parts.flatMap { TriggerSlots.types(app, it) }, code), addon.imported,
                if (missing.isEmpty()) null else "${addon.name} needs ${missing.joinToString(" and ")}. Install and turn on ${if (missing.size == 1) "that add-on" else "those add-ons"} first.")
        }
        val list = r.automations.mapNotNull { app.db.automation(it) }
        if (list.isEmpty()) return Plan(true, emptySet(), steps(app, emptySet(), EngineTriggers.take(1), ""), false, null)
        val access = list.flatMap { grantsOf(app, it) }.toSet()
        val code = whole(app, list.joinToString("\n") { it.source })
        return Plan(list.all { (it.enabled || Modules.isModule(it)) && it.grants.containsAll(grantsOf(app, it)) }, access,
            steps(app, access + grantsOf(app, Automation(source = code, trigger = "manual")), list.flatMap { TriggerSlots.types(app, it) }, code), false, null)
    }

    /** Switches it on with the access its code uses. */
    fun turnOn(app: Autom8App, r: Request) {
        val addon = r.addon?.let { UserAddons.get(app.db, it) }
        if (addon != null) { app.refreshRegistry(); UserAddons.setOn(app, addon, true) { grantsOf(app, it) }; addonChanges.intValue++; return }
        r.automations.mapNotNull { app.db.automation(it) }.forEach { a -> val next = a.copy(enabled = a.enabled || !Modules.isModule(a), grants = a.grants + grantsOf(app, a)); app.db.save(next); Scheduler.configure(app, next) }
    }

    private fun waiting(app: Autom8App, r: Request): Boolean = plan(app, r).let { p -> !p.on || p.steps.any { !it.optional && !runCatching { it.done() }.getOrDefault(true) } }

    /** Queues the sheet for an automation that is being switched on, when there is something to allow. False: nothing to do, switch it on as usual. */
    fun offer(app: Autom8App, a: Automation): Boolean {
        val r = Request(a.name, listOf(a.id)); val p = plan(app, r)
        val todo = !a.grants.containsAll(p.access) || p.steps.any { it.id != "watch" && it.id != "shizuku" && !it.optional && !runCatching { it.done() }.getOrDefault(true) }
        if (todo) queue += r
        return todo
    }
    /** The same for an add-on. */
    fun offer(app: Autom8App, a: UserAddon): Boolean {
        val r = Request(a.name, addon = a.id); val p = plan(app, r)
        val todo = p.access.isNotEmpty() || p.blocked != null || p.steps.any { !it.optional && !runCatching { it.done() }.getOrDefault(true) }
        if (todo) queue += r
        return todo
    }
    /** Something was just added from a file or the library: ask about turning it on, unless it is on and has all it needs. */
    /** What a switched-on add-on still needs allowed on the phone (Android can take a permission back, or a newer app asks for more). */
    fun unfinished(app: Autom8App, a: UserAddon): List<Step> = runCatching { plan(app, Request(a.name, addon = a.id)).steps.filter { it.id != "watch" && !it.optional && !runCatching { it.done() }.getOrDefault(true) } }.getOrDefault(emptyList())

    fun arrived(app: Autom8App, a: UserAddon) { val r = Request(a.name, addon = a.id); if (waiting(app, r)) queue += r }
    fun arrived(app: Autom8App, added: List<Automation>) {
        if (added.isEmpty()) return
        queue += Request(added.singleOrNull()?.name ?: "${added.size} automations", added.map { it.id })
    }

    /** First launch: the few things every automation needs, asked once. */
    fun welcome(app: Autom8App) {
        if (app.db.get("settings", "setup.welcomed") == true) return
        app.db.set("settings", "setup.welcomed", true)
        val r = Request("Welcome to Autom8")
        if (queue.isEmpty() && waiting(app, r)) queue += r
    }
}

/** Shows the set-up sheet for whatever is first in the queue. */
@Composable internal fun SetupHost(app: Autom8App, onMessage: (String) -> Unit) {
    // A file still being asked about goes first; its sheet follows.
    if (dev.autom8.MainActivity.opened.value != null) return
    val r = Setup.queue.firstOrNull() ?: return
    key(r) { SetupSheet(app, r, onMessage) { Setup.queue.remove(r) } }
}

@Composable private fun SetupSheet(app: Autom8App, r: Setup.Request, onMessage: (String) -> Unit, onClose: () -> Unit) {
    var tick by remember { mutableIntStateOf(0) }
    val plan = remember(tick) { Setup.plan(app, r) }
    val basics = r.addon == null && r.automations.isEmpty()
    var skipped by remember { mutableStateOf(setOf<String>()) }
    var refused by remember { mutableStateOf(setOf<String>()) }
    val done by produceState(emptyMap<String, Boolean>(), plan) { while (true) { value = withContext(Dispatchers.IO) { plan.steps.associate { it.id to runCatching { it.done() }.getOrDefault(false) } }; delay(700) } }
    // Agreed to, but only switched on once the steps are through, so it never starts without what it needs.
    var agreed by remember { mutableStateOf(false) }
    val going = plan.on || agreed
    val current = if (!going) null else plan.steps.firstOrNull { done[it.id] == false && it.id !in skipped }
    val checked = done.size == plan.steps.size
    val gate = rememberDisclosure(app)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result -> if (result.values.any { !it }) current?.let { refused = refused + it.id } }
    val healthAsk = rememberLauncherForActivityResult(androidx.health.connect.client.PermissionController.createRequestPermissionResultContract()) { got ->
        if (got.isEmpty()) current?.let { refused = refused + it.id } else Thread { runCatching { dev.autom8.health.PhoneHealth.recheck(); dev.autom8.health.PhoneHealth.sync(app) } }.start() }
    fun open(i: Intent) { runCatching { app.startActivity(i) }.onFailure { onMessage("That settings page couldn't be opened on this phone.") } }
    val finished = going && checked && current == null
    var trying by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf<Automation?>(null) }
    var tested by remember { mutableStateOf<Pair<Automation, Long>?>(null) }
    // The one to try for real once it's on: the first that starts by itself.
    val triggered = remember(tick) { r.automations.mapNotNull { app.db.automation(it) }.firstOrNull { it.trigger != "manual" && !Modules.isModule(it) } }
    LaunchedEffect(finished) { if (finished && !plan.on && plan.blocked == null) { Setup.turnOn(app, r); tick++ } }
    EditSheet(r.title, onClose, if (r.addon != null) icon(remember(r.addon) { dev.autom8.data.UserAddons.get(app.db, r.addon)?.icon }) else if (basics) Icons.Outlined.WavingHand else Icons.Outlined.AccountTree, MaterialTheme.colorScheme.primary,
        subtitle = if (basics) "Getting started" else "Set up", dismissLabel = if (finished) "Done" else "Not now") {
        when {
            plan.blocked != null && !plan.on -> Callout(plan.blocked, icon = Icons.Outlined.Extension)
            !going -> {
                if (plan.access.isEmpty()) Text("It is off at the moment.", style = MaterialTheme.typography.bodyLarge)
                else {
                    Text("Turning it on lets it use:", style = MaterialTheme.typography.bodyLarge)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { plan.access.map { AccessNames[it] ?: it }.sorted().forEach { Text("•  $it", style = MaterialTheme.typography.bodyMedium) } }
                }
                if (plan.imported || r.automations.isNotEmpty()) Text("Only turn on things from people you trust.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val left = plan.steps.count { !it.optional && done[it.id] == false }
                if (left > 0) Text(if (left == 1) "It turns on after one thing is allowed on your phone." else "It turns on after a few things are allowed on your phone, one at a time.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!basics) OutlinedButton(onClick = { trying = true }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Outlined.Visibility, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Try first") }
                Button(onClick = { agreed = true }, modifier = Modifier.fillMaxWidth()) { Text("Turn on") }
            }
            else -> {
                if (basics && !finished) Text("A few things to allow so your automations can run.", style = MaterialTheme.typography.bodyLarge)
                if (plan.steps.isNotEmpty()) RowGroup { plan.steps.forEachIndexed { i, s ->
                    if (i > 0) RowDivider()
                    val ok = done[s.id] == true
                    ListRow(s.title, if (s === current) null else s.why, if (ok) Icons.Outlined.CheckCircle else s.icon, if (ok) runColor("succeeded") else if (s === current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        trailing = { when { ok -> StatusPill("Allowed", runColor("succeeded")); s.id in skipped -> TextButton(onClick = { skipped = skipped - s.id }) { Text("Set up") }; s.optional && s !== current -> Text("Optional", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } })
                    if (s === current) Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(s.why, style = MaterialTheme.typography.bodyMedium)
                        val stuck = s.id in refused
                        (if (stuck && s.id == "health") "Open Health Connect, then App permissions, then Autom8, and allow steps, heart rate and sleep." else if (stuck) "Android has stopped asking. Tap Open App info, then Permissions, then ${s.title}, and allow it." else s.how)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        when {
                            s.run != null -> Button(onClick = { gate(s.id) { s.run.second() } }, modifier = Modifier.fillMaxWidth()) { Text(s.run.first) }
                            s.id == "health" && !stuck -> Button(onClick = { runCatching { healthAsk.launch(dev.autom8.health.PhoneHealth.permissions) }.onFailure { onMessage("Health Connect couldn't be opened on this phone.") } }, modifier = Modifier.fillMaxWidth()) { Text("Allow") }
                            s.ask.isNotEmpty() && !stuck -> Button(onClick = { gate(s.id) { ask.launch(s.ask.toTypedArray()) } }, modifier = Modifier.fillMaxWidth()) { Text("Allow") }
                            else -> s.open.forEachIndexed { n, (label, intent) -> if (n == 0) Button(onClick = { gate(s.id) { open(intent) } }, modifier = Modifier.fillMaxWidth()) { Text(label) } else OutlinedButton(onClick = { gate(s.id) { open(intent) } }, modifier = Modifier.fillMaxWidth()) { Text(label) } }
                        }
                        TextButton(onClick = { skipped = skipped + s.id }) { Text(if (s.optional) "Skip" else "Skip for now") }
                    }
                } }
                if (finished) {
                    val left = plan.steps.filter { done[it.id] != true && !it.optional }
                    if (left.isEmpty()) Callout(if (basics) "You're set. Add an automation with New, or find one in the Library." else "${r.title} is on and ready.", icon = Icons.Outlined.CheckCircle, color = runColor("succeeded"))
                    if (left.isEmpty()) r.addon?.let { id -> UserAddons.get(app.db, id)?.howto?.takeIf { h -> h.isNotBlank() } }?.let { h ->
                        Text("How to use", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary); Text(h, style = MaterialTheme.typography.bodyMedium) }
                    if (left.isEmpty()) { if (triggered != null) OutlinedButton(onClick = { testing = triggered }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Outlined.Science, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Try it now") } }
                    else { val who = if (basics) "Automations" else r.title; val rest = left.filter { it.id != "watch" }
                        Callout(listOfNotNull(rest.takeIf { it.isNotEmpty() }?.let { "$who may not work until ${it.joinToString(", ") { s -> s.title.lowercase() }} ${if (it.size == 1) "is" else "are"} allowed." },
                            "Connect your watch any time from the Watch page to use it with $who.".takeIf { left.any { it.id == "watch" } }).joinToString(" "), icon = Icons.Outlined.Info, color = Accent.Trigger) }
                }
            }
        }
    }
    if (trying) TrySheet(app, r.title, onDismiss = { trying = false }) {
        val addon = r.addon?.let { UserAddons.get(app.db, it) }
        if (addon != null) dev.autom8.runtime.TryMode.addon(app, addon) { x -> samplePayload(app, x.id, x.trigger) }
        else r.automations.mapNotNull { app.db.automation(it) }.filter { !Modules.isModule(it) }.map { a -> dev.autom8.runtime.TryMode.run(app, a, a.trigger, samplePayload(app, a.id, a.trigger)) }
    }
    testing?.let { a -> TestEventSheet(app, a.id, a.trigger, onDismiss = { testing = null }) { payload -> testing = null; tested = a to System.currentTimeMillis(); Scheduler.test(app, a, null, a.trigger, payload) } }
    tested?.let { (a, since) -> RunSheet(app, a.id, since, "test", "sample event", onDismiss = { tested = null }, onHistory = { tested = null }) }
}
