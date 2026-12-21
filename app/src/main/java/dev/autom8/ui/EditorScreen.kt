@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.autom8.ui

import android.graphics.Typeface
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.isActive
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import dev.autom8.Autom8App
import dev.autom8.core.*
import dev.autom8.data.*
import dev.autom8.runtime.*
import dev.autom8.workflow.LuaFormat
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticRegion
import io.github.rosemoe.sora.langs.textmate.TextMateColorScheme
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.SymbolPairMatch
import io.github.rosemoe.sora.widget.component.EditorAutoCompletion
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import kotlinx.coroutines.*

/** Access an automation needs, from its trigger and the SDK functions its source calls. */
/** Whether the code uses a function: calls it, or hands it on to be called (pcall(location.current)); setting it doesn't count. */
internal fun uses(source: String, path: String): Boolean = Regex("(^|[^\\w.])" + Regex.escape(path) + "(?![\\w.])(?!\\s*=[^=])").containsMatchIn(source)

internal fun requiredGrants(registry: Registry, source: String, trigger: String): Set<String> {
    val calls = registry.capabilities().filter { c -> c.permission != null && uses(source, c.path) }.mapNotNull { it.permission }
    // Add-on functions run with this automation's access, so it needs whatever the add-on's code uses.
    val addons = registry.capabilities().filter { c -> c.needs.isNotEmpty() && uses(source, c.path) }.flatMap { it.needs }.toSet()
    val fromTrigger = when (trigger) { "notification.received", "notification.words", "notification.removed" -> setOf("notificationEvents"); "messages.received" -> setOf("messagesRead"); "android.broadcast", "setting.changed", "content.changed" -> setOf("android"); else -> emptySet() }
    val shared = if (Regex("(^|[^\\w.])data\\.(get|set|increment)\\s*\\(").containsMatchIn(source)) setOf("sharedData") else emptySet()
    // Sending to people first: WhatsApp presses Send through UI control; Discord uses the network.
    val extra = buildSet {
        if (Regex("whatsapp\\.sendTo\\s*\\(|Via\\.WhatsApp").containsMatchIn(source)) add("uiControl")
        if (Regex("discord\\.sendTo\\s*\\(|Via\\.Discord").containsMatchIn(source)) add("network")
        if (Regex("agent\\.(run|decide)\\s*\\(").containsMatchIn(source)) addAll(listOf("ai", "network", "secrets", "launch", "uiControl"))
        if (Regex("ui\\.typeSecret\\s*\\(").containsMatchIn(source)) add("uiControl")
    }
    return calls.toSet() + fromTrigger + shared + extra + addons
}

@Composable internal fun AutomationEditor(app: Autom8App, original: Automation, onBack: () -> Unit, onActivity: () -> Unit, onDocs: (String?) -> Unit) {
    val context = LocalContext.current; val scope = rememberCoroutineScope()
    var name by rememberSaveable(original.id) { mutableStateOf(original.name) }
    var source by rememberSaveable(original.id) { mutableStateOf(original.source) }
    var trigger by rememberSaveable(original.id) { mutableStateOf(original.trigger) }
    var enabled by rememberSaveable(original.id) { mutableStateOf(original.enabled) }
    var grants by remember(original.id) { mutableStateOf(original.grants) }
    var timeout by rememberSaveable(original.id) { mutableIntStateOf(original.timeoutSeconds) }
    var group by rememberSaveable(original.id) { mutableStateOf(original.group) }
    var groupPicker by remember { mutableStateOf(false) }
    var codeMode by rememberSaveable(original.id) { mutableStateOf(app.db.get("settings", "editorMode.${original.id}") == "lua") }
    var blueprint by rememberSaveable(original.id) { mutableStateOf(app.db.get("settings", "editorMode.${original.id}") == "blueprint") }
    var status by remember { mutableStateOf("Saved") }
    var error by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var deleted by remember { mutableStateOf(false) }
    var triggerSheet by remember { mutableStateOf(false) }
    // A suggested next line (line index, text) from an on-device model, offered on a fresh empty line.
    var suggestion by remember { mutableStateOf<Pair<Int, String>?>(null) }
    val suggesting = remember { dev.autom8.ai.CodeSuggest.enabled(context) }
    var triggerOptions by remember { mutableStateOf<String?>(null) }
    var settingsSheet by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf<Int?>(null) }
    var searching by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf<Long?>(null) }
    var findings by remember { mutableStateOf<List<Diagnostic>>(emptyList()) }
    var undo by remember { mutableStateOf<List<String>>(emptyList()) }
    var redo by remember { mutableStateOf<List<String>>(emptyList()) }
    var changingEditor by remember { mutableStateOf(false) }
    val registry = remember(original.id) { app.refreshRegistry() }

    fun changeSource(next: String, record: Boolean = true) {
        if (next.length > 200000) { error = "Script exceeds 200 KB. The previous saved source is preserved."; return }
        if (next != source) { if (record) { undo = (undo + source).takeLast(100); redo = emptyList() }; source = next; error = null }
    }
    fun current() = original.copy(name = name.ifBlank { "Untitled automation" }, source = source, trigger = trigger, enabled = enabled, grants = grants, timeoutSeconds = timeout, group = group)
    val latest by rememberUpdatedState(current())
    fun save(): Boolean = try { if (!deleted) { val saved = app.db.save(current()); if (saved.name != name) name = saved.name; Scheduler.configure(app, saved); Versions.record(app, original.id, current().source) }; status = "Saved"; true } catch (e: Exception) { error = e.message; false }
    fun setTrigger(next: String) {
        // Keep any events.on wrappers for the old trigger in sync, so the flow still runs.
        val old = registry.symbols().find { it.path.startsWith("events.types.") && it.canonical == trigger }?.path
        val new = registry.symbols().find { it.path.startsWith("events.types.") && it.canonical == next }?.path
        if (old != null && new != null && source.contains("events.on($old")) changeSource(source.replace("events.on($old", "events.on($new"))
        trigger = next
    }

    val editor = remember(original.id) {
        createLuaEditor(context, registry, { trigger }, { if (!changingEditor) changeSource(it) }).apply {
            setText(source)
            registerDiagnosticProvider { container ->
                findings.forEach { d ->
                    val start = source.lines().take(d.line - 1).sumOf { it.length + 1 }
                    val end = (start + (source.lines().getOrNull(d.line - 1)?.length ?: 0)).coerceAtMost(source.length)
                    if (end > start) container.addDiagnostic(DiagnosticRegion(start, end, DiagnosticRegion.SEVERITY_WARNING))
                }
            }
        }
    }
    DisposableEffect(original.id) { onDispose { if (!deleted && !app.db.isDeleted(original.id)) app.db.save(latest); editor.release() } }
    LaunchedEffect(name, source, trigger, enabled, grants, timeout, group) { status = "Saving…"; delay(400); save() }
    LaunchedEffect(source) { delay(300); findings = withContext(Dispatchers.Default) { Diagnostics(registry).check(source) }; editor.invalidateDiagnostics() }
    LaunchedEffect(source, codeMode) {
        suggestion = null
        if (!suggesting || !codeMode) return@LaunchedEffect
        delay(800)
        val l = runCatching { editor.cursor.leftLine }.getOrNull() ?: return@LaunchedEffect
        if (editor.text.getLineString(l).isNotBlank()) return@LaunchedEffect
        val before = (0 until l).joinToString("\n") { editor.text.getLineString(it) }
        val next = withContext(Dispatchers.IO) { runCatching { dev.autom8.ai.CodeSuggest.suggest(app, before, trigger, name) { !isActive } }.getOrNull() }
        if (next != null && editor.cursor.leftLine == l && editor.text.getLineString(l).isBlank()) suggestion = l to next
    }
    LaunchedEffect(codeMode, blueprint) { app.db.set("settings", "editorMode.${original.id}", if (codeMode) "lua" else if (blueprint) "blueprint" else "blocks") }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch { try { withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri)!!.bufferedWriter().use { it.write(app.db.export(current())) } }; status = "Exported" } catch (e: Exception) { error = e.message } }
    }
    fun back() { if (save()) onBack() }
    BackHandler { back() }
    val missing = requiredGrants(registry, source, trigger) - grants
    val landscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    var testing by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(false) }
    var debug by remember { mutableStateOf(false) }
    var testLabel by remember { mutableStateOf<String?>(null) }
    var trying by remember { mutableStateOf(false) }
    var aiChange by remember { mutableStateOf(false) }
    fun runNow() { if (save()) { testLabel = null; running = System.currentTimeMillis(); Scheduler.enqueue(app, current()) } }
    fun runTest(src: String?, label: String, type: String = "manual", payload: Map<String, Any?> = emptyMap()) { if (save()) { testLabel = label; running = System.currentTimeMillis(); Scheduler.test(app, current(), src, type, payload) } }

    Scaffold(containerColor = MaterialTheme.colorScheme.background, topBar = {
        Column {
            TopAppBar(colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                title = {
                    Column(Modifier.clickable { rename = true }) {
                        Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(error ?: status, style = MaterialTheme.typography.labelSmall, color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                    }
                },
                navigationIcon = { IconButton(onClick = { back() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") } },
                actions = {
                    if (landscape) {
                        // The three views, as in portrait's switch: the one showing is highlighted.
                        Row(Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant, Square).padding(2.dp)) {
                            listOf(Triple("Blocks", Icons.Outlined.Widgets, !codeMode && !blueprint), Triple("Blueprint", Icons.Outlined.AccountTree, !codeMode && blueprint), Triple("Lua", Icons.Outlined.Code, codeMode)).forEach { (label, icon, on) ->
                                IconButton(onClick = { when (label) { "Lua" -> codeMode = true; "Blueprint" -> { codeMode = false; blueprint = true }; else -> { codeMode = false; blueprint = false } } },
                                    modifier = Modifier.size(40.dp).background(if (on) MaterialTheme.colorScheme.primary.copy(alpha = .14f) else androidx.compose.ui.graphics.Color.Transparent, Square)) {
                                    Icon(icon, "Show $label", tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        Spacer(Modifier.width(4.dp))
                        IconButton(onClick = { testing = true }) { Icon(Icons.Outlined.Science, "Test with sample event") }
                        IconButton(onClick = { runNow() }) { Icon(Icons.Outlined.PlayArrow, "Run") }
                    }
                    IconButton(enabled = codeMode || undo.isNotEmpty(), onClick = { if (codeMode) editor.undo() else { val previous = undo.last(); redo = redo + source; undo = undo.dropLast(1); source = previous } }) { Icon(Icons.AutoMirrored.Outlined.Undo, "Undo") }
                    IconButton(enabled = codeMode || redo.isNotEmpty(), onClick = { if (codeMode) editor.redo() else { val next = redo.last(); undo = undo + source; redo = redo.dropLast(1); source = next } }) { Icon(Icons.AutoMirrored.Outlined.Redo, "Redo") }
                    IconButton(onClick = { if (save()) aiChange = true }) { Icon(Icons.Outlined.AutoAwesome, "Change it with AI") }
                    IconButton(onClick = { settingsSheet = true }) {
                        BadgedBox(badge = { if (missing.isNotEmpty()) Badge() }) { Icon(Icons.Outlined.Tune, "Automation settings") }
                    }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, "Automation options") }
                        AppMenu(menu, { menu = false }) {
                            if (landscape) AppMenuItem(if (enabled) "Turn off" else "Turn on", if (enabled) Icons.Outlined.ToggleOn else Icons.Outlined.ToggleOff, onClick = { menu = false; enabled = !enabled; if (!enabled) Scheduler.cancel(app, original.id) })
                            AppMenuItem("Test with sample event…", Icons.Outlined.Science, onClick = { menu = false; testing = true })
                            AppMenuItem("Try without doing anything", Icons.Outlined.Visibility, onClick = { menu = false; if (save()) trying = true })
                            AppMenuItem("Rename", Icons.Outlined.DriveFileRenameOutline, onClick = { menu = false; rename = true })
                            AppMenuItem("Find and replace", Icons.Outlined.FindReplace, onClick = { menu = false; searching = true })
                            AppMenuItem("Export", Icons.Outlined.Share, onClick = { menu = false; if (save()) export.launch(name.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".autom8.json") })
                            AppMenuItem("Duplicate", Icons.Outlined.ContentCopy, onClick = { menu = false; app.db.save(current().copy(id = java.util.UUID.randomUUID().toString(), name = (name + " copy").take(120), enabled = false)); status = "Paused copy created" })
                            AppMenuItem("Version history", Icons.Outlined.History, onClick = { menu = false; save(); history = true })
                            AppMenuItem("Debug (step through)", Icons.Outlined.BugReport, onClick = { menu = false; if (save()) debug = true })
                            AppMenuItem("Run history", Icons.Outlined.ReceiptLong, onClick = { menu = false; if (save()) onActivity() })
                            if (remember { app.db.liveKeys(current().id).isNotEmpty() }) AppMenuItem("Saved values", Icons.Outlined.DataObject, onClick = { menu = false; if (save()) { DataFocus.value = current().id; dev.autom8.MainActivity.tab.value = DATA_TAB } })
                            AppMenuItem("Help", Icons.AutoMirrored.Outlined.HelpOutline, onClick = { menu = false; onDocs(if (codeMode) "lua" else if (blueprint) "blueprints" else "blocks") })
                            HorizontalDivider()
                            AppMenuItem("Delete automation", Icons.Outlined.Delete, onClick = { menu = false; deleting = true })
                        }
                    }
                })
            if (!landscape) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                SingleChoiceSegmentedButtonRow(Modifier.weight(1f)) {
                    SegmentedButton(!codeMode && !blueprint, { codeMode = false; blueprint = false }, segShape(0, 3), icon = {}) { Text("Blocks", maxLines = 1, softWrap = false) }
                    SegmentedButton(!codeMode && blueprint, { codeMode = false; blueprint = true }, segShape(1, 3), icon = {}) { Text("Blueprint", maxLines = 1, softWrap = false) }
                    SegmentedButton(codeMode, { codeMode = true }, segShape(2, 3), icon = {}) { Text("Lua", maxLines = 1, softWrap = false) }
                }
                Spacer(Modifier.width(12.dp))
                Text(if (enabled) "On" else "Off", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(end = 6.dp))
                Switch(enabled, { enabled = it; if (!it) Scheduler.cancel(app, original.id) })
            }
            // Notices above the steps: stacked on a tall screen, two to a row on a short (sideways) one so the steps keep their room.
            val notices: @Composable (Modifier) -> Unit = { cell ->
                androidx.compose.animation.AnimatedVisibility(missing.isNotEmpty(), cell, enter = AppearEnter, exit = AppearExit) { Callout("Needs access: " + missing.joinToString { AccessNames[it] ?: it }, Modifier.padding(top = 6.dp), icon = Icons.Outlined.Shield, color = Accent.Trigger, action = "Allow") { grants = grants + missing; Scheduler.cancel(app, original.id) } }
                // The last run didn't make it: say so here, where it can be fixed, with the reason and the way to its log.
                val lastBad = remember(original.id) { runCatching { app.db.runs().firstOrNull { it.automationId == original.id && it.state != "running" }?.takeIf { it.state in setOf("failed", "interrupted") && System.currentTimeMillis() - it.started < 7 * 86_400_000L } }.getOrNull() }
                if (lastBad != null) Callout("Last run (${java.text.SimpleDateFormat("EEE HH:mm", java.util.Locale.getDefault()).format(java.util.Date(lastBad.started))}) didn't finish: ${lastBad.error.lineSequence().firstOrNull().orEmpty().take(140).ifBlank { "no reason was recorded" }}", cell.padding(top = 6.dp), icon = Icons.Outlined.ErrorOutline, color = MaterialTheme.colorScheme.error, action = "See runs", onAction = onActivity)
                if (codeMode) ChainLinks(app, original.id, trigger)
                val held by produceState(false, enabled) { value = enabled && kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { dev.autom8.runtime.BatterySaver.waitingNow(app, original.id, false) }.getOrDefault(false) } }
                if (held) Callout("Waiting for the charger: the battery saver is holding it back while the battery is low. It is still on and runs when you plug in.", cell.padding(top = 6.dp))
                val namesake = remember(name) { app.db.automations().any { it.id != original.id && it.name.trim().equals(name.trim(), true) } }
                if (namesake) Callout("Another automation is also called “$name”. Anything that asks for it by name (a script, an add-on button, the assistant) can get the wrong one.", cell.padding(top = 6.dp), action = "Rename", onAction = { rename = true })
                // What it's likely to cost, before it's switched on (and measured once it has run).
                val cost by produceState<String?>(null, trigger, source.length / 200) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { dev.autom8.runtime.Energy.estimate(app, current()) }.getOrNull() } }
                if (!landscape) cost?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp)) }
                androidx.compose.animation.AnimatedVisibility(enabled && trigger in EngineTriggers && !RuntimeService.running, cell, enter = AppearEnter, exit = AppearExit) { Callout("The background engine is off, so this trigger won't fire.", icon = Icons.Outlined.PauseCircle, color = Accent.Trigger, action = "Turn on") { RuntimeService.start(app) } }
            }
            if (shortScreen()) FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = 2) { notices(Modifier.weight(1f)) }
            else Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { notices(Modifier.fillMaxWidth()) }
        }
    }, bottomBar = {
        Surface(tonalElevation = 3.dp) {
            Column(Modifier.navigationBarsPadding().imePadding()) {
                if (codeMode && suggestion != null) Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    val line = suggestion!!
                    AssistChip(onClick = {
                        runCatching {
                            val l = line.first.coerceAtMost(editor.lineCount - 1)
                            editor.text.replace(l, 0, l, editor.text.getColumnCount(l), line.second)
                            editor.setSelection(l, editor.text.getColumnCount(l))
                        }
                        suggestion = null
                    }, label = { Text(line.second.trim(), fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                        leadingIcon = { Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(16.dp)) }, modifier = Modifier.weight(1f).semantics { contentDescription = "Suggested next line: ${line.second.trim()}. Tap to insert" })
                    IconButton(onClick = { suggestion = null }) { Icon(Icons.Outlined.Close, "Dismiss suggestion") }
                }
                if (codeMode) LuaKeyBar(editor, onInsertMenu = { picker = it }, onFormat = {
                    val line = editor.cursor.leftLine
                    changeSource(LuaFormat.reindent(source)); editor.post { runCatching { editor.setSelection(line.coerceAtMost(editor.lineCount - 1), editor.text.getColumnCount(line.coerceAtMost(editor.lineCount - 1))) } }
                })
                if (!landscape) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = {
                        scope.launch {
                            val snapshot = source; status = "Checking…"
                            val syntax = withContext(Dispatchers.IO) { LuaEngine(app, app.db, app.registry, app.secrets).syntax(snapshot) }
                            if (source == snapshot) { error = syntax; status = syntax ?: if (findings.isEmpty()) "No problems found" else "${findings.size} warning(s)" }
                        }
                    }, modifier = Modifier.weight(1f)) { Icon(Icons.Outlined.Rule, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Check") }
                    FilledTonalIconButton(onClick = { testing = true }) { Icon(Icons.Outlined.Science, "Test with sample event") }
                    Button(onClick = { runNow() }, modifier = Modifier.weight(1f)) { Icon(Icons.Outlined.PlayArrow, null); Spacer(Modifier.width(4.dp)); Text("Run") }
                }
            }
        }
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (codeMode && findings.isNotEmpty()) Surface(color = MaterialTheme.colorScheme.errorContainer) {
                Text("Line ${findings.first().line}: ${findings.first().message}" + if (findings.size > 1) "  (+${findings.size - 1} more)" else "", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.fillMaxWidth().padding(8.dp))
            }
            if (codeMode) AndroidView(factory = { editor }, modifier = Modifier.fillMaxSize(), update = {
                if (it.text.toString() != source) { changingEditor = true; it.setText(source); changingEditor = false }
            })
            else if (blueprint) BlueprintScreen(app, original.id, source, trigger, onTrigger = { triggerSheet = true }, onTest = { src, label -> runTest(src, label) }) { next ->
                if (next != source) { app.db.set("source_history", original.id + "." + System.currentTimeMillis(), source); changeSource(next) }
            }
            else BlocksScreen(app, original.id, source, trigger, onTrigger = { triggerSheet = true }, onTriggerOptions = { triggerOptions = trigger }, onTest = { src, label -> runTest(src, label) }) { next ->
                if (next != source) { app.db.set("source_history", original.id + "." + System.currentTimeMillis(), source); changeSource(next) }
            }
        }
    }

    if (rename) {
        var text by remember { mutableStateOf(name) }
        AppDialog(onDismissRequest = { rename = false }, title = { Text("Name") }, text = {
            // A name another automation has would make references and "run Name" ambiguous, so it gets a number.
            val taken = remember(text) { text.isNotBlank() && !text.trim().equals(name.trim(), true) && app.db.automations().any { it.id != original.id && it.name.trim().equals(text.trim(), true) } }
            OutlinedTextField(text, { text = it.take(120) }, singleLine = true, label = { Text("Automation name") }, isError = taken,
                supportingText = if (taken) {{ Text("Another automation is called that, so this one will be saved as “${dev.autom8.data.AutomationRefs.free(app.db, text, original.id)}”.") }} else null) },
            confirmButton = { TextButton(onClick = { if (text.isNotBlank()) { name = text; rename = false } }) { Text("Save") } }, dismissButton = { TextButton(onClick = { rename = false }) { Text("Cancel") } })
    }
    if (deleting) ConfirmDialog("Delete $name?", "The automation and its private data will be removed. Shared data and history stay.", "Delete", onDismiss = { deleting = false }) { deleted = true; Scheduler.delete(app, original.id); deleting = false; onBack() }
    if (groupPicker) GroupPicker(app.db.automations().map { it.group }.filter { it.isNotEmpty() }.distinct().sorted(), group, onDismiss = { groupPicker = false }) { group = it; groupPicker = false }
    if (triggerSheet) TriggerSheet(trigger, onDismiss = { triggerSheet = false }) { setTrigger(it); triggerSheet = false; if (it in TriggersWithOptions) triggerOptions = it }
    triggerOptions?.let { t -> TriggerSettingsDialog(app, original.id, t) { triggerOptions = null; save(); dev.autom8.runtime.Clock.schedule(app) } }
    if (settingsSheet) AutomationSettingsSheet(app, original.id, trigger, timeout, grants, requiredGrants(registry, source, trigger),
        group, onGroup = { settingsSheet = false; groupPicker = true },
        onDismiss = { settingsSheet = false }, onTrigger = { settingsSheet = false; triggerSheet = true }, onTimeout = { timeout = it },
        onGrants = { grants = it; Scheduler.cancel(app, original.id) })
    picker?.let { initial ->
        ReferencePicker(app, initialTab = initial, onDismiss = { picker = null }, onSelect = { path ->
            val c = registry.capabilities().find { it.path == path }
            val insert = if (c != null) snippet(c, registry) else path
            editor.insertText(insert, insert.length); picker = null
        })
    }
    if (searching) FindReplaceDialog(onDismiss = { searching = false }, onReplaceAll = { find, replace -> changeSource(source.replace(find, replace)) }, onFind = { find ->
        val index = source.indexOf(find)
        if (index >= 0) { codeMode = true; val line = source.take(index).count { it == '\n' }; val column = index - (source.lastIndexOf('\n', index - 1) + 1); editor.post { editor.setSelection(line, column) }; status = "Found on line ${line + 1}" } else status = "No match"
    })
    if (testing) TestEventSheet(app, original.id, trigger, onDismiss = { testing = false }) { payload -> testing = false; runTest(null, "sample event", trigger, payload) }
    if (history) VersionHistoryDialog(app, original.id, source, onDismiss = { history = false }) { restored -> history = false; changeSource(restored); status = "Version restored" }
    if (aiChange) AiChangeDialog(app, current(), onDismiss = { aiChange = false }) { d ->
        aiChange = false
        val a = d.automation
        if (a.name != name) name = a.name
        if (a.group != group) group = a.group
        if (a.trigger != trigger) trigger = a.trigger
        if (d.options != dev.autom8.runtime.TriggerOptions.get(app, original.id)) dev.autom8.runtime.TriggerOptions.set(app, original.id, d.options)
        changeSource(a.source)
        // New access it needs is asked for the usual way (the "Needs access" bar), never given by itself.
        status = d.changed.ifBlank { "Changed with AI" }.take(120)
    }
    if (debug) DebuggerSheet(app, current(), onDismiss = { debug = false })
    if (trying) TrySheet(app, name, onDismiss = { trying = false }) { listOf(TryMode.run(app, latest, trigger, samplePayload(app, original.id, trigger))) }
    running?.let { since -> RunSheet(app, original.id, since, if (testLabel != null) "test" else trigger, testLabel, onDismiss = { running = null }, onHistory = { running = null; if (save()) onActivity() }) }
}


@Composable private fun FindReplaceDialog(onDismiss: () -> Unit, onReplaceAll: (String, String) -> Unit, onFind: (String) -> Unit) {
    var find by remember { mutableStateOf("") }
    var replace by remember { mutableStateOf("") }
    AppDialog(onDismissRequest = onDismiss, title = { Text("Find and replace") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { OutlinedTextField(find, { find = it }, label = { Text("Find") }, singleLine = true); OutlinedTextField(replace, { replace = it }, label = { Text("Replace with") }, singleLine = true) }
    }, confirmButton = { TextButton(enabled = find.isNotEmpty(), onClick = { onReplaceAll(find, replace); onDismiss() }) { Text("Replace all") } },
        dismissButton = { TextButton(enabled = find.isNotEmpty(), onClick = { onFind(find); onDismiss() }) { Text("Find") } })
}

/** One automation's settings: a short overview, each topic on its own page. */
@Composable private fun AutomationSettingsSheet(
    app: Autom8App, id: String, trigger: String, timeout: Int, grants: Set<String>, needed: Set<String>, group: String, onGroup: () -> Unit,
    onDismiss: () -> Unit, onTrigger: () -> Unit, onTimeout: (Int) -> Unit, onGrants: (Set<String>) -> Unit
) {
    var section by remember { mutableStateOf<String?>(null) }
    BackHandler(section != null) { section = null }
    var policy by remember { mutableStateOf(dev.autom8.runtime.RunPolicy.get(app, id)) }
    fun update(p: dev.autom8.runtime.RunPolicy.Policy) { policy = p; dev.autom8.runtime.RunPolicy.set(app, id, p) }
    ModalBottomSheet(sheetState = sheetState(), onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainerLow, dragHandle = { BottomSheetDefaults.DragHandle(color = MaterialTheme.colorScheme.primary.copy(alpha = .5f)) }) {
        Column(Modifier.padding(horizontal = 16.dp).verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
            val titles = mapOf("when" to "When it runs", "fails" to "If it fails", "limits" to "Limits and AI budget", "access" to "Access", "tile" to "Quick Settings tile", "insights" to "Insights")
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (section != null) IconButton(onClick = { section = null }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
                Text(section?.let { titles[it] } ?: "Automation settings", style = MaterialTheme.typography.titleLarge)
            }
            when (section) {
                null -> {
                    SectionHeader("What it does")
                    var description by remember { mutableStateOf(app.db.get("settings", "description.$id") as? String ?: "") }
                    OutlinedTextField(description, { description = it.take(300); app.db.set("settings", "description.$id", description.trim().ifEmpty { null }) }, Modifier.fillMaxWidth(), minLines = 2, placeholder = { Text("A line about what it's for") })
                    Spacer(Modifier.height(14.dp))
                    val only = listOfNotNull(if (policy.minBattery > 0) "battery ${policy.minBattery}%+" else null, if (policy.chargingOnly) "charging" else null, if (policy.wifiOnly) "on Wi-Fi" else null)
                    val limits = listOfNotNull(if (policy.maxRunsPerDay > 0) "${policy.maxRunsPerDay} runs a day" else null, if (policy.maxDataMb > 0) "${policy.maxDataMb.toString().removeSuffix(".0")} MB a day" else null,
                        if (policy.maxUsdDay > 0) "$${policy.maxUsdDay.toString().removeSuffix(".0")} AI a day" else null, if (policy.maxUsdMonth > 0) "$${policy.maxUsdMonth.toString().removeSuffix(".0")} AI a month" else null)
                    val slot = remember(section) { dev.autom8.system.QuickTiles.slotOf(app, id) }
                    val missing = needed.count { it !in grants }
                    RowGroup {
                        ListRow("When it runs", triggerInfo(trigger).label + if (only.isEmpty()) "" else " · only when ${only.joinToString(", ")}", triggerInfo(trigger).icon, Accent.Trigger, onClick = { section = "when" })
                        RowDivider()
                        ListRow("If it fails", (if (policy.retries == 0) "No retries" else "Tries again ${policy.retries}×") + " · stops after ${timeout} s", Icons.Outlined.Replay, onClick = { section = "fails" })
                        RowDivider()
                        ListRow("Limits and AI budget", if (limits.isEmpty()) "No limits" else limits.joinToString(" · "), Icons.Outlined.Speed, onClick = { section = "limits" })
                        RowDivider()
                        ListRow("Access", if (needed.isEmpty()) "Needs nothing special" else if (missing > 0) "$missing of ${needed.size} needed not allowed" else "${needed.size} allowed", Icons.Outlined.AdminPanelSettings,
                            if (missing > 0) Accent.Trigger else MaterialTheme.colorScheme.primary, onClick = { section = "access" })
                        RowDivider()
                        ListRow("Group", group.ifEmpty { "No group" }, Icons.Outlined.Folder, onClick = onGroup)
                        RowDivider()
                        ListRow("Quick Settings tile", if (slot == null) "Not on a tile" else "On tile ${slot.index}", Icons.Outlined.Widgets, onClick = { section = "tile" })
                        RowDivider()
                        ListRow("Insights", "Runs, success rate and time taken", Icons.Outlined.Insights, onClick = { section = "insights" })
                    }
                }
                "when" -> {
                    SectionHeader("Trigger")
                    RowGroup { ListRow(triggerInfo(trigger).label, triggerInfo(trigger).description, triggerInfo(trigger).icon, Accent.Trigger, onClick = onTrigger) }
                    ExtraTriggers(app, id)
                    ConditionsEditor(app, id)
                    SectionHeader("Only run automatically when")
                    RowGroup {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(if (policy.minBattery == 0) "Any battery level" else "Battery is at least ${policy.minBattery}% (or charging)", style = MaterialTheme.typography.bodyLarge)
                            Slider(policy.minBattery.toFloat(), { update(policy.copy(minBattery = (it / 5).toInt() * 5)) }, valueRange = 0f..90f)
                            Row(verticalAlignment = Alignment.CenterVertically) { Text("The phone is charging", Modifier.weight(1f)); Switch(policy.chargingOnly, { update(policy.copy(chargingOnly = it)) }) }
                            Row(verticalAlignment = Alignment.CenterVertically) { Text("On Wi-Fi (not mobile data)", Modifier.weight(1f)); Switch(policy.wifiOnly, { update(policy.copy(wifiOnly = it)) }) }
                        }
                    }
                }
                "fails" -> {
                    SectionHeader("Try again")
                    RowGroup {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                                listOf(0, 1, 2, 3, 5).forEachIndexed { i, n -> SegmentedButton(policy.retries == n, { update(policy.copy(retries = n)) }, segShape(i, 5)) { Text(if (n == 0) "Never" else "${n}×") } }
                            }
                            if (policy.retries > 0) {
                                Text("First retry after ${policy.retryDelay} s, then twice as long each time", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Slider(policy.retryDelay.toFloat(), { update(policy.copy(retryDelay = it.toInt())) }, valueRange = 10f..600f)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) { Text("Notify me when it fails", Modifier.weight(1f)); Switch(policy.notifyOnFailure, { update(policy.copy(notifyOnFailure = it)) }) }
                        }
                    }
                    SectionHeader("Time limit")
                    RowGroup {
                        Column(Modifier.padding(16.dp)) {
                            Text("Stop a run after $timeout seconds", style = MaterialTheme.typography.bodyLarge)
                            Slider(timeout.toFloat(), { onTimeout(it.toInt().coerceIn(1, 600)) }, valueRange = 5f..600f)
                            Text("Covers waits and web requests. Up to 10 minutes.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                "limits" -> {
                    val usage = remember { dev.autom8.runtime.RunPolicy.usage(app, id) }
                    SectionHeader("Each day")
                    RowGroup {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedTextField(if (policy.maxRunsPerDay == 0) "" else policy.maxRunsPerDay.toString(), { update(policy.copy(maxRunsPerDay = it.filter { c -> c.isDigit() }.take(5).toIntOrNull() ?: 0)) }, Modifier.weight(1f), label = { Text("Max runs/day") }, placeholder = { Text("No limit") }, singleLine = true)
                                OutlinedTextField(if (policy.maxDataMb == 0.0) "" else policy.maxDataMb.toString().removeSuffix(".0"), { update(policy.copy(maxDataMb = it.filter { c -> c.isDigit() || c == '.' }.toDoubleOrNull() ?: 0.0)) }, Modifier.weight(1f), label = { Text("Max data MB/day") }, placeholder = { Text("No limit") }, singleLine = true)
                            }
                            Text("Today: ${usage.runs} run${if (usage.runs == 1) "" else "s"} · ${"%.1f".format(usage.bytes / 1e6)} MB. Runs you start yourself aren't limited.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    SectionHeader("AI budget")
            RowGroup {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val spentToday = remember { dev.autom8.ai.Spend.day(app, id) }; val spentMonth = remember { dev.autom8.ai.Spend.month(app, id) }
                    Text("Spent on AI: ${dev.autom8.ai.Spend.usd(spentToday.usd)} today · ${dev.autom8.ai.Spend.usd(spentMonth.usd)} this month (${spentMonth.calls} calls)", style = MaterialTheme.typography.bodyMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(if (policy.maxUsdDay == 0.0) "" else policy.maxUsdDay.toString().removeSuffix(".0"), { update(policy.copy(maxUsdDay = it.filter { c -> c.isDigit() || c == '.' }.toDoubleOrNull() ?: 0.0)) }, Modifier.weight(1f), label = { Text("$ per day") }, placeholder = { Text("No limit") }, singleLine = true, prefix = { Text("$") })
                        OutlinedTextField(if (policy.maxUsdMonth == 0.0) "" else policy.maxUsdMonth.toString().removeSuffix(".0"), { update(policy.copy(maxUsdMonth = it.filter { c -> c.isDigit() || c == '.' }.toDoubleOrNull() ?: 0.0)) }, Modifier.weight(1f), label = { Text("$ per month") }, placeholder = { Text("No limit") }, singleLine = true, prefix = { Text("$") })
                    }
                    if (policy.maxUsdDay > 0 || policy.maxUsdMonth > 0) {
                        Text("When it's reached", style = MaterialTheme.typography.bodyMedium)
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                            SegmentedButton(policy.overBudget == "free", { update(policy.copy(overBudget = "free")) }, segShape(0, 2)) { Text("Use free models") }
                            SegmentedButton(policy.overBudget == "stop", { update(policy.copy(overBudget = "stop")) }, segShape(1, 2)) { Text("Stop AI steps") }
                        }
                        Text(if (policy.overBudget == "free") "Carries on with an on-device model (or your Gemini app) until the budget resets." else "AI steps fail with “budget reached” until it resets.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text("Estimated from list prices; on-device models and the Gemini app are free. Applies to runs you start yourself too.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
                }
                "access" -> {
                    Text("Turn on only what this automation needs.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp, bottom = 8.dp))
                    var others by remember { mutableStateOf(false) }
                    val used = AccessNames.keys.filter { it in needed || it in grants }
                    val rest = AccessNames.keys.filter { it !in used }
                    @Composable fun rows(keys: List<String>) = RowGroup {
                        keys.forEachIndexed { i, key ->
                            if (i > 0) RowDivider()
                            ListRow(AccessNames.getValue(key), if (key in needed) (if (key in grants) "Used by this automation" else "Used by this automation · not allowed") else "Allowed, not used by its steps".takeIf { key in grants }, accessIcon(key),
                                if (key in needed && key !in grants) Accent.Trigger else MaterialTheme.colorScheme.primary,
                                trailing = { Switch(key in grants, { v -> onGrants(if (v) grants + key else grants - key) }) })
                        }
                    }
                    if (used.isEmpty()) Text("Its steps don't need any special access.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 8.dp)) else rows(used)
                    if (rest.isNotEmpty()) {
                        SectionHeader(if (others) "Other access" else "Other access · ${rest.size}", action = if (others) "Hide" else "Show", onAction = { others = !others })
                        if (others) rows(rest)
                    }
                    if (trigger == "messages.received" || "messagesRead" in grants || "messagesSend" in grants) {
                        SectionHeader("Approved conversations")
                        var targets by remember { mutableStateOf(app.integrations.targets(id)) }
                        RowGroup { Column(Modifier.padding(8.dp)) { ContactTargets(app, targets) { targets = it; app.integrations.setTargets(id, it); Scheduler.cancel(app, id) } } }
                    }
                    Text("Android permissions (like notification access) are set up separately in Settings.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp))
                    RecentUse(app, dev.autom8.runtime.PermissionUse.ownerOf(id, null), null)
                }
                "tile" -> QuickTileSection(app, id)
                "insights" -> AutomationInsights(app, id)
            }
        }
    }
}
private fun accessIcon(key: String) = when (key) {
    "messagesRead", "messagesSend" -> Icons.Outlined.Forum; "memory" -> Icons.Outlined.Psychology; "ai" -> Icons.Outlined.AutoAwesome; "speech" -> Icons.Outlined.RecordVoiceOver
    "network" -> Icons.Outlined.Public; "notifications" -> Icons.Outlined.Notifications; "launch" -> Icons.Outlined.OpenInNew; "secrets" -> Icons.Outlined.Key
    "notificationEvents" -> Icons.Outlined.NotificationsActive; "sharedData" -> Icons.Outlined.Storage; "deviceControl" -> Icons.Outlined.VolumeUp; "settings" -> Icons.Outlined.Tune
    "uiControl" -> Icons.Outlined.Accessibility; "phoneCalls" -> Icons.Outlined.Call; "microphone" -> Icons.Outlined.Mic; "automations" -> Icons.Outlined.AutoAwesome; "gestures" -> Icons.Outlined.Gesture; "media" -> Icons.Outlined.MusicNote; "android" -> Icons.Outlined.Apps; "devices" -> Icons.Outlined.DevicesOther; else -> Icons.Outlined.AdminPanelSettings
}

/** Live output of the run started from the editor. */
@Composable internal fun RunSheet(app: Autom8App, automationId: String, since: Long, trigger: String, label: String?, onDismiss: () -> Unit, onHistory: () -> Unit) {
    var run by remember { mutableStateOf<Run?>(null) }
    var logs by remember { mutableStateOf<List<Entry>>(emptyList()) }
    LaunchedEffect(since) {
        while (true) {
            run = app.db.runs().filter { it.automationId == automationId && it.started >= since - 2000 }.minByOrNull { it.started }
            run?.let { logs = app.db.logs(it.id) }
            delay(500)
        }
    }
    ModalBottomSheet(sheetState = sheetState(), onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainerLow, dragHandle = { BottomSheetDefaults.DragHandle(color = MaterialTheme.colorScheme.primary.copy(alpha = .5f)) }) {
        Column(Modifier.fillMaxHeight(.75f)) {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (label != null) "Test run" else "Run output", style = MaterialTheme.typography.titleLarge)
                    label?.let { Text("Ran $it · messages and replies are simulated, not sent", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                run?.let { StatusPill(runLabel(it.state), runColor(it.state)) } ?: StatusPill("Starting", MaterialTheme.colorScheme.primary)
                TextButton(onClick = onHistory) { Text("History") }
            }
            if (run == null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp))
            if (trigger != "manual" && trigger != "test") Callout(if (trigger == "messages.received") "Run starts the flow by hand, so there's no incoming message: reply steps will fail. Use the test button (⚗) to try it with a sample message instead." else "Run starts the flow by hand, so trigger details (event.…) describe a manual run, not a real “${triggerLabel(trigger)}”.",
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp), icon = Icons.Outlined.Info)
            RunLog(app, run, logs)
        }
    }
}

internal fun snippet(c: Capability, registry: Registry): String {
    fun value(p: Parameter): String = when {
        p.type.startsWith("symbol:") -> registry.symbols().firstOrNull { it.path.substringBeforeLast('.') == p.type.removePrefix("symbol:") && it.available }?.path ?: "nil"
        p.type == "number" -> "0"; p.type == "boolean" -> "false"; p.type == "table" -> "{}"; p.type == "function" -> "function(event)\n  \nend"; else -> "\"\""
    }
    if (c.path == "events.on") return "events.on(events.types.Manual, function(event)\n  \nend)"
    val args = if (c.positional) c.parameters.filter { it.required }.joinToString(", ") { value(it) } else if (c.parameters.isEmpty()) "" else "{\n" + c.parameters.filter { it.required }.joinToString(",\n") { "  ${it.name} = ${value(it)}" } + "\n}"
    return "${c.path}($args)"
}

/** Builds a made-up trigger event so a flow can be tried without waiting for the real thing. Nothing is sent. */
@Composable internal fun TestEventSheet(app: Autom8App, automationId: String, trigger: String, onDismiss: () -> Unit, onRun: (Map<String, Any?>) -> Unit) {
    val info = triggerInfo(trigger)
    var text by remember { mutableStateOf(if (trigger == "messages.received") "hey, you around later?" else "") }
    var sender by remember { mutableStateOf("Alex") }
    var title by remember { mutableStateOf("Sample title") }
    var percent by remember { mutableStateOf("15") }
    var appPath by remember { mutableStateOf("") }
    var picking by remember { mutableStateOf(false) }
    val targets = remember { app.integrations.targets(automationId).mapNotNull { id -> runCatching { app.integrations.chat(id) }.getOrNull() } }
    var chatId by remember { mutableStateOf(targets.firstOrNull()?.id ?: "") }
    val shared = remember { app.db.sharedData() }
    var key by remember { mutableStateOf(shared.firstOrNull()?.name ?: "") }
    // For triggers without their own form: one box for each detail the trigger carries, filled with something believable.
    val fields = remember(trigger) { if (trigger in setOf("messages.received", "notification.received", "battery.changed", "app.foreground", "data.changed")) emptyList() else eventFields(trigger) }
    val made = remember(trigger) { androidx.compose.runtime.mutableStateMapOf<String, String>().apply { val o = dev.autom8.runtime.TriggerOptions.get(app, automationId)
        fields.forEach { (name, _) -> val k = name.removePrefix("event."); put(k, sampleFor(trigger, o, k)) } } }
    EditorDialog("Test with a sample event", onDismiss, applyLabel = "Run test", icon = Icons.Outlined.Science, color = Accent.Trigger, subtitle = info.label, onApply = {
        val payload: Map<String, Any?> = when (trigger) {
            "messages.received" -> {
                require(text.isNotBlank()) { "Type a sample message" }
                val chat = targets.find { it.id == chatId }
                mapOf("text" to text, "sender" to sender.ifBlank { "Test sender" }, "conversationId" to (chat?.id ?: ""), "conversation" to chat?.let { mapOf("__symbol" to "chats.${it.alias}") },
                    "app" to null, "isGroup" to (chat?.group ?: false), "canReply" to true)
            }
            "notification.received" -> mapOf("title" to title, "text" to text, "app" to appPath.ifBlank { null }?.let { mapOf("__symbol" to it) }, "package" to app.registry.symbols().find { it.path == appPath }?.canonical)
            "battery.changed" -> mapOf("percent" to (percent.toIntOrNull() ?: error("Enter a number")))
            "app.foreground" -> mapOf("app" to appPath.ifBlank { null }?.let { mapOf("__symbol" to it) }, "package" to app.registry.symbols().find { it.path == appPath }?.canonical)
            "data.changed" -> mapOf("key" to key.ifBlank { null }?.let { mapOf("__symbol" to "data.keys.$it") }, "origin" to "test")
            // Every other trigger: the details it carries, as typed here (numbers stay numbers).
            else -> made.entries.associate { (k, v) -> k to typedSample(v) }
        }
        onRun(payload)
    }) {
        Callout("Runs the whole flow as if this just happened, even while it's turned off. Replies and messages are simulated: the AI still writes its reply, but nothing is sent.", icon = Icons.Outlined.Info)
        when (trigger) {
            "messages.received" -> {
                if (targets.isNotEmpty()) FieldGroup("Conversation", "Its memory is used for AI replies.") { Choice("Conversation", chatId, listOf("" to "None (made up)") + targets.map { it.id to it.title }) { chatId = it } }
                OutlinedTextField(sender, { sender = it }, label = { Text("From") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(text, { text = it }, label = { Text("Message") }, minLines = 2, modifier = Modifier.fillMaxWidth())
            }
            "notification.received" -> {
                OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) { Text(appPath.removePrefix("apps.").ifBlank { "Choose the app" }) }
                OutlinedTextField(title, { title = it }, label = { Text("Title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(text, { text = it }, label = { Text("Text") }, minLines = 2, modifier = Modifier.fillMaxWidth())
            }
            "battery.changed" -> OutlinedTextField(percent, { percent = it.filter { c -> c.isDigit() }.take(3) }, label = { Text("Battery percent") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            "app.foreground" -> OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) { Text(appPath.removePrefix("apps.").ifBlank { "Choose the app that opened" }) }
            "data.changed" -> if (shared.isEmpty()) Text("No shared values exist yet.") else Choice("Changed value", key, shared.map { it.name to it.name }) { key = it }
            else -> if (fields.isEmpty()) Text("This trigger doesn't carry any details, so the test simply runs the flow as if it had just happened.", style = MaterialTheme.typography.bodyMedium)
                else { Text("Make up what happened. These are the details this trigger hands to the flow:", style = MaterialTheme.typography.bodyMedium)
                    fields.forEach { (name, what) -> val k = name.removePrefix("event.")
                        OutlinedTextField(made[k].orEmpty(), { made[k] = it.take(200) }, label = { Text(what) }, singleLine = true, modifier = Modifier.fillMaxWidth()) } }
        }
    }
    if (picking) ReferencePicker(app, namespace = "apps", onDismiss = { picking = false }, onSelect = { appPath = it; picking = false })
}

/** Put this automation on one of the Quick Settings tiles (run it, or switch it on/off, from the pull-down panel). */
@Composable private fun QuickTileSection(app: Autom8App, id: String) {
    val activity = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
    var slot by remember { mutableStateOf(dev.autom8.system.QuickTiles.slotOf(app, id)) }
    RowGroup {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(if (slot == null) "Add it to the pull-down Quick Settings panel" else "On Autom8 tile ${slot!!.index}", style = MaterialTheme.typography.bodyLarge)
            val slots = remember(slot) { dev.autom8.system.QuickTiles.slots(app) }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                FilterChip(slot == null, { dev.autom8.system.QuickTiles.slotOf(app, id)?.let { dev.autom8.system.QuickTiles.assign(app, it.index, null) }; slot = null }, label = { Text("None") })
                slots.forEach { sl ->
                    val other = sl.automationId != null && sl.automationId != id
                    FilterChip(slot?.index == sl.index, {
                        dev.autom8.system.QuickTiles.assign(app, sl.index, id, slot?.mode ?: "run"); slot = dev.autom8.system.QuickTiles.slotOf(app, id)
                        activity?.let { dev.autom8.system.QuickTiles.requestAdd(it, sl.index, app.db.automation(id)?.name ?: "Autom8") }
                    }, label = { Text("Tile ${sl.index}" + if (other) " ·" else "") })
                }
            }
            slot?.let { sl ->
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(sl.mode == "run", { dev.autom8.system.QuickTiles.assign(app, sl.index, id, "run"); slot = dev.autom8.system.QuickTiles.slotOf(app, id) }, segShape(0, 2)) { Text("Tap runs it") }
                    SegmentedButton(sl.mode == "toggle", { dev.autom8.system.QuickTiles.assign(app, sl.index, id, "toggle"); slot = dev.autom8.system.QuickTiles.slotOf(app, id) }, segShape(1, 2)) { Text("Tap turns it on/off") }
                }
            }
            Text("Tiles marked · already hold another automation (choosing one replaces it). If the tile isn't in your panel yet, edit Quick Settings and drag in “Autom8 tile N”.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A trigger detail as typed: numbers stay numbers, true/false become yes/no values. */
private fun typedSample(v: String): Any = v.trim().toLongOrNull() ?: v.trim().toDoubleOrNull() ?: when (v.trim().lowercase()) { "true" -> true; "false" -> false; else -> v.trim() }

/** A detail's starting value: from the trigger's own settings where it has one, else something believable. */
private fun sampleFor(trigger: String, o: Map<String, Any?>, k: String): String =
    (if (trigger == "automation.finished" && k == "id") o["automation"] else o[k])?.toString()?.takeIf { it.isNotBlank() } ?: sampleValue(k)

/** A made-up event for [trigger], without asking: what the test sheet starts with. Used to try things with nothing done for real. */
internal fun samplePayload(app: Autom8App, optionsId: String, trigger: String): Map<String, Any?> {
    val o = dev.autom8.runtime.TriggerOptions.get(app, optionsId)
    return when (trigger) {
        "manual" -> emptyMap()
        "messages.received" -> mapOf("text" to "hey, you around later?", "sender" to "Alex", "conversationId" to "", "isGroup" to false, "canReply" to true)
        "notification.received" -> mapOf("title" to "Sample title", "text" to "Sample text")
        "battery.changed" -> mapOf("percent" to 15)
        "call.ended" -> mapOf("missed" to true, "number" to "+15550100", "name" to "Alex", "seconds" to 0)
        "data.changed" -> mapOf("origin" to "test")
        else -> eventFields(trigger).map { it.first.removePrefix("event.") }.filter { it != "time" }.associateWith { typedSample(sampleFor(trigger, o, it)) }
    }
}

/** Something believable for a trigger's detail, by its name (the person can change it before running the test). */
private fun sampleValue(key: String): String = when (key) {
    "succeeded" -> "true"; "result", "error" -> ""
    "percent" -> "15"; "bpm" -> "128"; "resting" -> "62"; "steps" -> "8200"; "goal" -> "8000"; "minutes" -> "65"; "minutesAsleep" -> "410"; "hours" -> "6.8"; "below" -> "20"; "limit" -> "120"
    "name", "device" -> "Galaxy Buds"; "button" -> "Torch"; "gesture" -> "Circle"; "direction" -> "up"; "text" -> "Sample text"; "title" -> "Sample title"; "place" -> "Home"; "distance" -> "40"
    "appName" -> "YouTube"; "package" -> "com.google.android.youtube"; "lat" -> "51.5074"; "lon" -> "-0.1278"; "address" -> "10 Sample Street"; "score" -> "0.9"; "force" -> "3.2"; "missed" -> "false"
    else -> "sample"
}

/** "Runs after Morning routine" / "Then: Evening lights runs after this": the chain links of an automation, in a line or two. */
@Composable internal fun ChainLinks(app: Autom8App, id: String, trigger: String) {
    val links = remember(id, trigger) {
        val before = TriggerSlots.of(app, app.db.automation(id) ?: return@remember emptyList<String>()).filter { it.trigger == Chains.TRIGGER }
            .mapNotNull { TriggerOptions.summaryFor(app, it.trigger, it.optionsId) }
        val after = Chains.followers(app, id).map { it.name }
        before + listOfNotNull(after.takeIf { it.isNotEmpty() }?.let { "Then runs: " + it.joinToString(", ") })
    }
    links.forEach { Text(it, style = MaterialTheme.typography.labelMedium, color = Accent.Trigger, maxLines = 2, overflow = TextOverflow.Ellipsis) }
}
