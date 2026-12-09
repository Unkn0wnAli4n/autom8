@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.autom8.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import dev.autom8.data.Automation
import dev.autom8.data.UserAddon
import dev.autom8.data.UserAddons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The access one of an add-on's scripts needs to do its job (its code counts as a script too). */
private fun grantsFor(app: Autom8App, x: Automation): Set<String> = requiredGrants(app.registry, x.source, x.trigger)
/** Everything the add-on needs when it is switched on. */
private fun needs(app: Autom8App, a: UserAddon): Set<String> = (listOfNotNull(UserAddons.library(app.db, a)) + a.automations.mapNotNull { app.db.automation(it) }).flatMap { grantsFor(app, it) }.toSet() + a.access
private fun number(v: Any?): String = (v as? Number)?.toDouble()?.let { if (it == Math.floor(it) && Math.abs(it) < 1e15) it.toLong().toString() else it.toString() } ?: v?.toString().orEmpty()

/** Bumped whenever an add-on is added or removed from outside this screen, so the list redraws. */
internal val addonChanges = mutableIntStateOf(0)

/**
 * Installed add-ons: the list with a switch each, importing one, and each add-on's page (its settings, what it does,
 * export, remove). Add-ons are made outside the app; here they are only installed and used.
 */
@Composable internal fun UserAddonsSection(app: Autom8App, onMessage: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    val addons = remember(tick, addonChanges.intValue) { UserAddons.all(app.db) }
    var open by remember { mutableStateOf<String?>(null) }
    var turningOn by remember { mutableStateOf<UserAddon?>(null) }
    // The picked file goes through the same "add this?" question as a file opened from another app.
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) dev.autom8.MainActivity.opened.value = uri }
    fun switch(a: UserAddon, on: Boolean) {
        if (on) UserAddons.missing(app.db, a).let { if (it.isNotEmpty()) { onMessage("${a.name} needs ${it.joinToString(" and ")}. Install and switch on ${if (it.size == 1) "that add-on" else "those add-ons"} first."); return } }
        if (on && needs(app, a).isNotEmpty()) { turningOn = a; return }
        app.refreshRegistry(); UserAddons.setOn(app, a, on) { grantsFor(app, it) }; tick++; addonChanges.intValue++
    }
    SectionHeader("Installed", action = "Import", onAction = { import.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) })
    if (addons.isEmpty()) Text("None yet. An add-on is a feature of its own: switch it on and it works, with its own settings and nothing to wire up. Import one from a file, or tap an add-on file you downloaded.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 10.dp))
    else RowGroup(Modifier.padding(bottom = 10.dp)) {
        addons.forEachIndexed { i, a ->
            if (i > 0) RowDivider()
            ListRow(a.name, (if (UserAddons.library(app.db, a) == null) "Its code was deleted" else if (a.on) a.description.ifBlank { "On" } else "Off" + if (a.description.isBlank()) "" else " · ${a.description}").take(90),
                Icons.Outlined.Extension, if (a.on) Accent.Lua else MaterialTheme.colorScheme.onSurfaceVariant, onClick = { open = a.id }, trailing = { Switch(a.on, { switch(a, it) }) })
        }
    }
    open?.let { id -> remember(id, tick, addonChanges.intValue) { UserAddons.get(app.db, id) } }?.let { a ->
        AddonSheet(app, a, onDismiss = { open = null }, onChanged = { tick++ }, onSwitch = { switch(a, it) }, onMessage = onMessage, onDeleted = { open = null; tick++ })
    }
    turningOn?.let { a ->
        val access = needs(app, a).map { AccessNames[it] ?: it }.sorted()
        ConfirmDialog("Turn on ${a.name}?", "It will be allowed to use:\n\n" + access.joinToString("\n") { "•  $it" } + (if (a.imported) "\n\nSomeone else wrote this add-on. Only turn it on if you trust where it came from." else ""),
            "Allow and turn on", destructive = false, onDismiss = { turningOn = null }) { turningOn = null; app.refreshRegistry(); UserAddons.setOn(app, a, true) { grantsFor(app, it) }; tick++; addonChanges.intValue++; onMessage("${a.name} is on") }
    }
}

@Composable private fun AddonSheet(app: Autom8App, a: UserAddon, onDismiss: () -> Unit, onChanged: () -> Unit, onSwitch: (Boolean) -> Unit, onMessage: (String) -> Unit, onDeleted: () -> Unit) {
    val scope = rememberCoroutineScope()
    var deleting by remember { mutableStateOf(false) }
    val lib = UserAddons.library(app.db, a)
    val functions = remember(lib?.source) { lib?.let { UserAddons.functions(it.source) }.orEmpty() }
    val scripts = a.automations.mapNotNull { app.db.automation(it) }
    val assets = a.assets.mapNotNull { id -> runCatching { app.assets.get(id) }.getOrNull() }
    /** Settings take effect at once: the add-on's start function runs again. */
    fun applied() { if (a.on) lib?.let { UserAddons.call(app, a, "start", grantsFor(app, it) + a.access) } }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) scope.launch {
            runCatching { withContext(Dispatchers.IO) { app.contentResolver.openOutputStream(uri)!!.use { UserAddons.write(app, a, it, dev.autom8.BuildConfig.VERSION_NAME) } } }
                .onSuccess { onMessage("Exported ${a.name}") }.onFailure { onMessage(it.message ?: "Export failed") }
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(Icons.Outlined.Extension, if (a.on) Accent.Lua else MaterialTheme.colorScheme.onSurfaceVariant, 44); Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(a.name, style = MaterialTheme.typography.titleLarge)
                    Text(listOfNotNull("v${a.version}", a.author.takeIf { it.isNotBlank() }?.let { "by $it" }).joinToString("  ·  "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(a.on, onSwitch, enabled = lib != null)
            }
            if (a.description.isNotBlank()) Text(a.description, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp))
            if (!a.on) Callout("An add-on is code someone else wrote. It asks for the access it needs when you switch it on; only allow it if you trust where it came from.", Modifier.padding(top = 12.dp), icon = Icons.Outlined.Shield, color = Accent.Trigger)
            if (lib == null) Text("The code for this add-on was deleted, so it can't run. Remove it, or import it again.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 12.dp))
            if (a.on && a.pages.isNotEmpty()) Button(onClick = { onDismiss(); AddonNav.open(app, a.id, a.pages.first().id) }, modifier = Modifier.padding(top = 14.dp)) { Icon(Icons.Outlined.OpenInNew, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Open") }
            else if (a.on && functions.any { it.name == "open" }) Button(onClick = { lib?.let { UserAddons.call(app, a, "open", grantsFor(app, it) + a.access) } }, modifier = Modifier.padding(top = 14.dp)) { Icon(Icons.Outlined.OpenInNew, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Open") }

            // What the person using it can change.
            if (a.settings.isNotEmpty()) SectionHeader("Settings")
            val values = remember(a) { UserAddons.values(app.db, a) }
            a.settings.forEach { s -> key(a.id, s.key) {
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (s.type == "switch") {
                        var on by remember { mutableStateOf(values[s.key] == true) }
                        Text(s.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        Switch(on, { on = it; UserAddons.setValue(app.db, a, s.key, it); applied() })
                    } else if (s.type == "secret") {
                        // Never shown again once saved: only whether there is one.
                        var text by remember { mutableStateOf("") }
                        var has by remember { mutableStateOf(UserAddons.hasSecret(app.secrets, a, s.key)) }
                        OutlinedTextField(text, { text = it.take(4000) }, label = { Text(if (has) "${s.label} (saved; type to replace)" else s.label) }, singleLine = true, modifier = Modifier.weight(1f),
                            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                            trailingIcon = if (text.isNotBlank()) ({ IconButton(onClick = { UserAddons.setSecret(app.secrets, a, s.key, text.trim()); text = ""; has = true; applied() }) { Icon(Icons.Outlined.Check, "Save ${s.label}") } })
                                else if (has) ({ IconButton(onClick = { UserAddons.setSecret(app.secrets, a, s.key, ""); has = false; applied() }) { Icon(Icons.Outlined.DeleteOutline, "Forget ${s.label}") } }) else null)
                    } else {
                        var text by remember { mutableStateOf(if (s.type == "number") number(values[s.key]) else values[s.key]?.toString().orEmpty()) }
                        var saved by remember { mutableStateOf(text) }
                        OutlinedTextField(text, { text = it.take(500) }, label = { Text(s.label) }, singleLine = true, modifier = Modifier.weight(1f),
                            keyboardOptions = if (s.type == "number") KeyboardOptions(keyboardType = KeyboardType.Decimal) else KeyboardOptions.Default,
                            isError = s.type == "number" && text.isNotBlank() && text.trim().toDoubleOrNull() == null,
                            trailingIcon = if (text != saved && (s.type != "number" || text.trim().toDoubleOrNull() != null)) ({ IconButton(onClick = { UserAddons.setValue(app.db, a, s.key, text.trim()); saved = text; applied() }) { Icon(Icons.Outlined.Check, "Save ${s.label}") } }) else null)
                    }
                }
            } }

            // What it does without being asked.
            if (scripts.isNotEmpty()) {
                SectionHeader("Does by itself")
                RowGroup { scripts.forEachIndexed { i, x ->
                    if (i > 0) RowDivider()
                    val info = triggerInfo(x.trigger)
                    ListRow(x.name, info.label, info.icon, Accent.Trigger)
                } }
            }

            if (functions.isNotEmpty()) {
                SectionHeader("For your automations")
                RowGroup { functions.forEachIndexed { i, f ->
                    if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .6f))
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Text("${a.id}.${f.name}(${f.params.joinToString()})", style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
                        if (f.doc.isNotBlank()) Text(f.doc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                    }
                } }
                Text("Functions this add-on gives your scripts.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
            }
            if (assets.isNotEmpty()) { SectionHeader("Assets"); Text(assets.joinToString { it.name }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }

            Row(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { save.launch(UserAddons.fileName(a)) }, enabled = lib != null) { Icon(Icons.Outlined.IosShare, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Export") }
                OutlinedButton(onClick = { deleting = true }, colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text("Remove") }
            }
            Text("The exported file holds the code, what it does by itself, the settings list and copies of its assets. It never holds access grants, API keys, stored data or what you set.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        }
    }
    if (deleting) ConfirmDialog("Remove ${a.name}?",
        "Its code, what it does by itself and its settings go" + (if (a.imported && assets.isNotEmpty()) ", along with the ${assets.size} asset${if (assets.size == 1) "" else "s"} it brought" else "") + ". Automations of yours that call ${a.id}.… will stop with an error.",
        "Remove", onDismiss = { deleting = false }) { deleting = false; UserAddons.delete(app, a); addonChanges.intValue++; onMessage("${a.name} removed"); onDeleted() }
}

/** Asked before any file is added, whether it was picked in the app or opened with Autom8 from another app: says what it is and what the risk is. */
@Composable internal fun OpenedFileDialog(app: Autom8App, uri: android.net.Uri, onDone: (message: String?, addon: Boolean, opened: String?) -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val peek by produceState<Result<UserAddons.Peek>?>(null, uri) { value = withContext(Dispatchers.IO) { runCatching { UserAddons.peek { app.contentResolver.openInputStream(uri) ?: error("That file couldn't be opened") } } } }
    val p = peek ?: return
    val info = p.getOrNull()
    if (info == null) { LaunchedEffect(uri) { onDone(p.exceptionOrNull()?.message ?: "That file isn't an Autom8 automation or add-on", false, null) }; return }
    AppDialog(onDismissRequest = { if (!busy) onDone(null, false, null) }, icon = { Icon(if (info.addon) Icons.Outlined.Extension else Icons.Outlined.FileOpen, null) },
        title = { Text(if (info.addon) "Add the ${info.title} add-on?" else "Import ${info.title}?") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (info.detail.isNotBlank()) Text(info.detail)
            Callout((if (info.addon) "An add-on is code someone else wrote." else "An automation is code someone else may have written.") + " Once you switch it on and allow access it can act on your phone: read notifications, send messages, control the screen. Only add files from people you trust.",
                icon = Icons.Outlined.Shield, color = MaterialTheme.colorScheme.error)
            Text(if (info.addon) "It arrives switched off, and asks for the access it needs when you switch it on." else "It arrives switched off and without access. Read what it does before you allow anything.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } },
        confirmButton = { Button(enabled = !busy, onClick = { busy = true; scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching {
                if (info.addon) app.contentResolver.openInputStream(uri)!!.use { UserAddons.install(app, it) }.summary to null
                else app.contentResolver.openInputStream(uri)!!.use { dev.autom8.data.AutomationPack.read(app.db, it) }.let { r -> r.summary to r.added.singleOrNull()?.takeIf { _ -> r.failed.isEmpty() }?.id }
            } }
            if (info.addon && result.isSuccess) addonChanges.intValue++
            onDone(result.getOrNull()?.first ?: result.exceptionOrNull()?.message ?: "That file couldn't be read", info.addon && result.isSuccess, result.getOrNull()?.second)
        } }) { Text(if (info.addon) "Add" else "Import") } },
        dismissButton = { OutlinedButton(enabled = !busy, onClick = { onDone(null, false, null) }) { Text("Cancel") } })
}
