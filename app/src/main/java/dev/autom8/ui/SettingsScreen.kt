@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.autom8.ui

import android.Manifest
import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import dev.autom8.BuildConfig
import dev.autom8.ai.LocalChat
import dev.autom8.ai.ModelFiles
import dev.autom8.runtime.RuntimeService
import dev.autom8.system.*
import kotlinx.coroutines.*

/** Extra words each settings page should be found by (things on the page that aren't in its title). */
internal val SettingsKeywords = mapOf(
    "safety" to "security privacy backup restore export password links", "places" to "location home work geofence",
    "messaging" to "whatsapp discord telegram sms contacts people conversations", "ai" to "models gemini openai key api local gguf download nano needle spend cost", "speech" to "tts voices elevenlabs clone audio8",
    "agent" to "screen automation background hidden skills recordings animations guardrails payments purchases safety stop take over buttons", "developer" to "secrets http endpoints lua modules aliases", "battery" to "power drain energy usage warning", "home" to "launcher home screen apps grid wallpaper", "themes" to "theme colours colors fonts style corners outlines downloaded look appearance dark light", "icons" to "icon pack icons app icons look appearance", "permissions" to "accessibility shizuku notification access usage location microphone battery optimisation optimization background reliable reliability sleeping apps standby alarms reminders engine closed stopped killed")

@Composable internal fun SettingsScreen(
    app: Autom8App, initialPage: String?, theme: String, setTheme: (String) -> Unit, dynamic: Boolean, setDynamic: (Boolean) -> Unit,
    onBack: () -> Unit, onDocs: (String?) -> Unit, onMessage: (String) -> Unit, onOpen: (dev.autom8.data.Automation) -> Unit
) {
    // Pages can nest one level ("a/b" sits under "a"): Back goes up a level, then out.
    var page by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(initialPage) }
    fun up() { val p = page; if (p != null && '/' in p) page = p.substringBeforeLast('/') else if (p != null && initialPage == null) page = null else onBack() }
    androidx.activity.compose.BackHandler { up() }
    page?.let { full ->
        val id = full.substringAfterLast('/').let { if (it == "reliability") "permissions" else it }
        val info = settingsPage(id)
        Scaffold(topBar = {
            TopAppBar(title = { LookTitle(LookState.title(info.title)) }, navigationIcon = { IconButton(onClick = { up() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
        }, containerColor = MaterialTheme.colorScheme.background) { padding ->
            if (id == "permissions") PermissionsPage(Modifier.padding(padding), app, onMessage)
            else ConnectionPage(id, Modifier.padding(padding), app, onOpen, onMessage, onDocs, go = { page = it })
        }
        return
    }
    var tick by remember { mutableIntStateOf(0) }
    Polling(1500) { tick++ }
    fun open(action: String, uri: Uri? = null) { try { app.startActivity(Intent(action, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { onMessage(e.message ?: "Could not open settings") } }
    Scaffold(topBar = {
        TopAppBar(title = { LookTitle(LookState.title("Settings")) }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
    }, containerColor = MaterialTheme.colorScheme.background) { padding ->
        @Suppress("UNUSED_VARIABLE") val t = tick
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(LookState.margin, 0.dp, LookState.margin, 32.dp)) {
            // Find a setting by name instead of hunting through the pages.
            var query by remember { mutableStateOf("") }
            // The parts of the page in the order the theme in use puts them. Typing in the search leaves only what it finds.
            val inUse by produceState<Set<String>?>(null, tick / 20) { value = withContext(Dispatchers.IO) { extrasInUse(app) } }
            LookState.parts("settings").forEach { part -> if (part == "search") {
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(top = 4.dp), placeholder = { Text("Search settings") }, singleLine = true, leadingIcon = { Icon(Icons.Outlined.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, "Clear") } }, shape = Rounded)
            if (query.isNotBlank()) {
                val words = query.trim().lowercase().split(Regex("\\s+"))
                val found = (FeaturePages + ConnectionPages + BatteryPageInfo + ThemesPageInfo + IconsPageInfo + SettingsPage("permissions", "Permissions", "What Autom8 is allowed to do, and what keeps it running", Icons.Outlined.Shield, Accent.Device))
                    .filter { pg -> val hay = (pg.title + " " + pg.subtitle + " " + (SettingsKeywords[pg.id] ?: "")).lowercase(); words.all { it in hay } }
                if (found.isEmpty()) Text("Nothing called that. Try a simpler word, like “voice”, “backup” or “models”.", Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else { SectionHeader("${found.size} found"); RowGroup { found.forEachIndexed { i, c -> if (i > 0) RowDivider(); ListRow(c.title, c.subtitle, c.icon, c.color, onClick = { page = c.id }) } } }
            } } else if (query.isBlank()) when (part) { "engine" -> {
            SectionHeader("Background engine")
            RowGroup {
                ListRow(if (RuntimeService.running) "Engine is on" else "Engine is off",
                    if (RuntimeService.running) "Watching device triggers with a small ongoing notification" else RuntimeService.lastError ?: "Turn on to react to charging, screen, network and app events",
                    if (RuntimeService.running) Icons.Outlined.CheckCircle else Icons.Outlined.PauseCircle, if (RuntimeService.running) runColor("succeeded") else MaterialTheme.colorScheme.onSurfaceVariant,
                    trailing = { Switch(RuntimeService.running, { on -> if (on) { if (!RuntimeService.start(app)) onMessage(RuntimeService.lastError ?: "Could not start engine") } else RuntimeService.stop(app); tick++ }) })
            }

            val todayPct by produceState<Double?>(null) { value = withContext(Dispatchers.IO) { dev.autom8.runtime.Energy.breakdown(app, System.currentTimeMillis() - 86_400_000L).sumOf { it.mah }.let { dev.autom8.runtime.Energy.percent(app, it) } } }
            RowGroup {
                ListRow(BatteryPageInfo.title, todayPct?.let { p -> "Automations and add-ons used " + (if (p < 0.1) "under 0.1%" else "%.1f%%".format(p)) + " in the last day" } ?: BatteryPageInfo.subtitle,
                    BatteryPageInfo.icon, BatteryPageInfo.color, onClick = { page = "battery" })
            }

            } "access" -> {
            SectionHeader("Access and data")
            val perms = remember(tick) { permissionList(app) }
            val shizuku = ShizukuClient.status()
            RowGroup {
                val held by produceState<List<dev.autom8.runtime.Reliability.Check>?>(null, tick / 20) { value = withContext(Dispatchers.IO) { runCatching { dev.autom8.runtime.Reliability.problems(dev.autom8.runtime.Reliability.checks(app)) }.getOrNull() } }
                val h = held.orEmpty()
                ListRow("Permissions", if (h.isNotEmpty()) "Automations may be held back: " + h.joinToString { it.title.lowercase() }.replaceFirstChar { it.uppercase() }
                    else "${perms.count { it.allowed }} of ${perms.size} allowed" + (perms.firstOrNull { !it.allowed && it.important }?.let { " · ${it.title} isn't" } ?: ""),
                    if (h.isNotEmpty()) Icons.Outlined.Warning else Icons.Outlined.Shield, if (h.isNotEmpty()) MaterialTheme.colorScheme.error else Accent.Device, onClick = { page = "permissions" })
                RowDivider()
                ListRow(SafetyPage.title, SafetyPage.subtitle, SafetyPage.icon, SafetyPage.color, onClick = { page = SafetyPage.id })
                RowDivider()
                settingsPage("history").let { c -> ListRow(c.title, c.subtitle, c.icon, c.color, onClick = { page = c.id }) }
                if (shizuku["running"] == true) { RowDivider()
                    ListRow("Shizuku", if (shizuku["authorized"] == true) "Connected" else "Running · needs authorising", Icons.Outlined.AdminPanelSettings,
                        if (shizuku["authorized"] == true) runColor("succeeded") else MaterialTheme.colorScheme.onSurfaceVariant, onClick = { page = "permissions" }) }
            }

            } "features" -> {
            // Extras only once they're set up or used, the rest under More features.
            val used = inUse.orEmpty()
            val standing = remember(tick / 20) { buildMap<String, String> { runCatching { dev.autom8.messaging.Mail.account(app)?.address?.let { put("email", it) } } } }
            val shownExtras = ExtraPages.filter { it.id in used }
            if (shownExtras.isNotEmpty()) {
                SectionHeader("Your features")
                RowGroup { shownExtras.forEachIndexed { i, c -> if (i > 0) RowDivider(); ListRow(c.title, standing[c.id] ?: c.subtitle, c.icon, c.color, onClick = { page = c.id }) } }
            }
            if (inUse != null) {
                val rest = ExtraPages.filter { it.id !in used }
                Spacer(Modifier.height(if (shownExtras.isEmpty()) 24.dp else 10.dp))
                RowGroup { ListRow(MorePage.title, if (rest.isEmpty()) "Everything is set up" else rest.take(4).joinToString { it.title } + if (rest.size > 4) " and more" else "", MorePage.icon, MorePage.color, onClick = { page = "more" }) }
            }

            } "appearance" -> {
            SectionHeader("Appearance")
            val looks = dev.autom8.data.Looks.changes.intValue
            val look = remember(looks) { LookState.load(app) }
            RowGroup {
                Column(Modifier.padding(bottom = 16.dp)) {
                    // The heading opens the downloaded themes; the built-in ones stay right here.
                    Row(Modifier.fillMaxWidth().clickable(onClickLabel = "Open themes") { page = "themes" }.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Theme", style = MaterialTheme.typography.bodyLarge)
                            Text(when {
                                look != null && look.spec.full -> "${look.pack.name} is on. Pick one below to go back to a built-in theme."
                                look != null -> "${look.pack.name} restyles the theme you pick below."
                                theme == "black" -> "True black: on an OLED screen the background pixels are switched off."
                                theme == "system" -> "Follows your phone's light or dark mode."
                                else -> "Swipe for more, or open for downloaded themes." }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                        }
                        Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    // Picking a built-in theme while a downloaded one brings its own colours switches that one off, so the pick shows.
                    ThemePicker(if (look?.spec?.full == true) "" else theme) { setTheme(it); if (look?.spec?.full == true) dev.autom8.data.Looks.pick(app.db, dev.autom8.data.Looks.PICK_THEME, null) }
                }
                RowDivider()
                val packs = remember(looks) { listOfNotNull(dev.autom8.data.Looks.picked(app.db, dev.autom8.data.Looks.PICK_UI_ICONS), dev.autom8.data.Looks.picked(app.db, dev.autom8.data.Looks.PICK_APP_ICONS))
                    .distinct().mapNotNull { dev.autom8.data.Looks.get(app, dev.autom8.data.Looks.ICONS, it)?.name } }
                ListRow("Icons", if (packs.isEmpty()) "Built-in. Icon packs change Autom8's icons and your apps' icons" else packs.joinToString() + " in use", Icons.Outlined.Category, Accent.Logic, onClick = { page = "icons" })
                if (Build.VERSION.SDK_INT >= 31 && Themes.firstOrNull { it.id == theme }?.wallpaper != false && look?.spec?.full != true) {
                    RowDivider()
                    ListRow("Wallpaper colours", "Use Material You colours from your wallpaper", Icons.Outlined.Palette, Accent.Logic, trailing = { Switch(dynamic, setDynamic) })
                }
            }

            } "updates" -> UpdateSettings(app, onMessage)
            "help" -> {
            SectionHeader("Help")
            RowGroup {
                ListRow("Documentation", "Guides, block reference and the full Lua API", Icons.AutoMirrored.Outlined.MenuBook, Accent.Logic, onClick = { onDocs(null) })
                RowDivider()
                ListRow("Troubleshooting", "When an automation doesn't run", Icons.Outlined.HelpOutline, Accent.Trigger, onClick = { onDocs("troubleshooting") })
            }
            } } }
            Text("Autom8 ${BuildConfig.VERSION_NAME} · SDK 1 · Lua 5.4", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 20.dp).align(Alignment.CenterHorizontally))
        }
    }
}

/** One permission: what it's for, whether it's allowed, and how to ask. [ask] is a runtime permission (or several); otherwise [open] is a settings page. */
private class Permission(val title: String, val subtitle: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val allowed: Boolean, val group: String, val ask: List<String> = emptyList(), val open: Pair<String, Uri?>? = null, val important: Boolean = false)

private fun permissionList(app: Autom8App): List<Permission> {
    fun has(vararg p: String) = p.all { app.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    val nm = app.getSystemService(NotificationManager::class.java)
    val usage = app.getSystemService(AppOpsManager::class.java).checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), app.packageName) == AppOpsManager.MODE_ALLOWED
    val pkg = Uri.parse("package:${app.packageName}")
    val images = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
    return listOf(
        Permission("Post notifications", "Show notifications and engine status", Icons.Outlined.Notifications, nm.areNotificationsEnabled(), "Notifications", if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList(), Settings.ACTION_APP_NOTIFICATION_SETTINGS to null, important = true),
        Permission("Notification access", "Automations that start from notifications or messages, and replies to them", Icons.Outlined.NotificationsActive, androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(app).contains(app.packageName), "Notifications", open = Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS to null, important = true),
        Permission("Do Not Disturb access", "Ringer changes that affect DND", Icons.Outlined.DoNotDisturbOn, nm.isNotificationPolicyAccessGranted, "Notifications", open = Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS to null),
        Permission("Location", "Places, Wi-Fi names, sunrise and sunset, “where am I”", Icons.Outlined.Place, has(Manifest.permission.ACCESS_FINE_LOCATION), "Location", listOf(Manifest.permission.ACCESS_FINE_LOCATION), important = true),
        Permission("Location all the time", "Places work with Autom8 closed", Icons.Outlined.MyLocation, Build.VERSION.SDK_INT < 29 || has(Manifest.permission.ACCESS_BACKGROUND_LOCATION), "Location", if (Build.VERSION.SDK_INT >= 29) listOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION) else emptyList()),
        Permission("Usage access", "App opened, app used for…, screen time, suggested automations", Icons.Outlined.QueryStats, usage, "Phone", open = Settings.ACTION_USAGE_ACCESS_SETTINGS to null),
        Permission("Modify system settings", "Brightness, rotation, screen timeout", Icons.Outlined.Tune, Settings.System.canWrite(app), "Phone", open = Settings.ACTION_MANAGE_WRITE_SETTINGS to pkg),
        Permission("Camera", "The flashlight and QR scanning", Icons.Outlined.FlashlightOn, has(Manifest.permission.CAMERA), "Phone", listOf(Manifest.permission.CAMERA)),
        Permission("Nearby devices", "Bluetooth triggers and where the car is parked", Icons.Outlined.Bluetooth, Build.VERSION.SDK_INT < 31 || has(Manifest.permission.BLUETOOTH_CONNECT), "Phone", if (Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_CONNECT) else emptyList()),
        Permission("Physical activity", "Counting steps and the step-goal trigger", Icons.Outlined.DirectionsWalk, Build.VERSION.SDK_INT < 29 || has(Manifest.permission.ACTIVITY_RECOGNITION), "Phone", if (Build.VERSION.SDK_INT >= 29) listOf(Manifest.permission.ACTIVITY_RECOGNITION) else emptyList()),
        Permission("Photos", "The screenshot organiser", Icons.Outlined.Image, has(images), "Phone", listOf(images)),
        Permission("Calendar", "Calendar triggers and calendar functions", Icons.Outlined.CalendarMonth, has(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR), "People & calls", listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)),
        Permission("Contacts", "Finding people by name", Icons.Outlined.Contacts, has(Manifest.permission.READ_CONTACTS), "People & calls", listOf(Manifest.permission.READ_CONTACTS)),
        Permission("Phone calls", "Calling, answering and hanging up", Icons.Outlined.Call, has(Manifest.permission.CALL_PHONE, Manifest.permission.ANSWER_PHONE_CALLS), "People & calls", listOf(Manifest.permission.CALL_PHONE, Manifest.permission.ANSWER_PHONE_CALLS)),
        Permission("Phone state", "Call triggers", Icons.Outlined.PhoneInTalk, has(Manifest.permission.READ_PHONE_STATE), "People & calls", listOf(Manifest.permission.READ_PHONE_STATE)),
        Permission("Call log", "Who called, for call triggers", Icons.Outlined.History, has(Manifest.permission.READ_CALL_LOG), "People & calls", listOf(Manifest.permission.READ_CALL_LOG)),
    ).filter { dev.autom8.Edition.callLog || Manifest.permission.READ_CALL_LOG !in it.ask }
}

/** Every permission in one place, grouped, with Shizuku and the accessibility set-up. */
@Composable private fun PermissionsPage(modifier: Modifier, app: Autom8App, onMessage: (String) -> Unit) {
    var tick by remember { mutableIntStateOf(0) }
    var a11yGuide by remember { mutableStateOf(false) }
    var revoking by remember { mutableStateOf<Permission?>(null) }
    var a11yOff by remember { mutableStateOf(false) }
    val gate = rememberDisclosure(app)
    val disclosed = mapOf("Notification access" to "listener", "Location all the time" to "locationAlways", "Usage access" to "usage")
    val scope = rememberCoroutineScope()
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r -> tick++; if (r.values.any { !it }) onMessage("Not granted. If Android no longer asks, allow it in App info → Permissions.") }
    Polling(1200) { tick++ }
    fun open(action: String, uri: Uri? = null) { try { app.startActivity(Intent(action, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { onMessage(e.message ?: "Could not open settings") } }
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp, 0.dp, 16.dp, 32.dp)) {
        val perms = remember(tick) { permissionList(app) }
        // What the phone does to apps in the background: checked every few seconds and on return from a settings page.
        val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
        var resumed by remember { mutableIntStateOf(0) }
        DisposableEffect(owner) { val o = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) resumed++ }; owner.lifecycle.addObserver(o); onDispose { owner.lifecycle.removeObserver(o) } }
        val checks by produceState<List<dev.autom8.runtime.Reliability.Check>?>(null, tick / 4, resumed) { value = withContext(Dispatchers.IO) { runCatching { dev.autom8.runtime.Reliability.checks(app) }.getOrDefault(emptyList()) } }
        val problems = checks?.let { dev.autom8.runtime.Reliability.problems(it) }.orEmpty()
        if (problems.isNotEmpty()) Callout("Android can stop Autom8 while you're not using it, so automations may run late or not at all. Fix the ${if (problems.size == 1) "item" else "items"} marked under Running in the background.",
            Modifier.padding(top = 8.dp), icon = Icons.Outlined.Warning, color = MaterialTheme.colorScheme.error)
        Text("Only grant what you use. Each automation also has its own access switches in the editor.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        checks?.let { list ->
            SectionHeader("Running in the background")
            RowGroup { list.forEachIndexed { i, ch -> if (i > 0) RowDivider(); BackgroundRow(app, ch, onMessage) { tick += 4 } } }
        }
        SectionHeader("Screen control")
        RowGroup {
            val a11yConnected = ScreenAdapter.current != null
            val a11yListed = ScreenAdapter.enabledInSettings(app)
            ListRow("Accessibility (UI control)", when { a11yConnected -> "Connected: automations can tap and read the screen"; a11yListed -> "Switched on but blocked: tap to fix"; else -> "Tap, read screen text and navigate; also the gesture handle and focus mode" },
                Icons.Outlined.Accessibility, if (a11yConnected) runColor("succeeded") else Accent.Device, onClick = { if (a11yConnected) a11yOff = true else gate("screen") { a11yGuide = true } }, trailing = {
                    if (a11yConnected) StatusPill("Allowed", runColor("succeeded")) else Text(if (a11yListed) "Fix" else "Set up", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                })
        }
        perms.groupBy { it.group }.forEach { (group, list) ->
            SectionHeader(group)
            RowGroup { list.forEachIndexed { i, p -> if (i > 0) RowDivider()
                PermissionRow(p.title, p.subtitle, p.icon, p.allowed) { if (p.allowed) revoking = p else gate(disclosed[p.title] ?: "") { if (p.ask.isNotEmpty()) request.launch(p.ask.toTypedArray()) else p.open?.let { open(it.first, it.second) } ?: open(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.packageName}")) } } } }
        }
        SectionHeader("Shizuku (advanced)")
        ShizukuCard(app, scope, onMessage) { open(Intent.ACTION_VIEW, it) }
        RecentUse(app, null) { onMessage("Recent use cleared") }
        revoking?.let { p -> TurnOffDialog(p.title, "Automations that use it stop working: ${p.subtitle.replaceFirstChar { it.lowercase() }}.",
            if (p.ask.isNotEmpty() && Build.VERSION.SDK_INT >= 33) "Turn off" else "Open Android settings", onDismiss = { revoking = null }) {
            revoking = null
            if (p.ask.isNotEmpty() && Build.VERSION.SDK_INT >= 33) {
                // Android takes a permission back only once the app has closed, so close now and let it start again without it.
                app.revokeSelfPermissionsOnKill(p.ask); onMessage("Turned off. Autom8 is closing to finish; open it again.")
                dev.autom8.runtime.Reliability.closeSelf(app)
            } else if (p.ask.isNotEmpty()) open(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.packageName}"))
            else p.open?.let { open(it.first, it.second) } ?: open(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.packageName}"))
        } }
        if (a11yOff) TurnOffDialog("screen control", "Automations can't tap, type or read the screen, and the gesture handle and focus mode stop. Autom8 won't switch it back on by itself.",
            if (dev.autom8.system.AccessibilityKeeper.canWrite(app)) "Turn off" else "Open Android settings", onDismiss = { a11yOff = false }) {
            a11yOff = false
            if (dev.autom8.system.AccessibilityKeeper.turnOff(app)) { onMessage("Screen control is off"); tick++ } else open(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        }
        if (a11yGuide) AccessibilityGuide(app, onDismiss = { a11yGuide = false; tick++ }, openUri = { action, uri -> open(action, uri) })
    }
}

/** One thing the phone does to apps in the background: its state, and a tap that opens the page that changes it. */
@Composable private fun BackgroundRow(app: Autom8App, ch: dev.autom8.runtime.Reliability.Check, onMessage: (String) -> Unit, changed: () -> Unit) {
    var undoing by remember { mutableStateOf(false) }
    fun fix() {
        if (ch.ok) { if (ch.id != "closures") undoing = true; return }
        val intent = runCatching { ch.open(app) }.getOrNull()
        if (intent == null) { if (ch.id == "engine") { if (!RuntimeService.start(app)) onMessage(RuntimeService.lastError ?: "Could not start the engine"); changed() }; return }
        runCatching { app.startActivity(intent) }.onFailure { runCatching { app.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    }
    val good = when (ch.id) { "battery" -> "Off"; "sleeping" -> "Awake"; "engine" -> "On"; "closures" -> "None"; else -> "Allowed" }
    val icon = when (ch.id) { "battery" -> Icons.Outlined.BatteryAlert; "background" -> Icons.Outlined.Layers; "sleeping" -> Icons.Outlined.Bedtime; "alarms" -> Icons.Outlined.Alarm
        "engine" -> Icons.Outlined.Memory; else -> Icons.Outlined.History }
    val bad = !ch.ok && ch.serious
    ListRow(ch.title, ch.detail, icon, when { ch.ok -> runColor("succeeded"); bad -> MaterialTheme.colorScheme.error; else -> Accent.Trigger },
        onClick = if (ch.ok && ch.id != "closures" || !ch.ok && ch.fix != null) ({ fix() }) else null, trailing = {
            if (ch.ok) StatusPill(good, runColor("succeeded"))
            else if (ch.fix != null) Text(ch.fix, style = MaterialTheme.typography.labelLarge, color = if (bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        })
    if (undoing) {
        val (what, label) = when (ch.id) {
            "battery" -> "Android may pause Autom8 to save battery, and automations can run late or not at all. Pick Autom8 in the list and set it to Optimise." to "Open Android settings"
            "background" -> "Autom8 won't run while you're not using it. Restrict it under Battery in App info." to "Open Android settings"
            "alarms" -> "Timed automations may run a few minutes late." to "Open Android settings"
            "engine" -> "Automations that wait for something, like charging or a message, won't start until it's on again." to "Turn off"
            else -> "Android may hold back Autom8's work." to "Open Android settings"
        }
        TurnOffDialog(ch.title, what, label, onDismiss = { undoing = false }) {
            undoing = false
            val intent = when (ch.id) {
                "battery" -> Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                "engine" -> { RuntimeService.stop(app); changed(); null }
                else -> runCatching { ch.open(app) }.getOrNull()
            }
            intent?.let { i -> runCatching { app.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { onMessage("Could not open Android settings") } }
        }
    }
}

/** Asks before taking something away, saying what stops working. */
@Composable private fun TurnOffDialog(title: String, what: String, action: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (action == "Turn off") "Turn off $title?" else title) },
        text = { Text(what) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(action) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable private fun PermissionRow(title: String, subtitle: String, icon: androidx.compose.ui.graphics.vector.ImageVector, allowed: Boolean, onClick: () -> Unit) {
    ListRow(title, subtitle, icon, if (allowed) runColor("succeeded") else Accent.Device, onClick = onClick, trailing = {
        if (allowed) StatusPill("Allowed", runColor("succeeded")) else Text("Set up", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    })
}

@Composable private fun ShizukuCard(app: Autom8App, scope: CoroutineScope, onMessage: (String) -> Unit, openUri: (Uri) -> Unit) {
    var checking by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    val shizuku = ShizukuClient.status()
    RowGroup {
        ListRow(
            when { shizuku["authorized"] == true -> "Connected"; shizuku["running"] == true -> "Running · needs authorization"; else -> "Not running" },
            "Optional shell-level access for toggling Wi-Fi, Bluetooth and protected settings. Restart Shizuku after rebooting.",
            Icons.Outlined.AdminPanelSettings, if (shizuku["authorized"] == true) runColor("succeeded") else MaterialTheme.colorScheme.onSurfaceVariant
        )
        Row(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { try { val intent = app.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api"); if (intent != null) app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) else openUri(Uri.parse("https://shizuku.rikka.app/download/")) } catch (e: Exception) { onMessage(e.message.orEmpty()) } }) { Text("Open Shizuku") }
            if (shizuku["running"] == true && shizuku["authorized"] != true) Button(onClick = { try { ShizukuClient.requestPermission() } catch (e: Exception) { onMessage(e.message.orEmpty()) } }) { Text("Authorize") }
            if (shizuku["authorized"] == true) FilledTonalButton(enabled = !checking, onClick = { checking = true; scope.launch { result = try { "Verified: " + withContext(Dispatchers.IO) { ShizukuClient.call(app, "identity") } } catch (e: Exception) { e.message }; checking = false } }) { Text(if (checking) "Checking…" else "Test") }
        }
        result?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) }
    }
}

/** Compute backend preference for the local chat model plus a measured speed test. */
@Composable internal fun AccelerationSettings(app: Autom8App, onMessage: (String) -> Unit) {
    var pref by remember { mutableStateOf(app.db.get("settings", "aiAccelerator") as? String ?: "auto") }
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(app.db.get("settings", "aiBenchmark") as? String) }
    val devices by produceState(listOf("detecting…")) { value = withContext(Dispatchers.IO) { runCatching { LocalChat.devices(app) }.getOrElse { listOf("unavailable: ${it.message}") } } }
    val scope = rememberCoroutineScope()
    RowGroup {
        Column(Modifier.padding(16.dp)) {
            Text("Compute for local chat", style = MaterialTheme.typography.bodyLarge)
            Text("Automatic uses the GPU when it works on this device and falls back to the CPU.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                val options = listOf("auto" to "Automatic", "gpu" to "GPU", "cpu" to "CPU")
                options.forEachIndexed { i, (v, label) -> SegmentedButton(pref == v, { pref = v; app.db.set("settings", "aiAccelerator", v); LocalChat.reset() }, segShape(i, options.size)) { Text(label) } }
            }
            Text("Detected: " + devices.joinToString().ifBlank { "CPU" }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
            Text("NPU: Hexagon acceleration needs a vendor-specific build and isn't included yet.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        RowDivider()
        var suggest by remember { mutableStateOf(app.db.get("settings", "aiSuggest") != false) }
        ToggleRow("Suggest the next line", "While you write code, an on-device model suggests the next line. Tap it to insert.", suggest, Icons.Outlined.AutoAwesome) { suggest = it; app.db.set("settings", "aiSuggest", it) }
        RowDivider()
        val readyModels = remember { dev.autom8.ai.LocalModels.all(app).filter { ModelFiles.ready(app, it.bundle) } }
        var benchModel by remember { mutableStateOf(readyModels.firstOrNull()?.bundle) }
        if (readyModels.size > 1) Box(Modifier.padding(horizontal = 16.dp)) { Choice("Model to test", benchModel ?: "", readyModels.map { it.bundle to it.title }) { benchModel = it } }
        ListRow("Speed test", result ?: if (benchModel != null) "Measure prompt and generation speed" else "Download an on-device chat model first (Settings → AI models)", Icons.Outlined.Speed, Accent.Ai,
            trailing = {
                if (testing) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                else TextButton(enabled = benchModel != null, onClick = {
                    testing = true
                    scope.launch {
                        result = try { withContext(Dispatchers.IO) { (dev.autom8.ai.LocalModels.byBundle(app, benchModel!!)?.title?.let { "$it\n" } ?: "") + LocalChat.benchmark(app, benchModel!!) } } catch (e: Exception) { onMessage(e.message ?: "Speed test failed"); result }
                        result?.let { app.db.set("settings", "aiBenchmark", it) }; testing = false
                    }
                }) { Text("Run") }
            })
    }
}

/**
 * Android 13+ blocks accessibility for apps installed outside an app store until "restricted settings" are allowed
 * from the app's info page, and the Accessibility screen doesn't say why. This walks through it.
 */
@Composable private fun AccessibilityGuide(app: Autom8App, onDismiss: () -> Unit, openUri: (String, Uri?) -> Unit) {
    val connected = ScreenAdapter.current != null
    val listed = ScreenAdapter.enabledInSettings(app)
    EditSheet("Screen control", onDismiss, Icons.Outlined.Accessibility, Accent.Device, "Accessibility", dismissLabel = "Done") {
        var fixing by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        if (listed && !connected) {
            LaunchedEffect(Unit) { fixing = true; kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { dev.autom8.system.AccessibilityKeeper.ensure(app) }; fixing = false }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(enabled = !fixing, onClick = { scope.launch { fixing = true; kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { dev.autom8.system.AccessibilityKeeper.ensure(app) }; fixing = false } }) { Text(if (fixing) "Reconnecting…" else "Reconnect") }
                dev.autom8.system.AccessibilityKeeper.lastResult?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        if (dev.autom8.system.AccessibilityKeeper.canWrite(app)) Text("Autom8 reconnects this by itself after the app is closed, so you shouldn't need to switch it on again.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else Text("With Shizuku running, Autom8 reconnects this by itself after the app is fully closed.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        when {
            connected -> Callout("Connected. Grant “Screen control” to each automation that should tap or read the screen.", icon = Icons.Outlined.CheckCircle, color = runColor("succeeded"))
            listed -> Callout("Autom8 is switched on in Accessibility, but Android is blocking it from connecting. This usually means restricted settings haven't been allowed yet (step 1), or it needs switching off and on again (step 2).", icon = Icons.Outlined.Warning, color = Accent.Trigger)
            else -> Text("Lets automations read text on screen, tap buttons and go Back or Home. Android hides this for apps installed outside an app store until you allow it.", style = MaterialTheme.typography.bodyMedium)
        }
        if (Build.VERSION.SDK_INT >= 33) FieldGroup("1 · Allow restricted settings", "Open App info, tap ⋮ (top right), then “Allow restricted settings” and confirm. If you don't see the option, try step 2 first: Android only offers it after you've tried once.") {
            OutlinedButton(onClick = { openUri(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.packageName}")) }) { Icon(Icons.Outlined.Info, null); Spacer(Modifier.width(8.dp)); Text("Open App info") }
        }
        FieldGroup("${if (Build.VERSION.SDK_INT >= 33) "2" else "1"} · Switch on Autom8 UI automation", "In Accessibility, open Installed apps (or Downloaded apps) → Autom8 UI automation and switch it on. If it's already on, switch it off and on again.") {
            OutlinedButton(onClick = { openUri(Settings.ACTION_ACCESSIBILITY_SETTINGS, null) }) { Icon(Icons.Outlined.Accessibility, null); Spacer(Modifier.width(8.dp)); Text("Open Accessibility") }
        }
        Text("This screen updates by itself once it connects.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Updates: what's installed, whether there's something newer, and one button to get it. Only in builds that have a releases page. */
@Composable private fun UpdateSettings(app: Autom8App, onMessage: (String) -> Unit) {
    val U = dev.autom8.system.Updater
    // The watch app is kept up to date from here too, whenever there's a watch to keep.
    val watch = rememberWatchApp(app).value?.takeIf { it.kind != "none" }
    if (!U.available && watch == null) return
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var auto by remember { mutableStateOf(U.auto(app)) }
    val st = remember(tick) { U.state(app) }
    SectionHeader("Updates")
    if (!U.available) { RowGroup { watch?.let { WatchAppRow(app, it, onMessage); RowDivider(); WatchAutoRow(app) } }; return }
    RowGroup {
        val latest = st.latest
        ListRow(if (latest != null) "Autom8 ${latest.version} is available" else "Autom8 ${BuildConfig.VERSION_NAME}",
            when { busy && progress > 0f -> "Downloading… ${(progress * 100).toInt()}%"; busy -> "Checking…"
                latest != null -> "You have ${BuildConfig.VERSION_NAME}. Tap to update" + (if (latest.size > 0) " (${latest.size / 1_000_000} MB)" else "")
                st.problem != null -> "Couldn't check: ${st.problem}. Tap to try again"
                st.checkedAt > 0 -> "Up to date · checked ${android.text.format.DateUtils.getRelativeTimeSpanString(st.checkedAt)}. Tap to check now"; else -> "Tap to check for updates" },
            Icons.Outlined.SystemUpdate, Accent.Device, onClick = { if (!busy) { busy = true; progress = 0f; scope.launch {
                val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { U.run(app, byHand = true) { progress = it } }.getOrElse { it.message ?: "Couldn't update" } }
                busy = false; tick++; onMessage(r) } } })
        latest?.notes?.takeIf { it.isNotBlank() }?.let { Text(it.take(600), Modifier.padding(start = 72.dp, end = 16.dp, bottom = 12.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        RowDivider()
        ListRow("Update automatically", "Looks twice a day and installs when no automation is running. Android asks you the first time.", Icons.Outlined.Autorenew, Accent.Logic,
            trailing = { Switch(auto, { auto = it; U.setAuto(app, it) }) })
        watch?.let { RowDivider(); WatchAppRow(app, it, onMessage); RowDivider(); WatchAutoRow(app) }
    }
}

/** How long the Activity tab keeps runs and their logs; older ones are removed by themselves. */
@Composable internal fun HistorySettings(app: Autom8App, onMessage: (String) -> Unit) {
    var runs by remember { mutableIntStateOf(app.db.keepRunsDays()) }
    var logs by remember { mutableIntStateOf(app.db.keepLogsDays()) }
    var clearing by remember { mutableStateOf<String?>(null) }
    val spans = listOf(1 to "1 day", 3 to "3 days", 7 to "1 week", 14 to "2 weeks", 30 to "1 month", 90 to "3 months", 0 to "Keep everything")
    var undo by remember { mutableStateOf(dev.autom8.runtime.Undo.on(app)) }
    var muted by remember { mutableIntStateOf((app.db.get("settings", "undo.muted") as? List<*>)?.size ?: 0) }
    RowGroup {
        ListRow("Offer Undo", if (undo) "After an automation changes the volume, sound mode, Do not disturb, the torch or a system setting, a quiet notification lets you put it back for two minutes." else "Off",
            Icons.Outlined.Undo, Accent.Trigger, trailing = { Switch(undo, { undo = it; app.db.set("settings", "undo.offer", it) }) })
        if (undo && muted > 0) { HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .4f))
            ListRow("Not offered for $muted automation${if (muted == 1) "" else "s"}", "Tap to offer it for every automation again", Icons.Outlined.NotificationsOff, Accent.Trigger,
                onClick = { app.db.removeValue("settings", "undo.muted"); muted = 0 }) }
    }
    Spacer(Modifier.height(14.dp))
    RowGroup {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Choice("Keep runs for", runs.toString(), spans.map { it.first.toString() to it.second }) { v ->
                runs = v.toInt(); app.db.set("settings", "history.runsDays", runs)
                if (runs in 1 until logs || logs == 0 && runs > 0) { logs = runs; app.db.set("settings", "history.logsDays", logs) }
                app.db.prune(force = true) }
            Choice("Keep logs for", logs.toString(), spans.filter { runs == 0 || it.first in 1..runs }.map { it.first.toString() to it.second }) { v ->
                logs = v.toInt(); app.db.set("settings", "history.logsDays", logs); app.db.prune(force = true) }
            Text("Older runs and logs are removed automatically. Logs are the detailed lines inside each run.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        RowDivider()
        ListRow("Clear logs now", "Keeps the list of runs, removes the lines inside them", Icons.Outlined.Notes, MaterialTheme.colorScheme.error, onClick = { clearing = "logs" })
        RowDivider()
        ListRow("Clear history now", "Removes every finished run and its logs", Icons.Outlined.DeleteSweep, MaterialTheme.colorScheme.error, onClick = { clearing = "history" })
    }
    clearing?.let { kind -> if (kind == "logs") ConfirmDialog("Clear all logs?", "The list of runs stays. Running automations may write new lines.", "Clear",
        onDismiss = { clearing = null }) { app.db.clearLogs(); clearing = null; onMessage("Logs cleared") }
    else ConfirmDialog("Clear all history?", "Every finished run and its logs are removed. Running automations aren't affected.", "Clear",
        onDismiss = { clearing = null }) { app.db.clearHistory(); clearing = null; onMessage("History cleared") } }
}
