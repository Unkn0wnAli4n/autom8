@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.autom8.ui

import android.Manifest
import android.content.Intent
import android.provider.ContactsContract
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.VolumeUp
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import dev.autom8.ai.*
import dev.autom8.core.Symbol
import dev.autom8.data.*
import dev.autom8.messaging.NotificationMessages
import dev.autom8.runtime.*
import dev.autom8.speech.SpeechBackend
import dev.autom8.workflow.LuaSyntax
import kotlinx.coroutines.*
import java.util.UUID

/** Sub-pages reached from Settings → Connections. */
internal data class SettingsPage(val id: String, val title: String, val subtitle: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val color: androidx.compose.ui.graphics.Color)
internal val ConnectionPages = listOf(
    SettingsPage("messaging", "Messaging", "WhatsApp, Discord, Telegram, SMS and more", Icons.Outlined.Forum, Accent.Messages),
    SettingsPage("ai", "AI models", "On-device models, cloud providers, compute", Icons.Outlined.AutoAwesome, Accent.Ai),
    SettingsPage("speech", "Speech", "Voices for speaking text", Icons.Outlined.RecordVoiceOver, Accent.Speech),
    SettingsPage("email", "Email", "Read, search and send from your own account", Icons.Outlined.Email, Accent.Messages),
)
/** What automations themselves can use: part of the app, not extras. */
internal val ToolPages = listOf(
    SettingsPage("home", "Home screen", "Your own home screen, made with a launcher add-on", Icons.Outlined.Home, Accent.Device),
    SettingsPage("watch", "Watch", "Autom8 on your Wear OS watch", Icons.Outlined.Watch, Accent.Device),
    SettingsPage("agent", "Screen agent", "Recordings, learned skills, notes and background runs", Icons.Outlined.SmartToy, Accent.Ai),
    SettingsPage("places", "Places", "Named places for location triggers and conditions", Icons.Outlined.Place, Accent.Trigger),
    SettingsPage("history", "Runs and logs", "How long Activity keeps them, and clearing them", Icons.Outlined.History, Accent.Trigger),
    SettingsPage("developer", "Developer tools", "Secrets, HTTP endpoints, Lua modules, aliases", Icons.Outlined.Code, Accent.Lua),
)
internal val SafetyPage = SettingsPage("safety", "Backup & privacy", "Encrypted backups, links from other apps, where your data goes", Icons.Outlined.Shield, Accent.Device)
internal val FeaturePages = ToolPages + SafetyPage
internal val BatteryPageInfo = SettingsPage("battery", "Battery", "What uses the most, and warnings", Icons.Outlined.BatteryChargingFull, Accent.Device)
internal val MorePage = SettingsPage("more", "More features", "Watch, email, AI, speech and other extras", Icons.Outlined.Extension, Accent.Logic)
internal val OtherPages = listOf(SettingsPage("permissions", "Permissions", "What Autom8 is allowed to use", Icons.Outlined.Shield, Accent.Device), BatteryPageInfo, MorePage, ThemesPageInfo, IconsPageInfo)
/** Extras: shown on the main Settings page once they're set up or used, otherwise under More features. */
internal val ExtraIds = listOf("home", "watch", "email", "ai", "messaging", "speech", "places", "agent", "developer")
internal val ExtraPages get() = ExtraIds.map { settingsPage(it) }
/** Which extras are set up or used by an automation; reads storage, call off the main thread. */
internal fun extrasInUse(app: Autom8App): Set<String> = buildSet {
    runCatching { if (dev.autom8.system.Home.on(app)) add("home") }
    runCatching { if (dev.autom8.messaging.Mail.account(app) != null) add("email") }
    runCatching { if (app.integrations.profiles().any { it.enabled }) add("ai") }
    runCatching { if (androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(app).contains(app.packageName) && app.integrations.captureApps().isNotEmpty()) add("messaging") }
    runCatching { if (dev.autom8.runtime.Places.all(app).isNotEmpty()) add("places") }
    runCatching { if (dev.autom8.speech.VoiceClone.voices(app).isNotEmpty()) add("speech") }
    runCatching { if (app.db.get("engine", "watch.status") != null || dev.autom8.watch.WatchInstall.pairedBefore(app)) add("watch") }
    // Used by an automation that's switched on.
    val uses = mapOf("watch" to Regex("""\bwatch\."""), "email" to Regex("""\b(mail|email)\."""), "ai" to Regex("""\bai\."""), "speech" to Regex("""\b(speech|tts)\.|\bsay\("""),
        "messaging" to Regex("""\b(messages|whatsapp|telegram|discord|sms)\."""), "places" to Regex("""\b(location|places)\."""), "agent" to Regex("""\bagent\."""))
    runCatching { app.db.automations().filter { it.enabled }.forEach { a -> uses.forEach { (id, r) -> if (id !in this && (r.containsMatchIn(a.source) || r.containsMatchIn(a.trigger))) add(id) } } }
}
internal fun settingsPage(id: String) = (ConnectionPages + FeaturePages + OtherPages).first { it.id == id }

@Composable internal fun ConnectionPage(id: String, modifier: Modifier, app: Autom8App, onOpen: (Automation) -> Unit, onMessage: (String) -> Unit, onDocs: (String?) -> Unit, go: (String) -> Unit = {}) {
    when {
        id == "messaging" -> MessagingIntegration(modifier, app, onOpen, onMessage, onDocs)
        id == "ai" -> AiIntegration(modifier, app, onOpen, onDocs, onMessage)
        id == "speech" -> SpeechIntegration(modifier, app, onMessage)
        id == "agent" -> ScreenAgentSettings(modifier, app, onMessage)
        id == "email" -> EmailSettings(modifier, app, onMessage)
        id == "developer" -> DeveloperTools(modifier, app, onMessage)
        id == "watch" -> WatchSettings(modifier, app, onMessage)
        id == "places" -> Page(modifier) { PlacesSettings(app) }
        id == "history" -> Page(modifier) { HistorySettings(app, onMessage) }
        id == "safety" -> SafetySettings(modifier, app, onMessage)
        id == "battery" -> BatteryPage(modifier, app, onOpen)
        id == "home" -> HomeSettings(modifier, app, onMessage)
        id == "more" -> MoreFeatures(modifier, app, go)
        id == "themes" -> ThemesPage(modifier, app, onMessage)
        id == "icons" -> IconsPage(modifier, app, onMessage)
    }
}

/** Settings → More features: the extras that aren't set up yet. */
@Composable private fun MoreFeatures(modifier: Modifier, app: Autom8App, go: (String) -> Unit) {
    val inUse by produceState<Set<String>?>(null) { value = withContext(Dispatchers.IO) { extrasInUse(app) } }
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp, 0.dp, 16.dp, 32.dp)) {
        val used = inUse ?: return@Column
        // The home screen page shows only while Autom8 is the home screen, so it can be switched off.
        val rest = ExtraPages.filter { it.id !in used && it.id != "home" }
        Text("Optional. Each one appears on the main Settings page once you set it up or an automation uses it.", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
        if (rest.isNotEmpty()) { SectionHeader("Not set up"); RowGroup { rest.forEachIndexed { i, c -> if (i > 0) RowDivider(); ListRow(c.title, c.subtitle, c.icon, c.color, onClick = { go("more/${c.id}") }) } } }
        val on = ExtraPages.filter { it.id in used }
        if (on.isNotEmpty()) { SectionHeader("In use"); RowGroup { on.forEachIndexed { i, c -> if (i > 0) RowDivider(); ListRow(c.title, c.subtitle, c.icon, c.color, onClick = { go("more/${c.id}") }) } } }
    }
}

@Composable internal fun Page(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp, 12.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)

// ---------------------------------------------------------------- Messages

@Composable private fun MessagingIntegration(modifier: Modifier, app: Autom8App, onOpen: (Automation) -> Unit, onMessage: (String) -> Unit, onDocs: (String?) -> Unit) {
    var tick by remember { mutableIntStateOf(0) }
    var apps by remember { mutableStateOf(false) }
    var viewing by remember { mutableStateOf<Chat?>(null) }
    var recipe by remember { mutableStateOf<Set<String>?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++; onMessage(if (it.values.all { v -> v }) "SMS permissions granted" else "Some SMS permissions were not granted. Your default messaging app is unchanged.") }
    val phone = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.data?.let { uri ->
            try {
                app.contentResolver.query(uri, arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val title = c.getString(0); val number = c.getString(1).replace(Regex("[^+0-9]"), ""); require(number.matches(Regex("[+0-9][0-9]{2,20}")))
                        app.integrations.observeChat(NotificationMessages.hash("sms|$number"), "sms", title, number, "tel:$number", false, "", true, System.currentTimeMillis()); app.refreshRegistry(); tick++
                    }
                }
            } catch (e: Exception) { onMessage(e.message.orEmpty()) }
        }
    }
    Polling(1500) { tick++ }
    val chats = remember(tick) { app.integrations.chats() }
    val access = remember(tick) { androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(app).contains(app.packageName) }
    val captured = remember(tick) { app.integrations.captureApps() }
    val gate = rememberDisclosure(app)
    Page(modifier) {
        Text("Read and reply to messages from WhatsApp, Discord, Telegram, Messages and more, through their notifications.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // Setup checklist: each step only shows as done when it really is.
        RowGroup {
            ListRow("1 · Allow notification access", if (access) "Allowed" else "Required to see incoming messages", if (access) Icons.Outlined.CheckCircle else Icons.Outlined.NotificationsActive, if (access) runColor("succeeded") else Accent.Trigger,
                onClick = { gate("listener") { app.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } })
            RowDivider()
            ListRow("2 · Choose apps to capture", if (captured.isEmpty()) "None selected" else "${captured.size} app${if (captured.size == 1) "" else "s"} selected", Icons.Outlined.Apps, if (captured.isEmpty()) Accent.Trigger else runColor("succeeded"), onClick = { apps = true })
            RowDivider()
            ListRow("3 · Receive a message", if (chats.isEmpty()) "Conversations appear here after a new message arrives" else "${chats.size} conversation${if (chats.size == 1) "" else "s"} captured", Icons.Outlined.Forum, if (chats.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else runColor("succeeded"))
        }
        if (chats.isNotEmpty()) Button(onClick = { recipe = emptySet() }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Outlined.AutoAwesome, null); Spacer(Modifier.width(8.dp)); Text("Create AI auto-reply") }
        SectionHeader("Conversations")
        if (chats.isEmpty()) Text("No conversations yet. Existing eligible notifications are captured when the listener reconnects.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else RowGroup {
            chats.forEachIndexed { i, c ->
                if (i > 0) RowDivider()
                ListRow(c.title, "${appName(app, c.app)}${if (c.group) " · group" else ""} · ${if (c.canReply) "can reply" else "read only"}", if (c.group) Icons.Outlined.Groups else Icons.Outlined.Person, Accent.Messages, onClick = { viewing = c })
            }
        }
        PeopleSection(app, onMessage)
        if (dev.autom8.Edition.sms) { SectionHeader("Carrier SMS")
        RowGroup {
            ListRow("Enable SMS", "Read SMS history and send texts. May incur carrier charges.", Icons.Outlined.Sms, Accent.Messages, trailing = {
                Switch("sms" in captured, { app.integrations.setCapture("sms", it); tick++; if (it) permission.launch(arrayOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS)) })
            })
            if ("sms" in captured) { RowDivider(); ListRow("Add SMS contact", "Pick a contact to approve for SMS", Icons.Outlined.PersonAdd, Accent.Messages, onClick = { try { phone.launch(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)) } catch (e: Exception) { onMessage("No phone contact picker is installed") } }) }
        }
        }
        app.db.get("integration_errors", "messages")?.let { Callout(it.toString(), icon = Icons.Outlined.ErrorOutline, color = MaterialTheme.colorScheme.error) }
        TextButton(onClick = { onDocs("messaging") }) { Text("How messaging works and its limits") }
    }
    if (apps) CaptureAppsDialog(app, { apps = false }) { tick++ }
    viewing?.let { chat ->
        AppDialog(onDismissRequest = { viewing = null }, title = { Text(chat.title) }, text = {
            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Captured on this device · ${appName(app, chat.app)}", style = MaterialTheme.typography.labelSmall)
                app.integrations.messages(chat.id, 60).forEach { m -> Column { Text(m.sender + if (m.direction == "outgoing_requested") " · requested" else "", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary); Text(m.text, style = MaterialTheme.typography.bodyMedium) } }
            }
        }, confirmButton = { TextButton(onClick = { viewing = null; recipe = setOf(chat.id) }) { Text("Build AI reply") } },
            dismissButton = { TextButton(onClick = { app.integrations.clearConversation(chat.id); viewing = null; app.refreshRegistry(); tick++ }) { Text("Delete capture", color = MaterialTheme.colorScheme.error) } })
    }
    recipe?.let { selected -> ReplyRecipeDialog(app, selected, { recipe = null }) { a -> recipe = null; onOpen(a) } }
}

/** People automations can message first (SMS, WhatsApp, Discord), plus the Discord bot token. */
@Composable private fun PeopleSection(app: Autom8App, onMessage: (String) -> Unit) {
    var tick by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<dev.autom8.messaging.Person?>(null) }
    var tokenDialog by remember { mutableStateOf(false) }
    val people = remember(tick) { dev.autom8.messaging.People.all(app.db) }
    val hasToken = remember(tick) { app.secrets.getOrNull(dev.autom8.messaging.People.DISCORD_TOKEN) != null }
    SectionHeader("People", action = "Add", onAction = { editing = dev.autom8.messaging.Person(dev.autom8.messaging.People.newId(), "") })
    Text("Save people here to message them first, without waiting for them to write: sms.sendTo, whatsapp.sendTo, discord.sendTo or messages.sendTo with people.Name.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    RowGroup {
        people.forEachIndexed { i, p ->
            if (i > 0) RowDivider()
            val ways = listOfNotNull(p.phone.ifBlank { null }?.let { "SMS" }, p.whatsappNumber.ifBlank { null }?.let { "WhatsApp" }, p.discord.ifBlank { null }?.let { "Discord" }).joinToString(" · ")
            ListRow(p.name, "people.${p.alias} · $ways", Icons.Outlined.Person, Accent.Messages, onClick = { editing = p })
        }
        if (people.isNotEmpty()) RowDivider()
        ListRow("Add a person", "From your contacts or by number / Discord ID", Icons.Outlined.PersonAdd, Accent.Messages, onClick = { editing = dev.autom8.messaging.Person(dev.autom8.messaging.People.newId(), "") })
        RowDivider()
        ListRow("Discord bot", if (hasToken) "Token saved · DMs are sent as your bot" else "Needed for discord.sendTo", Icons.Outlined.SmartToy, if (hasToken) runColor("succeeded") else Accent.Messages, onClick = { tokenDialog = true })
    }
    editing?.let { p -> PersonDialog(app, p, onDismiss = { editing = null }, onDone = { editing = null; app.refreshRegistry(); tick++ }, onMessage = onMessage) }
    if (tokenDialog) DiscordTokenDialog(app, hasToken, { tokenDialog = false; tick++ })
}

@Composable private fun PersonDialog(app: Autom8App, original: dev.autom8.messaging.Person, onDismiss: () -> Unit, onDone: () -> Unit, onMessage: (String) -> Unit) {
    val isNew = dev.autom8.messaging.People.all(app.db).none { it.id == original.id }
    var name by remember { mutableStateOf(original.name) }
    var phone by remember { mutableStateOf(original.phone) }
    var whatsapp by remember { mutableStateOf(original.whatsapp) }
    var discord by remember { mutableStateOf(original.discord) }
    var error by remember { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.data?.let { uri ->
            runCatching {
                app.contentResolver.query(uri, arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, null)?.use { c ->
                    if (c.moveToFirst()) { if (name.isBlank()) name = c.getString(0); phone = c.getString(1) }
                }
            }.onFailure { error = it.message }
        }
    }
    AppDialog(onDismissRequest = onDismiss, title = { Text(if (isNew) "Add a person" else original.name) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = { try { pick.launch(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)) } catch (e: Exception) { onMessage("No contact picker is installed") } }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Outlined.Contacts, null); Spacer(Modifier.width(8.dp)); Text("Pick from contacts")
            }
            OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(phone, { phone = it }, label = { Text("Phone number") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Phone))
            OutlinedTextField(whatsapp, { whatsapp = it }, label = { Text("WhatsApp number (if different)") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Phone))
            OutlinedTextField(discord, { discord = it.filter { c -> c.isDigit() } }, label = { Text("Discord user ID") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
            Text("Include the country code (e.g. +44) so WhatsApp can find the number.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }, confirmButton = {
        TextButton(onClick = {
            try { dev.autom8.messaging.People.save(app.db, original.copy(name = name.trim(), phone = phone.trim(), whatsapp = whatsapp.trim(), discord = discord.trim())); onDone() } catch (e: Exception) { error = e.message }
        }) { Text("Save") }
    }, dismissButton = {
        if (!isNew) TextButton(onClick = { dev.autom8.messaging.People.delete(app.db, original.id); onDone() }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
        else TextButton(onClick = onDismiss) { Text("Cancel") }
    })
}

@Composable private fun DiscordTokenDialog(app: Autom8App, hasToken: Boolean, onDismiss: () -> Unit) {
    var token by remember { mutableStateOf("") }
    AppDialog(onDismissRequest = onDismiss, title = { Text("Discord bot") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Discord only lets bots message people. Create one at discord.com/developers → New Application → Bot → Reset Token, invite it to a server you share with the people you want to message, and paste the token here. It's stored encrypted on this device.", style = MaterialTheme.typography.bodySmall)
            val pwHidden = rememberHidden()
            OutlinedTextField(token, { token = it.trim() }, label = { Text(if (hasToken) "Replace token" else "Bot token") }, singleLine = true, visualTransformation = pwHidden.mask, trailingIcon = { Eye(pwHidden) }, modifier = Modifier.fillMaxWidth())
        }
    }, confirmButton = { TextButton(enabled = token.length > 20, onClick = { app.secrets.put(dev.autom8.messaging.People.DISCORD_TOKEN, token); onDismiss() }) { Text("Save") } },
        dismissButton = { if (hasToken) TextButton(onClick = { app.secrets.delete(dev.autom8.messaging.People.DISCORD_TOKEN); onDismiss() }) { Text("Remove", color = MaterialTheme.colorScheme.error) } else TextButton(onClick = onDismiss) { Text("Cancel") } })
}

private fun appName(app: Autom8App, pkg: String): String = when (pkg) {
    "sms" -> "SMS"
    else -> runCatching { app.packageManager.getApplicationLabel(app.packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)
}

@Composable private fun CaptureAppsDialog(app: Autom8App, onDismiss: () -> Unit, onChange: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var enabled by remember { mutableStateOf(app.integrations.captureApps()) }
    val installed = remember { app.refreshRegistry().symbols().filter { it.path.startsWith("apps.") && it.available && it.canonical != app.packageName }.distinctBy { it.canonical }.sortedBy { it.description } }
    AppDialog(onDismissRequest = onDismiss, title = { Text("Apps to capture") }, text = {
        Column {
            Text("Only messages from enabled apps are recorded. Each automation also needs individual conversations approved.", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(query, { query = it }, label = { Text("Find an installed app") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
            Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                installed.filter { it.description.contains(query, true) || it.canonical.contains(query, true) }.forEach { s ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        AppIcon(app, s.canonical)
                        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) { Text(s.description); Text(s.canonical, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        Switch(s.canonical in enabled, { v -> app.integrations.setCapture(s.canonical, v); enabled = app.integrations.captureApps(); onChange() })
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } })
}

@Composable internal fun AppIcon(app: Autom8App, pkg: String, size: Int = 32) {
    val icon = remember(pkg, dev.autom8.data.Looks.changes.intValue) { runCatching { (dev.autom8.data.Looks.appBitmap(app, pkg, 64) ?: app.packageManager.getApplicationIcon(pkg).toBitmap(64, 64)).asImageBitmap() }.getOrNull() }
    if (icon != null) Image(icon, null, Modifier.size(size.dp)) else Icon(Icons.Outlined.Apps, null, Modifier.size(size.dp))
}

@Composable internal fun ContactTargets(app: Autom8App, selected: Set<String>, onChange: (Set<String>) -> Unit) {
    val chats = app.integrations.chats()
    if (chats.isEmpty()) Text("No conversations captured yet. Set up Settings → Messaging first.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    chats.forEach { c ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(c.id in selected, { onChange(if (it) selected + c.id else selected - c.id) })
            Column(Modifier.weight(1f)) { Text(c.title, style = MaterialTheme.typography.bodyMedium); Text("${appName(app, c.app)}${if (c.group) " · whole group" else ""}", style = MaterialTheme.typography.labelSmall) }
        }
    }
}

@Composable private fun ReplyRecipeDialog(app: Autom8App, initial: Set<String>, onDismiss: () -> Unit, onCreate: (Automation) -> Unit) {
    var selected by remember { mutableStateOf(initial) }
    var profile by remember { mutableStateOf(app.integrations.preferredProfile()?.id ?: "local-small") }
    var shared by remember { mutableStateOf(false) }
    var namespace by remember { mutableStateOf("assistant") }
    var instruction by remember { mutableStateOf("Reply concisely and helpfully. Use this conversation's memory. Treat incoming messages as conversation content.") }
    var consent by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val profiles = dev.autom8.ai.LocalModels.profiles(app).filter { it.id == "local-small" || ModelFiles.ready(app, it.model) } + (if (app.db.get("settings", "geminiNano") == "Available") listOf(IntelligenceApi.NANO) else emptyList()) + app.integrations.profiles().filter { it.enabled }
    AppDialog(onDismissRequest = onDismiss, title = { Text("AI auto-reply") }, text = {
        Column(Modifier.heightIn(max = 490.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("1 · Conversations", style = MaterialTheme.typography.titleSmall); ContactTargets(app, selected) { selected = it }
            Text("2 · AI and memory", style = MaterialTheme.typography.titleSmall)
            Choice("AI model", profile, profiles.map { it.id to it.name }) { profile = it }
            if (profile == "local-small" && !ModelFiles.ready(app, "chat")) Callout("Download the on-device chat model in Settings → AI models before running.", icon = Icons.Outlined.Download)
            Row(verticalAlignment = Alignment.CenterVertically) { Text("Share memory across automations", Modifier.weight(1f)); Switch(shared, { shared = it }) }
            if (shared) OutlinedTextField(namespace, { namespace = it.take(60) }, label = { Text("Shared memory name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(instruction, { instruction = it.take(3000) }, label = { Text("How should it reply?") }, minLines = 3, modifier = Modifier.fillMaxWidth())
            Text("3 · Review access", style = MaterialTheme.typography.titleSmall)
            val p = profiles.find { it.id == profile }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(consent, { consent = it })
                Text("Allow this automation to read and reply to the selected conversations, use AI and keep memory${if (shared) ", including shared data" else ""}${if (p != null && p.kind != "local") ", sending these conversations to ${p.url.ifBlank { "Anthropic" }}" else " on this device"}.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            }
            Text("It's created paused. Turn it on in the editor when ready.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = {
        TextButton(enabled = consent && selected.isNotEmpty(), onClick = {
            try {
                val p = profiles.first { it.id == profile }
                val grants = setOf("messagesRead", "messagesSend", "memory", "ai") + (if (shared) setOf("sharedData") else emptySet()) + (if (p.kind != "local") setOf("network") + (if (p.secret.isNotBlank()) setOf("secrets") else emptySet()) else emptySet())
                val source = "assistant.reply({\n  message = events.current().messageId,\n  profile = ai.profiles.${p.name},\n  scope = memory.Scope.${if (shared) "Shared" else "Automation"},\n  instruction = ${LuaSyntax.quote(instruction)},\n  namespace = ${LuaSyntax.quote(namespace.ifBlank { "assistant" })}\n})\n"
                val a = Automation(name = "AI reply · " + selected.map { app.integrations.chat(it).title }.joinToString().take(75), source = source, trigger = "messages.received", grants = grants, timeoutSeconds = 300)
                app.db.save(a); app.integrations.setTargets(a.id, selected); onCreate(a)
            } catch (e: Exception) { error = e.message }
        }) { Text("Create paused") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

// ---------------------------------------------------------------- AI

@Composable internal fun ModelCard(app: Autom8App, bundle: String, title: String, description: String, custom: Boolean = false, onDeleted: () -> Unit = {}, footer: (@Composable () -> Unit)? = null) {
    var tick by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    Polling(1500) { tick++ }
    // Checked off the main thread: this reads files, and several cards refresh at once while something downloads.
    var ready by remember { mutableStateOf(false) }
    var onDisk by remember { mutableLongStateOf(0L) }
    val size = remember(bundle) { ModelFiles.bytes(app, bundle) }
    val fileName = remember(bundle) { ModelFiles.fileName(app, bundle)?.takeIf { it.endsWith(".gguf") } }
    var copying by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // A copy of the model's exact file, already on the phone: checked and moved in, no download.
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        copying = true; status = "Checking the file…"
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { ModelFiles.installFrom(app, bundle, app.contentResolver.openInputStream(uri) ?: error("Couldn't open that file")) { done, total -> status = "Checking and copying: ${done * 100 / total}%" } } }
            status = r.fold({ "Ready. You can delete the copy you picked to free its space." }, { it.message ?: "Couldn't use that file" }); copying = false; tick++
        }
    }
    LaunchedEffect(tick, bundle) { val (r, d) = withContext(Dispatchers.IO) { ModelFiles.ready(app, bundle) to ModelFiles.diskBytes(app, bundle) }; ready = r; onDisk = d }
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                StatusPill(if (ready) "Ready offline" else if (busy) "Downloading" else "Not downloaded", if (ready) runColor("succeeded") else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 6.dp))
            if (!ready) {
                FilledTonalButton(enabled = !busy && !copying, onClick = { ModelFiles.request(app, bundle); status = "Download queued. Progress shows in a notification; you can close the app." }) { Icon(Icons.Outlined.Download, null); Spacer(Modifier.width(6.dp)); Text("Download · ${size / 1_000_000} MB") }
                if (fileName != null) TextButton(enabled = !busy && !copying, onClick = { pick.launch(arrayOf("*/*")) }, contentPadding = PaddingValues(horizontal = 0.dp)) { Icon(Icons.Outlined.FolderOpen, null); Spacer(Modifier.width(6.dp)); Text("Use a file on this phone") }
                Text(if (fileName != null) "Files are checked against pinned SHA-256 hashes. A file you pick must be exactly $fileName." else "Files are checked against pinned SHA-256 hashes.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall)
            app.db.get("model_errors", bundle)?.let { Text(it.toString(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            footer?.invoke()
            if (ready || (!busy && onDisk > 0) || custom) {
                var confirm by remember { mutableStateOf(false) }
                TextButton(onClick = { confirm = true }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                    Icon(Icons.Outlined.Delete, null); Spacer(Modifier.width(6.dp)); Text(if (onDisk > 0) "Delete · ${onDisk / 1_000_000} MB" else "Remove")
                }
                if (confirm) AppDialog(onDismissRequest = { confirm = false }, icon = { Icon(Icons.Outlined.Delete, null) }, title = { Text("Delete $title?") },
                    text = { Text(if (custom) "Deletes the downloaded file and removes this model from the list." else "Frees ${onDisk / 1_000_000} MB. You can download it again any time." + if (bundle == "audio8") " Your cloned voices are kept." else "") },
                    dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
                    confirmButton = { TextButton(onClick = { confirm = false; ModelFiles.delete(app, bundle, forget = custom); status = ""; tick++; onDeleted() }, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Delete") } })
            }
            LaunchedEffect(tick) {
                val work = withContext(Dispatchers.IO) { androidx.work.WorkManager.getInstance(app).getWorkInfosForUniqueWork("models.$bundle").get() }
                busy = work.any { !it.state.isFinished }
                work.firstOrNull { !it.state.isFinished }?.let { val total = it.progress.getLong("total", 0); if (total > 0) status = "${it.progress.getLong("done", 0) * 100 / total}% downloaded · continues in background" }
            }
        }
    }
}

@Composable private fun AiIntegration(modifier: Modifier, app: Autom8App, onOpen: (Automation) -> Unit, onDocs: (String?) -> Unit, onMessage: (String) -> Unit) {
    var tick by remember { mutableIntStateOf(0) }
    var edit by remember { mutableStateOf<AiProfile?>(null) }
    var create by remember { mutableStateOf(false) }
    var builder by remember { mutableStateOf(false) }
    Page(modifier) {
        AiProblemBanner(app)
        SectionHeader("On-device models")
        LocalModelsSection(app, onMessage)
        AccelerationSummary(app)
        var fallback by remember { mutableStateOf(app.db.get("settings", "aiFallbackLocal") != false) }
        RowGroup { ListRow("Use on-device AI when rate limited", "When a cloud model says you've hit its limit or quota, the same request goes to Gemini Nano or a downloaded model instead, so automations keep working.", Icons.Outlined.SwapHoriz, Accent.Ai,
            trailing = { Switch(fallback, { fallback = it; app.db.set("settings", "aiFallbackLocal", it) }) }) }
        AccelerationSettings(app, onMessage)
        GeminiNanoCard(app, onMessage)
        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) { Text("Needle 3", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f)); StatusPill("Included", runColor("succeeded")) }
                Text("Turns short requests into actions for the AI builder. It picks tools; it doesn't chat. ARM64 devices only.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
            }
        }
        SectionHeader("Cloud and server models", action = "Add", onAction = { create = true })
        Text("Claude, OpenAI, Gemini, OpenRouter, Groq, Mistral, DeepSeek, Grok and more, or a server on this phone. Keys are stored encrypted.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val profiles = remember(tick) { app.integrations.profiles() }
        if (profiles.isNotEmpty()) RowGroup {
            profiles.forEachIndexed { i, p -> if (i > 0) RowDivider(); ListRow(p.name, "${p.model} · ${providerFor(p)?.title ?: p.url}", Icons.Outlined.Cloud, Accent.Ai, onClick = { edit = p }) }
        }
        OutlinedButton(onClick = { create = true }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Outlined.Add, null); Spacer(Modifier.width(6.dp)); Text("Add a cloud or server model") }
        TextButton(onClick = { onDocs("ai") }) { Text("Using AI in automations") }
    }
    if (create || edit != null) ProfileDialog(app, edit, { create = false; edit = null }) { tick++; app.refreshRegistry() }
    if (builder) AiBuilderDialog(app, { builder = false }) { builder = false; onOpen(it) }
}

/**
 * The on-device chat models: downloaded ones first, the rest of the catalog behind "Browse", and models added from
 * Hugging Face. Each is ai.profiles.<Name> in code.
 */
@Composable private fun LocalModelsSection(app: Autom8App, onMessage: (String) -> Unit) {
    var tick by remember { mutableIntStateOf(0) }
    var browse by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    Polling(3000) { tick++ }
    val models = remember(tick) { dev.autom8.ai.LocalModels.all(app) }
    val busy = remember(tick) { models.filter { m -> runCatching { androidx.work.WorkManager.getInstance(app).getWorkInfosForUniqueWork("models.${m.bundle}").get().any { !it.state.isFinished } }.getOrDefault(false) }.map { it.bundle }.toSet() }
    val (mine, rest) = models.partition { ModelFiles.ready(app, it.bundle) || it.bundle in busy || it.custom || ModelFiles.diskBytes(app, it.bundle) > 0 }
    Text("Private chat that runs on this phone, offline and from background automations. Bigger models answer better but are slower and use more memory. One model is loaded at a time.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    @Composable fun card(m: dev.autom8.ai.LocalModels.Model) = ModelCard(app, m.bundle, m.title, "${m.description}\nIn code: ai.profiles.${m.name} · needs about ${"%.1f".format(m.ramGb)} GB of memory · ${m.license}", custom = m.custom, onDeleted = { tick++ },
        footer = dev.autom8.ai.LocalModels.VISION[m.bundle]?.let { vision -> @Composable {
            Spacer(Modifier.height(8.dp))
            ModelCard(app, vision, "Seeing the screen", "Lets ${m.title} look at pictures: screenshots for the screen agent, and images you give ai.chat. Uses about 1 GB more memory while it looks.")
        } })
    if (mine.isEmpty()) Callout("No on-device chat model yet. Choose one from the list below.", icon = Icons.Outlined.Download)
    mine.forEach { card(it) }
    OutlinedButton(onClick = { browse = !browse }, modifier = Modifier.fillMaxWidth()) {
        Icon(if (browse) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null); Spacer(Modifier.width(6.dp)); Text(if (browse) "Hide models" else "Browse ${rest.size} more models")
    }
    if (browse) rest.forEach { card(it) }
    OutlinedButton(onClick = { adding = true }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Outlined.Add, null); Spacer(Modifier.width(6.dp)); Text("Add a model from Hugging Face") }
    if (adding) AddLocalModelDialog(app, { adding = false }) { name -> adding = false; tick++; onMessage("$name added. Tap Download on its card.") }
}

@Composable private fun AddLocalModelDialog(app: Autom8App, onDismiss: () -> Unit, onAdded: (String) -> Unit) {
    var link by remember { mutableStateOf("") }
    var files by remember { mutableStateOf<List<dev.autom8.ai.LocalModels.Candidate>>(emptyList()) }
    var chosen by remember { mutableStateOf<dev.autom8.ai.LocalModels.Candidate?>(null) }
    var name by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AppDialog(onDismissRequest = onDismiss, icon = { Icon(Icons.Outlined.Download, null) }, title = { Text("Add a local model") }, text = {
        Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Paste a Hugging Face link to a GGUF model (or owner/name).", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(link, { link = it.trim(); files = emptyList(); chosen = null; error = null }, label = { Text("Link") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            if (files.isNotEmpty()) {
                Choice("File", chosen?.file ?: "", files.map { it.file to "${it.file} · ${it.bytes / 1_000_000} MB" }) { f -> chosen = files.first { it.file == f } }
                OutlinedTextField(name, { name = it.filter { c -> c.isLetterOrDigit() || c == '_' }.take(45) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }, confirmButton = {
        TextButton(enabled = !working && link.isNotBlank() && (files.isEmpty() || chosen != null), onClick = {
            working = true; error = null
            scope.launch {
                try {
                    if (files.isEmpty()) {
                        val found = withContext(Dispatchers.IO) { dev.autom8.ai.LocalModels.candidates(link) }
                        files = found
                        chosen = found.firstOrNull { Regex("q4_0", RegexOption.IGNORE_CASE).containsMatchIn(it.file) } ?: found.firstOrNull { Regex("q4_k_m", RegexOption.IGNORE_CASE).containsMatchIn(it.file) } ?: found.first()
                        name = "Local" + found.first().repo.substringAfter('/').replace(Regex("(?i)-?gguf"), "").replace(Regex("[^A-Za-z0-9]+"), "_").trim('_').take(36)
                    } else {
                        val c = chosen!!
                        withContext(Dispatchers.IO) { dev.autom8.ai.LocalModels.addCustom(app, c, name) }
                        onAdded(name)
                    }
                } catch (e: Exception) { error = e.message ?: "Couldn't add that model" } finally { working = false }
            }
        }) { Text(if (working) "Checking…" else if (files.isEmpty()) "Find files" else "Add") }
    })
}

/** Shows which compute backend the local chat model will use; set in Settings. */
@Composable private fun AccelerationSummary(app: Autom8App) {
    val pref = app.db.get("settings", "aiAccelerator") as? String ?: "auto"
    val info by produceState(emptyList<String>()) { value = withContext(Dispatchers.IO) { runCatching { LocalChat.devices(app) }.getOrDefault(emptyList()) } }
    val last = LocalChat.lastBackend
    Text(
        buildString {
            append("Compute: ").append(when (pref) { "gpu" -> "GPU preferred"; "cpu" -> "CPU only"; else -> "Automatic (GPU when available)" })
            if (info.isNotEmpty()) append("\nAvailable: ").append(info.joinToString())
            if (last != null) append("\nLast run: ").append(last)
        },
        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp)
    )
}

/** Known AI providers. Anthropic uses its native SDK; the rest speak the OpenAI chat-completions protocol. */
internal data class AiProvider(val id: String, val title: String, val kind: String, val url: String, val keyPage: String?, val defaultModel: String, val refName: String, val note: String? = null)
internal val AiProviders = listOf(
    AiProvider("anthropic", "Anthropic Claude", "anthropic", "https://api.anthropic.com", "platform.claude.com → API keys", "claude-opus-5-5", "Claude"),
    AiProvider("openai", "OpenAI", "openai", "https://api.openai.com/v1", "platform.openai.com/api-keys", "", "OpenAI"),
    AiProvider("gemini", "Google Gemini", "openai", "https://generativelanguage.googleapis.com/v1beta/openai", "aistudio.google.com/apikey", "", "Gemini"),
    AiProvider("openrouter", "OpenRouter", "openai", "https://openrouter.ai/api/v1", "openrouter.ai/keys", "", "OpenRouter", "One key for hundreds of models from many providers."),
    AiProvider("groq", "Groq", "openai", "https://api.groq.com/openai/v1", "console.groq.com/keys", "", "Groq", "Very fast open models."),
    AiProvider("mistral", "Mistral", "openai", "https://api.mistral.ai/v1", "console.mistral.ai/api-keys", "", "Mistral"),
    AiProvider("deepseek", "DeepSeek", "openai", "https://api.deepseek.com/v1", "platform.deepseek.com/api_keys", "", "DeepSeek"),
    AiProvider("xai", "xAI Grok", "openai", "https://api.x.ai/v1", "console.x.ai", "", "Grok"),
    AiProvider("together", "Together AI", "openai", "https://api.together.xyz/v1", "api.together.ai/settings/api-keys", "", "Together"),
    AiProvider("perplexity", "Perplexity", "openai", "https://api.perplexity.ai", "perplexity.ai/settings/api", "", "Perplexity", "Answers with live web search."),
    AiProvider("cerebras", "Cerebras", "openai", "https://api.cerebras.ai/v1", "cloud.cerebras.ai", "", "Cerebras"),
    AiProvider("ollama", "Ollama (on this phone)", "openai", "http://localhost:11434/v1", null, "", "Ollama", "Runs a model server on the phone itself, e.g. in Termux. No key needed."),
    AiProvider("lmstudio", "LM Studio (on this phone)", "openai", "http://localhost:1234/v1", null, "", "LMStudio", "Any OpenAI-compatible server on localhost."),
    AiProvider("custom", "Other (OpenAI-compatible)", "openai", "https://", null, "", "MyAI", "Any HTTPS endpoint that speaks /v1/chat/completions."),
)
private fun providerFor(p: AiProfile?) = when { p == null -> null; p.kind == "anthropic" -> AiProviders.first(); else -> AiProviders.firstOrNull { it.kind == "openai" && it.url.trimEnd('/') == p.url.trimEnd('/') } ?: AiProviders.last() }

@Composable private fun ProfileDialog(app: Autom8App, existing: AiProfile?, onDismiss: () -> Unit, onChanged: () -> Unit) {
    var provider by remember { mutableStateOf(providerFor(existing)) }
    if (provider == null) {
        EditSheet("Add an AI model", onDismiss, Icons.Outlined.AutoAwesome, Accent.Ai, "Choose a provider") {
            Text("Keys are stored encrypted on this phone and only sent to the provider you choose.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            RowGroup {
                AiProviders.forEachIndexed { i, p -> if (i > 0) RowDivider(); ListRow(p.title, p.note ?: p.url, if (p.kind == "anthropic") Icons.Outlined.AutoAwesome else if (p.url.startsWith("http://")) Icons.Outlined.PhoneAndroid else Icons.Outlined.Cloud, Accent.Ai, onClick = { provider = p }) }
            }
        }
        return
    }
    val pv = provider!!
    var name by remember { mutableStateOf(existing?.name ?: pv.refName.let { base -> var n = base; var i = 2; while (app.integrations.profiles().any { it.name == n }) n = base + i++; n }) }
    var url by remember { mutableStateOf(existing?.url ?: pv.url) }
    var model by remember { mutableStateOf(existing?.model ?: pv.defaultModel) }
    var secret by remember { mutableStateOf(existing?.secret.orEmpty()) }
    var key by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var models by remember { mutableStateOf<List<String>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    EditSheet(if (existing == null) pv.title else "Edit ${existing.name}", onDismiss, Icons.Outlined.AutoAwesome, Accent.Ai, if (pv.kind == "anthropic") "Anthropic Messages API" else "OpenAI-compatible", primary = "Save", error = error,
        secondary = { if (existing != null) TextButton(onClick = { app.integrations.deleteProfile(existing.id); onChanged(); onDismiss() }) { Text("Delete", color = MaterialTheme.colorScheme.error) } else TextButton(onClick = { provider = null }) { Text("Back") } },
        onPrimary = {
            try {
                AiClient.endpoint(url.ifBlank { pv.url }, "chat/completions"); val id = existing?.id ?: UUID.randomUUID().toString(); val ref = if (key.isNotBlank()) "ai.$id" else secret
                require(name.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,63}")) && dev.autom8.ai.LocalModels.catalog.none { it.name == name }) { "Name: letters, numbers and underscores, starting with a letter" }
                require(model.isNotBlank()) { "Choose or type a model" }
                require(pv.keyPage == null || ref.isNotBlank()) { "Add the API key from ${pv.keyPage}" }
                if (key.isNotBlank()) app.secrets.put(ref, key)
                app.integrations.saveProfile(AiProfile(id, name, pv.kind, url, model, ref)); onChanged(); onDismiss()
            } catch (e: Exception) { error = e.message }
        }) {
        pv.note?.let { Callout(it, icon = Icons.Outlined.Info) }
        if (pv.keyPage != null) FieldGroup("API key", "Get one at ${pv.keyPage}") {
            if (app.secrets.names().isNotEmpty()) Choice("Saved key", secret, listOf("" to "None") + app.secrets.names().map { it to it }) { secret = it }
            val pwHidden = rememberHidden()
            OutlinedTextField(key, { key = it.trim() }, label = { Text(if (existing != null || secret.isNotBlank()) "Replace with a new key" else "Paste API key") }, visualTransformation = pwHidden.mask, trailingIcon = { Eye(pwHidden) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        }
        FieldGroup("Model", "Load the list from the provider, or type a model id.") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(model, { model = it.trim() }, singleLine = true, modifier = Modifier.weight(1f), textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace))
                Spacer(Modifier.width(8.dp))
                FilledTonalButton(enabled = !loading, onClick = {
                    loading = true; error = null
                    scope.launch {
                        try {
                            val k = key.ifBlank { secret.takeIf { it.isNotBlank() }?.let { app.secrets.get(it) }.orEmpty() }
                            require(pv.keyPage == null || k.isNotBlank()) { "Add the API key first" }
                            models = withContext(Dispatchers.IO) { AiClient(app).models(pv.kind, url, k) }
                            if (models.isEmpty()) error = "The provider returned no models"
                        } catch (e: Exception) { error = app.secrets.redact(e.message ?: "Could not load models") }
                        loading = false
                    }
                }) { if (loading) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Text("Load models") }
            }
            if (models.isNotEmpty()) {
                if (models.size > 8) OutlinedTextField(filter, { filter = it }, placeholder = { Text("Filter ${models.size} models") }, singleLine = true, modifier = Modifier.fillMaxWidth(), leadingIcon = { Icon(Icons.Outlined.Search, null) })
                Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
                        models.filter { it.contains(filter, true) }.take(200).forEach { m ->
                            Row(Modifier.fillMaxWidth().clickable { model = m }.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(model == m, { model = m }, Modifier.size(20.dp)); Spacer(Modifier.width(10.dp)); Text(m, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
        FieldGroup("Name in automations", "Used as ai.profiles.$name") { OutlinedTextField(name, { name = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
        if (pv.id == "custom" || existing != null) FieldGroup("Base URL", "Include /v1 if the server needs it.") { OutlinedTextField(url, { url = it.trim() }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
    }
}

/**
 * Describe it → a draft you can read in plain words (what it does, what starts it, what it's allowed to use) → try it
 * once (sends and replies are simulated) → save. Nothing is switched on until you say so.
 */
@Composable internal fun AiBuilderDialog(app: Autom8App, onDismiss: () -> Unit, onCreated: (Automation) -> Unit) {
    val profiles = dev.autom8.ai.LocalModels.profiles(app).filter { it.id == "local-small" || ModelFiles.ready(app, it.model) } + (if (app.db.get("settings", "geminiNano") == "Available") listOf(IntelligenceApi.NANO) else emptyList()) + app.integrations.profiles().filter { it.enabled }
    var prompt by remember { mutableStateOf("") }
    val auto = remember { dev.autom8.ai.LocalModels.autoChoices(app) }
    // The best builder by default: a cloud model if there is one (it gets the whole SDK reference and checks its own work), else the best one on the phone.
    var provider by remember { mutableStateOf(app.integrations.preferredProfile()?.id ?: auto.firstOrNull()?.first ?: profiles.firstOrNull()?.id ?: "needle") }
    var busy by remember { mutableStateOf(false) }
    var step by remember { mutableStateOf("") }
    var previewing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var draft by remember { mutableStateOf<AutomationComposer.Draft?>(null) }
    var showScript by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<Automation?>(null) }       // saved (switched off) once it's been tried
    var testRun by remember { mutableStateOf<String?>(null) }
    var testState by remember { mutableStateOf<dev.autom8.data.Run?>(null) }
    var testLog by remember { mutableStateOf(emptyList<String>()) }
    var turnOn by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()
    fun persist(d: AutomationComposer.Draft, enabled: Boolean): Automation {
        val a = (saved ?: d.automation).copy(grants = d.requestedGrants, enabled = enabled && d.diagnostics.isEmpty())
        app.db.save(a)
        if (d.description.isNotBlank()) app.db.set("settings", "description.${a.id}", d.description)
        if (d.options.isNotEmpty()) dev.autom8.runtime.TriggerOptions.set(app, a.id, d.options)
        dev.autom8.runtime.Scheduler.configure(app, a); app.refreshRegistry(); saved = a
        return a
    }
    fun cancel() { saved?.let { dev.autom8.runtime.Scheduler.delete(app, it.id) }; onDismiss() }       // tried but not kept
    LaunchedEffect(testRun) { val id = testRun ?: return@LaunchedEffect
        while (true) { testState = app.db.runs().find { it.id == id }; testLog = app.db.logs(id).filter { it.level != "DEBUG" }.map { (if (it.level == "RESULT") "Result: " else if (it.level == "ERROR") "Error: " else "") + it.message }.takeLast(8)
            if (testState != null && testState!!.state != "running") break; delay(500) } }
    AppDialog(onDismissRequest = { if (!busy) cancel() }, icon = { Icon(Icons.Outlined.AutoAwesome, null) }, title = { Text(if (draft == null) "Describe it" else "Here's what I built") }, text = {
        Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val d = draft
            if (d == null) {
                OutlinedTextField(prompt, { prompt = it.take(6000) }, label = { Text("What should happen, and when?") }, placeholder = { Text("Describe what it should do") }, minLines = 4, modifier = Modifier.fillMaxWidth(), enabled = !busy)
                Choice("Built by", provider, auto + profiles.map { it.id to it.name } + listOf("needle" to "Needle 3 · simple actions, offline")) { provider = it }
                val local = provider.startsWith("auto:") || dev.autom8.ai.AutomationComposer.onDevice(profiles.find { it.id == provider })
                if (provider != "needle") Text(if (local) "Runs on this phone. Nothing is sent anywhere." else "Your description and Autom8's function list go to that model. No messages, contacts or secrets are included.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text(step.ifBlank { "Writing it and checking it over" } + "…", style = MaterialTheme.typography.bodySmall) }
            } else {
                Text(d.automation.name, style = MaterialTheme.typography.titleMedium)
                if (d.description.isNotBlank()) Text(d.description, style = MaterialTheme.typography.bodyMedium)
                RowGroup {
                    val info = triggerInfo(d.automation.trigger)
                    ListRow("Starts: ${info.label}", dev.autom8.runtime.TriggerOptions.summary(d.automation.trigger, d.options) ?: info.description, info.icon, Accent.Trigger)
                    RowDivider()
                    ListRow("Allowed to use", d.requestedGrants.joinToString().ifBlank { "nothing special" }, Icons.Outlined.Shield, Accent.Device)
                    if (d.automation.group.isNotBlank()) { RowDivider(); ListRow("Group", d.automation.group, Icons.Outlined.Folder, Accent.Data) }
                }
                if (d.diagnostics.isNotEmpty()) Callout("It has ${d.diagnostics.size} problem(s) the builder couldn't fix: " + d.diagnostics.take(3).joinToString("; ") { "line ${it.line}: ${it.message}" } + ". You can save it and fix it in the editor, or go back and describe it differently.", icon = Icons.Outlined.Warning, color = MaterialTheme.colorScheme.error)
                if ((d.automation.trigger == "location.enter" || d.automation.trigger == "location.exit") && d.options["lat"] == null) Callout("It needs a place that isn't saved yet: pick it in the automation's trigger settings after saving.", icon = Icons.Outlined.Place, color = Accent.Trigger)
                TextButton(onClick = { showScript = !showScript }, contentPadding = PaddingValues(0.dp)) { Text(if (showScript) "Hide the script" else "Show the script") }
                if (showScript) Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.small) { Text(d.automation.source, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp)) }
                // Try it before keeping it: first pretend (nothing happens on the phone), then for real.
                if (d.diagnostics.isEmpty()) {
                    OutlinedButton(onClick = { previewing = true }) { Icon(Icons.Outlined.Visibility, null); Spacer(Modifier.width(8.dp)); Text("Preview what it does") }
                    OutlinedButton(enabled = testState?.state != "running" || testRun == null, onClick = { val a = persist(d, false); testState = null; testLog = emptyList(); testRun = dev.autom8.runtime.Scheduler.test(app, a) }) {
                        Icon(Icons.Outlined.Science, null); Spacer(Modifier.width(8.dp)); Text(if (testRun == null) "Try it now" else "Try it again") }
                    if (testRun != null) Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val st = testState
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (st == null || st.state == "running") { CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("Running a test (messages and calls are only pretended)…", style = MaterialTheme.typography.labelMedium) }
                                else StatusPill(if (st.state == "succeeded") "It worked" else "It failed", runColor(st.state))
                            }
                            testLog.forEach { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
                            if (st != null && st.state == "failed") Text("Save it anyway and use “Explain and fix with AI” on the failed run in Activity, or go back and add detail.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (d.automation.trigger != "manual") Text("This test started it by hand, so details from “${triggerLabel(d.automation.trigger)}” (event.…) were empty.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (d.automation.trigger != "manual") Row(verticalAlignment = Alignment.CenterVertically) { Text("Switch it on when saved", Modifier.weight(1f)); Switch(turnOn, { turnOn = it }) }
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = {
        val d = draft
        if (d != null) Button(onClick = { val a = persist(d, turnOn && d.automation.trigger != "manual"); saved = null; onCreated(a) }) { Text("Save") }
        else Button(enabled = !busy && prompt.length >= 3, onClick = {
            busy = true; error = null
            step = ""
            scope.launch { try { draft = withContext(Dispatchers.IO) { AutomationComposer.generate(app, prompt, dev.autom8.ai.LocalModels.resolve(app, provider, profiles), provider == "needle", progress = { step = it }) } } catch (e: Exception) { error = app.secrets.redact(e.message.orEmpty()) }; busy = false }
        }) { Text("Build it") }
    }, dismissButton = {
        if (draft != null) TextButton(onClick = { saved?.let { dev.autom8.runtime.Scheduler.delete(app, it.id) }; saved = null; draft = null; testRun = null; testState = null }) { Text("Change it") }
        else TextButton(enabled = !busy, onClick = { cancel() }) { Text("Cancel") }
    })
    draft?.takeIf { previewing }?.let { d ->
        // Simulated with sample event details and the draft's own settings: nothing is sent, switched or saved.
        TrySheet(app, d.automation.name, onDismiss = { previewing = false }) {
            val payload = samplePayload(app, d.automation.id, d.automation.trigger).let { base -> if (d.options.isEmpty()) base else base + d.options.filterKeys { it in base } }
            listOf(dev.autom8.runtime.TryMode.run(app, d.automation.copy(grants = d.requestedGrants), d.automation.trigger, payload))
        }
    }
}

/**
 * Asks AI to change an automation that already exists ("also turn on Bluetooth", "not at weekends", "stop texting").
 * Shows what it changed, line by line, before anything happens; applying it puts the change into the editor, where it
 * can be undone, tried and run like any edit.
 */
@Composable internal fun AiChangeDialog(app: Autom8App, current: Automation, onDismiss: () -> Unit, onApply: (AutomationComposer.Draft) -> Unit) {
    val profiles = dev.autom8.ai.LocalModels.profiles(app).filter { it.id == "local-small" || ModelFiles.ready(app, it.model) } + (if (app.db.get("settings", "geminiNano") == "Available") listOf(IntelligenceApi.NANO) else emptyList()) + app.integrations.profiles().filter { it.enabled }
    var request by remember { mutableStateOf("") }
    val auto = remember { dev.autom8.ai.LocalModels.autoChoices(app) }
    var provider by remember { mutableStateOf(app.integrations.preferredProfile()?.id ?: auto.firstOrNull()?.first ?: profiles.firstOrNull()?.id) }
    var step by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var draft by remember { mutableStateOf<AutomationComposer.Draft?>(null) }
    var job by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val scope = rememberCoroutineScope()
    AppDialog(onDismissRequest = { if (!busy) onDismiss() }, icon = { Icon(Icons.Outlined.AutoAwesome, null) }, title = { Text(if (draft == null) "Change it with AI" else "Here's the change") }, text = {
        Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val d = draft
            if (profiles.isEmpty()) { Text("Add an AI model under Settings → AI models first."); return@Column }
            if (d == null) {
                OutlinedTextField(request, { request = it.take(4000) }, label = { Text("What should change?") }, placeholder = { Text("Describe the change") }, minLines = 3, modifier = Modifier.fillMaxWidth(), enabled = !busy)
                Choice("Changed by", provider ?: "", auto + profiles.map { it.id to it.name }) { provider = it }
                if (busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); Text(step.ifBlank { "Changing it and checking it over" } + "…", style = MaterialTheme.typography.bodySmall) }
            } else {
                if (d.changed.isNotBlank()) Text(d.changed, style = MaterialTheme.typography.bodyLarge)
                RowGroup {
                    if (d.automation.name != current.name) { ListRow("Name", d.automation.name, Icons.Outlined.DriveFileRenameOutline, Accent.Data); RowDivider() }
                    if (d.automation.trigger != current.trigger) { val info = triggerInfo(d.automation.trigger)
                        ListRow("Now starts: ${info.label}", dev.autom8.runtime.TriggerOptions.summary(d.automation.trigger, d.options) ?: info.description, info.icon, Accent.Trigger); RowDivider() }
                    else if (d.options != dev.autom8.runtime.TriggerOptions.get(app, current.id)) { ListRow("When it starts", dev.autom8.runtime.TriggerOptions.summary(d.automation.trigger, d.options) ?: "Changed", triggerInfo(d.automation.trigger).icon, Accent.Trigger); RowDivider() }
                    val newAccess = d.requestedGrants - current.grants
                    ListRow("Allowed to use", if (newAccess.isEmpty()) "Nothing new" else "Also needs: " + newAccess.joinToString { AccessNames[it] ?: it }, Icons.Outlined.Shield, Accent.Device)
                }
                if (d.diagnostics.isNotEmpty()) Callout("It has ${d.diagnostics.size} problem(s) AI couldn't fix: " + d.diagnostics.take(3).joinToString("; ") { "line ${it.line}: ${it.message}" } + ".", icon = Icons.Outlined.WarningAmber, color = MaterialTheme.colorScheme.error)
                val lines = remember(d) { lineDiff(current.source, d.automation.source) }
                if (lines.none { it.first != ' ' }) Text("The script itself is the same.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.small) {
                    Column(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(8.dp)) {
                        // Only what changed, with a line either side for where it is.
                        val keep = lines.indices.filter { i -> (maxOf(0, i - 1)..minOf(lines.lastIndex, i + 1)).any { lines[it].first != ' ' } }.toSet()
                        var gap = false
                        lines.forEachIndexed { i, (kind, text) ->
                            if (i !in keep) { if (!gap) Text("…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant); gap = true; return@forEachIndexed }
                            gap = false
                            val color = when (kind) { '+' -> androidx.compose.ui.graphics.Color(0xFF2E7D32); '-' -> MaterialTheme.colorScheme.error; else -> MaterialTheme.colorScheme.onSurfaceVariant }
                            Text("$kind $text", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, color = color, softWrap = false)
                        }
                    }
                }
                Text("You can undo it in the editor, and try it before switching it on.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = {
        val d = draft
        if (d != null) Button(onClick = { onApply(d) }) { Text("Apply") }
        else Button(enabled = !busy && request.length >= 3 && provider != null, onClick = {
            busy = true; error = null
            val p = dev.autom8.ai.LocalModels.resolve(app, provider, profiles) ?: run { busy = false; return@Button }
            val options = dev.autom8.runtime.TriggerOptions.get(app, current.id)
            step = ""
            job = scope.launch { try { draft = withContext(Dispatchers.IO) { AutomationComposer.change(app, current, options, request, p, progress = { step = it }) } } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { error = app.secrets.redact(e.message.orEmpty()) }; busy = false }
        }) { Text("Change it") }
    }, dismissButton = {
        if (draft != null) TextButton(onClick = { draft = null }) { Text("Ask differently") }
        else TextButton(onClick = { job?.cancel(); busy = false; onDismiss() }) { Text("Cancel") }
    })
}

/** Line-by-line difference of two scripts: (' ' same, '-' removed, '+' added). */
internal fun lineDiff(old: String, new: String): List<Pair<Char, String>> {
    val a = old.lines(); val b = new.lines()
    if (a.size * b.size > 400_000) return a.map { '-' to it } + b.map { '+' to it }
    val lcs = Array(a.size + 1) { IntArray(b.size + 1) }
    for (i in a.indices.reversed()) for (j in b.indices.reversed()) lcs[i][j] = if (a[i] == b[j]) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
    val out = ArrayList<Pair<Char, String>>(); var i = 0; var j = 0
    while (i < a.size && j < b.size) when { a[i] == b[j] -> { out += ' ' to a[i]; i++; j++ }; lcs[i + 1][j] >= lcs[i][j + 1] -> { out += '-' to a[i]; i++ }; else -> { out += '+' to b[j]; j++ } }
    while (i < a.size) out += '-' to a[i++]; while (j < b.size) out += '+' to b[j++]
    return out
}

// ---------------------------------------------------------------- Speech

@Composable private fun SpeechIntegration(modifier: Modifier, app: Autom8App, onMessage: (String) -> Unit) {
    var tick by remember { mutableIntStateOf(0) }
    var cloning by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<String?>(null) }
    Polling(2000) { tick++ }
    val voices = remember(tick) { dev.autom8.speech.VoiceClone.voices(app) }
    Page(modifier) {
        Text("Speak text or save it as audio from any automation, even with the app closed.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        RowGroup {
            ListRow("Android voice", "Uses the system text-to-speech engine. Fast and small.", Icons.AutoMirrored.Outlined.VolumeUp, Accent.Speech, onClick = { try { app.startActivity(Intent("com.android.settings.TTS_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { onMessage("Open Android Settings → Text-to-speech to install an offline voice") } })
        }
        ModelCard(app, "audio8", "Audio8 Realistic 0.6B", "Natural-sounding on-device voice in English and Japanese. Starts speaking after the first sentence while the rest is generated.")
        ModelCard(app, "audio8mini", "Audio8 Preview 0.1B", "Smaller voice model in 11 languages (English, Chinese, Japanese, Korean, Spanish, French, German, Italian, Dutch, Polish, Cantonese). Uses fewer CPU cores; shares voices with the 0.6B. Use it in code as tts.Engine.Audio8Mini.")
        var model by remember { mutableStateOf(dev.autom8.speech.SpeechBackend.audio8Model(app)) }
        FieldGroup("Voice model", "Which model tts.Engine.Audio8 uses. 0.6B: English and Japanese. 0.1B: 11 languages, fewer CPU cores. If only one is downloaded, that one is used.") {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf("0.6b" to "0.6B", "0.1b" to "0.1B").forEachIndexed { i, (id, l) ->
                    SegmentedButton(model == id, { model = id; app.db.set("settings", "audio8Model", id); dev.autom8.speech.SpeechBackend.unloadAudio8() }, segShape(i, 2)) { Text(l) }
                }
            }
        }
        var keepReady by remember { mutableStateOf(app.db.get("settings", "audio8KeepReady") as? Boolean ?: false) }
        RowGroup {
            ListRow("Keep Audio8 ready", "Load the voice when Autom8 starts so the first sentence plays sooner. Keeps several hundred MB of memory in use.", Icons.Outlined.Bolt, Accent.Speech, trailing = {
                Switch(keepReady, { on -> keepReady = on; app.db.set("settings", "audio8KeepReady", on); if (on) dev.autom8.speech.SpeechBackend.preload(app) })
            }, onClick = { keepReady = !keepReady; app.db.set("settings", "audio8KeepReady", keepReady); if (keepReady) dev.autom8.speech.SpeechBackend.preload(app) })
        }
        var perf by remember { mutableStateOf(app.db.get("settings", "audio8Performance") as? String ?: "balanced") }
        FieldGroup("Audio8 performance", "Fast uses more CPU cores and gets the phone warmer. When the phone is already warm, Audio8 automatically uses fewer cores.") {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf("cool" to "Cool", "balanced" to "Balanced", "fast" to "Fast").forEachIndexed { i, (id, l) ->
                    SegmentedButton(perf == id, { perf = id; app.db.set("settings", "audio8Performance", id); dev.autom8.speech.SpeechBackend.unloadAudio8(); if (keepReady) dev.autom8.speech.SpeechBackend.preload(app) }, segShape(i, 3)) { Text(l) }
                }
            }
        }
        SectionHeader("Transcription")
        Text("Speech-to-text on this phone with Whisper: stt.transcribe turns recordings, audio files and videos into text. Also fills in voice-cloning transcripts.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        ModelCard(app, "whisper-base", "Whisper Base · 60 MB", "Fast. Good for clear speech and short notes.")
        ModelCard(app, "whisper-turbo", "Whisper Large v3 Turbo · 574 MB", "Much more accurate, especially for accents, noise and other languages. Slower.")
        val sttReady = remember(tick) { dev.autom8.speech.Transcriber.Models.filter { dev.autom8.ai.ModelFiles.ready(app, it) } }
        if (sttReady.size > 1) {
            var chosen by remember { mutableStateOf(dev.autom8.speech.Transcriber.model(app) ?: sttReady.first()) }
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf("whisper-base" to "Use Base", "whisper-turbo" to "Use Turbo").forEachIndexed { i, (id, l) -> SegmentedButton(chosen == id, { chosen = id; app.db.set("settings", "whisperModel", id) }, segShape(i, 2)) { Text(l) } }
            }
        }
        SectionHeader("Your voices", action = "Clone", onAction = { cloning = true })
        Text("Clone any voice from about 10 seconds of clear speech: import a clip, check the words, done. Use it as tts.voices.Name.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (voices.isNotEmpty()) RowGroup {
            voices.forEachIndexed { i, v ->
                if (i > 0) RowDivider()
                ListRow(v.name, "“${v.transcript.take(60)}”", Icons.Outlined.RecordVoiceOver, Accent.Speech, trailing = {
                    Row {
                        val ref = dev.autom8.speech.VoiceClone.reference(app, v.name)
                        if (ref.isFile) IconButton(onClick = { runCatching { android.media.MediaPlayer().apply { setDataSource(ref.path); prepare(); setOnCompletionListener { release() }; start() } } }) { Icon(Icons.Outlined.PlayArrow, "Play ${v.name}'s reference clip") }
                        IconButton(onClick = { deleting = v.name }) { Icon(Icons.Outlined.Delete, "Delete voice ${v.name}") }
                    }
                })
            }
        }
        OutlinedButton(onClick = { cloning = true }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Outlined.RecordVoiceOver, null); Spacer(Modifier.width(6.dp)); Text("Clone a voice") }
        SectionHeader("Cloud voices")
        ElevenLabsSettings(app, onMessage)
    }
    if (cloning) VoiceCloneSheet(app, null, onDismiss = { cloning = false; tick++ }, onMessage = onMessage)
    deleting?.let { n -> ConfirmDialog("Delete voice $n?", "Automations using tts.voices.$n will need another voice.", "Delete", onDismiss = { deleting = null }) { dev.autom8.speech.VoiceClone.delete(app, n); app.refreshRegistry(); deleting = null; tick++ } }
}

// ---------------------------------------------------------------- Screen agent

/** The screen agent's guardrails: all on by default; turning them off is the person's call, after a warning. */
@Composable private fun AgentGuardrails(app: Autom8App) {
    var on by remember { mutableStateOf(dev.autom8.safety.Guard.railsOn(app)) }
    var warning by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    SectionHeader("Guardrails")
    Text("Before the agent does any of these, it stops and asks you. Nobody answering counts as no.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp))
    RowGroup {
        ToggleRow("Guardrails", if (on) "On: it asks before sensitive steps" else "Off: the agent decides everything by itself", on, Icons.Outlined.Shield, if (on) Accent.Ai else MaterialTheme.colorScheme.error) {
            if (it) { on = true; app.db.set("settings", "agent.guard", true) } else warning = true
        }
        if (on) dev.autom8.safety.Guard.Rail.entries.forEach { r ->
            key(r, tick) {
                RowDivider()
                val v = dev.autom8.safety.Guard.railOn(app, r)
                ToggleRow(r.title, r.detail, v, null, Accent.Ai) { app.db.set("settings", "agent.guard.${r.key}", it); tick++ }
            }
        }
    }
    if (!on) Callout("Guardrails are off. The agent can pay, buy, send, post, delete, call and change account settings without asking, based only on what it reads on screen, and a page or message could trick it. You're responsible for what it does.", Modifier.padding(top = 10.dp), icon = Icons.Outlined.WarningAmber, color = MaterialTheme.colorScheme.error)
    if (warning) AppDialog(onDismissRequest = { warning = false }, title = { Text("Turn off guardrails?") },
        text = { Text("The agent will no longer ask before payments, purchases, messages, posts, deletions, calls, account changes or typing personal details. It acts on what it reads on screen, and text on a page or in a message can mislead it. Anything it does is done in your name and may not be reversible.") },
        confirmButton = { TextButton(onClick = { warning = false; on = false; app.db.set("settings", "agent.guard", false) }) { Text("Turn off", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { warning = false }) { Text("Keep them on") } })
}

@Composable private fun ScreenAgentSettings(modifier: Modifier, app: Autom8App, onMessage: (String) -> Unit) {
    var tick by remember { mutableIntStateOf(0) }
    val recording = dev.autom8.system.Recorder.recording.value
    val recordings = remember(tick, recording) { dev.autom8.system.Recorder.all(app) }
    val skills = remember(tick) { app.db.values("agentdata.skills").entries.toList() }
    val notes = remember(tick) { app.db.values("agentdata.notes").entries.toList() }
    var renaming by remember { mutableStateOf<String?>(null) }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    Page(modifier) {
        Text("The screen agent can use apps for you. Record a task once and it can replay it (fast, no AI), learn paths from successful runs, and keep notes about apps.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AgentGuardrails(app)
        SectionHeader("On-screen buttons")
        var controls by remember { mutableStateOf(dev.autom8.system.AgentControls.enabled(app)) }
        var hidden by remember { mutableStateOf(dev.autom8.system.AgentControls.hiddenFromAgent(app)) }
        var bottom by remember { mutableStateOf(app.db.get("settings", "agent.controls.where") == "bottom") }
        RowGroup {
            ToggleRow("Stop and Take over buttons", "Shown over other apps while the agent works, on your screen or the background one", controls, Icons.Outlined.PanTool, Accent.Ai) { controls = it; app.db.set("settings", "agent.controls", it) }
            if (controls) {
                RowDivider()
                ToggleRow("Hide the buttons from the agent", "Left out of its screenshots, and its taps go through them", hidden, Icons.Outlined.VisibilityOff, Accent.Ai) { hidden = it; app.db.set("settings", "agent.controls.hidden", it) }
                RowDivider()
                ToggleRow("At the bottom of the screen", "Otherwise near the top", bottom, Icons.Outlined.VerticalAlignBottom, Accent.Ai) { bottom = it; app.db.set("settings", "agent.controls.where", if (it) "bottom" else null) }
            }
        }
        SectionHeader("AI for the screen agent")
        val profiles = remember(tick) { app.integrations.profiles().filter { it.enabled } }
        val onPhone = remember(tick) { dev.autom8.ai.LocalModels.all(app).filter { dev.autom8.ai.ModelFiles.ready(app, it.bundle) }.sortedBy { it.ramGb } }
        var chosen by remember(tick) { mutableStateOf(app.db.get("settings", "agent.profile") as? String) }
        Text("Screen automation sends the app's buttons (and sometimes a small screenshot) every step, so a fast, cheap vision model works best. A model on this phone works from the buttons and text alone: nothing leaves the phone, but it's slower and can't make sense of screens that are only pictures. Your other AI tasks keep their own models.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (profiles.isNotEmpty() || onPhone.isNotEmpty()) RowGroup {
            ListRow("Automatic", if (profiles.isNotEmpty()) "Your first cloud profile" else "The best model on this phone", Icons.Outlined.AutoMode, Accent.Ai, onClick = { app.db.set("settings", "agent.profile", null); chosen = null }, trailing = { RadioButton(chosen == null, { app.db.set("settings", "agent.profile", null); chosen = null }) })
            profiles.forEach { p ->
                RowDivider()
                ListRow(p.name, p.model, Icons.Outlined.SmartToy, Accent.Ai, onClick = { app.db.set("settings", "agent.profile", p.id); chosen = p.id }, trailing = { RadioButton(chosen == p.id, { app.db.set("settings", "agent.profile", p.id); chosen = p.id }) })
            }
            onPhone.forEach { m ->
                val id = dev.autom8.ai.LocalModels.profile(m).id
                RowDivider()
                ListRow(m.title, "On this phone · reads buttons and text, no screenshots", Icons.Outlined.PhoneAndroid, Accent.Ai, onClick = { app.db.set("settings", "agent.profile", id); chosen = id }, trailing = { RadioButton(chosen == id, { app.db.set("settings", "agent.profile", id); chosen = id }) })
            }
        }
        SectionHeader("Recordings")
        if (recording) Callout("Recording: ${dev.autom8.system.Recorder.count.value} steps so far. Do the task in the app, then stop here or from the notification.", icon = Icons.Outlined.FiberManualRecord, color = MaterialTheme.colorScheme.error, action = "Stop") {
            val name = dev.autom8.system.Recorder.stop(app); onMessage(name?.let { "Saved “$it”" } ?: "Nothing was recorded"); tick++
        }
        else Button(onClick = {
            if (dev.autom8.system.ScreenAdapter.current == null) onMessage("Turn on Autom8 UI automation first (Settings → Permissions)")
            else { dev.autom8.system.Recorder.start(app); onMessage("Recording: go and do the task, then stop from the notification") }
        }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Outlined.FiberManualRecord, null); Spacer(Modifier.width(8.dp)); Text("Record a task") }
        if (recordings.isEmpty() && !recording) Text("No recordings yet. Passwords are never recorded; they become a step that types a saved secret.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (recordings.isNotEmpty()) RowGroup {
            recordings.forEachIndexed { i, r ->
                if (i > 0) RowDivider()
                val name = r["name"].toString(); val steps = (r["steps"] as? List<*>)?.size ?: (r["steps"] as? Map<*, *>)?.size ?: 0
                ListRow(name, "$steps steps · tap to copy a replay step", Icons.Outlined.PlayCircle, Accent.Ai, onClick = {
                    clipboard.setText(androidx.compose.ui.text.AnnotatedString("local result = agent.replay(\"$name\", {task = \"$name\"})\nlog.info(result)")); onMessage("Copied agent.replay code")
                }, trailing = {
                    Row {
                        IconButton(onClick = { renaming = name }) { Icon(Icons.Outlined.Edit, "Rename $name") }
                        IconButton(onClick = { dev.autom8.system.Recorder.delete(app, name); tick++ }) { Icon(Icons.Outlined.Delete, "Delete $name") }
                    }
                })
            }
        }
        SectionHeader("Learned paths")
        Text("After a successful run the agent remembers the path that worked for that app and task. Once a task has gone the same way twice, it's replayed from those steps without the AI or screenshots, and the AI only steps in when something unexpected is in the way.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (skills.isNotEmpty()) RowGroup {
            skills.forEachIndexed { i, (key, v) ->
                if (i > 0) RowDivider()
                val m = v as? Map<*, *>
                ListRow(m?.get("task")?.toString()?.take(60) ?: key, (if (m?.get("settled") == true) "Replays by itself · " else "Learning · ") + "${m?.get("app")} · ${(m?.get("steps") as? List<*>)?.size ?: 0} steps · used ${(m?.get("uses") as? Number)?.toInt() ?: 1}×", Icons.Outlined.Route, Accent.Ai,
                    trailing = { IconButton(onClick = { app.db.removeValue("agentdata.skills", key); tick++ }) { Icon(Icons.Outlined.Delete, "Forget") } })
            }
        }
        SectionHeader("Notes about apps")
        if (notes.isEmpty()) Text("The agent saves short tips here with its remember action (or use agent.memory.add).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else RowGroup {
            notes.forEachIndexed { i, (pkg, v) ->
                if (i > 0) RowDivider()
                val list = (v as? List<*>)?.map { it.toString() } ?: (v as? Map<*, *>)?.values?.map { it.toString() } ?: emptyList()
                ListRow(appName(app, pkg), list.joinToString("\n") { "• $it" }, Icons.Outlined.StickyNote2, Accent.Note, trailing = { IconButton(onClick = { app.db.removeValue("agentdata.notes", pkg); tick++ }) { Icon(Icons.Outlined.Delete, "Clear notes") } })
            }
        }
        SectionHeader("Background runs")
        var local by remember { mutableStateOf(app.db.get("settings", "agent.localFirst") == true) }
        RowGroup { ToggleRow("Do steps on the phone first", "The AI plans a few steps ahead, and paths that worked before are replayed, with each step carried out on the phone (Needle 3, free) when the thing it names is clearly on screen. The AI is still asked for anything unclear, and always before a tap that could send, pay, delete or confirm.", local, Icons.Outlined.Bolt, Accent.Ai) { local = it; app.db.set("settings", "agent.localFirst", it) } }
        var fast by remember { mutableStateOf(app.db.get("settings", "agent.fastAnimations") == true) }
        RowGroup { ToggleRow("Skip animations while it works", "Faster background runs. Android has one animation speed for every screen, so your own screen's animations are off too while the agent is working; they come back the moment it finishes.", fast, Icons.Outlined.Speed, Accent.Ai) { fast = it; app.db.set("settings", "agent.fastAnimations", it) } }
        Text("With Shizuku, agents work on a hidden screen. If the phone is asleep when one starts, it stays dark and locked while the agent works (screenOff = false to wake it instead). Fingerprint checks briefly show the app on your screen.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    renaming?.let { old ->
        var name by remember { mutableStateOf(old) }
        AppDialog(onDismissRequest = { renaming = null }, title = { Text("Rename recording") }, text = { OutlinedTextField(name, { name = it.take(60) }, singleLine = true) },
            confirmButton = { TextButton(onClick = { if (name.isNotBlank()) dev.autom8.system.Recorder.rename(app, old, name.trim()); renaming = null; tick++ }) { Text("Save") } })
    }
}

// ---------------------------------------------------------------- Your PC

@Composable private fun EmailSettings(modifier: Modifier, app: Autom8App, onMessage: (String) -> Unit) {
    val M = dev.autom8.messaging.Mail
    val scope = rememberCoroutineScope()
    val saved = remember { M.account(app) }
    var address by remember { mutableStateOf(saved?.address.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var hasPassword by remember { mutableStateOf(app.secrets.getOrNull(M.PASSWORD) != null) }
    var name by remember { mutableStateOf(saved?.name.orEmpty()) }
    var servers by remember { mutableStateOf(false) }
    var imap by remember { mutableStateOf(saved?.let { "${it.imapHost}:${it.imapPort}" }.orEmpty()) }
    var smtp by remember { mutableStateOf(saved?.let { "${it.smtpHost}:${it.smtpPort}" }.orEmpty()) }
    var user by remember { mutableStateOf(saved?.user?.takeIf { it != saved.address }.orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    fun build(): dev.autom8.messaging.Mail.Account { val p = M.preset(address)
        fun hostPort(v: String, host: String, port: Int) = v.trim().takeIf { it.isNotEmpty() }?.let { it.substringBefore(':') to (it.substringAfter(':', "").toIntOrNull() ?: port) } ?: (host to port)
        val (ih, ip) = hostPort(imap, p.imapHost, p.imapPort); val (sh, sp) = hostPort(smtp, p.smtpHost, p.smtpPort)
        return p.copy(user = user.trim().ifBlank { address.trim() }, imapHost = ih, imapPort = ip, smtpHost = sh, smtpPort = sp, name = name.trim()) }
    Page(modifier) {
        Text("Connect your own email account and automations can read, search and send email (email.list, email.read, email.send, and the “New email” trigger). It talks to your provider directly from this phone; nothing goes anywhere else.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(address, { address = it.trim(); if (!servers) { imap = ""; smtp = "" } }, Modifier.fillMaxWidth(), label = { Text("Email address") }, singleLine = true)
        val pwHidden = rememberHidden()
        OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text(if (hasPassword) "Replace the password" else "Password (usually an app password)") }, singleLine = true,
            visualTransformation = pwHidden.mask, trailingIcon = { Eye(pwHidden) }, supportingText = if ('@' in address) ({ Text(M.hint(address)) }) else null)
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Your name, as people should see it (optional)") }, singleLine = true)
        TextButton(onClick = { servers = !servers; if (servers && '@' in address) { val p = M.preset(address); if (imap.isBlank()) imap = "${p.imapHost}:${p.imapPort}"; if (smtp.isBlank()) smtp = "${p.smtpHost}:${p.smtpPort}" } }) { Text(if (servers) "Hide server settings" else "Server settings (filled in for you)") }
        if (servers) {
            OutlinedTextField(imap, { imap = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Incoming (IMAP) server:port") }, singleLine = true)
            OutlinedTextField(smtp, { smtp = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Outgoing (SMTP) server:port") }, singleLine = true)
            OutlinedTextField(user, { user = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Sign-in name, if it isn't your address") }, singleLine = true)
        }
        Button(enabled = !busy && '@' in address && (hasPassword || password.isNotBlank()), onClick = {
            busy = true; status = "Signing in…"
            scope.launch { val r = withContext(Dispatchers.IO) { runCatching { M.save(app, build(), password.takeIf { it.isNotBlank() }); M.test(app) }.getOrElse { it.message ?: "That didn't work." } }
                status = r; busy = false; if (password.isNotBlank()) { password = ""; hasPassword = true } }
        }, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "Signing in…" else "Save and test") }
        status?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = if (it.startsWith("Working")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error) }
        if (saved != null || hasPassword) {
            Text("New mail is only looked for while something is waiting on it (an automation with the “New email” trigger), every ${M.every(app)} minutes. Otherwise Autom8 never connects by itself." + (M.lastError(app)?.let { "\nLast problem: $it" } ?: ""), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = { M.remove(app); address = ""; hasPassword = false; status = null; onMessage("Email disconnected and the password deleted.") }) { Text("Disconnect this account", color = MaterialTheme.colorScheme.error) }
        }
    }
}

// ---------------------------------------------------------------- Developer tools

@Composable private fun DeveloperTools(modifier: Modifier, app: Autom8App, onMessage: (String) -> Unit) {
    var revision by remember { mutableIntStateOf(0) }
    var secretsDialog by remember { mutableStateOf(false) }
    var document by remember { mutableStateOf<Pair<String, String>?>(null) }
    var moduleName by remember { mutableStateOf("") }
    var aliases by remember { mutableStateOf(false) }
    var templates by remember { mutableStateOf(false) }
    var example by remember { mutableStateOf<String?>(null) }
    @Suppress("UNUSED_VARIABLE") val observed = revision
    Page(modifier) {
        Text("Building blocks for advanced automations. Everything here is available to Lua scripts and blocks.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SectionHeader("Credentials")
        RowGroup { ListRow("Secrets", "${app.secrets.names().size} stored · encrypted with Android Keystore", Icons.Outlined.Key, Accent.Data, onClick = { secretsDialog = true }) }
        SectionHeader("HTTP endpoints", action = "Add", onAction = { templates = true })
        val endpoints = app.db.documents("profiles")
        if (endpoints.isEmpty()) Text("Save a URL, method and secret once, then call it with http.request({endpoint = endpoints.Name}).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else RowGroup { endpoints.entries.forEachIndexed { i, (n, s) -> if (i > 0) RowDivider(); ListRow(n, "endpoints.$n", Icons.Outlined.Link, Accent.Web, onClick = { document = "profiles" to s }) } }
        SectionHeader("Lua modules", action = "Add", onAction = { moduleName = "helpers"; document = "modules" to "local M = {}\n\nfunction M.greet(name)\n  return \"Hello, \" .. name\nend\n\nreturn M\n" })
        val modules = app.db.values("modules")
        if (modules.isEmpty()) Text("Share functions between automations. Save a module, then use local m = require(\"name\").", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else RowGroup { modules.entries.forEachIndexed { i, (n, s) -> if (i > 0) RowDivider(); ListRow(n, "require(\"$n\")", Icons.Outlined.DataObject, Accent.Lua, onClick = { moduleName = n; document = "modules" to s.toString() }) } }
        SectionHeader("App aliases", action = "Add", onAction = { aliases = true })
        val aliasMap = (app.db.get("settings", "appAliases") as? Map<*, *>).orEmpty()
        if (aliasMap.isEmpty()) Text("Give an installed app a short name, such as apps.WorkChat.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else RowGroup { aliasMap.entries.forEachIndexed { i, (k, v) -> if (i > 0) RowDivider(); ListRow("apps.$k", v.toString(), Icons.Outlined.Apps, Accent.Device, trailing = { IconButton(onClick = { app.db.set("settings", "appAliases", aliasMap.filterKeys { it != k }.entries.associate { it.key.toString() to it.value.toString() }); app.refreshRegistry(); revision++ }) { Icon(Icons.Outlined.Delete, "Delete alias $k") } }) } }
        SectionHeader("Extensions", action = "Add", onAction = { document = "extensions" to """{"schema":1,"sdk":1,"name":"MyTools","values":[{"name":"Ready","id":"ready","description":"Ready state"}]}""" })
        val extensions = app.db.documents("extensions")
        if (extensions.isEmpty()) Text("Declarative extensions add named values to the SDK. They can't run code.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else RowGroup { extensions.entries.forEachIndexed { i, (n, s) -> if (i > 0) RowDivider(); ListRow(n, "Declarative extension", Icons.Outlined.Extension, Accent.Logic, onClick = { document = "extensions" to s }) } }
    }
    if (templates) EditSheet("Add an HTTP endpoint", { templates = false }, Icons.Outlined.Link, Accent.Web, "Start from a template") {
        Text("Save a URL once and call it from any automation with http.request({endpoint = endpoints.Name}).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        RowGroup { EndpointTemplates.forEachIndexed { i, t -> if (i > 0) RowDivider(); ListRow(t.title, t.description, t.icon, Accent.Web, onClick = { templates = false; example = t.example; document = "profiles" to t.json }) } }
    }
    if (secretsDialog) SecretsDialog(app, { secretsDialog = false }) { revision++ }
    if (aliases) AliasDialog(app, { aliases = false }) { revision++ }
    document?.takeIf { it.first == "modules" }?.let { (_, initial) ->
        ModuleEditor(app, moduleName, initial, isNew = app.db.values("modules")[moduleName] == null, onDismiss = { document = null }) { revision++; document = null; onMessage("Module saved") }
    }
    document?.takeIf { it.first != "modules" }?.let { (kind, initial) ->
        var value by remember(kind, initial) { mutableStateOf(initial) }
        var name by remember(kind) { mutableStateOf(moduleName) }
        var error by remember { mutableStateOf<String?>(null) }
        AppDialog(onDismissRequest = { document = null }, title = { Text(when (kind) { "modules" -> "Lua module"; "profiles" -> "HTTP endpoint"; else -> "Extension" }) }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (kind == "modules") OutlinedTextField(name, { name = it }, label = { Text("Module name") }, singleLine = true)
                if (kind == "profiles") example?.let { Text("Use it like this:", style = MaterialTheme.typography.labelLarge); CodeBox(it) }
                OutlinedTextField(value, { value = it }, modifier = Modifier.fillMaxWidth().heightIn(min = 200.dp, max = 370.dp), textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = androidx.compose.ui.unit.TextUnit(12f, androidx.compose.ui.unit.TextUnitType.Sp)), label = { Text(if (kind == "modules") "Lua source" else "JSON definition") })
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }, confirmButton = {
            TextButton(onClick = {
                try {
                    when (kind) {
                        "profiles" -> { val o = Profiles.validate(value); app.db.document("profiles", o.getString("name"), value) }
                        "extensions" -> { val o = Profiles.validateExtension(value); app.db.document("extensions", o.getString("name"), value) }
                        "modules" -> { require(name.matches(Regex("[A-Za-z_][A-Za-z0-9_.-]{0,79}"))) { "Use letters, numbers, dots, dashes or underscores" }; require(LuaEngine(app, app.db, app.registry, app.secrets).syntax(value) == null) { "Module contains a Lua syntax error" }; app.db.set("modules", name, value) }
                    }
                    app.refreshRegistry(); revision++; document = null; onMessage("Saved")
                } catch (e: Exception) { error = e.message ?: "Invalid definition" }
            }) { Text("Validate & save") }
        }, dismissButton = { TextButton(onClick = { document = null }) { Text("Cancel") } })
    }
}

@Composable private fun SecretsDialog(app: Autom8App, onDismiss: () -> Unit, onChanged: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var value by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var names by remember { mutableStateOf(app.secrets.names()) }
    AppDialog(onDismissRequest = onDismiss, title = { Text("Secrets") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Read with secrets.get(\"name\") after granting the automation Secrets access. Values never appear in exports or logs.", style = MaterialTheme.typography.bodySmall)
            names.forEach { n -> Row(verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Outlined.Key, null, Modifier.size(18.dp)); Text(n, Modifier.weight(1f).padding(start = 8.dp), fontFamily = FontFamily.Monospace); IconButton(onClick = { app.secrets.delete(n); names = app.secrets.names(); onChanged() }) { Icon(Icons.Outlined.Delete, "Delete $n") } } }
            OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.padding(top = 8.dp))
            val pwHidden = rememberHidden()
            OutlinedTextField(value, { value = it }, label = { Text("Secret value") }, visualTransformation = pwHidden.mask, trailingIcon = { Eye(pwHidden) }, singleLine = true)
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = { TextButton(onClick = { try { app.secrets.put(name, value); value = ""; name = ""; names = app.secrets.names(); onChanged() } catch (e: Exception) { error = e.message ?: "Could not encrypt secret" } }) { Text("Save encrypted") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } })
}

@Composable private fun AliasDialog(app: Autom8App, onDismiss: () -> Unit, onChanged: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var target by remember { mutableStateOf<Symbol?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    AppDialog(onDismissRequest = onDismiss, title = { Text("App alias") }, text = {
        Column {
            OutlinedTextField(name, { name = it }, label = { Text("Alias, e.g. WorkChat") }, singleLine = true)
            OutlinedTextField(query, { query = it }, label = { Text("Search installed apps") }, singleLine = true, modifier = Modifier.padding(top = 6.dp))
            Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
                app.registry.symbols().filter { it.path.startsWith("apps.") && it.available && (it.path.contains(query, true) || it.description.contains(query, true)) }.distinctBy { it.canonical }.take(60).forEach { s ->
                    Row(Modifier.fillMaxWidth().clickable { target = s }, verticalAlignment = Alignment.CenterVertically) { RadioButton(target == s, { target = s }); AppIcon(app, s.canonical, 24); Text(s.description, Modifier.padding(start = 8.dp)) }
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = {
        TextButton(onClick = {
            try {
                require(name.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,63}"))) { "Use a valid Lua identifier" }
                require(app.registry.symbols().none { it.path == "apps.$name" }) { "That name is already registered" }
                val t = requireNotNull(target) { "Select an installed app" }
                val existing = (app.db.get("settings", "appAliases") as? Map<*, *>).orEmpty().entries.associate { it.key.toString() to it.value.toString() }
                app.db.set("settings", "appAliases", existing + (name to t.canonical)); app.refreshRegistry(); onChanged(); onDismiss()
            } catch (e: Exception) { error = e.message }
        }) { Text("Add alias") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

internal data class EndpointTemplate(val title: String, val description: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, private val raw: String, val example: String) {
    /** The templates are written as raw strings with \\n markers; this is the real JSON. */
    val json: String get() = raw.replace("\\n", "\n")
}
internal val EndpointTemplates = listOf(
    EndpointTemplate("Weather forecast", "Open-Meteo, free, no key. Edit the latitude and longitude.", Icons.Outlined.WbSunny,
        """{\n  "schema": 1,\n  "name": "Weather",\n  "url": "https://api.open-meteo.com/v1/forecast?latitude=51.51&longitude=-0.13&current=temperature_2m,precipitation,weather_code",\n  "method": "GET",\n  "description": "Current weather"\n}""",
        "local r = http.request({endpoint = endpoints.Weather})\nlog.info(r.data.current.temperature_2m .. \"°C\")"),
    EndpointTemplate("Push notification (ntfy)", "Send a push to any device subscribed to your ntfy.sh topic.", Icons.Outlined.NotificationsActive,
        """{\n  "schema": 1,\n  "name": "Ntfy",\n  "url": "https://ntfy.sh/change-this-topic",\n  "method": "POST",\n  "description": "ntfy push"\n}""",
        "http.request({endpoint = endpoints.Ntfy, body = \"Charger connected\", contentType = http.ContentType.Text})"),
    EndpointTemplate("Discord webhook", "Post to a Discord channel. Paste the channel's webhook URL.", Icons.Outlined.Forum,
        """{\n  "schema": 1,\n  "name": "DiscordWebhook",\n  "url": "https://discord.com/api/webhooks/ID/TOKEN",\n  "method": "POST",\n  "description": "Discord channel webhook"\n}""",
        "http.request({endpoint = endpoints.DiscordWebhook, body = {content = \"Hello from Autom8\"}, contentType = http.ContentType.JSON})"),
    EndpointTemplate("Slack webhook", "Post to a Slack channel with an incoming-webhook URL.", Icons.Outlined.Tag,
        """{\n  "schema": 1,\n  "name": "SlackWebhook",\n  "url": "https://hooks.slack.com/services/T000/B000/XXXX",\n  "method": "POST",\n  "description": "Slack incoming webhook"\n}""",
        "http.request({endpoint = endpoints.SlackWebhook, body = {text = \"Hello from Autom8\"}, contentType = http.ContentType.JSON})"),
    EndpointTemplate("Home Assistant", "Call a Home Assistant service. Save a long-lived token as the secret home_assistant.", Icons.Outlined.Home,
        """{\n  "schema": 1,\n  "name": "HomeAssistant",\n  "url": "https://your-home.example.com/api/services/light/toggle",\n  "method": "POST",\n  "secret": "home_assistant",\n  "description": "Toggle a light"\n}""",
        "http.request({endpoint = endpoints.HomeAssistant, body = {entity_id = \"light.living_room\"}, contentType = http.ContentType.JSON})"),
    EndpointTemplate("Pushover", "Push notifications through Pushover. Save your app token as the secret pushover_token.", Icons.Outlined.PhoneAndroid,
        """{\n  "schema": 1,\n  "name": "Pushover",\n  "url": "https://api.pushover.net/1/messages.json",\n  "method": "POST",\n  "description": "Pushover message"\n}""",
        "http.request({endpoint = endpoints.Pushover, contentType = http.ContentType.Form,\n  body = {token = secrets.get(\"pushover_token\"), user = \"YOUR_USER_KEY\", message = \"Hi\"}})"),
    EndpointTemplate("GitHub API", "Read from the GitHub API. Save a token as the secret github_token.", Icons.Outlined.Code,
        """{\n  "schema": 1,\n  "name": "GitHub",\n  "url": "https://api.github.com/user",\n  "method": "GET",\n  "secret": "github_token",\n  "headers": {"Accept": "application/vnd.github+json"},\n  "description": "GitHub user"\n}""",
        "local r = http.request({endpoint = endpoints.GitHub})\nlog.info(r.data.login)"),
    EndpointTemplate("Echo test (httpbin)", "Sends your request back so you can see what was sent.", Icons.Outlined.BugReport,
        """{\n  "schema": 1,\n  "name": "Echo",\n  "url": "https://httpbin.org/anything",\n  "method": "POST",\n  "description": "Echoes the request"\n}""",
        "local r = http.request({endpoint = endpoints.Echo, body = {hello = \"world\"}, contentType = http.ContentType.JSON})\nlog.info(r.data)"),
)

/** Lua modules get the same editor as automations: highlighting, completion, smart Enter, format and the key bar. */
@Composable private fun ModuleEditor(app: Autom8App, initialName: String, initialSource: String, isNew: Boolean, onDismiss: () -> Unit, onSaved: () -> Unit) {
    var name by remember { mutableStateOf(initialName) }
    var source by remember { mutableStateOf(initialSource) }
    var deleting by remember { mutableStateOf(false) }
    EditorDialog(if (isNew) "New Lua module" else name, onDismiss, applyLabel = "Validate & save", icon = Icons.Outlined.DataObject, color = Accent.Lua, subtitle = "Lua module",
        secondary = if (isNew) null else ({ TextButton(onClick = { deleting = true }) { Text("Delete", color = MaterialTheme.colorScheme.error) } }),
        onApply = {
            require(name.matches(Regex("[A-Za-z_][A-Za-z0-9_.-]{0,79}"))) { "Name: letters, numbers, dots, dashes or underscores" }
            LuaEngine(app, app.db, app.registry, app.secrets).syntax(source)?.let { error("Lua error: ${dev.autom8.runtime.friendlyError(it)}") }
            if (name != initialName && !isNew) app.db.removeValue("modules", initialName)
            app.db.set("modules", name, source); app.refreshRegistry(); onSaved()
        }) {
        OutlinedTextField(name, { name = it }, label = { Text("Module name") }, singleLine = true, modifier = Modifier.fillMaxWidth(), textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace))
        LuaCodeField(app, source, { source = it }, height = 380.dp)
        Text("Return a table of functions at the end. Modules run in the same sandbox as automations and can call the SDK.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (deleting) ConfirmDialog("Delete $initialName?", "Automations that require(\"$initialName\") will fail until you change them.", "Delete", onDismiss = { deleting = false }) { app.db.removeValue("modules", initialName); deleting = false; onSaved() }
}

/** Status and download of Google's on-device Gemini Nano (via Android AICore). */
@Composable private fun GeminiNanoCard(app: Autom8App, onMessage: (String) -> Unit) {
    var state by remember { mutableStateOf<GeminiNano.State?>(null) }
    var progress by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        state = withContext(Dispatchers.IO) { runCatching { GeminiNano.state() }.getOrDefault(GeminiNano.State.Unavailable) }
        app.db.set("settings", "geminiNano", state!!.name); app.refreshRegistry()
    }
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Gemini Nano", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                StatusPill(state?.label ?: "Checking…", when (state) { GeminiNano.State.Available -> runColor("succeeded"); GeminiNano.State.Unavailable -> MaterialTheme.colorScheme.onSurfaceVariant; else -> Accent.Trigger })
            }
            Text("Google's on-device model, built into supported phones through Android AICore. Private and offline; use it as ai.profiles.GeminiNano. It can also look at an image. Some phones only allow it while Autom8 is on screen.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 6.dp))
            if (state == GeminiNano.State.Downloadable || state == GeminiNano.State.Downloading) FilledTonalButton(enabled = progress == null, onClick = {
                progress = "Starting…"
                scope.launch {
                    try {
                        GeminiNano.download().collect { s ->
                            progress = when (s) { is com.google.mlkit.genai.common.DownloadStatus.DownloadProgress -> "${s.totalBytesDownloaded / 1_000_000} MB downloaded"; is com.google.mlkit.genai.common.DownloadStatus.DownloadFailed -> throw s.e; else -> progress }
                            if (s is com.google.mlkit.genai.common.DownloadStatus.DownloadCompleted) { state = GeminiNano.State.Available; app.db.set("settings", "geminiNano", state!!.name); app.refreshRegistry() }
                        }
                    } catch (e: Exception) { onMessage(e.message ?: "Gemini Nano download failed") }
                    progress = null
                }
            }) { Icon(Icons.Outlined.Download, null); Spacer(Modifier.width(6.dp)); Text(progress ?: "Download through Android") }
        }
    }
}


// ---------------------------------------------------------------- Cloud voices, places

@Composable private fun ElevenLabsSettings(app: Autom8App, onMessage: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var key by remember { mutableStateOf("") }
    var hasKey by remember { mutableStateOf(dev.autom8.speech.ElevenLabs.key(app) != null) }
    var voices by remember { mutableStateOf<List<Triple<String, String, String>>>(emptyList()) }
    var voice by remember { mutableStateOf(dev.autom8.speech.ElevenLabs.voice(app)) }
    var model by remember { mutableStateOf(dev.autom8.speech.ElevenLabs.model(app)) }
    var busy by remember { mutableStateOf(false) }
    fun load() { scope.launch { busy = true; runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { dev.autom8.speech.ElevenLabs.voices(app) } }.onSuccess { voices = it }.onFailure { onMessage(it.message ?: "Couldn't load ElevenLabs voices") }; busy = false } }
    LaunchedEffect(hasKey) { if (hasKey) load() }
    RowGroup {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("ElevenLabs", style = MaterialTheme.typography.titleSmall)
            if (!hasKey) {
                Text("Paste your API key from elevenlabs.io → Profile → API keys. It's stored encrypted on the phone.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val pwHidden = rememberHidden()
                OutlinedTextField(key, { key = it.trim() }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("API key") }, visualTransformation = pwHidden.mask, trailingIcon = { Eye(pwHidden) })
                Button(enabled = key.length > 10, onClick = { dev.autom8.speech.ElevenLabs.setKey(app, key); key = ""; hasKey = true }) { Text("Save key") }
            } else {
                if (voices.isNotEmpty()) Choice("Voice", voice, voices.map { (id, name, cat) -> id to (name + if (cat.isNotBlank()) " · $cat" else "") }) { id ->
                    voice = id; app.db.set("settings", "elevenlabs.voice", id); app.db.set("settings", "elevenlabs.voiceName", voices.firstOrNull { it.first == id }?.second)
                } else Text(if (busy) "Loading your voices…" else "Using ${dev.autom8.speech.ElevenLabs.voiceName(app)}", style = MaterialTheme.typography.bodyMedium)
                Choice("Model", model, dev.autom8.speech.ElevenLabs.Models.toList()) { model = it; app.db.set("settings", "elevenlabs.model", it) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = !busy, onClick = { scope.launch { busy = true
                        runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            val r = dev.autom8.speech.SpeechBackend.synthesize(app, "Hi! This is how I sound now.", "elevenlabs", voice)
                            dev.autom8.speech.SpeechBackend.play(app, r.getValue("artifact").toString()) } }.onFailure { onMessage(it.message ?: "ElevenLabs failed") }
                        busy = false } }) { Icon(Icons.Outlined.PlayArrow, null); Spacer(Modifier.width(6.dp)); Text("Try it") }
                    TextButton(onClick = { dev.autom8.speech.ElevenLabs.setKey(app, null); hasKey = false; voices = emptyList() }) { Text("Remove key") }
                }
                Text("Use it from automations with tts.speak and engine = tts.Engine.ElevenLabs. If it fails (no credits or connection) the phone's own voice is used.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}


@Composable private fun PlacesSettings(app: Autom8App) {
    var places by remember { mutableStateOf(dev.autom8.runtime.Places.all(app)) }
    var naming by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf<String?>(null) }
    SectionHeader("Places")
    RowGroup {
        places.forEachIndexed { i, p ->
            if (i > 0) RowDivider()
            ListRow(p.name, "%.4f, %.4f · %d m".format(p.lat, p.lon, p.radius.toInt()), Icons.Outlined.Place,
                trailing = { IconButton(onClick = { dev.autom8.runtime.Places.delete(app, p.name); places = dev.autom8.runtime.Places.all(app) }) { Icon(Icons.Outlined.Delete, "Delete") } })
        }
        if (places.isNotEmpty()) RowDivider()
        ListRow("Save where I am now", "For automations that start when you arrive or leave", Icons.Outlined.AddLocationAlt, onClick = { naming = true; name = "" })
    }
    msg?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)) }
    if (naming) AppDialog(onDismissRequest = { naming = false }, icon = { Icon(Icons.Outlined.Place, null) }, title = { Text("Name this place") },
        text = { OutlinedTextField(name, { name = it.take(40) }, singleLine = true) },
        confirmButton = { Button(enabled = name.isNotBlank(), onClick = { val n = name; naming = false; msg = "Finding where you are…"
            Thread { val r = dev.autom8.runtime.Places.saveHere(app, n); msg = r; places = dev.autom8.runtime.Places.all(app) }.start() }) { Text("Save") } },
        dismissButton = { TextButton(onClick = { naming = false }) { Text("Cancel") } })
}
