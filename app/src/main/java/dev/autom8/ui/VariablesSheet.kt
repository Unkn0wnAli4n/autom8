package dev.autom8.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import dev.autom8.data.Json
import dev.autom8.workflow.*

/** See and edit everything a flow remembers: its variables, its private stored values and the shared values it uses. */
@Composable internal fun VariablesSheet(app: Autom8App, automationId: String, source: String, blocks: List<Block>, onDismiss: () -> Unit, onSource: (String) -> Unit) {
    var editing by remember { mutableStateOf<String?>(null) }   // variable name, or "" for a new one
    var stored by remember { mutableStateOf<Pair<String, Any?>?>(null) }
    var sharedEdit by remember { mutableStateOf<dev.autom8.data.DataValue?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    val ctx = remember(source) { FlowContext(app, "manual", Variables.declared(source), Functions.defined(source)) }
    val all = remember(blocks) { Workflow.all(blocks) }
    fun definition(name: String) = all.firstOrNull { Variables.parseAssignment(it.code)?.name == name && it.children == null }
    fun uses(name: String) = LuaSyntax.tokens(source).count { it.text == name }
    EditSheet("Variables", onDismiss, Icons.Outlined.DataObject, Accent.Variable, "This automation", dismissLabel = "Done") {
        FieldGroup("In this flow", "Names set by steps. They're forgotten when a run ends.") {
            if (ctx.variables.isEmpty()) Text("No variables yet. Add one, or use “Save result as” on an action.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else RowGroup {
                ctx.variables.forEachIndexed { i, name ->
                    if (i > 0) RowDivider()
                    val def = definition(name)
                    val call = def?.let { callIn(it.code) }
                    val subtitle = when {
                        call != null -> "Result of “${friendlyAction(call)}”"
                        def != null -> "Starts as " + Conditions.describe(Variables.parseAssignment(def.code)!!.value)
                        else -> "Loop item"
                    } + " · used ${uses(name)}×"
                    ListRow(name, subtitle, if (call != null) actionIcon(call) else Icons.Outlined.DataObject, Accent.Variable, onClick = { editing = name })
                }
            }
            OutlinedButton(onClick = { editing = "" }) { Icon(Icons.Outlined.Add, null); Spacer(Modifier.width(6.dp)); Text("Add variable") }
        }
        val private = remember(tick) { app.db.values(automationId) }
        FieldGroup("Remembered by this automation", "Kept between runs with storage.set / “Remember private value”.") {
            if (private.isEmpty()) Text("Nothing stored yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else RowGroup {
                private.entries.forEachIndexed { i, (k, v) -> if (i > 0) RowDivider(); ListRow(k, Json.encode(v).take(80), Icons.Outlined.Lock, Accent.Data, onClick = { stored = k to v }) }
            }
            TextButton(onClick = { stored = "" to null }) { Icon(Icons.Outlined.Add, null); Spacer(Modifier.width(4.dp)); Text("Add stored value") }
        }
        val usedShared = remember(source, tick) { Regex("data\\.keys\\.(\\w+)").findAll(source).map { it.groupValues[1] }.toSet().let { names -> app.db.sharedData().filter { it.name in names } } }
        if (usedShared.isNotEmpty()) FieldGroup("Shared values used", "Shared with other automations. Edit them here or in Data.") {
            RowGroup { usedShared.forEachIndexed { i, v -> if (i > 0) RowDivider(); ListRow(v.name, (if (v.value is String) v.value as String else Json.encode(v.value)).take(80), Icons.Outlined.Storage, Accent.Data, onClick = { sharedEdit = v }) } }
        }
    }
    editing?.let { original -> VariableEditSheet(app, ctx, original, definition(original), blocks, source, onDismiss = { editing = null }) { onSource(it); editing = null } }
    stored?.let { (key, value) ->
        var k by remember(key) { mutableStateOf(key) }
        var json by remember(key) { mutableStateOf(if (key.isEmpty()) "" else Json.encode(value)) }
        EditorDialog(if (key.isEmpty()) "New stored value" else key, { stored = null }, icon = Icons.Outlined.Lock, color = Accent.Data, subtitle = "Remembered value", onApply = {
            require(k.isNotBlank()) { "Enter a key" }
            app.db.set(automationId, k, Json.decode(json)); tick++; stored = null
        }, secondary = if (key.isEmpty()) null else ({ TextButton(onClick = { app.db.removeValue(automationId, key); tick++; stored = null }) { Text("Forget", color = MaterialTheme.colorScheme.error) } })) {
            OutlinedTextField(k, { k = it }, label = { Text("Key") }, singleLine = true, enabled = key.isEmpty(), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(json, { json = it }, label = { Text("Value (JSON)") }, supportingText = { Text("e.g. 42, \"text\", true, [1, 2]") }, modifier = Modifier.fillMaxWidth(), textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace))
        }
    }
    sharedEdit?.let { v ->
        var text by remember(v.id) { mutableStateOf(if (v.value is String) v.value as String else Json.encode(v.value)) }
        EditorDialog(v.name, { sharedEdit = null }, icon = Icons.Outlined.Storage, color = Accent.Data, subtitle = "Shared ${v.type}", onApply = {
            app.db.saveShared(v.copy(value = if (v.type == "string") text else Json.decode(text), updated = System.currentTimeMillis())); tick++; sharedEdit = null
        }) {
            OutlinedTextField(text, { text = it }, label = { Text(if (v.type == "string") "Text" else "Value (JSON)") }, modifier = Modifier.fillMaxWidth())
        }
    }
}

/** Rename a variable everywhere it's used, and change the value it starts with. */
@Composable private fun VariableEditSheet(app: Autom8App, ctx: FlowContext, original: String, def: Block?, blocks: List<Block>, source: String, onDismiss: () -> Unit, onSource: (String) -> Unit) {
    val assignment = def?.let { Variables.parseAssignment(it.code) }
    val isCall = def != null && callIn(def.code) != null
    var name by remember { mutableStateOf(original.ifEmpty { "value" }) }
    var value by remember { mutableStateOf(assignment?.value ?: "0") }
    EditorDialog(if (original.isEmpty()) "New variable" else original, onDismiss, icon = Icons.Outlined.DataObject, color = Accent.Variable, subtitle = "Variable", onApply = {
        require(name.matches(Regex("[A-Za-z_]\\w*")) && name !in Conditions.LuaKeywords) { "Use a simple name: letters, numbers and underscores" }
        require(name == original || name !in ctx.variables) { "“$name” is already used" }
        if (original.isEmpty()) {
            onSource(Workflow.source(Workflow.insert(blocks, 0, Block(kind = BlockKind.Variable, code = Variables.renderAssignment(Variables.Assignment(name, value, true))), 0)))
            return@EditorDialog
        }
        var next = source
        if (def != null && assignment != null && !isCall && value != assignment.value) {
            val indent = def.code.takeWhile { it == ' ' || it == '\t' }
            next = Workflow.source(Workflow.replace(blocks, def.id, listOf(def.copy(code = indent + Variables.renderAssignment(assignment.copy(value = value))))))
        }
        if (name != original) next = Workflow.rename(next, original, name)
        onSource(next)
    }) {
        OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth(), textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace),
            supportingText = { if (original.isNotEmpty()) Text("Renaming updates every step that uses it.") })
        when {
            isCall -> Callout("Its value comes from the “${friendlyAction(callIn(def!!.code)!!)}” step. Edit that step to change it.", icon = Icons.Outlined.Info)
            def == null && original.isNotEmpty() -> Callout("Set by a loop; each item takes this name in turn.", icon = Icons.Outlined.Info)
            else -> OperandField("Starts as", value, ctx, { value = it })
        }
        if (original.isEmpty()) Text("Added at the top of the flow.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
