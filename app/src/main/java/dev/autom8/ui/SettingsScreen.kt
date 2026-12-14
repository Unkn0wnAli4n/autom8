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
    "gestures" to "draw shape swipe handle pad",
    "messaging" to "whatsapp discord telegram sms contacts people conversations", "ai" to "models gemini openai key api local gguf download nano needle spend cost", "speech" to "tts voices elevenlabs clone audio8",
    "agent" to "screen automation background hidden skills recordings animations", "developer" to "secrets http endpoints lua modules aliases", "permissions" to "accessibility shizuku notification access usage location microphone battery")

@Composable internal fun SettingsScreen(
    app: Autom8App, initialPage: String?, theme: String, setTheme: (String) -> Unit, dynamic: Boolean, setDynamic: (Boolean) -> Unit,
    onBack: () -> Unit, onDocs: (String?) -> Unit, onMessage: (String) -> Unit, onOpen: (dev.autom8.data.Automation) -> Unit
) {
    // Pages can nest one level ("a/b" sits under "a"): Back goes up a level, then out.
    var page by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(initialPage) }
    fun up() { val p = page; if (p != null && '/' in p) page = p.substringBeforeLast('/') else if (p != null && initialPage == null) page = null else onBack() }
    androidx.activity.compose.BackHandler { up() }
    page?.let { id ->
        val info = settingsPage(id)
        Scaffold(topBar = {
            TopAppBar(title = { Text(info.title) }, navigationIcon = { IconButton(onClick = { up() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
        }, containerColor = MaterialTheme.colorScheme.background) { padding ->
            if (id == "permissions") PermissionsPage(Modifier.padding(padding), app, onMessage)
            else ConnectionPage(id, Modifier.padding(padding), app, onOpen, onMessage, onDocs, go = { page = it })
        }
        return
    }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(1500); tick++ } }
    fun open(action: String, uri: Uri? = null) { try { app.startActivity(Intent(action, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { onMessage(e.message ?: "Could not open settings") } }
    Scaffold(topBar = {
        TopAppBar(title = { Text("Settings") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background))
    }, containerColor = MaterialTheme.colorScheme.background) { padding ->
        @Suppress("UNUSED_VARIABLE") val t = tick
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp, 0.dp, 16.dp, 32.dp)) {
            // Find a setting by name instead of hunting through the pages.
            var query by remember { mutableStateOf("") }
            OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(top = 4.dp), placeholder = { Text("Search settings") }, singleLine = true, leadingIcon = { Icon(Icons.Outlined.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, "Clear") } }, shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp))
            if (query.isNotBlank()) {
                val words = query.trim().lowercase().split(Regex("\\s+"))
                val found = (FeaturePages + ConnectionPages + SettingsPage("permissions", "Permissions", "What Autom8 is allowed to do, accessibility, Shizuku", Icons.Outlined.Shield, Accent.Device))
                    .filter { pg -> val hay = (pg.title + " " + pg.subtitle + " " + (SettingsKeywords[pg.id] ?: "")).lowercase(); words.all { it in hay } }
                if (found.isEmpty()) Text("Nothing called that. Try a simpler word, like “voice”, “backup” or “models”.", Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else { SectionHeader("${found.size} found"); RowGroup { found.forEachIndexed { i, c -> if (i > 0) RowDivider(); ListRow(c.title, c.subtitle, c.icon, c.color, onClick = { page = c.id }) } } }
            } else {
            SectionHeader("Background engine")
            RowGroup {
                ListRow(if (RuntimeService.running) "Engine is on" else "Engine is off",
                    if (RuntimeService.running) "Watching device triggers with a small ongoing notification" else RuntimeService.lastError ?: "Turn on to react to charging, screen, network and app events",
                    if (RuntimeService.running) Icons.Outlined.CheckCircle else Icons.Outlined.PauseCircle, if (RuntimeService.running) runColor("succeeded") else MaterialTheme.colorScheme.onSurfaceVariant,
                    trailing = { Switch(RuntimeService.running, { on -> if (on) { if (!RuntimeService.start(app)) onMessage(RuntimeService.lastError ?: "Could not start engine") } else RuntimeService.stop(app); tick++ }) })
                if (!(app.getSystemService(android.os.PowerManager::class.java)?.isIgnoringBatteryOptimizations(app.packageName) ?: false)) { RowDivider()
                ListRow("Battery optimisation", "Choose “Unrestricted” so Android doesn't pause automations", Icons.Outlined.BatterySaver, Accent.Device, onClick = { open(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.packageName}")) }) }
            }

            SectionHeader("Automation tools")
            RowGroup { ToolPages.forEachIndexed { i, c -> if (i > 0) RowDivider(); ListRow(c.title, c.subtitle, c.icon, c.color, onClick = { page = c.id }) } }

            SectionHeader("Connections")
            // Each says how it stands right now where it can; the ones you've set up come first.
            val standing = remember(tick) { buildMap<String, String> {
                runCatching { put("email", dev.autom8.messaging.Mail.account(app)?.address.orEmpty()) }
            } }
            RowGroup { ConnectionPages.sortedBy { if (standing[it.id].isNullOrEmpty() && it.id in standing) 1 else 0 }.forEachIndexed { i, c -> if (i > 0) RowDivider()
                ListRow(c.title, standing[c.id]?.ifEmpty { "Not set up · ${c.subtitle}" } ?: c.subtitle, c.icon, c.color, onClick = { page = c.id }) } }

            SectionHeader("Access")
            val perms = remember(tick) { permissionList(app) }
            val shizuku = ShizukuClient.status()
            RowGroup {
                ListRow(SafetyPage.title, SafetyPage.subtitle, SafetyPage.icon, SafetyPage.color, onClick = { page = SafetyPage.id })
                RowDivider()
                ListRow("Permissions", "${perms.count { it.allowed }} of ${perms.size} allowed" + (perms.firstOrNull { !it.allowed && it.important }?.let { " · ${it.title} isn't" } ?: ""), Icons.Outlined.Shield, Accent.Device, onClick = { page = "permissions" })
                RowDivider()
                ListRow("Shizuku", when { shizuku["authorized"] == true -> "Connected"; shizuku["running"] == true -> "Running · needs authorising"; else -> "Not running (background screen, Wi-Fi and Bluetooth switches need it)" },
                    Icons.Outlined.AdminPanelSettings, if (shizuku["authorized"] == true) runColor("succeeded") else MaterialTheme.colorScheme.onSurfaceVariant, onClick = { page = "permissions" })
            }

            SectionHeader("Appearance")
            RowGroup {
                Column(Modifier.padding(vertical = 16.dp)) {
                    Text("Theme", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = 16.dp))
                    Text(when (theme) { "black" -> "True black: on an OLED screen the background pixels are switched off."; "system" -> "Follows your phone's light or dark mode."; else -> "Swipe for more." }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 10.dp))
                    ThemePicker(theme, setTheme)
                }
                if (Build.VERSION.SDK_INT >= 31 && Themes.firstOrNull { it.id == theme }?.wallpaper != false) {
                    RowDivider()
                    ListRow("Wallpaper colours", "Use Material You colours from your wallpaper", Icons.Outlined.Palette, Accent.Logic, trailing = { Switch(dynamic, setDynamic) })
                }
            }

            UpdateSettings(app, onMessage)
            SectionHeader("Help")
            RowGroup {
                ListRow("Documentation", "Guides, block reference and the full Lua API", Icons.AutoMirrored.Outlined.MenuBook, Accent.Logic, onClick = { onDocs(null) })
                RowDivider()
                ListRow("Troubleshooting", "When an automation doesn't run", Icons.Outlined.HelpOutline, Accent.Trigger, onClick = { onDocs("troubleshooting") })
            }
            }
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
        Permission("Notification access", "Notification and message triggers, focus mode, the digest, spending", Icons.Outlined.NotificationsActive, androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(app).contains(app.packageName), "Notifications", open = Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS to null, important = true),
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
    )
}

/** Every permission in one place, grouped, with Shizuku and the accessibility set-up. */
@Composable private fun PermissionsPage(modifier: Modifier, app: Autom8App, onMessage: (String) -> Unit) {
    var tick by remember { mutableIntStateOf(0) }
    var a11yGuide by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r -> tick++; if (r.values.any { !it }) onMessage("Not granted. If Android no longer asks, allow it in App info → Permissions.") }
    LaunchedEffect(Unit) { while (true) { delay(1200); tick++ } }
    fun open(action: String, uri: Uri? = null) { try { app.startActivity(Intent(action, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { onMessage(e.message ?: "Could not open settings") } }
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp, 0.dp, 16.dp, 32.dp)) {
        Text("Only grant what you use. Each automation also has its own access switches in the editor.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        val perms = remember(tick) { permissionList(app) }
        SectionHeader("Screen control")
        RowGroup {
            val a11yConnected = ScreenAdapter.current != null
            val a11yListed = ScreenAdapter.enabledInSettings(app)
            ListRow("Accessibility (UI control)", when { a11yConnected -> "Connected: automations can tap and read the screen"; a11yListed -> "Switched on but blocked: tap to fix"; else -> "Tap, read screen text and navigate; also the gesture handle and focus mode" },
                Icons.Outlined.Accessibility, if (a11yConnected) runColor("succeeded") else Accent.Device, onClick = { a11yGuide = true }, trailing = {
                    if (a11yConnected) StatusPill("Allowed", runColor("succeeded")) else Text(if (a11yListed) "Fix" else "Set up", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                })
        }
        perms.groupBy { it.group }.forEach { (group, list) ->
            SectionHeader(group)
            RowGroup { list.forEachIndexed { i, p -> if (i > 0) RowDivider()
                PermissionRow(p.title, p.subtitle, p.icon, p.allowed) { if (p.ask.isNotEmpty() && !p.allowed) request.launch(p.ask.toTypedArray()) else p.open?.let { open(it.first, it.second) } ?: open(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.packageName}")) } } }
        }
        SectionHeader("Shizuku (advanced)")
        ShizukuCard(app, scope, onMessage) { open(Intent.ACTION_VIEW, it) }
        if (a11yGuide) AccessibilityGuide(app, onDismiss = { a11yGuide = false; tick++ }, openUri = { action, uri -> open(action, uri) })
    }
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
                options.forEachIndexed { i, (v, label) -> SegmentedButton(pref == v, { pref = v; app.db.set("settings", "aiAccelerator", v); LocalChat.reset() }, SegmentedButtonDefaults.itemShape(i, options.size)) { Text(label) } }
            }
            Text("Detected: " + devices.joinToString().ifBlank { "CPU" }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
            Text("NPU: Hexagon acceleration needs a vendor-specific build and isn't included yet.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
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
        else Text("Tip: with Shizuku running, Autom8 can reconnect this by itself after the app is fully closed (it grants itself permission to the first time).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
