@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
package dev.autom8.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import dev.autom8.data.*
import dev.autom8.workflow.LuaSyntax
import kotlinx.coroutines.delay
import java.util.UUID

/** Everything automations keep: the values they store (shared ones and each automation's own) and their files. */
@Composable internal fun DataScreen(modifier: Modifier, app: Autom8App, onChanged: () -> Unit, onMessage: (String) -> Unit) {
    var files by rememberSaveable { mutableStateOf(false) }
    Column(modifier.fillMaxSize()) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
            SegmentedButton(!files, { files = false }, segShape(0, 2), icon = { Icon(Icons.Outlined.DataObject, null, Modifier.size(18.dp)) }) { Text("Values") }
            SegmentedButton(files, { files = true }, segShape(1, 2), icon = { Icon(Icons.Outlined.FolderOpen, null, Modifier.size(18.dp)) }) { Text("Files") }
        }
        if (files) AssetsTab(Modifier.weight(1f), app, onMessage) else Values(Modifier.weight(1f), app, onChanged, onMessage)
    }
}

private const val SHARED = "shared"
private fun preview(v: Any?) = if (v is String) v else Json.encode(v)
private fun typeOf(v: Any?) = when (v) { is String -> "string"; is Number -> "number"; is Boolean -> "boolean"; is List<*> -> "array"; else -> "object" }
private fun typeLabel(type: String) = when (type) { "string" -> "Text"; "number" -> "Number"; "boolean" -> "True/false"; "array" -> "List"; else -> "Object" }
private fun typeColor(type: String) = when (type) { "number" -> Accent.Device; "boolean" -> Accent.Logic; "object", "array" -> Accent.Variable; else -> Accent.Messages }

/** One stored value being created or changed: [scope] is [SHARED] or the id of the automation it belongs to. */
private data class Editing(val scope: String, val key: String, val value: Any?, val shared: DataValue? = null, val isNew: Boolean = false)
/** An automation whose saved values Data should open at (asked for from its editor). */
internal val DataFocus = mutableStateOf<String?>(null)
private class Stored(val shared: List<DataValue>, val owned: List<Pair<dev.autom8.data.Automation, Map<String, Any?>>>, val automations: List<dev.autom8.data.Automation>)

@Composable private fun Values(modifier: Modifier, app: Autom8App, onChanged: () -> Unit, onMessage: (String) -> Unit) {
    var tick by remember { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var editing by remember { mutableStateOf<Editing?>(null) }
    var deleting by remember { mutableStateOf<Editing?>(null) }
    // Each automation's own values are folded under its name; the one asked for from its editor opens by itself.
    var unfolded by rememberSaveable { mutableStateOf(setOf<String>()) }
    DataFocus.value?.let { id -> LaunchedEffect(id) { unfolded = unfolded + id; DataFocus.value = null } }
    Polling(2000) { tick++ }
    val stored by produceState<Stored?>(null, tick) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching {
            val all = app.db.automations()
            Stored(app.db.sharedData(), all.sortedBy { it.name.lowercase() }.mapNotNull { a -> app.db.liveKeys(a.id).takeIf { it.isNotEmpty() }?.let { keys -> val v = app.db.values(a.id); a to keys.associateWith { v[it] } } }, all.filter { !dev.autom8.runtime.Modules.isModule(it) }.sortedBy { it.name.lowercase() })
        }.getOrNull() } ?: value
    }
    val s = stored ?: return
    val q = query.trim()
    fun hit(name: String, v: Any?) = q.isEmpty() || name.contains(q, true) || preview(v).contains(q, true)
    val shared = s.shared.filter { hit(it.name, it.value) }
    val owned = s.owned.mapNotNull { (a, values) -> values.filter { a.name.contains(q, true) || hit(it.key, it.value) }.takeIf { it.isNotEmpty() }?.let { a to it } }
    val total = s.shared.size + s.owned.sumOf { it.second.size }
    fun pin(scope: String, key: String) { val on = dev.autom8.system.ValuesWidget.toggle(app, dev.autom8.system.ValuesWidget.Pin(scope, key)); tick++
        onMessage(if (!on) "Removed from the home screen" else if (dev.autom8.system.ValuesWidget.placed(app)) "Shown on your home screen" else if (dev.autom8.system.ValuesWidget.place(app)) "Pinned. Place the widget to see it on your home screen." else "Pinned. Add the Autom8 Values widget to your home screen to see it.") }
    fun pinLabel(scope: String, key: String) = if (dev.autom8.system.ValuesWidget.pinned(app, dev.autom8.system.ValuesWidget.Pin(scope, key))) "Remove from home screen" else "Show on home screen"
    val pinnedNow = remember(tick) { runCatching { dev.autom8.system.ValuesWidget.shown(app) }.getOrDefault(emptyList()) }
    fun copy(label: String, text: String, said: String) { app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text)); onMessage(said) }

    Box(modifier.fillMaxSize()) {
    if (total == 0) EmptyState(Icons.Outlined.DataObject, "Nothing stored", "Values kept by automations are listed here.")
    else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(LookState.margin, 6.dp, LookState.margin, 112.dp)) {
        // The parts of the page in the order the theme in use puts them.
        LookState.parts("data").forEach { part -> when (part) { "search" ->
        item("top") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (total > 6) OutlinedTextField(query, { query = it }, modifier = Modifier.weight(1f).padding(end = 10.dp), singleLine = true, placeholder = { Text("Search values") }, leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    trailingIcon = if (query.isNotEmpty()) ({ IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, "Clear search") } }) else null)
                else Spacer(Modifier.weight(1f))
            }
        }
        "pinned" -> if (pinnedNow.isNotEmpty() && q.isEmpty()) item("pinned") {
            SectionHeader("Pinned")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pinnedNow.take(4).forEach { p -> Surface(Modifier.weight(1f).combinedClickable(onClick = {}, onLongClick = { pin(p.pin.scope, p.pin.key) }), shape = Rounded, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(Modifier.padding(12.dp)) {
                        Text(p.value, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(p.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    } } }
            }
            pinnedNow.drop(4).takeIf { it.isNotEmpty() }?.let { more -> RowGroup(Modifier.padding(top = 8.dp)) { more.forEachIndexed { i, p -> if (i > 0) ValueDivider(); ListRow(p.label, p.value, trailing = { IconButton(onClick = { pin(p.pin.scope, p.pin.key) }) { Icon(Icons.Outlined.Close, "Unpin") } }) } } }
        }
        "shared" -> if (shared.isNotEmpty()) item("shared") {
            SectionHeader("Shared")
            RowGroup { shared.forEachIndexed { i, v ->
                if (i > 0) ValueDivider()
                val reference = "data.get(data.keys.${v.name})"
                ValueRow(v.name, v.type, preview(v.value), v.description.ifBlank { null }, onClick = { editing = Editing(SHARED, v.name, v.value, v) }, actions = { listOf(
                    MenuAction("Edit", Icons.Outlined.Edit) { editing = Editing(SHARED, v.name, v.value, v) },
                    MenuAction(pinLabel(SHARED, v.name), Icons.Outlined.PushPin) { pin(SHARED, v.name) },
                    MenuAction("Copy Lua reference", Icons.Outlined.ContentCopy) { copy("Lua reference", reference, "Reference copied") },
                    MenuAction("Copy value", Icons.Outlined.ContentPaste) { copy(v.name, preview(v.value), "Value copied") },
                    MenuDivider, MenuAction("Delete", Icons.Outlined.Delete, destructive = true) { deleting = Editing(SHARED, v.name, v.value, v) }) })
            } }
        }
        "owned" -> {
        if (owned.isNotEmpty()) item("ownedHead") { SectionHeader("Kept by automations") }
        items(owned, key = { it.first.id }) { (a, values) ->
            val open = q.isNotEmpty() || a.id in unfolded
            RowGroup(Modifier.padding(bottom = 8.dp)) {
                ListRow(a.name, "${values.size} value${if (values.size == 1) "" else "s"}", Icons.Outlined.AccountTree, Accent.Data,
                    onClick = { unfolded = if (a.id in unfolded) unfolded - a.id else unfolded + a.id },
                    trailing = { Row(verticalAlignment = Alignment.CenterVertically) {
                        if (open) IconButton(onClick = { editing = Editing(a.id, "", "", isNew = true) }) { Icon(Icons.Outlined.Add, "Add a value") }
                        Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, if (open) "Fold" else "Show") } })
                if (open) values.entries.forEachIndexed { i, v ->
                ValueDivider()
                ValueRow(v.key, typeOf(v.value), preview(v.value), null, onClick = { editing = Editing(a.id, v.key, v.value) }, actions = { listOf(
                    MenuAction("Edit", Icons.Outlined.Edit) { editing = Editing(a.id, v.key, v.value) },
                    MenuAction(pinLabel(a.id, v.key), Icons.Outlined.PushPin) { pin(a.id, v.key) },
                    MenuAction("Copy Lua reference", Icons.Outlined.ContentCopy) { copy("Lua reference", "storage.get(${LuaSyntax.quote(v.key)})", "Reference copied") },
                    MenuAction("Copy value", Icons.Outlined.ContentPaste) { copy(v.key, preview(v.value), "Value copied") },
                    MenuDivider, MenuAction("Delete", Icons.Outlined.Delete, destructive = true) { deleting = Editing(a.id, v.key, v.value) }) })
            } }
        }
        } } }
        if (shared.isEmpty() && owned.isEmpty()) item("none") { Text("No value matches “$q”.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 24.dp)) }
    }
    CornerButton("New", Icons.Outlined.Add, Modifier.align(Alignment.BottomEnd)) { editing = Editing(SHARED, "", "", isNew = true) }
    }

    editing?.let { e ->
        ValueDialog(e, s.automations, onDismiss = { editing = null }) { scope, name, type, value, description ->
            if (scope == SHARED) { app.db.saveShared(DataValue(e.shared?.id ?: UUID.randomUUID().toString(), name, type, value, description, System.currentTimeMillis())); app.refreshRegistry(); onChanged() }
            else app.db.set(scope, name, value)
            editing = null; tick++; Thread { dev.autom8.system.ValuesWidget.refresh(app) }.start()
        }
    }
    deleting?.let { d ->
        val owner = if (d.scope == SHARED) null else s.automations.firstOrNull { it.id == d.scope }?.name
        ConfirmDialog("Delete ${d.key}?", if (d.shared != null) "Automations that use data.keys.${d.key} will report a missing reference until they are changed." else "${owner ?: "Its automation"} will find nothing under this key the next time it runs.", "Delete", onDismiss = { deleting = null }) {
            if (d.shared != null) { app.db.deleteShared(d.shared.id); app.refreshRegistry(); onChanged() } else app.db.removeValue(d.scope, d.key)
            deleting = null; tick++
        }
    }
}

@Composable private fun ValueDivider() = HorizontalDivider(Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .6f))

/** One value: its name and kind on the first line, what it holds underneath. Tap to change it, hold for more. */
@Composable private fun ValueRow(name: String, type: String, value: String, note: String?, onClick: () -> Unit, actions: () -> List<MenuAction>) {
    var menu by remember { mutableStateOf(false) }
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    Box {
        ActionMenu(menu, { menu = false }, if (menu) actions() else emptyList())
        Column(Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); menu = true }).padding(horizontal = 16.dp, vertical = 11.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 10.dp))
                Text(typeLabel(type), style = MaterialTheme.typography.labelSmall, color = typeColor(type))
            }
            Text(value.ifEmpty { "(empty)" }, style = MaterialTheme.typography.bodyMedium, fontFamily = if (type == "string") null else FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp)) }
        }
    }
}

/** Creates or changes a value. A new one can be shared or given to one automation; an existing one stays where it is. */
@Composable private fun ValueDialog(e: Editing, automations: List<dev.autom8.data.Automation>, onDismiss: () -> Unit, onSave: (scope: String, name: String, type: String, value: Any?, description: String) -> Unit) {
    var scope by remember { mutableStateOf(e.scope) }
    var name by remember { mutableStateOf(e.key) }
    var type by remember { mutableStateOf(e.shared?.type ?: if (e.isNew) "string" else typeOf(e.value)) }
    var value by remember { mutableStateOf(if (e.isNew) "" else preview(e.value)) }
    var description by remember { mutableStateOf(e.shared?.description ?: "") }
    var error by remember { mutableStateOf<String?>(null) }
    val shared = scope == SHARED
    AppDialog(onDismissRequest = onDismiss, title = { Text(if (e.isNew) "New value" else "Edit ${e.key}") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (e.isNew && automations.isNotEmpty()) Choice("Kept for", scope, listOf(SHARED to "Every automation (shared)") + automations.map { it.id to it.name }) { scope = it; error = null }
            OutlinedTextField(name, { name = it }, modifier = Modifier.testTag("shared_name"), label = { Text(if (shared) "Name" else "Key") }, enabled = e.isNew, singleLine = true,
                supportingText = if (shared && e.isNew) ({ Text("Letters, numbers and underscores. It can't be renamed later.") }) else null)
            Text("Type", style = MaterialTheme.typography.labelLarge)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("string", "number", "boolean", "array", "object").forEach { t ->
                    FilterChip(type == t, { type = t; value = when (t) { "number" -> "0"; "boolean" -> "false"; "object" -> "{}"; "array" -> "[]"; else -> "" } }, label = { Text(typeLabel(t)) }, modifier = Modifier.testTag("type_$t"))
                }
            }
            if (type == "boolean") Row(verticalAlignment = Alignment.CenterVertically) { Text("Value", Modifier.weight(1f)); Switch(value == "true", { value = it.toString() }) }
            else OutlinedTextField(value, { value = it }, modifier = Modifier.testTag("shared_value").fillMaxWidth(), label = { Text(if (type == "string") "Text" else if (type == "number") "Number" else "JSON") }, minLines = if (type in setOf("object", "array")) 3 else 1,
                textStyle = if (type == "string") LocalTextStyle.current else LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace),
                keyboardOptions = if (type == "number") androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal) else androidx.compose.foundation.text.KeyboardOptions.Default)
            if (shared) OutlinedTextField(description, { description = it }, label = { Text("Description (optional)") })
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = {
        TextButton(onClick = { try {
            require(name.isNotBlank()) { if (shared) "Enter a name" else "Enter a key" }
            onSave(scope, name.trim(), type, if (type == "string") value else Json.decode(value), description)
        } catch (x: Exception) { error = x.message ?: "That value can't be read" } }) { Text("Save") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}
