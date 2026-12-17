@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.autom8.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.automirrored.outlined.KeyboardReturn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import dev.autom8.core.*
import dev.autom8.workflow.*
import dev.autom8.workflow.Conditions.Kind
import dev.autom8.workflow.Conditions.Op

/** What an editor knows about the flow it's editing: used for suggestions. */
internal data class FlowContext(val app: Autom8App, val trigger: String, val variables: List<String>, val functions: List<Functions.Signature> = emptyList()) {
    val eventFields: List<Pair<String, String>> get() = eventFields(trigger)
    val sharedKeys: List<String> get() = app.registry.symbols().filter { it.path.startsWith("data.keys.") }.map { it.path.removePrefix("data.keys.") }
}

internal fun eventFields(trigger: String): List<Pair<String, String>> = when (trigger) {
    "battery.changed" -> listOf("event.percent" to "Battery percent")
    "app.used" -> listOf("event.appName" to "App name", "event.package" to "Package name", "event.minutes" to "Minutes open")
    "screentime.limit" -> listOf("event.minutes" to "Minutes used today", "event.limit" to "Your limit")
    "email.received" -> listOf("event.from" to "Who it's from", "event.fromAddress" to "Their address", "event.subject" to "The subject", "event.text" to "The email's text", "event.id" to "Its id (for email.read / email.send replyTo)")
    "share.received" -> listOf("event.text" to "The shared text", "event.url" to "The link in it (if any)", "event.subject" to "Its title (if the app gave one)", "event.uri" to "A shared picture's address", "event.from" to "The app it came from")
    "steps.goal" -> listOf("event.steps" to "Steps today", "event.goal" to "Your goal")
    "watch.button" -> listOf("event.button" to "Button name")
    "watch.heartRate" -> listOf("event.bpm" to "Heart rate (beats a minute)")
    "watch.steps" -> listOf("event.steps" to "Steps today", "event.goal" to "Your goal")
    "watch.battery", "watch.charging", "watch.unplugged" -> listOf("event.percent" to "Watch battery percent")
    "car.parked" -> listOf("event.address" to "Where it's parked", "event.lat" to "Latitude", "event.lon" to "Longitude", "event.device" to "The car's Bluetooth")
    "gesture.drawn" -> listOf("event.gesture" to "Gesture name", "event.score" to "How close the drawing was (0–1)")
    "qr.scanned", "clipboard.changed" -> listOf("event.text" to "The text")
    "fingerprint.swipe" -> listOf("event.direction" to "up, down, left or right")
    "location.enter", "location.exit" -> listOf("event.place" to "Place name", "event.distance" to "Distance from its centre (m)")
    "wifi.connected", "wifi.disconnected" -> listOf("event.ssid" to "Network name")
    "bluetooth.connected", "bluetooth.disconnected" -> listOf("event.device" to "Device name", "event.kind" to "Kind of device")
    "android.broadcast" -> listOf("event.action" to "Action", "event.data" to "Data", "event.extras" to "Extras")
    "setting.changed" -> listOf("event.value" to "New value", "event.before" to "Before", "event.name" to "Setting")
    "content.changed" -> listOf("event.uri" to "What changed")
    "bluetooth.battery" -> listOf("event.percent" to "Battery percent", "event.device" to "Device name", "event.kind" to "Kind of device")
    "notification.removed" -> listOf("event.app" to "App", "event.title" to "Title", "event.package" to "Package name", "event.key" to "Notification", "event.category" to "Kind")
    "media.changed" -> listOf("event.change" to "What changed", "event.title" to "Title", "event.artist" to "Artist", "event.appName" to "App", "event.playing" to "Playing", "event.position" to "Position (s)", "event.duration" to "Length (s)")
    "notification.received", "notification.words" -> listOf("event.app" to "App", "event.title" to "Title", "event.text" to "Text", "event.package" to "Package name", "event.key" to "Notification (to reply / act on)", "event.canReply" to "Can be replied to")
    "messages.received" -> listOf("event.text" to "Message text", "event.sender" to "Sender", "event.app" to "App", "event.conversation" to "Conversation", "event.isGroup" to "Is a group chat", "event.canReply" to "Can reply", "event.messageId" to "Message id")
    "app.foreground" -> listOf("event.app" to "App opened", "event.package" to "Package name")
    "voice.command" -> listOf("event.text" to "What was said", "event.source" to "Where it came from")
    "data.changed" -> listOf("event.key" to "Which value changed", "event.origin" to "Automation that changed it")
    "automation.finished" -> listOf("event.name" to "The automation that finished", "event.id" to "Its id", "event.succeeded" to "Whether it worked", "event.result" to "What it returned (text)", "event.error" to "What went wrong (if it failed)")
    else -> emptyList()
} + listOf("event.time" to "When it happened (ms)")

private val commonExpressions = listOf("device.battery().percent" to "Battery percent", "device.battery().charging" to "Charging state", "device.connectivity()" to "Network type", "time.now()" to "Current time (ms)", "time.date().hour" to "Hour of day", "time.date().weekday" to "Day of week")

// ---------------------------------------------------------------- Operands

/** Edits one Lua value. The user picks what kind of thing it is; the field renders valid Lua for it. */
@Composable internal fun OperandField(label: String, value: String, ctx: FlowContext, onChange: (String) -> Unit, modifier: Modifier = Modifier, kinds: List<Kind> = Kind.entries) {
    var kind by remember { mutableStateOf(Conditions.kind(value)) }
    var menu by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    Column(modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            Box {
                AssistChip(onClick = { menu = true }, label = { Text(kind.label, style = MaterialTheme.typography.labelSmall) }, trailingIcon = { Icon(Icons.Outlined.ExpandMore, null, Modifier.size(16.dp)) }, modifier = Modifier.height(28.dp))
                AppMenu(menu, { menu = false }) {
                    kinds.forEach { k ->
                        DropdownMenuItem(text = { Text(k.label) }, onClick = {
                            menu = false; kind = k
                            onChange(when (k) {
                                Kind.Text -> "\"\""; Kind.Number -> "0"; Kind.Bool -> "true"
                                Kind.Variable -> ctx.variables.firstOrNull() ?: "value"
                                Kind.Event -> ctx.eventFields.first().first
                                Kind.Shared -> ctx.sharedKeys.firstOrNull()?.let { "data.get(data.keys.$it)" } ?: value
                                Kind.App -> if (Conditions.kind(value) == Kind.App) value else "apps.Autom8"
                                Kind.Template -> "`" + (LuaSyntax.unquote(value) ?: "") + "`"
                                Kind.Math -> Expressions.renderBinary(Expressions.Binary(value.ifBlank { "0" }, "+", "1"))
                                Kind.Function -> Expressions.renderCall(Expressions.Call("math.round", listOf(value.ifBlank { "0" })))
                                Kind.Random -> "random.int(1, 10)"
                                Kind.Expression -> value
                            })
                            if (k == Kind.App) picking = true
                        })
                    }
                }
            }
        }
        when (kind) {
            Kind.Text -> OutlinedTextField(LuaSyntax.unquote(value) ?: value, { onChange(LuaSyntax.quote(it)) }, Modifier.fillMaxWidth(), placeholder = { Text("Text") })
            Kind.Number -> OutlinedTextField(value, { onChange(it.filter { c -> c.isDigit() || c == '.' || c == '-' }) }, Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            Kind.Bool -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("true" to "True", "false" to "False").forEach { (v, l) -> FilterChip(value == v, { onChange(v) }, label = { Text(l) }) } }
            Kind.Variable -> {
                OutlinedTextField(value, { onChange(it.filter { c -> c.isLetterOrDigit() || c == '_' }) }, Modifier.fillMaxWidth(), singleLine = true, textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace))
                if (ctx.variables.isNotEmpty()) Row(Modifier.horizontalScrollRow(), horizontalArrangement = Arrangement.spacedBy(6.dp)) { ctx.variables.forEach { v -> SuggestionChip({ onChange(v) }, label = { Text(v) }) } }
            }
            Kind.Event -> Choice("Trigger detail", value, ctx.eventFields) { onChange(it) }
            Kind.Shared -> if (ctx.sharedKeys.isEmpty()) Text("Create a shared value in Data first.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                else Choice("Shared value", value, ctx.sharedKeys.map { "data.get(data.keys.$it)" to it }) { onChange(it) }
            Kind.App -> OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) { Text(value.removePrefix("apps."), Modifier.weight(1f)); Icon(Icons.Outlined.Apps, null) }
            Kind.Template -> {
                OutlinedTextField(Expressions.templateText(value), { onChange(Expressions.template(it)) }, Modifier.fillMaxWidth(), placeholder = { Text("Hi {name}, battery is {event.percent}%") })
                Text("Put any variable or Lua inside {braces}.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val inserts = ctx.variables + ctx.eventFields.map { it.first }
                if (inserts.isNotEmpty()) Row(Modifier.horizontalScrollRow(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    inserts.forEach { v -> SuggestionChip({ onChange(Expressions.template(Expressions.templateText(value) + "{" + v + "}")) }, label = { Text("{$v}") }) }
                }
            }
            Kind.Math -> MathField(value, ctx, onChange)
            Kind.Function -> FunctionField(value, ctx, onChange)
            Kind.Random -> RandomField(value, ctx, onChange)
            Kind.Expression -> {
                OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace), placeholder = { Text("Any Lua expression") })
                Row(Modifier.horizontalScrollRow(), horizontalArrangement = Arrangement.spacedBy(6.dp)) { commonExpressions.forEach { (e, l) -> SuggestionChip({ onChange(e) }, label = { Text(l) }) } }
            }
        }
    }
    if (picking) ReferencePicker(ctx.app, namespace = "apps", onDismiss = { picking = false }, onSelect = { onChange(it); picking = false })
}

/** left ⊕ right, each side a full operand (so calculations can nest by picking “Calculation” again). */
@Composable private fun MathField(value: String, ctx: FlowContext, onChange: (String) -> Unit) {
    val b = Expressions.parseBinary(value) ?: Expressions.Binary(value, "+", "1")
    val sides = listOf(Kind.Number, Kind.Variable, Kind.Event, Kind.Shared, Kind.Math, Kind.Function, Kind.Random, Kind.Text, Kind.Expression)
    fun wrap(x: String) = if (Expressions.parseBinary(x) != null) "($x)" else x
    fun unwrap(x: String) = x.trim().let { if (it.startsWith("(") && it.endsWith(")") && Expressions.parseBinary(it.substring(1, it.length - 1)) != null) it.substring(1, it.length - 1) else it }
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OperandField("First", unwrap(b.left), ctx, { onChange(Expressions.renderBinary(b.copy(left = wrap(it)))) }, kinds = sides)
            Choice("Operation", b.op, Expressions.Operators.map { it.first to "${it.first}   ${it.second}" }) { onChange(Expressions.renderBinary(b.copy(op = it))) }
            OperandField("Second", unwrap(b.right), ctx, { onChange(Expressions.renderBinary(b.copy(right = wrap(it)))) }, kinds = sides)
        }
    }
}

@Composable private fun FunctionField(value: String, ctx: FlowContext, onChange: (String) -> Unit) = CallField(value, ctx, Expressions.Functions, "Function", onChange)
@Composable private fun RandomField(value: String, ctx: FlowContext, onChange: (String) -> Unit) = CallField(value, ctx, Expressions.RandomKinds, "Random", onChange)

@Composable private fun CallField(value: String, ctx: FlowContext, fns: List<Expressions.Fn>, label: String, onChange: (String) -> Unit) {
    val call = Expressions.parseCall(value, fns.map { it.name }) ?: Expressions.Call(fns.first().name, fns.first().args.map { "0" })
    val fn = fns.first { it.name == call.fn }
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Choice(label, call.fn, fns.map { it.name to it.label }) { name ->
                val f = fns.first { it.name == name }
                onChange(Expressions.renderCall(Expressions.Call(name, f.args.mapIndexed { i, a -> call.args.getOrNull(i) ?: if (a == "list") "{1, 2, 3}" else if (a == "chance") "0.5" else "0" })))
            }
            fn.args.forEachIndexed { i, a ->
                key(fn.name, i) {
                    OperandField(a.replaceFirstChar { it.uppercase() }, call.args.getOrNull(i) ?: "", ctx, { v ->
                        val args = fn.args.indices.map { j -> if (j == i) v else call.args.getOrNull(j) ?: "nil" }
                        onChange(Expressions.renderCall(call.copy(args = args)))
                    }, kinds = listOf(Kind.Number, Kind.Text, Kind.Variable, Kind.Event, Kind.Shared, Kind.Math, Kind.Function, Kind.Random, Kind.Expression))
                }
            }
        }
    }
}

@Composable private fun Modifier.horizontalScrollRow() = this.then(Modifier.horizontalScroll(rememberScrollState()).padding(top = 4.dp))

// ---------------------------------------------------------------- Conditions

@Composable internal fun ConditionBuilder(initial: String, ctx: FlowContext, onChange: (String) -> Unit) {
    val parsed = remember { Conditions.parse(initial) }
    var raw by remember { mutableStateOf(parsed == null && initial.isNotBlank()) }
    var text by remember { mutableStateOf(initial) }
    var condition by remember { mutableStateOf(parsed ?: Conditions.Condition(listOf(defaultClause(ctx)))) }
    LaunchedEffect(condition, raw, text) { onChange(if (raw) text else Conditions.render(condition)) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (raw) "Lua expression" else "Conditions", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = { if (raw) Conditions.parse(text)?.let { condition = it; raw = false } else { text = Conditions.render(condition); raw = true } }) {
                Text(if (raw) "Use builder" else "Edit as Lua")
            }
        }
        if (raw) {
            LuaCodeField(ctx.app, text, { text = it }, ctx.trigger, 110.dp)
            if (Conditions.parse(text) == null) Text("This expression is edited as Lua. Simple comparisons can use the builder.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            if (condition.clauses.size > 1) SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(!condition.any, { condition = condition.copy(any = false) }, segShape(0, 2)) { Text("All match") }
                SegmentedButton(condition.any, { condition = condition.copy(any = true) }, segShape(1, 2)) { Text("Any matches") }
            }
            condition.clauses.forEachIndexed { i, clause ->
                key(i, condition.clauses.size) {
                    Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            fun update(c: Conditions.Clause) { condition = condition.copy(clauses = condition.clauses.toMutableList().also { it[i] = c }) }
                            OperandField("Value", clause.left, ctx, { update(clause.copy(left = it)) })
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.weight(1f)) { Choice("Check", clause.op.name, Op.entries.map { it.name to it.label }) { update(clause.copy(op = Op.valueOf(it), right = clause.right.ifBlank { "\"\"" })) } }
                                if (condition.clauses.size > 1) IconButton(onClick = { condition = condition.copy(clauses = condition.clauses.filterIndexed { j, _ -> j != i }) }) { Icon(Icons.Outlined.RemoveCircleOutline, "Remove condition") }
                            }
                            if (!clause.op.unary) OperandField("Compared with", clause.right.ifBlank { "\"\"" }, ctx, { update(clause.copy(right = it)) })
                        }
                    }
                }
            }
            TextButton(onClick = { condition = condition.copy(clauses = condition.clauses + defaultClause(ctx)) }) { Icon(Icons.Outlined.Add, null); Spacer(Modifier.width(4.dp)); Text("Add another condition") }
        }
    }
}
private fun defaultClause(ctx: FlowContext): Conditions.Clause {
    val field = ctx.eventFields.firstOrNull { it.first != "event.time" }?.first
    return when {
        field == "event.percent" -> Conditions.Clause(field, Op.Lt, "20")
        field != null -> Conditions.Clause(field, Op.Contains, "\"\"")
        else -> Conditions.Clause("device.battery().percent", Op.Lt, "20")
    }
}

@Composable internal fun ConditionDialog(block: Block, ctx: FlowContext, onDismiss: () -> Unit, onSave: (Block) -> Unit) {
    var expression by remember { mutableStateOf(block.title()) }
    var otherwise by remember { mutableStateOf(block.elseHeader.isNotEmpty()) }
    val indent = block.header.takeWhile { it == ' ' || it == '\t' }
    EditorDialog("If", onDismiss, icon = Icons.Outlined.CallSplit, color = Accent.Logic, subtitle = "Condition", onApply = {
        require(expression.isNotBlank()) { "Enter a condition" }
        onSave(block.copy(header = "${indent}if $expression then\n", elseHeader = if (otherwise) (block.elseHeader.ifEmpty { "${indent}else\n" }) else "", otherwise = if (otherwise) block.otherwise else emptyList()))
    }) {
        Text("Run the steps inside only when this is true.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        ConditionBuilder(block.title(), ctx) { expression = it }
        Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(otherwise, { otherwise = it }); Text("Also run other steps when it's false (otherwise)") }
    }
}

// ---------------------------------------------------------------- Loops

@Composable internal fun LoopDialog(block: Block, ctx: FlowContext, onDismiss: () -> Unit, onSave: (Block) -> Unit) {
    val parsed = remember { Loops.parse(block.header) }
    var type by remember { mutableIntStateOf(when (parsed) { is Loops.ForEach -> 1; is Loops.While -> 2; else -> 0 }) }
    var count by remember { mutableStateOf((parsed as? Loops.Repeat)?.count ?: "3") }
    var counter by remember { mutableStateOf((parsed as? Loops.Repeat)?.variable ?: "i") }
    var list by remember { mutableStateOf((parsed as? Loops.ForEach)?.list ?: ctx.variables.firstOrNull() ?: "items") }
    var item by remember { mutableStateOf((parsed as? Loops.ForEach)?.item ?: "item") }
    var condition by remember { mutableStateOf((parsed as? Loops.While)?.condition ?: "") }
    var raw by remember { mutableStateOf(if (parsed == null) block.header.trim() else "") }
    val indent = block.header.takeWhile { it == ' ' || it == '\t' }
    EditorDialog("Repeat steps", onDismiss, icon = Icons.Outlined.Repeat, color = Accent.Loop, subtitle = "Loop", onApply = {
        val header = if (parsed == null && raw.isNotBlank() && type == 3) raw.trim() + "\n" else when (type) {
            0 -> Loops.render(Loops.Repeat(counter.ifBlank { "i" }, count.ifBlank { "1" }))
            1 -> { require(item.matches(Regex("[A-Za-z_]\\w*"))) { "Item name must be a simple name" }; Loops.render(Loops.ForEach("_", item, list)) }
            2 -> { require(condition.isNotBlank()) { "Enter a condition" }; Loops.render(Loops.While(condition)) }
            else -> raw.trim() + "\n"
        }
        onSave(block.copy(header = indent + header))
    }) {
        val types = listOf("Repeat", "For each", "While") + if (parsed == null) listOf("Lua") else emptyList()
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) { types.forEachIndexed { i, t -> SegmentedButton(type == i, { type = i }, segShape(i, types.size)) { Text(t) } } }
        when (type) {
            0 -> {
                Text("Run the steps inside a fixed number of times. “$counter” counts 1, 2, 3…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OperandField("Times", count, ctx, { count = it }, kinds = listOf(Kind.Number, Kind.Variable, Kind.Shared, Kind.Expression))
            }
            1 -> {
                Text("Run the steps once for every item in a list, such as messages from “Read conversation”.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OperandField("List", list, ctx, { list = it }, kinds = listOf(Kind.Variable, Kind.Shared, Kind.Expression))
                OutlinedTextField(item, { item = it }, label = { Text("Call each item") }, singleLine = true, textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace))
            }
            2 -> {
                Callout("Repeats while the condition is true. Make sure something inside changes it; the run deadline stops runaway loops.", icon = Icons.Outlined.Warning, color = Accent.Trigger)
                ConditionBuilder(condition, ctx) { condition = it }
            }
            else -> OutlinedTextField(raw, { raw = it }, Modifier.fillMaxWidth(), label = { Text("Loop header") }, textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace))
        }
    }
}

// ---------------------------------------------------------------- Variables

@Composable internal fun VariableDialog(block: Block, ctx: FlowContext, onDismiss: () -> Unit, onSave: (Block) -> Unit) {
    val change = remember { Variables.parseChange(block.code) }
    val assignment = remember { Variables.parseAssignment(block.code) }
    var mode by remember { mutableIntStateOf(if (change != null) 1 else 0) }
    var name by remember { mutableStateOf(change?.name ?: assignment?.name ?: "value") }
    var value by remember { mutableStateOf(if (change != null) change.amount else assignment?.value ?: "0") }
    val indent = block.code.takeWhile { it == ' ' || it == '\t' }
    EditorDialog("Variable", onDismiss, icon = Icons.Outlined.DataObject, color = Accent.Variable, subtitle = "Remember a value", onApply = {
        require(name.matches(Regex("[A-Za-z_]\\w*")) && name !in Conditions.LuaKeywords) { "Use a simple name: letters, numbers and underscores" }
        require(value.isNotBlank()) { "Enter a value" }
        val code = if (mode == 1) Variables.renderChange(Variables.Change(name, value)) else Variables.renderAssignment(Variables.Assignment(name, value, assignment?.local ?: (name !in ctx.variables)))
        onSave(block.copy(code = indent + code))
    }) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            SegmentedButton(mode == 0, { mode = 0 }, segShape(0, 2)) { Text("Set") }
            SegmentedButton(mode == 1, { mode = 1; if (Conditions.kind(value) != Kind.Number) value = "1" }, segShape(1, 2)) { Text("Change by") }
        }
        Text(if (mode == 0) "Store a value under a name to use in later steps." else "Add to a number variable. Use a negative number to subtract.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(name, { name = it }, label = { Text("Variable name") }, singleLine = true, modifier = Modifier.fillMaxWidth(), textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace))
        OperandField(if (mode == 0) "Value" else "Amount", value, ctx, { value = it })
    }
}

// ---------------------------------------------------------------- Sections

@Composable internal fun SectionDialog(block: Block, onDismiss: () -> Unit, onSave: (Block) -> Unit) {
    var name by remember { mutableStateOf(Sections.name(block.header)) }
    val indent = block.header.takeWhile { it == ' ' || it == '\t' }
    EditorDialog("Section", onDismiss, icon = Icons.Outlined.ViewAgenda, color = Accent.Note, subtitle = "Group of steps", onApply = {
        onSave(block.copy(header = "$indent-- #region ${name.trim().ifEmpty { "Section" }.replace("\n", " ")}\n"))
    }) {
        Text("Sections only organise the flow: fold them away to keep long automations tidy. They don't change how it runs.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(name, { name = it.take(60) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Name") })
    }
}

// ---------------------------------------------------------------- Functions

/** Name, parameters and local/global for `function name(a, b) … end`; the steps inside stay as blocks. */
@Composable internal fun FunctionDialog(block: Block, onDismiss: () -> Unit, onSave: (Block) -> Unit) {
    val sig = remember { Functions.parse(block.header) ?: Functions.Signature("myFunction", emptyList(), true) }
    var name by remember { mutableStateOf(sig.name) }
    val params = remember { mutableStateListOf(*sig.params.toTypedArray()) }
    var version by remember { mutableIntStateOf(0) }
    val indent = block.header.takeWhile { it == ' ' || it == '\t' }
    EditorDialog("Function", onDismiss, icon = Icons.Outlined.Functions, color = Accent.Function, subtitle = "Reusable steps", onApply = {
        require(name.matches(Regex("[A-Za-z_][\\w.:]*")) && name !in Conditions.LuaKeywords) { "Use a simple name: letters, numbers and underscores" }
        params.forEach { require(it.matches(Regex("[A-Za-z_]\\w*|\\.\\.\\.")) && it !in Conditions.LuaKeywords) { "“$it” isn't a valid input name" } }
        require(params.toSet().size == params.size) { "Input names must be different" }
        onSave(block.copy(header = indent + Functions.render(sig.copy(name = name, params = params.toList(), local = sig.local && !name.contains('.') && !name.contains(':')))))
    }) {
        Text("A function is a set of steps you can run from several places with a Call function block. Inputs become variables inside it; use a Return block to give a value back.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(name, { name = it.filter { c -> c.isLetterOrDigit() || c == '_' || c == '.' || c == ':' } }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true, textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace))
        FieldGroup("Inputs", "Values the caller passes in, in order.") {
            params.forEachIndexed { i, p ->
                key(version, i) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(p, { params[i] = it.filter { c -> c.isLetterOrDigit() || c == '_' || c == '.' } }, Modifier.weight(1f), singleLine = true, placeholder = { Text("input name") }, textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace))
                        IconButton(onClick = { params.removeAt(i); version++ }) { Icon(Icons.Outlined.Close, "Remove input") }
                    }
                }
            }
            TextButton(onClick = { params += if (params.isEmpty()) "value" else "value${params.size + 1}"; version++ }) { Icon(Icons.Outlined.Add, null); Spacer(Modifier.width(6.dp)); Text("Add an input") }
        }
    }
}

/** `name(a, b)` or `local result = name(a, b)` for one of the flow's functions. */
@Composable internal fun CallFunctionDialog(block: Block, ctx: FlowContext, onDismiss: () -> Unit, onSave: (Block) -> Unit) {
    val names = ctx.functions.map { it.name }
    val parsed = remember { Functions.parseCall(block.code.trim(), names + listOfNotNull(userCall(block.code)?.name)) }
    var fn by remember { mutableStateOf(parsed?.name ?: names.firstOrNull() ?: "") }
    val args = remember { mutableStateListOf(*(parsed?.args ?: emptyList()).toTypedArray()) }
    var result by remember { mutableStateOf(parsed?.result ?: "") }
    var version by remember { mutableIntStateOf(0) }
    val sig = ctx.functions.firstOrNull { it.name == fn }
    LaunchedEffect(fn) { val n = sig?.params?.size ?: args.size; while (args.size < n) args += "nil"; version++ }
    val indent = block.code.takeWhile { it == ' ' || it == '\t' }
    EditorDialog("Call function", onDismiss, icon = Icons.Outlined.Functions, color = Accent.Function, subtitle = "Run a function's steps", onApply = {
        require(fn.isNotBlank()) { "Add a Function block first" }
        require(result.isBlank() || (result.matches(Regex("[A-Za-z_]\\w*")) && result !in Conditions.LuaKeywords)) { "Result name must be a simple name" }
        val n = sig?.params?.size ?: args.size
        val used = args.take(n).let { a -> a.dropLastWhile { it == "nil" || it.isBlank() } }
        val call = Functions.Call(result.ifBlank { null }, result.isNotBlank() && (parsed?.result != result || parsed.local) && result !in ctx.variables, fn, used.map { it.ifBlank { "nil" } })
        onSave(block.copy(kind = BlockKind.Variable, code = indent + Functions.renderCall(call) + "\n"))
    }) {
        if (names.isEmpty()) Text("This flow has no functions yet. Add a Function block, then call it from here.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        else Choice("Function", fn, ctx.functions.map { it.name to "${it.name}(${it.params.joinToString(", ")})" }) { fn = it }
        (sig?.params ?: List(args.size) { "value ${it + 1}" }).forEachIndexed { i, p ->
            key(version, fn, i) { OperandField(p, args.getOrElse(i) { "nil" }, ctx, { v -> while (args.size <= i) args += "nil"; args[i] = v }) }
        }
        OutlinedTextField(result, { result = it.filter { c -> c.isLetterOrDigit() || c == '_' } }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Keep the returned value as (optional)") }, placeholder = { Text("e.g. total") }, textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace))
    }
}

/** `return value` (or plain `return`) inside a function. */
@Composable internal fun ReturnDialog(block: Block, ctx: FlowContext, onDismiss: () -> Unit, onSave: (Block) -> Unit) {
    val current = block.code.trim().removePrefix("return").trim()
    var value by remember { mutableStateOf(current.ifBlank { "nil" }) }
    var hasValue by remember { mutableStateOf(current.isNotBlank()) }
    val indent = block.code.takeWhile { it == ' ' || it == '\t' }
    EditorDialog("Return", onDismiss, icon = Icons.AutoMirrored.Outlined.KeyboardReturn, color = Accent.Function, subtitle = "Finish the function", onApply = {
        onSave(block.copy(code = indent + (if (hasValue) "return $value" else "return") + "\n"))
    }) {
        Text("Ends the function here. The value goes back to the Call function block that ran it. Must be the last step in its group.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(hasValue, { hasValue = true }, label = { Text("Give back a value") }); FilterChip(!hasValue, { hasValue = false }, label = { Text("Just stop") })
        }
        if (hasValue) OperandField("Value", value, ctx, { value = it })
    }
}

// ---------------------------------------------------------------- Log with several values

internal val LogLevels = listOf("log.info" to "Info", "log.debug" to "Debug", "log.warn" to "Warning", "log.error" to "Error")
/** `log.info(a, b, c)`: the call path and its values, or null if this isn't a plain log call. */
internal fun parseLog(code: String): Pair<String, List<String>>? {
    val m = Regex("^\\s*(log\\.(?:info|debug|warn|error))\\s*\\(([\\s\\S]*)\\)\\s*;?\\s*$").matchEntire(code) ?: return null
    return m.groupValues[1] to LuaSyntax.split(m.groupValues[2])
}

@Composable internal fun LogDialog(block: Block, ctx: FlowContext, onDismiss: () -> Unit, onSave: (Block) -> Unit) {
    val parsed = remember { parseLog(block.code) }
    var level by remember { mutableStateOf(parsed?.first ?: "log.info") }
    val values = remember { mutableStateListOf(*(parsed?.second?.ifEmpty { null } ?: listOf("\"\"")).toTypedArray()) }
    var version by remember { mutableIntStateOf(0) }
    val indent = block.code.takeWhile { it == ' ' || it == '\t' }
    EditorDialog("Write to log", onDismiss, icon = androidx.compose.material.icons.Icons.AutoMirrored.Outlined.Notes, color = Accent.Note, subtitle = "Record values in Activity", onApply = {
        require(values.any { it.isNotBlank() }) { "Add something to log" }
        onSave(block.copy(code = indent + "$level(" + values.filter { it.isNotBlank() }.joinToString(", ") + ")\n"))
    }) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            LogLevels.forEachIndexed { i, (path, label) -> SegmentedButton(level == path, { level = path }, segShape(i, LogLevels.size)) { Text(label, style = MaterialTheme.typography.labelSmall) } }
        }
        Text("Values are written on one line, separated by spaces. Tables are shown as JSON.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        values.forEachIndexed { i, v ->
            key(version, i) {
                Row(verticalAlignment = Alignment.Top) {
                    OperandField("Value ${i + 1}", v, ctx, { values[i] = it }, Modifier.weight(1f))
                    if (values.size > 1) IconButton(onClick = { values.removeAt(i); version++ }) { Icon(Icons.Outlined.Close, "Remove value") }
                }
            }
        }
        TextButton(onClick = { values += "\"\""; version++ }) { Icon(Icons.Outlined.Add, null); Spacer(Modifier.width(6.dp)); Text("Add another value") }
    }
}

// ---------------------------------------------------------------- Notes and raw Lua

@Composable internal fun NoteDialog(block: Block, onDismiss: () -> Unit, onSave: (Block) -> Unit) {
    var text by remember { mutableStateOf(block.code.lineSequence().map { it.trim().removePrefix("--").removePrefix(" ") }.joinToString("\n").trim()) }
    val indent = block.code.lineSequence().firstOrNull { it.isNotBlank() }?.takeWhile { it == ' ' || it == '\t' }.orEmpty()
    EditorDialog("Note", onDismiss, icon = Icons.Outlined.StickyNote2, color = Accent.Note, subtitle = "Comment", onApply = { onSave(block.copy(code = text.trim().lines().joinToString("") { "$indent-- $it\n" })) }) {
        Text("Notes explain your flow. They don't do anything when it runs.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), minLines = 3)
    }
}

@Composable internal fun LuaDialog(app: Autom8App, block: Block, onDismiss: () -> Unit, trigger: String = "manual", onSave: (Block) -> Unit) {
    var picked by remember { mutableIntStateOf(0) }
    var text by remember(block.id) { mutableStateOf(if (block.children != null) block.header.trimEnd() else block.code.trimEnd()) }
    var picker by remember { mutableStateOf(false) }
    EditorDialog(if (block.children != null) "Block header" else "Lua code", onDismiss, icon = Icons.Outlined.Code, color = Accent.Lua, subtitle = "Lua", onApply = {
        require(text.isNotBlank()) { "Enter some Lua" }
        onSave(if (block.children == null) block.copy(code = text + "\n") else block.copy(header = text + "\n"))
    }) {
        if (block.children != null) Text("Only the first line is edited here; steps inside are kept.", style = MaterialTheme.typography.bodySmall)
        key(picked) { LuaCodeField(app, text, { text = it }, trigger, if (block.children != null) 120.dp else 260.dp) }
        TextButton(onClick = { picker = true }) { Icon(Icons.Outlined.Add, null); Text("Insert a reference") }
    }
    if (picker) ReferencePicker(app, onDismiss = { picker = false }, onSelect = { text += it; picked++; picker = false })
}

@Composable internal fun EventDialog(app: Autom8App, block: Block, onDismiss: () -> Unit, onSave: (Block) -> Unit) {
    var event by remember { mutableStateOf(Regex("events\\.types\\.\\w+").find(block.header)?.value ?: "events.types.Manual") }
    val choices = app.registry.symbols().filter { it.path.startsWith("events.types.") }.map { it.path to triggerLabel(it.canonical) }
    EditorDialog("Event handler", onDismiss, icon = Icons.Outlined.Bolt, color = Accent.Trigger, subtitle = "Legacy", onApply = { onSave(block.copy(header = block.header.replace(Regex("events\\.types\\.\\w+"), event))) }) {
        Text("Steps inside run only when this event is the one being delivered. Most flows don't need this: the trigger at the top already decides when the flow runs.", style = MaterialTheme.typography.bodySmall)
        Choice("Event", event, choices) { event = it }
    }
}

/** Shared editor chrome: a styled bottom sheet whose Apply button reports validation errors inline. */
@Composable internal fun EditorDialog(title: String, onDismiss: () -> Unit, onApply: () -> Unit, applyLabel: String = "Apply", icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
                                      color: androidx.compose.ui.graphics.Color = Accent.Logic, subtitle: String? = null, secondary: (@Composable RowScope.() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    var error by remember { mutableStateOf<String?>(null) }
    EditSheet(title, onDismiss, icon, color, subtitle, applyLabel, onPrimary = { try { error = null; onApply() } catch (e: Exception) { error = e.message } }, secondary = secondary, error = error, content = content)
}

// ---------------------------------------------------------------- Actions

private data class FormValue(val text: String, val expression: Boolean)

/** Form for one SDK call. Renders `path(args)` or `local name = path(args)` when the result is saved. */
@Composable internal fun ActionForm(app: Autom8App, cap: Capability, code: String, ctx: FlowContext, onDismiss: () -> Unit, onApply: (String) -> Unit) {
    val assignment = remember { Variables.parseAssignment(code)?.takeIf { callIn(code) != null } }
    val call = assignment?.value ?: code.trim()
    val originalArgs = remember { Regex("^[\\w.]+\\s*\\(([\\s\\S]*)\\)\\s*;?$").matchEntire(call.trim())?.groupValues?.get(1).orEmpty() }
    val indent = code.takeWhile { it == ' ' || it == '\t' }
    val existing = remember {
        if (cap.positional) LuaSyntax.split(originalArgs).mapIndexed { i, v -> cap.parameters.getOrNull(i)?.name.orEmpty() to v }.toMap()
        else LuaSyntax.split(originalArgs.trim().removePrefix("{").removeSuffix("}")).mapNotNull { field -> val i = field.indexOf('='); if (i > 0) field.substring(0, i).trim() to field.substring(i + 1).trim() else null }.toMap()
    }
    val incomingFns = setOf("assistant.reply", "messages.reply", "whatsapp.reply", "discord.reply")
    var values by remember {
        mutableStateOf(cap.parameters.associate { p ->
            val raw = existing[p.name].orEmpty().ifBlank { if (cap.path in incomingFns && p.name == "message") "event.messageId" else if (cap.path == "time.sleep") "1" else "" }
            val decoded = LuaSyntax.unquote(raw)
            p.name to FormValue(decoded ?: raw, if (p.type in setOf("string", "any")) raw.isNotBlank() && decoded == null else true)
        })
    }
    var resultName by remember { mutableStateOf(assignment?.name ?: if (cap.path in setOf("assistant.reply", "ai.chat") && code.trim() == "${cap.path}()") "reply" else "") }
    var choosing by remember { mutableStateOf<Parameter?>(null) }
    var inserting by remember { mutableStateOf<String?>(null) }
    EditorDialog(friendlyAction(cap.path), onDismiss, applyLabel = "Apply action", icon = actionIcon(cap.path), color = actionColor(cap.path), subtitle = categoryOf(cap.path)?.title ?: cap.path.substringBefore('.'), onApply = {
        val rendered = cap.parameters.map { p ->
            val v = values.getValue(p.name)
            require(!p.required || v.text.isNotBlank() || p.type == "string") { "Fill in “${p.name}”" }
            p to if (v.text.isBlank() && !p.required) null else if (v.expression) v.text else LuaSyntax.quote(v.text)
        }
        val args = if (cap.positional) { val last = rendered.indexOfLast { it.second != null }; rendered.take(last + 1).joinToString(", ") { it.second ?: "nil" } }
            else if (rendered.none { it.second != null }) "" else "{\n" + rendered.filter { it.second != null }.joinToString(",\n") { "$indent  ${it.first.name} = ${it.second}" } + "\n$indent}"
        require(resultName.isBlank() || (resultName.matches(Regex("[A-Za-z_]\\w*")) && resultName !in Conditions.LuaKeywords)) { "Result name must be a simple name" }
        val callSource = "${cap.path}($args)"
        onApply(indent + if (resultName.isBlank()) callSource else "${if (assignment?.local == false) "" else "local "}$resultName = $callSource")
    }) {
        Text(cap.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        cap.parameters.forEach { p ->
            val current = values.getValue(p.name)
            fun set(v: FormValue) { values = values + (p.name to v) }
            Text(p.name.replace(Regex("([a-z])([A-Z])"), "$1 $2").replaceFirstChar { it.uppercase() } + if (p.required) "" else " (optional)", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
            when {
                p.type.startsWith("symbol:") -> {
                    val options = app.registry.symbols().filter { it.path.substringBeforeLast('.') == p.type.removePrefix("symbol:") && it.available }
                    if (options.size in 1..12) Choice(p.description, current.text, listOf("" to "Not set") + options.map { it.path to it.description }) { set(FormValue(it, true)) }
                    else OutlinedButton(onClick = { choosing = p }, modifier = Modifier.fillMaxWidth()) { Text(current.text.ifBlank { "Choose ${p.type.removePrefix("symbol:").substringAfterLast('.')}" }, maxLines = 2) }
                }
                cap.path.endsWith(".sendTo") && p.name == "to" -> {
                    val people = app.registry.symbols().filter { it.path.startsWith("people.") }
                    val isPerson = current.expression && current.text.startsWith("people.")
                    if (people.isNotEmpty()) Choice("Saved person", if (isPerson) current.text else "", listOf("" to "Someone else (type below)") + people.map { it.path to it.description }) { set(FormValue(it, it.isNotEmpty())) }
                    else Text("Save people in Settings → Messaging → People to pick them here.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!isPerson) OutlinedTextField(LuaSyntax.unquote(current.text) ?: current.text, { set(FormValue(LuaSyntax.quote(it), true)) }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text(if (cap.path == "discord.sendTo") "Discord user ID" else "Phone number") }, placeholder = { Text(if (cap.path == "discord.sendTo") "123456789012345678" else "+44 7700 900123") })
                }
                cap.path in incomingFns && p.name == "message" ->
                    Choice("Message", current.text, listOf("event.messageId" to "The message that triggered this flow", "messages.current().id" to "Current captured message")) { set(FormValue(it, true)) }
                p.type == "number" -> Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(current.text, { set(FormValue(it, true)) }, modifier = Modifier.weight(1f).testTag("action_parameter_${p.name}"), singleLine = true, supportingText = { Text(p.description) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    IconButton(onClick = { set(FormValue(trimNumber((current.text.toDoubleOrNull() ?: 0.0) - 1), true)) }) { Icon(Icons.Outlined.Remove, "Decrease ${p.name}") }
                    IconButton(onClick = { set(FormValue(trimNumber((current.text.toDoubleOrNull() ?: 0.0) + 1), true)) }) { Icon(Icons.Outlined.Add, "Increase ${p.name}") }
                }.also { VariableChips(ctx, current.text) { set(FormValue(it, true)) } }
                p.type == "boolean" -> Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("true" to "Yes", "false" to "No").forEach { (v, l) -> FilterChip(current.text == v, { set(FormValue(v, true)) }, label = { Text(l) }) }
                    ctx.variables.forEach { v -> FilterChip(current.text == v, { set(FormValue(v, true)) }, label = { Text(v) }, leadingIcon = { Icon(Icons.Outlined.DataObject, null, Modifier.size(14.dp)) }) }
                }
                else -> {
                    OutlinedTextField(current.text, { set(current.copy(text = it)) }, modifier = Modifier.fillMaxWidth().testTag("action_parameter_${p.name}"),
                        label = { Text(if (current.expression) "Lua expression" else "Text") }, supportingText = { Text(p.description) }, minLines = if (p.type == "table") 2 else 1,
                        textStyle = if (current.expression) LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace) else LocalTextStyle.current)
                    if (p.type == "string" || p.type == "any") Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { set(current.copy(expression = !current.expression, text = if (!current.expression) LuaSyntax.quote(current.text) else LuaSyntax.unquote(current.text) ?: current.text)) }) {
                            Text(if (current.expression) "Use plain text" else "Use a value or expression", style = MaterialTheme.typography.labelSmall)
                        }
                        TextButton(onClick = { inserting = p.name }) { Icon(Icons.Outlined.Add, null, Modifier.size(14.dp)); Text("Insert into text", style = MaterialTheme.typography.labelSmall) }
                    }
                    VariableChips(ctx, if (current.expression) current.text else null) { set(FormValue(it, true)) }
                }
            }
        }
        if (cap.returns != "nil") {
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            Text("Save result as (optional)", style = MaterialTheme.typography.labelLarge)
            OutlinedTextField(resultName, { resultName = it }, placeholder = { Text("e.g. result") }, singleLine = true, modifier = Modifier.fillMaxWidth(), supportingText = { Text("Returns ${cap.returns}") }, textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace))
        }
        cap.permission?.let { Callout("Needs “${AccessNames[it] ?: it}” access in this automation's settings.", icon = Icons.Outlined.Shield) }
    }
    choosing?.let { p -> ReferencePicker(app, namespace = p.type.removePrefix("symbol:"), onDismiss = { choosing = null }, onSelect = { values = values + (p.name to FormValue(it, true)); choosing = null }) }
    inserting?.let { name ->
        // Joins a value into a text parameter: "Battery is " .. device.battery().percent
        val options = ctx.eventFields + ctx.variables.map { it to "Variable $it" } + ctx.sharedKeys.map { "data.get(data.keys.$it)" to "Shared $it" } + commonExpressions
        AppDialog(onDismissRequest = { inserting = null }, title = { Text("Insert a value") }, text = {
            Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                options.forEach { (expr, label) ->
                    ListRow(label, expr, onClick = {
                        val current = values.getValue(name)
                        val joined = when {
                            !current.expression -> Expressions.template(current.text.replace("{", "\\{").replace("}", "\\}") + (if (current.text.isEmpty() || current.text.endsWith(" ")) "" else " ") + "{$expr}")
                            Expressions.isTemplate(current.text) -> Expressions.template(Expressions.templateText(current.text) + " {$expr}")
                            current.text.isBlank() -> expr
                            else -> "${current.text} .. tostring($expr)"
                        }
                        values = values + (name to FormValue(joined, true)); inserting = null
                    })
                }
            }
        }, confirmButton = { TextButton(onClick = { inserting = null }) { Text("Cancel") } })
    }
}
/** Tap to use one of the flow's variables (or trigger details) as the value. */
@Composable private fun VariableChips(ctx: FlowContext, selected: String?, onPick: (String) -> Unit) {
    val options = ctx.variables.map { it to it } + ctx.eventFields.map { it.first to it.second }
    if (options.isEmpty()) return
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Use", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        options.forEach { (expr, label) ->
            FilterChip(selected == expr, { onPick(expr) }, label = { Text(label, style = MaterialTheme.typography.labelSmall) }, modifier = Modifier.height(30.dp),
                leadingIcon = { Icon(if (expr.startsWith("event.")) Icons.Outlined.Bolt else Icons.Outlined.DataObject, null, Modifier.size(14.dp)) })
        }
    }
}
private fun trimNumber(d: Double) = if (d == Math.floor(d) && !d.isInfinite()) d.toLong().toString() else d.toString()

internal val AccessNames = mapOf(
    "messagesRead" to "Read approved conversations", "messagesSend" to "Send to approved conversations", "memory" to "Conversation memory", "ai" to "Run AI models",
    "speech" to "Speech", "network" to "Internet", "notifications" to "Post notifications", "launch" to "Open apps and links", "secrets" to "Read secrets",
    "notificationEvents" to "Notification contents", "sharedData" to "Shared data", "deviceControl" to "Sound, vibration and flashlight", "android" to "Other apps and Android", "devices" to "Bluetooth, USB and NFC devices", "settings" to "System settings",
    "uiControl" to "Screen control (accessibility)", "shizuku" to "Shizuku", "media" to "Play sounds", "calendar" to "Calendar", "health" to "Health data", "contacts" to "Contacts", "phoneCalls" to "Make and answer phone calls", "microphone" to "Microphone", "automations" to "Create and change automations", "gestures" to "Record gestures and choose where they're drawn"
)
