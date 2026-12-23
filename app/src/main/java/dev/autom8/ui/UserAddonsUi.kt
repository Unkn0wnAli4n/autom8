@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.autom8.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
/** An add-on that comes with the app, shown in the same list and the same way as installed ones. on = null: nothing to switch (it is only a page). */
internal class BuiltInRow(val id: String, val title: String, val subtitle: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val tint: androidx.compose.ui.graphics.Color,
    val on: Boolean?, val onClick: () -> Unit, val onSwitch: ((Boolean) -> Unit)? = null, val onRemove: (() -> Unit)? = null, val below: (@Composable () -> Unit)? = null)

@Composable internal fun UserAddonsSection(app: Autom8App, onMessage: (String) -> Unit, builtIn: List<BuiltInRow> = emptyList()) {
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    val addons = remember(tick, addonChanges.intValue) { UserAddons.all(app.db) }
    var open by remember { mutableStateOf<String?>(null) }
    var turningOn by remember { mutableStateOf<UserAddon?>(null) }
    var limited by remember { mutableStateOf<Pair<UserAddon, String>?>(null) }
    // The picked file goes through the same "add this?" question as a file opened from another app.
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) dev.autom8.MainActivity.opened.value = uri }
    fun switch(a: UserAddon, on: Boolean, swap: Boolean = false) {
        if (on) UserAddons.missing(app.db, a).let { if (it.isNotEmpty()) { onMessage("${a.name} needs ${it.joinToString(" and ")}. Install and switch on ${if (it.size == 1) "that add-on" else "those add-ons"} first."); return } }
        // The free pick moves when it actually turns on (in setOn), so backing out of set-up changes nothing.
        if (on && !a.on && !swap) dev.autom8.billing.Plan.blocked(app, app.db, a)?.let { limited = a to it; return }
        if (on && Setup.offer(app, a)) return
        app.refreshRegistry()
        runCatching { UserAddons.setOn(app, a, on) { grantsFor(app, it) } }.onFailure { onMessage(it.message ?: "That didn't work") }
        tick++; addonChanges.intValue++
    }
    limited?.let { (a, why) ->
        val swap = dev.autom8.billing.Plan.daysLeft(app.db) == 0
        PlanDialog(app, why, onDismiss = { limited = null }, other = if (swap) "Use ${a.name} instead" else null,
            onOther = { limited = null; switch(a, true, swap = true) },
            onUnlocked = { limited = null; switch(a, true) }, onMessage = onMessage)
    }
    if (addons.isNotEmpty()) PlanCard(app, onMessage, Modifier.padding(top = 8.dp))
    SectionHeader("Installed")
    var removing by remember { mutableStateOf<Any?>(null) }
    // Add-ons that build on another installed one are listed under it, folded away until its count is tapped.
    val under: Map<String, List<UserAddon>> = remember(addons) {
        val byId = addons.associateBy { it.id }
        addons.mapNotNull { a -> UserAddons.parentOf(a, byId)?.let { it to a } }.groupBy({ it.first }, { it.second }).mapValues { (_, l) -> l.sortedBy { it.name.lowercase() } }
    }
    val tucked = remember(under) { under.values.flatten().map { it.id }.toSet() }
    var unfolded by remember { mutableStateOf(setOf<String>()) }
    // One list: what came with the app and what was installed, the ones switched on first.
    val rows: List<Any> = remember(addons, builtIn, tucked) {
        (builtIn + addons.filter { it.id !in tucked }).sortedWith(compareBy<Any>({ when (it) { is BuiltInRow -> if (it.on == null) 0 else if (it.on) 1 else 2; is UserAddon -> if (it.on) 1 else 2; else -> 3 } },
            { ((it as? BuiltInRow)?.title ?: (it as? UserAddon)?.name).orEmpty().lowercase() })) }
    if (rows.isEmpty()) Text("None yet. An add-on is a feature of its own: switch it on and it works, with its own settings and nothing to wire up. Import one from a file, or tap an add-on file you downloaded.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 10.dp))
    else {
        RowGroup(Modifier.padding(bottom = 6.dp)) {
            rows.forEachIndexed { i, row ->
                if (i > 0) RowDivider()
                when (row) {
                    is BuiltInRow -> {
                        ListRow(row.title, row.subtitle.take(90), row.icon, if (row.on != false) row.tint else MaterialTheme.colorScheme.onSurfaceVariant, onClick = row.onClick,
                            trailing = if (row.on != null && row.onSwitch != null) ({ Switch(row.on, row.onSwitch) }) else null, onLongClick = row.onRemove?.let { { removing = row } })
                        row.below?.invoke()
                    }
                    is UserAddon -> {
                        val kids = under[row.id].orEmpty(); val shown = row.id in unfolded
                        AddonRow(app, row, onOpen = { open = row.id }, onSwitch = { switch(row, it) }, onRemove = { removing = row }, folded = if (kids.isEmpty()) null else kids.size to shown,
                            onFold = { unfolded = if (shown) unfolded - row.id else unfolded + row.id })
                        if (shown) kids.forEach { k ->
                            RowDivider()
                            Row(Modifier.height(IntrinsicSize.Min)) {
                                Spacer(Modifier.width(34.dp))
                                Box(Modifier.width(2.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outlineVariant))
                                Box(Modifier.weight(1f)) { AddonRow(app, k, onOpen = { open = k.id }, onSwitch = { switch(k, it) }, onRemove = { removing = k }) }
                            }
                        }
                    }
                }
            }
        }
        Text("Hold an add-on to remove it.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, bottom = 10.dp))
    }
    when (val r = removing) {
        is BuiltInRow -> ConfirmDialog("Remove ${r.title}?", "It is switched off and leaves this list. What it has saved is kept, and you can put it back from the bottom of this page.",
            "Remove", onDismiss = { removing = null }) { removing = null; r.onRemove?.invoke(); onMessage("${r.title} removed") }
        is UserAddon -> ConfirmDialog("Remove ${r.name}?", "Its code, what it does by itself and its settings go. Automations of yours that call ${r.id}.… will stop with an error." +
            UserAddons.dependents(app.db, r.id).let { d -> if (d.isEmpty()) "" else "\n\n${d.joinToString(" and ") { it.name }} ${if (d.size == 1) "needs it and stops" else "need it and stop"} working too." },
            "Remove", onDismiss = { removing = null }) { removing = null; UserAddons.delete(app, r); tick++; addonChanges.intValue++; onMessage("${r.name} removed") }
        else -> {}
    }
    open?.let { id -> remember(id, tick, addonChanges.intValue) { UserAddons.get(app.db, id) } }?.let { a ->
        AddonSheet(app, a, onDismiss = { open = null }, onChanged = { tick++ }, onSwitch = { switch(a, it) }, onMessage = onMessage, onDeleted = { open = null; tick++ }, onOpen = { open = it })
    }
    turningOn?.let { a ->
        val access = needs(app, a).map { AccessNames[it] ?: it }.sorted()
        ConfirmDialog("Turn on ${a.name}?", "It will be allowed to use:\n\n" + access.joinToString("\n") { "•  $it" } + (if (a.imported) "\n\nSomeone else wrote this add-on. Only turn it on if you trust where it came from." else ""),
            "Allow and turn on", destructive = false, onDismiss = { turningOn = null }) { turningOn = null; app.refreshRegistry(); UserAddons.setOn(app, a, true) { grantsFor(app, it) }; tick++; addonChanges.intValue++; onMessage("${a.name} is on") }
    }
}

/** One installed add-on in the list. [folded]: how many add-ons are listed under it and whether they are showing. */
@Composable private fun AddonRow(app: Autom8App, a: UserAddon, onOpen: () -> Unit, onSwitch: (Boolean) -> Unit, onRemove: () -> Unit,
                                 folded: Pair<Int, Boolean>? = null, onFold: () -> Unit = {}) {
    val tags = remember(a) { runCatching { dev.autom8.data.AddonCategories.of(app.db, a) }.getOrDefault(emptyList()) }
    val waiting by produceState(false, a.id, a.on) { value = a.on && kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { dev.autom8.runtime.BatterySaver.waitingNow(app, a.id, true) }.getOrDefault(false) } }
    // Two add-ons with the same name: tell them apart by who made them (or their id).
    val shownName = remember(a) { if (UserAddons.all(app.db).count { it.name.trim().equals(a.name.trim(), true) } > 1) "${a.name} (${a.author.ifBlank { a.id }})" else a.name }
    ListRow(shownName, (if (UserAddons.library(app.db, a) == null) "Its code was deleted" else if (a.on && waiting) "Waiting for the charger: on, paused by the battery saver" else if (a.on) a.description.ifBlank { "On" } else "Off" + if (a.description.isBlank()) "" else " · ${a.description}").let { d -> if (d.length > 90) d.take(88).trimEnd() + "…" else d },
        if (hasIcon(a.icon)) icon(a.icon) else categoryIcon(tags.firstOrNull()), if (a.on) Accent.Lua else MaterialTheme.colorScheme.onSurfaceVariant, onClick = onOpen, onLongClick = onRemove,
        below = if (tags.isEmpty()) null else ({ FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { tags.forEach { c -> Tag(dev.autom8.data.AddonCategories.label(c)) } } }), trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                folded?.let { (count, shown) ->
                    TextButton(onFold, contentPadding = PaddingValues(horizontal = 8.dp), modifier = Modifier.semantics { contentDescription = if (shown) "Hide the $count add-ons that build on ${a.name}" else "Show the $count add-ons that build on ${a.name}" }) {
                        Text("$count", style = MaterialTheme.typography.labelLarge)
                        Icon(if (shown) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, Modifier.size(18.dp))
                    }
                }
                Switch(a.on, onSwitch)
            }
        })
}

@Composable private fun AddonSheet(app: Autom8App, a: UserAddon, onDismiss: () -> Unit, onChanged: () -> Unit, onSwitch: (Boolean) -> Unit, onMessage: (String) -> Unit, onDeleted: () -> Unit, onOpen: (String) -> Unit = {}) {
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
                IconBadge(icon(a.icon), if (a.on) Accent.Lua else MaterialTheme.colorScheme.onSurfaceVariant, 44); Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(a.name, style = MaterialTheme.typography.titleLarge)
                    Text(listOfNotNull("v${a.version}", a.author.takeIf { it.isNotBlank() }?.let { "by $it" }).joinToString("  ·  "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(a.on, onSwitch, enabled = lib != null)
            }
            if (a.description.isNotBlank()) Text(a.description, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 12.dp))
            if (a.howto.isNotBlank()) { SectionHeader("How to use"); Surface(shape = Rounded, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                Text(a.howto, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(14.dp)) } }
            if (!a.on) Callout("An add-on is code someone else wrote. It asks for the access it needs when you switch it on; only allow it if you trust where it came from.", Modifier.padding(top = 12.dp), icon = Icons.Outlined.Shield, color = Accent.Trigger)
            if (lib == null) Text("The code for this add-on was deleted, so it can't run. Remove it, or import it again.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 12.dp))
            if (a.on) {
                val todo = remember(a) { Setup.unfinished(app, a) }
                if (todo.isNotEmpty()) Surface(onClick = { onDismiss(); Setup.queue += Setup.Request(a.name, addon = a.id) }, shape = Rounded,
                    color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.WarningAmber, null, tint = MaterialTheme.colorScheme.onErrorContainer); Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Finish setting up", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onErrorContainer)
                            Text("Still needs: ${todo.joinToString { it.title }}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                        }
                        Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onErrorContainer)
                    }
                }
            }
            if (a.on && a.pages.isNotEmpty()) Button(onClick = { onDismiss(); AddonNav.open(app, a.id, a.pages.first().id) }, modifier = Modifier.padding(top = 14.dp)) { Icon(Icons.Outlined.OpenInNew, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Open") }
            else if (a.on && functions.any { it.name == "open" }) Button(onClick = { lib?.let { UserAddons.call(app, a, "open", grantsFor(app, it) + a.access) } }, modifier = Modifier.padding(top = 14.dp)) { Icon(Icons.Outlined.OpenInNew, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Open") }

            // How it fits with other add-ons: what it needs, and what builds on it.
            val needed = remember(a) { a.requires.map { id -> id to UserAddons.get(app.db, id) } }
            if (needed.isNotEmpty()) {
                SectionHeader("Needs")
                RowGroup { needed.forEachIndexed { i, (id, b) -> if (i > 0) RowDivider()
                    if (b != null) ListRow(b.name, if (b.on) "On" else "Off: switch it on first", icon(b.icon), if (b.on) Accent.Lua else MaterialTheme.colorScheme.onSurfaceVariant, onClick = { onOpen(b.id) })
                    else ListRow(id, "Not installed", Icons.Outlined.ExtensionOff, MaterialTheme.colorScheme.error) } }
            }
            val building = remember(a) { UserAddons.dependents(app.db, a.id) }
            if (building.isNotEmpty()) {
                SectionHeader("Add-ons that build on it")
                RowGroup { building.forEachIndexed { i, b -> if (i > 0) RowDivider()
                    ListRow(b.name, if (b.on) "On" else "Off", icon(b.icon), if (b.on) Accent.Lua else MaterialTheme.colorScheme.onSurfaceVariant, onClick = { onOpen(b.id) }) } }
                Text("They switch off with it, and back on when it does.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, top = 6.dp))
            }

            // What the person using it can change.
            if (a.settings.isNotEmpty()) SectionHeader("Settings")
            AddonSettingsGroups(app, a) { applied() }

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
            RecentUse(app, dev.autom8.runtime.PermissionUse.ownerOf("", a.id), null)
            if (assets.isNotEmpty()) { SectionHeader("Assets"); Text(assets.joinToString { it.name }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }

            Row(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { save.launch(UserAddons.fileName(a)) }, enabled = lib != null) { Icon(Icons.Outlined.IosShare, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Export") }
                OutlinedButton(enabled = lib != null, onClick = { runCatching { val out = java.io.ByteArrayOutputStream(); UserAddons.write(app, a, out, dev.autom8.BuildConfig.VERSION_NAME); dev.autom8.system.Library.sharing.value = dev.autom8.system.Library.Share(a.name, a.description, out.toByteArray(), true); onDismiss() }.onFailure { onMessage(it.message ?: "That add-on can't be shared") } }) { Text("Share") }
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
    // Themes and icon packs first: they hold no code, so they get their own, plainer question.
    val look by produceState<Result<dev.autom8.data.Looks.Peek?>?>(null, uri) { value = withContext(Dispatchers.IO) { runCatching { dev.autom8.data.Looks.peek(app) { app.contentResolver.openInputStream(uri) ?: error("That file couldn't be opened") } } } }
    val lp = look ?: return
    lp.getOrNull()?.let { LookFileDialog(app, uri, it, onDone); return }
    val scope = rememberCoroutineScope()
    var busy by remember(uri) { mutableStateOf(false) }
    val peek by produceState<Result<UserAddons.Peek>?>(null, uri) { value = withContext(Dispatchers.IO) { runCatching { UserAddons.peek(app.db, dev.autom8.system.Library.arrivingItem(uri), { dev.autom8.system.Library.origin(app, it) }) { app.contentResolver.openInputStream(uri) ?: error("That file couldn't be opened") } } } }
    val p = peek ?: return
    val info = p.getOrNull()
    if (info == null) { LaunchedEffect(uri) { onDone(p.exceptionOrNull().let { e -> if (e is SecurityException) "That file couldn't be opened" else e?.message } ?: "That file isn't an Autom8 automation or add-on", false, null) }; return }
    // Automations with the same name already here: replace one of them (keeps on/off, access, history and values) or add a copy.
    val matches = remember(info) { if (info.addon) emptyList() else dev.autom8.data.AutomationRefs.named(app.db, info.title) }
    var pick by remember(uri, matches) { mutableStateOf(matches.singleOrNull()?.id) }
    val same = matches.firstOrNull { it.id == pick }
    val replacing = same != null
    AppDialog(onDismissRequest = { if (!busy) onDone(null, false, null) }, icon = { Icon(if (info.addon) Icons.Outlined.Extension else Icons.Outlined.FileOpen, null) },
        title = { Text(when { !info.addon && same != null && replacing -> "Replace ${same.name}?"; !info.addon -> "Import ${info.title}?"; info.replaces?.same == true -> "Update ${info.title}?"; info.replaces != null -> "Replace ${info.replaces.name}?"; else -> "Add the ${info.title} add-on?" }) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (info.detail.isNotBlank()) Text(info.detail)
            if (matches.isNotEmpty()) Column {
                Text(if (matches.size == 1) "You already have “${matches[0].name}”." else "You already have ${matches.size} called “${matches[0].name}”. Pick the one to replace:",
                    style = MaterialTheme.typography.titleSmall)
                val thisYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
                fun day(t: Long) = java.text.SimpleDateFormat(if (java.util.Calendar.getInstance().apply { timeInMillis = t }.get(java.util.Calendar.YEAR) == thisYear) "d MMM" else "d MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date(t))
                val options = matches.map { m -> m.id as String? to (if (matches.size == 1) "Replace it: it stays ${if (m.enabled) "on" else "off"} and keeps its access, history and saved values"
                    else "Replace the one that's ${if (m.enabled) "on" else "off"}" + (if (m.group.isNotBlank()) ", in ${m.group}" else "") + ", changed ${day(m.updated)}") } +
                    (null to "Add it as a copy, called “${dev.autom8.data.AutomationRefs.free(app.db, info.title)}”")
                options.forEach { (v, label) ->
                    Row(Modifier.fillMaxWidth().clickable { pick = v }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(pick == v, { pick = v }); Text(label, style = MaterialTheme.typography.bodyMedium) } }
                if (matches.size > 1) Text("The one you replace keeps its access, history and saved values.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            info.replaces?.let { r ->
                if (r.same) Text("From version ${r.from} to ${r.to}.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else Callout("This isn't an update from where your ${r.name} came from: it's a different file using the same name, and it would take its place." +
                    (if (r.users.isNotEmpty()) " ${r.users.joinToString()} ${if (r.users.size == 1) "uses" else "use"} ${r.name}, so ${if (r.users.size == 1) "it" else "they"} would run this file's code with ${if (r.users.size == 1) "its" else "their"} access." else "") +
                    " Only continue if you trust where this file came from.", icon = Icons.Outlined.Warning, color = MaterialTheme.colorScheme.error)
            }
            Callout((if (info.addon) "An add-on is code someone else wrote." else "An automation is code someone else may have written.") + " Once you switch it on and allow access it can act on your phone: read notifications, send messages, control the screen. Only add files from people you trust.",
                icon = Icons.Outlined.Shield, color = MaterialTheme.colorScheme.error)
            if (!replacing) Text("It arrives switched off. You choose whether to turn it on next.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } },
        confirmButton = { Button(enabled = !busy, onClick = { busy = true; scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching {
                if (info.addon) app.contentResolver.openInputStream(uri)!!.use { UserAddons.install(app, it) }.also { Setup.arrived(app, it.addon) }.summary to null
                else app.contentResolver.openInputStream(uri)!!.use { dev.autom8.data.AutomationPack.read(app.db, it, if (replacing) same else null) }.also { r -> r.added.forEach { a -> if (a.id == same?.id) dev.autom8.runtime.Scheduler.configure(app, a) } }.also { r -> Setup.arrived(app, r.added) }.let { r -> r.summary to r.added.singleOrNull()?.takeIf { _ -> r.failed.isEmpty() }?.id }
            } }
            if (info.addon && result.isSuccess) addonChanges.intValue++
            onDone(result.getOrNull()?.first ?: result.exceptionOrNull()?.message ?: "That file couldn't be read", info.addon && result.isSuccess, result.getOrNull()?.second)
        } }) { Text(when { !info.addon && same != null && replacing -> "Replace"; !info.addon -> "Import"; info.replaces?.same == true -> "Update"; info.replaces != null -> "Replace"; else -> "Add" }) } },
        dismissButton = { OutlinedButton(enabled = !busy, onClick = { onDone(null, false, null) }) { Text("Cancel") } })
}

/** Asked before a theme or icon pack is added. Adding opens its page in Settings, where it can be switched on or off. */
@Composable private fun LookFileDialog(app: Autom8App, uri: android.net.Uri, info: dev.autom8.data.Looks.Peek, onDone: (message: String?, addon: Boolean, opened: String?) -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember(uri) { mutableStateOf(false) }
    val theme = info.kind == dev.autom8.data.Looks.THEME
    val what = if (theme) "theme" else "icon pack"
    fun add(use: Boolean) { busy = true; scope.launch {
        val r = withContext(Dispatchers.IO) { runCatching { app.contentResolver.openInputStream(uri)!!.use { dev.autom8.data.Looks.install(app, it) }.also { p ->
            if (use) { val L = dev.autom8.data.Looks
                if (theme) L.pick(app.db, L.PICK_THEME, p.id)
                else { if (p.files("ui").isNotEmpty()) L.pick(app.db, L.PICK_UI_ICONS, p.id); if (p.files("apps").isNotEmpty()) L.pick(app.db, L.PICK_APP_ICONS, p.id) } }
        } } }
        dev.autom8.system.Library.arrived(app, uri, r.isSuccess)
        r.onSuccess { p -> dev.autom8.MainActivity.settingsPage.value = if (theme) "themes" else "icons"
            onDone(if (use) "${p.name} is on" else "Added ${p.name}. Switch it on here when you like.", false, null) }
            .onFailure { e -> onDone(e.message ?: "That file couldn't be read", false, null) }
    } }
    AppDialog(onDismissRequest = { if (!busy) onDone(null, false, null) }, icon = { Icon(if (theme) Icons.Outlined.Palette else Icons.Outlined.Category, null) },
        title = { Text(when { info.replaces != null -> "Update ${info.name}?"; else -> "Add the ${info.name} $what?" }) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (info.detail.isNotBlank()) Text(info.detail)
            info.replaces?.let { Text("You have version $it. This one takes its place.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Text("${if (theme) "A theme" else "An icon pack"} holds no code: it only changes how Autom8 looks. You'll find it in Settings, under Appearance.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } },
        confirmButton = { Button(enabled = !busy, onClick = { add(true) }) { Text(if (info.replaces != null) "Update and use" else "Add and use") } },
        dismissButton = { Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(enabled = !busy, onClick = { onDone(null, false, null) }) { Text("Cancel") }
            OutlinedButton(enabled = !busy, onClick = { add(false) }) { Text(if (info.replaces != null) "Update" else "Add") } } })
}

private val Swatches = listOf("#ff2d2d", "#ff8a3d", "#f2bf6c", "#22e05a", "#5fd4c4", "#4f8dff", "#8e7cf0", "#f07c9a", "#ffffff")
private fun colourOf(hex: String?): androidx.compose.ui.graphics.Color = runCatching { androidx.compose.ui.graphics.Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(androidx.compose.ui.graphics.Color.Gray)

/** One setting of an add-on, drawn for what it is: a switch, a slider, colour swatches, a choice of chips, a secret or a text box. */
/**
 * An add-on's settings, grouped: each group folds into one row saying how many are changed (the first starts open),
 * "More options" holds the advanced ones, settings that don't apply right now are hidden, and with many there's a search.
 */
@Composable private fun AddonSettingsGroups(app: Autom8App, a: UserAddon, applied: () -> Unit) {
    var version by remember(a.id) { mutableIntStateOf(0) }
    val values = remember(a, version) { UserAddons.values(app.db, a) }
    val groups = remember(a) { a.settings.groupBy { it.group } }
    var open by androidx.compose.runtime.saveable.rememberSaveable(a.id) { mutableStateOf(setOfNotNull(groups.keys.firstOrNull())) }
    var more by androidx.compose.runtime.saveable.rememberSaveable(a.id) { mutableStateOf(setOf<String>()) }
    var query by androidx.compose.runtime.saveable.rememberSaveable(a.id) { mutableStateOf("") }
    var reset by remember(a.id) { mutableIntStateOf(0) }
    fun changed(s: dev.autom8.data.AddonSetting) = s.type != "secret" && values[s.key] != s.default
    if (a.settings.size > 12) OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(top = 6.dp), singleLine = true, placeholder = { Text("Search these settings") },
        leadingIcon = { Icon(Icons.Outlined.Search, null) }, trailingIcon = if (query.isNotEmpty()) ({ IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, "Clear") } }) else null)
    val q = query.trim()
    groups.forEach { (group, all) ->
        val list = all.filter { it.shown(values) && (q.isEmpty() || it.label.contains(q, true) || it.help.contains(q, true) || group.contains(q, true)) }
        if (list.isEmpty()) return@forEach
        val isOpen = q.isNotEmpty() || group.isBlank() || group in open
        val edited = all.count { changed(it) }
        Surface(shape = Rounded, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
            Column {
                if (group.isNotBlank()) Row(Modifier.fillMaxWidth().clickable { open = if (group in open) open - group else open + group }.padding(16.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(group, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        Text(if (edited == 0) "${all.size} setting${if (all.size == 1) "" else "s"}" else "$edited of ${all.size} changed", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (isOpen && edited > 0) TextButton(onClick = { all.forEach { UserAddons.setValue(app.db, a, it.key, it.default) }; reset++; version++; applied() }) { Text("Reset") }
                    Icon(if (isOpen) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, if (isOpen) "Fold" else "Show")
                }
                if (isOpen) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
                    val basic = list.filter { !it.advanced || q.isNotEmpty() }; val extra = if (q.isNotEmpty()) emptyList() else list.filter { it.advanced }
                    val showExtra = group in more
                    (basic + if (showExtra) extra else emptyList()).forEachIndexed { i, s -> key(a.id, s.key, reset) {
                        if (i > 0 || group.isNotBlank()) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        AddonSettingRow(app, a, s, values[s.key]) { version++; applied() }
                    } }
                    if (extra.isNotEmpty()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        TextButton(onClick = { more = if (showExtra) more - group else more + group }) {
                            Icon(if (showExtra) Icons.Outlined.ExpandLess else Icons.Outlined.Tune, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
                            Text(if (showExtra) "Fewer options" else "More options (${extra.size})")
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun AddonSettingRow(app: Autom8App, a: UserAddon, s: dev.autom8.data.AddonSetting, value: Any?, applied: () -> Unit) {
    fun set(v: Any?) { UserAddons.setValue(app.db, a, s.key, v); applied() }
    @Composable fun Help() { if (s.help.isNotBlank()) Text(s.help, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        when {
            s.type == "switch" -> Row(verticalAlignment = Alignment.CenterVertically) {
                var on by remember { mutableStateOf(value == true) }
                Column(Modifier.weight(1f).padding(end = 12.dp)) { Text(s.label, style = MaterialTheme.typography.bodyLarge); Help() }
                Switch(on, { on = it; set(it) })
            }
            s.type == "number" && s.min != null && s.max != null && s.max > s.min -> {
                var v by remember { mutableFloatStateOf(((value as? Number)?.toFloat() ?: s.min.toFloat()).coerceIn(s.min.toFloat(), s.max.toFloat())) }
                val step = s.step ?: if (s.max - s.min <= 4) 0.1 else 1.0
                fun snap(x: Float) = (Math.round((x - s.min) / step) * step + s.min).coerceIn(s.min, s.max)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(s.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Text(number(snap(v)) + (if (s.unit.isNotBlank()) " ${s.unit}" else ""), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
                Help()
                Slider(v, { v = it }, valueRange = s.min.toFloat()..s.max.toFloat(), onValueChangeFinished = { val n = snap(v); v = n.toFloat(); set(n) })
            }
            s.type == "colour" -> {
                var hex by remember { mutableStateOf(value?.toString().orEmpty()) }
                var typed by remember { mutableStateOf(hex) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(s.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Box(Modifier.size(22.dp).background(colourOf(hex), androidx.compose.foundation.shape.CircleShape).border(1.dp, MaterialTheme.colorScheme.outline, androidx.compose.foundation.shape.CircleShape))
                }
                Help()
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Swatches.forEach { c ->
                        Box(Modifier.size(34.dp).background(colourOf(c), androidx.compose.foundation.shape.CircleShape)
                            .border(if (c.equals(hex, true)) 3.dp else 1.dp, if (c.equals(hex, true)) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, androidx.compose.foundation.shape.CircleShape)
                            .clickable { hex = c; typed = c; set(c) })
                    }
                    OutlinedTextField(typed, { t -> typed = t.take(7); if (typed.matches(dev.autom8.data.AddonSetting.HEX)) { hex = typed; set(typed) } }, singleLine = true, modifier = Modifier.width(130.dp),
                        label = { Text("#rrggbb") }, isError = typed.isNotBlank() && !typed.matches(dev.autom8.data.AddonSetting.HEX))
                }
            }
            s.type == "choice" -> {
                var chosen by remember { mutableStateOf(value?.toString().orEmpty()) }
                Text(s.label, style = MaterialTheme.typography.bodyLarge); Help()
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    s.options.forEach { (v, label) -> FilterChip(chosen == v, { chosen = v; set(v) }, label = { Text(label) }) }
                }
            }
            s.type == "secret" -> {
                // Never shown again once saved: only whether there is one.
                var text by remember { mutableStateOf("") }
                var has by remember { mutableStateOf(UserAddons.hasSecret(app.secrets, a, s.key)) }
                val pwHidden = rememberHidden()
                OutlinedTextField(text, { text = it.take(4000) }, label = { Text(if (has) "${s.label} (saved; type to replace)" else s.label) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    visualTransformation = pwHidden.mask,
                    trailingIcon = { Row { Eye(pwHidden)
                        if (text.isNotBlank()) IconButton(onClick = { UserAddons.setSecret(app.secrets, a, s.key, text.trim()); text = ""; has = true; applied() }) { Icon(Icons.Outlined.Check, "Save ${s.label}") }
                        else if (has) IconButton(onClick = { UserAddons.setSecret(app.secrets, a, s.key, ""); has = false; applied() }) { Icon(Icons.Outlined.DeleteOutline, "Forget ${s.label}") } } })
                Help()
            }
            else -> {
                var text by remember { mutableStateOf(if (s.type == "number") number(value) else value?.toString().orEmpty()) }
                var saved by remember { mutableStateOf(text) }
                OutlinedTextField(text, { text = it.take(500) }, label = { Text(s.label + if (s.unit.isNotBlank()) " (${s.unit})" else "") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = if (s.type == "number") KeyboardOptions(keyboardType = KeyboardType.Decimal) else KeyboardOptions.Default,
                    isError = s.type == "number" && text.isNotBlank() && text.trim().toDoubleOrNull() == null,
                    trailingIcon = if (text != saved && (s.type != "number" || text.trim().toDoubleOrNull() != null)) ({ IconButton(onClick = { UserAddons.setValue(app.db, a, s.key, text.trim()); saved = text; applied() }) { Icon(Icons.Outlined.Check, "Save ${s.label}") } }) else null)
                Help()
            }
        }
    }
}
