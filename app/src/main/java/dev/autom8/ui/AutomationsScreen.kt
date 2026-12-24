@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
package dev.autom8.ui

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import dev.autom8.data.*
import dev.autom8.runtime.*
import kotlinx.coroutines.launch

@Composable internal fun AutomationsScreen(
    modifier: Modifier, app: Autom8App, flows: List<Automation>, runs: List<Run>,
    onOpen: (Automation) -> Unit, onCreate: () -> Unit, onChanged: () -> Unit, onMessage: (String) -> Unit, onSettings: () -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    var deleting by remember { mutableStateOf<Automation?>(null) }
    var moving by remember { mutableStateOf<Automation?>(null) }
    var renaming by remember { mutableStateOf<String?>(null) }
    // Export: remember what was asked for while the system "save as" screen is open.
    var exporting by remember { mutableStateOf<List<Automation>>(emptyList()) }
    val scope = rememberCoroutineScope()
    val saveZip = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val list = exporting; exporting = emptyList()
        if (uri != null && list.isNotEmpty()) scope.launch {
            runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { app.contentResolver.openOutputStream(uri)!!.use { dev.autom8.data.AutomationPack.write(app.db, list, it, dev.autom8.BuildConfig.VERSION_NAME) } } }
                .onSuccess { onMessage("Exported ${list.size} automation${if (list.size == 1) "" else "s"}") }.onFailure { onMessage(it.message ?: "Export failed") }
        }
    }
    fun export(list: List<Automation>, label: String) {
        if (list.isEmpty()) return
        exporting = list
        saveZip.launch("autom8-" + label.replace(Regex("[^A-Za-z0-9_-]+"), "_").trim('_').take(40).ifEmpty { "automations" } + ".autom8")
    }
    var collapsed by remember { mutableStateOf((app.db.get("settings", "collapsedGroups") as? List<*>).orEmpty().map { it.toString() }.toSet()) }
    // The view you chose, else the one the theme in use starts with.
    var view by remember(dev.autom8.data.Looks.changes.intValue) { mutableStateOf(app.db.get("settings", "automations.view") as? String ?: LookState.spec?.screens?.get("automations")?.view ?: "list") }
    var grouping by remember { mutableStateOf(app.db.get("settings", "automations.groupBy") as? String ?: "folder") }
    var sorting by remember { mutableStateOf(app.db.get("settings", "automations.sort") as? String ?: "name") }
    val lastRun = remember(runs) { runs.groupBy { it.automationId }.mapValues { it.value.maxOf { r -> r.started } } }
    val shown = flows.filter { it.name.contains(query, true) && (filter == 0 || it.enabled == (filter == 1)) }.let { list ->
        when (sorting) { "recent" -> list.sortedByDescending { lastRun[it.id] ?: 0L }; "edited" -> list.sortedByDescending { it.updated }; else -> list.sortedBy { it.name.lowercase() } }
    }
    val fromAddons = addonElements(app, dev.autom8.data.Places.HOME, emptyMap(), refresh = runs.firstOrNull()?.id)
    fun LazyGridScope.wide(key: Any, content: @Composable LazyGridItemScope.() -> Unit) = item(key = key, span = { GridItemSpan(maxLineSpan) }, content = content)
    LazyVerticalGrid(if (view == "tiles") GridCells.Adaptive(158.dp) else GridCells.Fixed(1), modifier.fillMaxSize(), contentPadding = PaddingValues(LookState.margin, 10.dp, LookState.margin, 104.dp),
        verticalArrangement = Arrangement.spacedBy(if (view == "compact") 6.dp else LookState.gap(10)), horizontalArrangement = Arrangement.spacedBy(LookState.gap(10))) {
        // Only what needs saying right now: the engine when it's off (its switch lives in Settings), what's running, what just ran.
        // Banners and search in one column: one with nothing to say takes no room, so search sits right under the title.
        // The parts of the page in the order the theme in use puts them; the ones above or below the list share a column.
        val notices: @Composable () -> Unit = {
            if (!RuntimeService.running) EngineBanner(app, flows, onMessage, onSettings)
            if (query.isEmpty()) NowStrip(app, flows, runs, onOpen, onMessage)
            if (query.isEmpty()) BtwCard(app, flows, runs.firstOrNull()?.id, onOpen, onSettings, onMessage)
            if (query.isEmpty() && fromAddons.isNotEmpty()) AddonElements(app, fromAddons)
            AiProblemBanner(app)
            CheckupBanner(app, flows, runs, onOpen, onSettings)
        }
        val search: @Composable () -> Unit = {
            if (flows.isNotEmpty()) Column {
                OutlinedTextField(query, { query = it }, placeholder = { Text("Search automations") }, leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, "Clear search") } },
                    singleLine = true, shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth())
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    val enabled = flows.count { it.enabled }
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DropFilter(listOf("0" to "All · ${flows.size}", "1" to "On · $enabled", "2" to "Off · ${flows.size - enabled}"), filter.toString(), { filter = it.toInt() }, title = "Show")
                    }
                    ViewSwitcher(view, grouping, sorting,
                        onView = { view = it; app.db.set("settings", "automations.view", it) },
                        onGroup = { grouping = it; app.db.set("settings", "automations.groupBy", it) },
                        onSort = { sorting = it; app.db.set("settings", "automations.sort", it) },
                        exportLabel = if (shown.size == flows.size) "Export all ${flows.size} as a file" else "Export these ${shown.size} as a file",
                        onExport = { export(shown, if (shown.size == flows.size) "automations" else query.ifBlank { "automations" }) })
                }
            }
        }
        val parts = LookState.parts("automations"); val at = parts.indexOf("list").let { if (it < 0) parts.size else it }
        @Composable fun column(names: List<String>) = Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { names.forEach { if (it == "notices") notices() else if (it == "search") search() } }
        if (at > 0) wide("top") { column(parts.take(at)) }
        if (flows.isEmpty()) wide("empty") {
            EmptyState(Icons.Outlined.AccountTree, "No automations yet", "An automation waits for a trigger, such as plugging in the charger or a message arriving, and then runs its steps.", action = "Create your first automation", onAction = onCreate,
                second = "Add a few examples", onSecond = { val n = Templates.addStarters(app); onChanged(); onMessage("Added $n examples. Switch one on to use it.") })
        } else if (shown.isEmpty()) wide("nomatch") {
            EmptyState(Icons.Outlined.SearchOff, "Nothing matches", "Try another name or filter.")
        }
        // Sections: folders (alphabetical, ungrouped last), trigger types, status, or one list. Each can be collapsed.
        val sections: Map<String, List<Automation>> = when (grouping) {
            "trigger" -> shown.groupBy { a -> if (dev.autom8.runtime.Modules.isModule(a)) "Modules" else if (a.trigger == "manual") "Run by hand" else triggerInfo(a.trigger)?.label ?: a.trigger }.toSortedMap(compareBy { it.lowercase() })
            "status" -> shown.groupBy { a -> val last = runs.firstOrNull { it.automationId == a.id }
                when { last?.state == "running" -> "Running now"; last?.state == "failed" -> "Failed last time"; a.enabled -> "On"; else -> "Off" } }
                .toSortedMap(compareBy { listOf("Running now", "Failed last time", "On", "Off").indexOf(it) })
            "none" -> if (shown.isEmpty()) emptyMap() else mapOf("" to shown)
            else -> shown.groupBy { it.group }.toSortedMap(compareBy<String> { it.isEmpty() }.thenBy { it.lowercase() })
        }
        sections.forEach { (group, members) ->
            val key = "$grouping:$group"
            if (grouping != "none" && (group.isNotEmpty() || sections.size > 1)) wide("group-$key") {
                GroupHeader(group.ifEmpty { "Other" }, members, collapsed = key in collapsed || (grouping == "folder" && group in collapsed), Modifier.animateItem(),
                    icon = when (grouping) { "trigger" -> members.first().let { triggerInfo(it.trigger)?.icon } ?: Icons.Outlined.Bolt; "status" -> Icons.Outlined.Insights; else -> Icons.Outlined.Folder },
                    onToggle = { val k = if (grouping == "folder") group else key; collapsed = if (k in collapsed) collapsed - k else collapsed + k; app.db.set("settings", "collapsedGroups", collapsed.toList()) },
                    onSetAll = { on -> members.forEach { a -> val next = a.copy(enabled = on); app.db.save(next); Scheduler.configure(app, next); if (!on) Scheduler.cancel(app, a.id) }; onChanged(); onMessage(if (on) "Turned on ${members.size}" else "Turned off ${members.size}") },
                    onRunAll = { members.forEach { Scheduler.enqueue(app, it) }; onMessage("Running ${members.size} automations") },
                    onRename = if (grouping != "folder" || group.isEmpty()) null else ({ renaming = group }),
                    onExport = { export(members, group.ifEmpty { "other" }) })
            }
            val hidden = if (grouping == "folder") group in collapsed else key in collapsed
            if (!hidden) items(members, key = { it.id }, span = { if (view == "tiles") GridItemSpan(1) else GridItemSpan(maxLineSpan) }) { a ->
                AutomationCard(app, a, runs.firstOrNull { it.automationId == a.id }, Modifier.animateItem().lookEnter(), view = view, onOpen = { onOpen(a) }, onChanged = onChanged, onMessage = onMessage, onDelete = { deleting = a }, onMove = { moving = a }, onExport = { export(listOf(a), a.name) })
            }
        }
        if (at < parts.size - 1) wide("bottom") { column(parts.drop(at + 1)) }
    }
    moving?.let { a -> GroupPicker(flows.map { it.group }.filter { it.isNotEmpty() }.distinct().sorted(), a.group, onDismiss = { moving = null }) { g -> app.db.save(a.copy(group = g)); moving = null; onChanged() } }
    renaming?.let { g ->
        var text by remember(g) { mutableStateOf(g) }
        AppDialog(onDismissRequest = { renaming = null }, icon = { Icon(Icons.Outlined.Folder, null) }, title = { Text("Rename group") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { OutlinedTextField(text, { text = it.take(60) }, singleLine = true, label = { Text("Group name") }); Text("Leave it empty to ungroup these automations.", style = MaterialTheme.typography.bodySmall) } },
            confirmButton = { TextButton(onClick = { app.db.renameGroup(g, text); if (g in collapsed && text.isNotBlank()) collapsed = collapsed - g + text.trim(); renaming = null; onChanged() }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } })
    }
    deleting?.let { a ->
        ConfirmDialog("Delete ${a.name}?", "This removes the automation and its private data. Shared data and execution history stay available.", "Delete", onDismiss = { deleting = null }) {
            Scheduler.delete(app, a.id); deleting = null; onChanged()
        }
    }
}

@Composable private fun AutomationCard(app: Autom8App, a: Automation, last: Run?, modifier: Modifier = Modifier, view: String = "list", onOpen: () -> Unit, onChanged: () -> Unit, onMessage: (String) -> Unit, onDelete: () -> Unit, onMove: () -> Unit, onExport: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var styling by remember { mutableStateOf(false) }
    var lookVersion by remember { mutableIntStateOf(0) }
    val look = remember(a.id, lookVersion) { AutomationLooks.of(app, a.id) }
    val info = triggerInfo(a.trigger)
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    var testing by remember { mutableStateOf(false) }
    var trying by remember { mutableStateOf(false) }
    var tested by remember { mutableStateOf<Long?>(null) }
    val isModuleRow = dev.autom8.runtime.Modules.isModule(a)
    val actions = listOfNotNull(
        MenuAction("Run now", Icons.Outlined.PlayArrow) { Scheduler.enqueue(app, a); onMessage("Running ${a.name}") },
        if (isModuleRow) null else MenuAction("Test", Icons.Outlined.Science) { testing = true },
        if (isModuleRow) null else MenuAction("Try without doing anything", Icons.Outlined.Visibility) { trying = true },
        MenuAction("Edit", Icons.Outlined.Edit, onClick = onOpen),
        MenuAction(if (a.enabled) "Turn off" else "Turn on", if (a.enabled) Icons.Outlined.ToggleOff else Icons.Outlined.ToggleOn) { val next = a.copy(enabled = !a.enabled && !Setup.offer(app, a)); app.db.save(next); Scheduler.configure(app, next); if (a.enabled) Scheduler.cancel(app, a.id); onChanged() },
        MenuAction("Icon & colour…", Icons.Outlined.Palette) { styling = true },
        MenuAction("Duplicate", Icons.Outlined.ContentCopy) { app.db.save(a.copy(id = java.util.UUID.randomUUID().toString(), name = (a.name + " copy").take(120), enabled = false)); onChanged() },
        MenuAction(if (a.group.isEmpty()) "Add to group…" else "Move to group…", Icons.Outlined.DriveFileMove, onClick = onMove),
        MenuAction("Export", Icons.Outlined.FolderZip, onClick = onExport),
        MenuAction("Share to the library", Icons.Outlined.Public) { runCatching { dev.autom8.system.Library.sharing.value = dev.autom8.system.Library.Share(a.name, "", dev.autom8.data.AutomationPack.one(app.db, a).toString(2).toByteArray(), false) }.onFailure { onMessage(it.message ?: "That automation can't be shared") } },
        MenuAction("Add to home screen", Icons.Outlined.AddToHomeScreen) { if (!dev.autom8.agent.RunActivity.pin(app, a)) onMessage("Your launcher doesn't support shortcuts") },
        MenuDivider,
        MenuAction("Delete automation", Icons.Outlined.Delete, destructive = true, onClick = onDelete),
    )
    if (styling) LookDialog(app, a, onDismiss = { styling = false }) { styling = false; lookVersion++; onChanged() }
    if (testing) TestEventSheet(app, a.id, a.trigger, onDismiss = { testing = false }) { payload -> testing = false; tested = System.currentTimeMillis(); Scheduler.test(app, a, null, a.trigger, payload) }
    tested?.let { since -> RunSheet(app, a.id, since, "test", "sample event", onDismiss = { tested = null; onChanged() }, onHistory = { tested = null; onChanged() }) }
    if (trying) TrySheet(app, a.name, onDismiss = { trying = false }) { listOf(dev.autom8.runtime.TryMode.run(app, a, a.trigger, samplePayload(app, a.id, a.trigger))) }
    val isModule = dev.autom8.runtime.Modules.isModule(a)
    // Held back by the battery saver: still on, waiting for the charger.
    val waiting by produceState(false, a.id, a.enabled, last?.started) { value = a.enabled && !isModule && kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { dev.autom8.runtime.BatterySaver.waitingNow(app, a.id, false) }.getOrDefault(false) } }
    val tint = if (a.enabled) look.color ?: Accent.Trigger else MaterialTheme.colorScheme.onSurfaceVariant
    val icon = look.icon?.let { AutomationLooks.Icons[it] } ?: info.icon
    val toggle = { v: Boolean -> val next = a.copy(enabled = v && !Setup.offer(app, a)); app.db.save(next); Scheduler.configure(app, next); if (!v) Scheduler.cancel(app, a.id); onChanged()
         }
    val press = Modifier.pressScale().clip(MaterialTheme.shapes.medium).combinedClickable(onClick = onOpen, onLongClick = { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); menu = true }, onLongClickLabel = "Automation options")
    if (view == "tiles") {
        // A square-ish tile: big icon on a wash of the automation's colour, name, last run, switch and run.
        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer, modifier = modifier.fillMaxWidth().then(press)) {
            Box(Modifier.background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(tint.copy(alpha = if (a.enabled) .16f else .06f), androidx.compose.ui.graphics.Color.Transparent)))) {
                Column(Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.Top) {
                        IconBadge(icon, tint, 46)
                        Spacer(Modifier.weight(1f))
                        if (!isModule) Switch(a.enabled, toggle, Modifier.graphicsLayer { scaleX = .82f; scaleY = .82f })
                    }
                    Text(a.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 10.dp).heightIn(min = 40.dp))
                    Text(if (isModule) "Module" else if (a.trigger == "manual") "Run by hand" else info.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (last != null) Box(Modifier.size(8.dp).clip(androidx.compose.foundation.shape.CircleShape).background(runColor(last.state)))
                        Text(if (waiting) " Waiting for the charger" else if (last != null) " " + relativeTime(last.started) else "Not run yet", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, modifier = Modifier.weight(1f))
                        if (!isModule) FilledTonalIconButton(onClick = { Scheduler.enqueue(app, a); onMessage("Running ${a.name}") }, modifier = Modifier.size(34.dp)) { Icon(Icons.Outlined.PlayArrow, "Run ${a.name}", Modifier.size(18.dp)) }
                        Box { ActionMenu(menu, { menu = false }, actions, title = a.name) }
                    }
                }
            }
        }
        return
    }
    if (view == "compact") {
        // One line each: icon, name, last run dot, switch.
        Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainer, modifier = modifier.fillMaxWidth().then(press)) {
            Row(Modifier.padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                IconBadge(icon, tint, 30)
                Text(a.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 10.dp))
                if (waiting) Icon(Icons.Outlined.HourglassTop, "Waiting for the charger", Modifier.padding(end = 6.dp).size(16.dp), tint = Accent.Trigger)
                else if (last != null) Box(Modifier.padding(end = 6.dp).size(8.dp).clip(androidx.compose.foundation.shape.CircleShape).background(runColor(last.state)))
                if (!isModule) Switch(a.enabled, toggle, Modifier.graphicsLayer { scaleX = .8f; scaleY = .8f })
                Box { IconButton(onClick = { menu = true }, modifier = Modifier.size(36.dp)) { Icon(Icons.Outlined.MoreVert, "Options for ${a.name}", Modifier.size(20.dp)) }; ActionMenu(menu, { menu = false }, actions, title = a.name) }
            }
        }
        return
    }
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer, modifier = modifier.fillMaxWidth().pressScale().clip(MaterialTheme.shapes.medium)
        .combinedClickable(onClick = onOpen, onLongClick = { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); menu = true }, onLongClickLabel = "Automation options")) {
        Column(Modifier.padding(start = 14.dp, top = 14.dp, end = 6.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(look.icon?.let { AutomationLooks.Icons[it] } ?: info.icon, if (a.enabled) look.color ?: Accent.Trigger else MaterialTheme.colorScheme.onSurfaceVariant)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(a.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (dev.autom8.runtime.Modules.isModule(a)) Text("Module · require(\"${a.name}\")", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                    else Text(if (a.trigger == "manual") "Runs when you tap Run" else (dev.autom8.runtime.TriggerOptions.summaryFor(app, a.trigger, a.id)?.takeIf { a.trigger in setOf("interval", "time.daily", "automation.finished") } ?: "When ${info.label.replaceFirstChar { it.lowercase() }}") + dev.autom8.runtime.TriggerSlots.extras(app, a.id).size.let { if (it > 0) " · +$it more" else "" }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
                if (!dev.autom8.runtime.Modules.isModule(a)) Switch(a.enabled, { v ->
                    val next = a.copy(enabled = v && !Setup.offer(app, a)); app.db.save(next); Scheduler.configure(app, next); if (!v) Scheduler.cancel(app, a.id); onChanged()
                    
                })
            }
            Row(Modifier.fillMaxWidth().padding(start = 52.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (waiting) StatusPill("Waiting for the charger", Accent.Trigger)
                else if (last != null) StatusPill("${runLabel(last.state)} · ${relativeTime(last.started)}", runColor(last.state))
                else Text("Not run yet", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.weight(1f))
                if (!dev.autom8.runtime.Modules.isModule(a)) TextButton(onClick = { Scheduler.enqueue(app, a); onMessage("Running ${a.name}") }) { Icon(Icons.Outlined.PlayArrow, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Run") }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "Options for ${a.name}") }
                    ActionMenu(menu, { menu = false }, actions)
                }
            }
        }
    }
}

/** Shows whether device triggers are being monitored; only nags when it matters. */
/**
 * What's going on at the moment: automations running now, ones you usually start by hand around this time (one tap runs
 * them), and the last few that ran in the past hour. Nothing at all when it's quiet.
 */
@Composable private fun NowStrip(app: Autom8App, flows: List<Automation>, runs: List<Run>, onOpen: (Automation) -> Unit, onMessage: (String) -> Unit) {
    val now = System.currentTimeMillis()
    val byId = flows.associateBy { it.id }
    val running = runs.filter { it.state == "running" && now - it.started < 15 * 60_000 }.distinctBy { it.automationId }.mapNotNull { r -> byId[r.automationId]?.let { it to r } }
    val recent = runs.filter { it.state != "running" && now - it.started < 60 * 60_000 }.distinctBy { it.automationId }.filter { r -> running.none { it.first.id == r.automationId } }.take(4).mapNotNull { r -> byId[r.automationId]?.let { it to r } }
    // Started by hand at about this hour on at least three of the last fourteen days, and not yet in the last two hours.
    val usual by produceState(emptyList<Automation>(), flows.size, runs.firstOrNull()?.id) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching {
            val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY); val cal = java.util.Calendar.getInstance(); val days = HashMap<String, HashSet<Int>>(); val lately = HashSet<String>()
            app.db.readableDatabase.rawQuery("SELECT automation_id,started FROM runs WHERE started>?", arrayOf((now - 14 * 86_400_000L).toString())).use { q -> while (q.moveToNext()) {
                val t = q.getLong(1); if (now - t < 2 * 3_600_000L) lately += q.getString(0); cal.timeInMillis = t
                val d = kotlin.math.abs(cal.get(java.util.Calendar.HOUR_OF_DAY) - hour); if (d <= 1 || d == 23) days.getOrPut(q.getString(0)) { HashSet() } += cal.get(java.util.Calendar.DAY_OF_YEAR) } }
            flows.filter { it.trigger == "manual" && !dev.autom8.runtime.Modules.isModule(it) && it.id !in lately && (days[it.id]?.size ?: 0) >= 3 }.sortedByDescending { days[it.id]!!.size }.take(2)
        }.getOrDefault(emptyList()) } }
    if (running.isEmpty() && recent.isEmpty() && usual.isEmpty()) return
    fun ago(t: Long): String { val m = (now - t) / 60_000; return if (m < 1) "just now" else "$m min ago" }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        running.forEach { (a, _) -> AssistChip(onClick = { onOpen(a) }, label = { Text("${a.name} · running") }, leadingIcon = { CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp) }) }
        usual.forEach { a -> AssistChip(onClick = { Scheduler.enqueue(app, a); onMessage("Running ${a.name}") }, label = { Text("Run ${a.name}") }, leadingIcon = { Icon(Icons.Outlined.PlayArrow, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary) }) }
        recent.forEach { (a, r) -> val skipped = r.state == "skipped"; val failed = !skipped && r.state != "succeeded"
            AssistChip(onClick = { onOpen(a) }, label = { Text("${a.name} · ${if (failed) "failed " else if (skipped) "waited " else ""}${ago(r.started)}") },
                leadingIcon = { Icon(if (skipped) Icons.Outlined.HourglassTop else if (failed) Icons.Outlined.ErrorOutline else Icons.Outlined.CheckCircle, null, Modifier.size(16.dp), tint = if (skipped) Accent.Trigger else runColor(if (failed) "failed" else "succeeded")) }) }
    }
}

/** "By the way": up to three things worth knowing right now (see [dev.autom8.system.Btw]). Tap one to open what it's about; the cross waves it away for a week. */
@Composable private fun BtwCard(app: Autom8App, flows: List<Automation>, lastRun: String?, onOpen: (Automation) -> Unit, onSettings: () -> Unit, onMessage: (String) -> Unit = {}) {
    var tick by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    var all by remember { mutableStateOf(false) }
    val items by produceState(emptyList<dev.autom8.system.Btw.Item>(), flows.size, lastRun, tick) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { dev.autom8.system.Btw.now(app) }.getOrDefault(emptyList()) } }
    if (items.isEmpty()) return
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 6.dp)) {
            Text("Worth knowing", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            (if (all) items else items.take(3)).forEach { it ->
                val target = it.open?.let { id -> flows.firstOrNull { f -> f.id == id } }
                Row(Modifier.fillMaxWidth().then(if (target != null || it.open == "settings") Modifier.clickable { if (target != null) onOpen(target) else onSettings() } else Modifier).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(when (it.kind) { "next" -> Icons.Outlined.Schedule; "battery" -> Icons.Outlined.BatteryAlert; "spend" -> Icons.Outlined.Payments; "habit" -> Icons.Outlined.AutoAwesome; "slow" -> Icons.Outlined.Timer; "stale", "tidy" -> Icons.Outlined.Bedtime; "failed" -> Icons.Outlined.ErrorOutline; "update" -> Icons.Outlined.SystemUpdate; "watching" -> Icons.Outlined.Visibility; else -> Icons.Outlined.ChatBubbleOutline },
                        null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                        Text(it.text, style = MaterialTheme.typography.bodyMedium)
                        it.from?.let { f -> Text("from $f", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
                    it.run?.let { id -> flows.firstOrNull { f -> f.id == id } }?.let { a -> TextButton(onClick = { Scheduler.enqueue(app, a); dev.autom8.system.Btw.dismiss(app, it.id); tick++ }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Run again") } }
                    if (it.schedule != null) target?.let { a -> TextButton(onClick = { val t = it.schedule; scope.launch { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { dev.autom8.system.Habits.schedule(app, a, t) }; dev.autom8.system.Btw.dismiss(app, it.id); tick++; onMessage("“${a.name}” now starts by itself at ${t.time}. Change it in its trigger settings.") } }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Start at ${it.schedule.time}") } }
                    it.suggestion?.let { sg -> TextButton(onClick = { scope.launch { val made = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { dev.autom8.system.Habits.accept(app, sg) }; dev.autom8.system.Btw.dismiss(app, it.id); tick++; onOpen(made) } }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Make it") } }
                    IconButton(onClick = { dev.autom8.system.Btw.dismiss(app, it.id); tick++ }, modifier = Modifier.size(36.dp)) { Icon(Icons.Outlined.Close, "Not interested", Modifier.size(16.dp)) }
                }
            }
            if (items.size > 3 && !all) TextButton(onClick = { all = true }) { Text("${items.size - 3} more") }
        }
    }
}

@Composable private fun EngineBanner(app: Autom8App, flows: List<Automation>, onMessage: (String) -> Unit, onSettings: () -> Unit) {
    val monitored = flows.count { a -> a.enabled && dev.autom8.runtime.TriggerSlots.types(app, a).any { it in EngineTriggers } }
    val running = RuntimeService.running
    Surface(shape = MaterialTheme.shapes.medium, color = if (running || monitored == 0) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (running) Icons.Outlined.CheckCircle else Icons.Outlined.PauseCircle, null, tint = if (running) runColor("succeeded") else MaterialTheme.colorScheme.onTertiaryContainer)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(if (running) "Background engine on" else "Background engine off", style = MaterialTheme.typography.titleSmall)
                Text(
                    when {
                        running && monitored > 0 -> "Watching $monitored trigger${if (monitored == 1) "" else "s"} while the app is closed"
                        running -> "Ready to watch device triggers"
                        monitored > 0 -> "$monitored enabled automation${if (monitored == 1) " needs" else "s need"} it to react to device events"
                        else -> RuntimeService.lastError ?: "Needed for device triggers like charging or screen on"
                    },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(running, { on -> if (on) { if (!RuntimeService.start(app)) onMessage(RuntimeService.lastError ?: "Could not start engine") } else RuntimeService.stop(app) })
        }
    }
}

/** Scheduler.dispatch drops every event while the engine is disabled; only manual and scheduled runs bypass it. */
internal val EngineTriggers = Triggers.map { it.canonical }.toSet() - setOf("manual", "scheduled")

@Composable private fun GroupHeader(name: String, members: List<Automation>, collapsed: Boolean, modifier: Modifier, icon: androidx.compose.ui.graphics.vector.ImageVector = Icons.Outlined.Folder, onToggle: () -> Unit, onSetAll: (Boolean) -> Unit, onRunAll: () -> Unit, onRename: (() -> Unit)?, onExport: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val on = members.count { it.enabled }
    val rotation by androidx.compose.animation.core.animateFloatAsState(if (collapsed) -90f else 0f, label = "chevron")
    Row(modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).combinedClickable(onClick = onToggle, onLongClick = { menu = true }).padding(top = 10.dp, bottom = 2.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.ExpandMore, if (collapsed) "Expand $name" else "Collapse $name", Modifier.size(20.dp).graphicsLayer { rotationZ = rotation }, tint = MaterialTheme.colorScheme.primary)
        Icon(icon, null, Modifier.padding(start = 6.dp).size(18.dp), tint = MaterialTheme.colorScheme.primary)
        Text(name, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 8.dp))
        Text("  $on of ${members.size} on", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        Box {
            IconButton(onClick = { menu = true }, modifier = Modifier.size(36.dp)) { Icon(Icons.Outlined.MoreVert, "Options for group $name", Modifier.size(20.dp)) }
            ActionMenu(menu, { menu = false }, listOfNotNull(
                MenuAction("Turn all on", Icons.Outlined.ToggleOn) { onSetAll(true) },
                MenuAction("Turn all off", Icons.Outlined.ToggleOff) { onSetAll(false) },
                MenuAction("Run all now", Icons.Outlined.PlayArrow, onClick = onRunAll),
                MenuAction("Export", Icons.Outlined.FolderZip, onClick = onExport),
                onRename?.let { MenuAction("Rename or ungroup", Icons.Outlined.DriveFileRenameOutline, onClick = it) },
            ))
        }
    }
}

/** Choose an existing group, make a new one, or remove the automation from its group. */
@Composable internal fun GroupPicker(groups: List<String>, current: String, onDismiss: () -> Unit, noun: String = "group", about: String = "Groups bundle related automations so you can collapse them and turn them all on or off together.", example: String = "e.g. Home, Work, Messages", onPick: (String) -> Unit) {
    var newName by remember { mutableStateOf("") }
    EditSheet(noun.replaceFirstChar { it.uppercase() }, onDismiss, Icons.Outlined.Folder, MaterialTheme.colorScheme.primary, "Organise", primary = "Create & move", onPrimary = if (newName.isBlank()) null else ({ onPick(newName.trim()) })) {
        Text(about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (groups.isNotEmpty() || current.isNotEmpty()) RowGroup {
            groups.forEachIndexed { i, g -> if (i > 0) RowDivider(); ListRow(g, if (g == current) "Current $noun" else null, Icons.Outlined.Folder, onClick = { onPick(g) }, trailing = { if (g == current) Icon(Icons.Outlined.Check, null, tint = MaterialTheme.colorScheme.primary) }) }
            if (current.isNotEmpty()) { RowDivider(); ListRow("No $noun", "Remove from “$current”", Icons.Outlined.FolderOff, onClick = { onPick("") }) }
        }
        OutlinedTextField(newName, { newName = it.take(60) }, label = { Text("New $noun") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    }
}

/** View, grouping and sort for the automations page, in one menu. */
@Composable private fun ViewSwitcher(view: String, grouping: String, sorting: String, onView: (String) -> Unit, onGroup: (String) -> Unit, onSort: (String) -> Unit, exportLabel: String, onExport: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilledTonalIconButton(onClick = { open = true }) { Icon(when (view) { "tiles" -> Icons.Outlined.GridView; "compact" -> Icons.Outlined.ViewHeadline; else -> Icons.Outlined.ViewAgenda }, "Change view") }
        AppMenu(open, { open = false }) {
            @Composable fun header(t: String) = Text(t, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 16.dp, top = 8.dp, bottom = 2.dp))
            header("View")
            listOf(Triple("list", "Cards", Icons.Outlined.ViewAgenda), Triple("compact", "Compact list", Icons.Outlined.ViewHeadline), Triple("tiles", "Tiles", Icons.Outlined.GridView)).forEach { (id, l, i) ->
                AppMenuItem(l, i, onClick = { onView(id); open = false }, selected = view == id) }
            HorizontalDivider(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
            header("Group by")
            listOf(Triple("folder", "Folders", Icons.Outlined.Folder), Triple("trigger", "Trigger", Icons.Outlined.Bolt), Triple("status", "Status", Icons.Outlined.Insights), Triple("none", "No groups", Icons.Outlined.List)).forEach { (id, l, i) ->
                AppMenuItem(l, i, onClick = { onGroup(id); open = false }, selected = grouping == id, tint = Accent.Logic) }
            HorizontalDivider(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
            header("Sort")
            listOf(Triple("name", "Name", Icons.Outlined.SortByAlpha), Triple("recent", "Last run", Icons.Outlined.History), Triple("edited", "Last edited", Icons.Outlined.EditCalendar)).forEach { (id, l, i) ->
                AppMenuItem(l, i, onClick = { onSort(id); open = false }, selected = sorting == id, tint = Accent.Data) }
            HorizontalDivider(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .5f))
            AppMenuItem(exportLabel, Icons.Outlined.FolderZip, onClick = { open = false; onExport() })
        }
    }
}



/**
 * "2 automations need attention": the ones that keep failing or can't run because something they need is off or not
 * allowed. Tap for what's wrong with each and where to fix it. Quiet when everything is fine; "Not now" hides it for a day.
 */
@Composable private fun CheckupBanner(app: Autom8App, flows: List<Automation>, runs: List<Run>, onOpen: (Automation) -> Unit, onSettings: () -> Unit) {
    var tick by remember { mutableIntStateOf(0) }
    val findings by produceState(emptyList<dev.autom8.runtime.Doctor.Finding>(), flows.size, runs.firstOrNull()?.id, tick) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { dev.autom8.runtime.Doctor.check(app) }.getOrDefault(emptyList()) } }
    var open by remember { mutableStateOf(false) }
    val hiddenUntil = remember(tick) { (app.db.get("engine", "checkup.hiddenUntil") as? Number)?.toLong() ?: 0 }
    val serious = findings.filter { it.serious }
    if (serious.isEmpty() || System.currentTimeMillis() < hiddenUntil) return
    val names = serious.map { it.automation.name }.distinct()
    Callout(if (names.size == 1) "“${names[0]}” needs attention: ${serious[0].problem.lowercase()}." else "${names.size} automations need attention.", icon = Icons.Outlined.HealthAndSafety, color = Accent.Trigger, action = "See why") { open = true }
    if (open) AlertDialog(onDismissRequest = { open = false }, title = { Text("Automation check-up") },
        text = { Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            findings.forEach { f -> Column(Modifier.fillMaxWidth().clickable { open = false; if (f.fix != null) { if (!Setup.offer(app, f.automation)) onSettings() } else onOpen(f.automation) }) {
                Text("${f.automation.name} · ${f.problem}", style = MaterialTheme.typography.titleSmall)
                Text(f.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(when (f.fix) { null -> "Tap to open the automation"; else -> "Tap to fix" },
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) } } } },
        confirmButton = { TextButton(onClick = { open = false }) { Text("Close") } },
        dismissButton = { TextButton(onClick = { app.db.set("engine", "checkup.hiddenUntil", System.currentTimeMillis() + 86_400_000L); open = false; tick++ }) { Text("Not now") } })
}
