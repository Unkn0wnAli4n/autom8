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

@Composable internal fun DataScreen(modifier: Modifier, app: Autom8App, onChanged: () -> Unit, onMessage: (String) -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Column(modifier.fillMaxSize()) {
        SubTabs(listOf("Shared values", "Private values", "Assets", "Conversation memory"), tab) { tab = it }
        when (tab) {
            0 -> SharedValues(Modifier.weight(1f), app, onChanged, onMessage)
            1 -> PrivateValues(Modifier.weight(1f), app)
            2 -> AssetsTab(Modifier.weight(1f), app, onMessage)
            3 -> ConversationMemory(Modifier.weight(1f), app)
        }
    }
}

private fun preview(v: Any?) = if (v is String) v else Json.encode(v)
private fun typeColor(type: String) = when (type) { "number" -> Accent.Device; "boolean" -> Accent.Logic; "object", "array" -> Accent.Variable; else -> Accent.Messages }

@Composable private fun SharedValues(modifier: Modifier, app: Autom8App, onChanged: () -> Unit, onMessage: (String) -> Unit) {
    var tick by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<DataValue?>(null) }
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<DataValue?>(null) }
    LaunchedEffect(Unit) { while (true) { delay(1000); tick++ } }
    val shared = remember(tick) { app.db.sharedData() }
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            if (shared.isEmpty()) Callout("Shared values are available to every automation that has Shared data access. Use them for counters, settings and state that several automations share.")
            FilledTonalButton(onClick = { creating = true }, modifier = Modifier.padding(top = 10.dp)) { Icon(Icons.Outlined.Add, null); Spacer(Modifier.width(6.dp)); Text("Create value") }
        }
        if (shared.isEmpty()) item { EmptyState(Icons.Outlined.Storage, "No shared values yet", "Create a counter, text, list or object, then use it from blocks or Lua.") }
        items(shared, key = { it.id }) { v ->
            var menu by remember { mutableStateOf(false) }
            val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
            val reference = "data.get(data.keys.${v.name})"
            Box { ActionMenu(menu, { menu = false }, listOf(
                MenuAction("Edit", Icons.Outlined.Edit) { editing = v },
                MenuAction("Copy Lua reference", Icons.Outlined.ContentCopy) { app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Lua reference", reference)); onMessage("Reference copied") },
                MenuAction("Copy value", Icons.Outlined.ContentPaste) { app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(v.name, preview(v.value))); onMessage("Value copied") },
                MenuDivider, MenuAction("Delete", Icons.Outlined.Delete, destructive = true) { deleting = v })) }
            Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.animateItem().fillMaxWidth().pressScale().clip(MaterialTheme.shapes.medium)
                .combinedClickable(onClick = { editing = v }, onLongClick = { haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); menu = true })) {
                Column(Modifier.padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(v.name, style = MaterialTheme.typography.titleMedium)
                            StatusPill(v.type, typeColor(v.type), Modifier.padding(top = 2.dp))
                        }
                        IconButton(onClick = { editing = v }) { Icon(Icons.Outlined.Edit, "Edit ${v.name}") }
                        IconButton(onClick = { deleting = v }) { Icon(Icons.Outlined.Delete, "Delete ${v.name}") }
                    }
                    Text(preview(v.value), style = MaterialTheme.typography.bodyLarge, fontFamily = if (v.type == "string") null else FontFamily.Monospace, modifier = Modifier.padding(vertical = 6.dp), maxLines = 5, overflow = TextOverflow.Ellipsis)
                    if (v.description.isNotBlank()) Text(v.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(reference, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                        Text("Updated ${relativeTime(v.updated)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        IconButton(onClick = { app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Lua reference", reference)); onMessage("Reference copied") }) { Icon(Icons.Outlined.ContentCopy, "Copy reference", Modifier.size(18.dp)) }
                    }
                }
            }
        }
    }
    if (creating || editing != null) DataValueDialog(editing, onDismiss = { creating = false; editing = null }) { value -> app.db.saveShared(value); app.refreshRegistry(); creating = false; editing = null; tick++; onChanged() }
    deleting?.let { v -> ConfirmDialog("Delete ${v.name}?", "Automations that use data.keys.${v.name} will report a missing reference until you update them.", "Delete", onDismiss = { deleting = null }) { app.db.deleteShared(v.id); app.refreshRegistry(); deleting = null; tick++; onChanged() } }
}

@Composable private fun PrivateValues(modifier: Modifier, app: Autom8App) {
    val flows = remember { app.db.automations() }
    var scopeId by rememberSaveable { mutableStateOf(flows.firstOrNull()?.id ?: "") }
    var tick by remember { mutableIntStateOf(0) }
    var editingLocal by remember { mutableStateOf<Pair<String, Any?>?>(null) }
    LaunchedEffect(Unit) { while (true) { delay(1000); tick++ } }
    val local = remember(tick, scopeId) { if (scopeId.isBlank()) emptyMap() else app.db.values(scopeId) }
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Callout("Private values belong to one automation. Scripts use storage.get(\"key\") and storage.set(\"key\", value); blocks use “Remember value”.")
            if (flows.isEmpty()) EmptyState(Icons.Outlined.Lock, "No automations", "Private values appear once an automation stores something.")
            else {
                Box(Modifier.padding(top = 10.dp)) { Choice("Automation", scopeId, flows.map { it.id to it.name }) { scopeId = it } }
                FilledTonalButton(onClick = { editingLocal = "" to "" }, modifier = Modifier.padding(top = 10.dp)) { Icon(Icons.Outlined.Add, null); Spacer(Modifier.width(6.dp)); Text("Add private value") }
            }
        }
        if (flows.isNotEmpty() && local.isEmpty()) item { Text("This automation hasn't stored anything yet.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp)) }
        items(local.entries.toList(), key = { it.key }) { v ->
            Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(v.key, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        IconButton(onClick = { editingLocal = v.key to v.value }) { Icon(Icons.Outlined.Edit, "Edit ${v.key}") }
                        IconButton(onClick = { app.db.removeValue(scopeId, v.key); tick++ }) { Icon(Icons.Outlined.Delete, "Delete ${v.key}") }
                    }
                    Text(Json.encode(v.value), maxLines = 4, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
                    Text("storage.get(${LuaSyntax.quote(v.key)})", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
    }
    editingLocal?.let { v ->
        var key by remember(v) { mutableStateOf(v.first) }
        var json by remember(v) { mutableStateOf(if (v.first.isEmpty()) "" else Json.encode(v.second)) }
        var error by remember { mutableStateOf<String?>(null) }
        AppDialog(onDismissRequest = { editingLocal = null }, title = { Text(if (v.first.isEmpty()) "Add private value" else "Edit ${v.first}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(key, { key = it }, label = { Text("Key") }, singleLine = true, enabled = v.first.isEmpty())
                    OutlinedTextField(json, { json = it }, label = { Text("Value as JSON") }, supportingText = { Text("Examples: 42, \"text\", true, [1, 2], {\"a\": 1}") }, minLines = 3, textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace))
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = { TextButton(onClick = { try { require(key.isNotBlank()) { "Enter a key" }; app.db.set(scopeId, key, Json.decode(json)); tick++; editingLocal = null } catch (e: Exception) { error = e.message ?: "Invalid JSON" } }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { editingLocal = null }) { Text("Cancel") } })
    }
}

@Composable private fun DataValueDialog(original: DataValue?, onDismiss: () -> Unit, onSave: (DataValue) -> Unit) {
    var name by remember { mutableStateOf(original?.name ?: "") }
    var type by remember { mutableStateOf(original?.type ?: "string") }
    var value by remember { mutableStateOf(original?.let { if (it.value is String) it.value else Json.encode(it.value) } ?: "") }
    var description by remember { mutableStateOf(original?.description ?: "") }
    var error by remember { mutableStateOf<String?>(null) }
    AppDialog(onDismissRequest = onDismiss, title = { Text(if (original == null) "Create shared value" else "Edit ${original.name}") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it }, modifier = Modifier.testTag("shared_name"), label = { Text("Name") }, supportingText = { Text("Letters, numbers and underscores. Used as data.keys.Name and can't be changed later.") }, enabled = original == null, singleLine = true)
            Text("Type", style = MaterialTheme.typography.labelLarge)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("string" to "Text", "number" to "Number", "boolean" to "True/false", "array" to "List", "object" to "Object").forEach { (t, label) ->
                    FilterChip(type == t, { type = t; value = when (t) { "number" -> "0"; "boolean" -> "false"; "object" -> "{}"; "array" -> "[]"; else -> "" } }, label = { Text(label) }, modifier = Modifier.testTag("type_$t"))
                }
            }
            if (type == "boolean") Row(verticalAlignment = Alignment.CenterVertically) { Text("Value", Modifier.weight(1f)); Switch(value == "true", { value = it.toString() }) }
            else OutlinedTextField(value, { value = it }, modifier = Modifier.testTag("shared_value").fillMaxWidth(), label = { Text(if (type == "string") "Text" else if (type == "number") "Number" else "JSON") }, minLines = if (type in setOf("object", "array")) 3 else 1,
                keyboardOptions = if (type == "number") androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal) else androidx.compose.foundation.text.KeyboardOptions.Default)
            OutlinedTextField(description, { description = it }, label = { Text("Description (optional)") })
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = {
        TextButton(onClick = { try { val parsed = if (type == "string") value else Json.decode(value); onSave(DataValue(original?.id ?: UUID.randomUUID().toString(), name, type, parsed, description, System.currentTimeMillis())) } catch (e: Exception) { error = e.message ?: "Invalid value" } }) { Text("Save value") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable private fun ConversationMemory(modifier: Modifier, app: Autom8App) {
    var tick by remember { mutableIntStateOf(0) }
    var viewing by remember { mutableStateOf<Pair<String, String>?>(null) }
    LaunchedEffect(Unit) { while (true) { delay(1500); tick++ } }
    val keys = remember(tick) { app.integrations.memoryKeys() }
    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 12.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Callout("AI replies remember each conversation separately. Private memory belongs to one automation; shared memory can be used by any automation with Shared data access.") }
        if (keys.isEmpty()) item { EmptyState(Icons.Outlined.Psychology, "No conversation memory yet", "Memory is saved after an AI reply is sent or when a script calls memory.append.") }
        items(keys, key = { it.first + "|" + it.second }) { pair ->
            val owner = if (pair.first == "shared") "Shared" else app.db.automation(pair.first.removePrefix("automation:"))?.name ?: "Private automation"
            val chat = app.integrations.chats().find { pair.second.endsWith("/" + it.id) }
            Surface(onClick = { viewing = pair }, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                ListRow(chat?.title ?: pair.second, "$owner · ${pair.second.substringBefore('/')}", Icons.Outlined.Psychology, Accent.Ai, onClick = { viewing = pair })
            }
        }
    }
    viewing?.let { pair ->
        AppDialog(onDismissRequest = { viewing = null }, title = { Text("Conversation memory") }, text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                app.integrations.history(pair.first, pair.second, 100).forEach { m -> Column { Text(m.role, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary); Text(m.text) } }
            }
        }, confirmButton = { TextButton(onClick = { viewing = null }) { Text("Done") } },
            dismissButton = { TextButton(onClick = { app.integrations.clearMemory(pair.first, pair.second); viewing = null; tick++ }) { Text("Clear this memory", color = MaterialTheme.colorScheme.error) } })
    }
}
