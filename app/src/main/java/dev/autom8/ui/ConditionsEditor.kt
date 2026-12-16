@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.autom8.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import dev.autom8.runtime.Conditions

internal fun conditionIcon(type: String): ImageVector = when (type) {
    "time" -> Icons.Outlined.Schedule; "days" -> Icons.Outlined.CalendarMonth; "wifi" -> Icons.Outlined.Wifi; "mobile" -> Icons.Outlined.SignalCellularAlt
    "offline" -> Icons.Outlined.CloudOff; "charging" -> Icons.Outlined.BatteryChargingFull; "battery_below", "battery_above" -> Icons.Outlined.Battery5Bar
    "screen_on" -> Icons.Outlined.PhoneAndroid; "headphones" -> Icons.Outlined.Headphones; "vpn" -> Icons.Outlined.VpnLock; "ringer" -> Icons.Outlined.NotificationsActive
    "dnd" -> Icons.Outlined.DoNotDisturbOn; "data" -> Icons.Outlined.Storage; else -> Icons.Outlined.Rule
}

/** "Only when…": conditions every automatic run must meet (all or any), edited without code. */
@Composable internal fun ConditionsEditor(app: Autom8App, id: String) {
    var set by remember { mutableStateOf(Conditions.get(app, id)) }
    var editing by remember { mutableStateOf<Int?>(null) }          // index, or -1 for a new one
    var waiting by remember { mutableStateOf(false) }
    fun save(s: Conditions.Set) { set = s; Conditions.set(app, id, s) }
    SectionHeader("Only when…")
    RowGroup {
        if (set.list.size > 1) Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Run if", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            SingleChoiceSegmentedButtonRow {
                SegmentedButton(set.mode == "all", { save(set.copy(mode = "all")) }, segShape(0, 2)) { Text("All match") }
                SegmentedButton(set.mode == "any", { save(set.copy(mode = "any")) }, segShape(1, 2)) { Text("Any matches") }
            }
        }
        set.list.forEachIndexed { i, c ->
            if (i > 0 || set.list.size > 1) RowDivider()
            val now = remember(c) { Conditions.holds(app, c) }
            ListRow(Conditions.describe(c), if (now) "True right now" else "Not true right now", conditionIcon(c.type), if (now) Accent.Device else Accent.Trigger, onClick = { editing = i },
                trailing = { IconButton(onClick = { save(set.copy(list = set.list.filterIndexed { j, _ -> j != i })) }) { Icon(Icons.Outlined.Close, "Remove condition") } })
        }
        if (set.list.isNotEmpty()) {
            RowDivider()
            ListRow("Only if still true after…", if (set.wait == 0) "Off" else "${set.wait} minute${if (set.wait == 1) "" else "s"}", Icons.Outlined.HourglassTop, onClick = { waiting = true })
            RowDivider()
        }
        ListRow("Add a condition", if (set.list.isEmpty()) "e.g. only on weekdays, only on home Wi-Fi, only while charging" else null, Icons.Outlined.AddCircleOutline, onClick = { editing = -1 })
    }
    if (set.list.isNotEmpty()) Text("Checked before each automatic run; when they aren't met it quietly doesn't run. Runs you start yourself always go ahead.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
    if (waiting) {
        var text by remember { mutableStateOf(if (set.wait == 0) "" else set.wait.toString()) }
        EditSheet("Only if still true after…", { waiting = false }, Icons.Outlined.HourglassTop, Accent.Logic, "Only when", primary = "Save",
            onPrimary = { save(set.copy(wait = (text.toIntOrNull() ?: 0).coerceIn(0, Conditions.MAX_WAIT))); waiting = false }) {
            OutlinedTextField(text, { text = it.filter { c -> c.isDigit() }.take(4) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Minutes") }, placeholder = { Text("0") },
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { listOf(0, 5, 10, 30, 60).forEach { n -> FilterChip(text == (if (n == 0) "" else "$n") || text == "$n", { text = if (n == 0) "" else "$n" }, label = { Text(if (n == 0) "Off" else "$n min") }) } }
            Text("When it's triggered and the conditions are met, it waits this long, then runs only if they are still met. If it's triggered again meanwhile, the wait starts over.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    editing?.let { index ->
        ConditionSheet(set.list.getOrNull(index), onDismiss = { editing = null }) { c ->
            save(set.copy(list = if (index < 0) set.list + c else set.list.mapIndexed { j, old -> if (j == index) c else old })); editing = null
        }
    }
}

@Composable private fun ConditionSheet(initial: Conditions.Condition?, onDismiss: () -> Unit, onSave: (Conditions.Condition) -> Unit) {
    var type by remember { mutableStateOf(initial?.type ?: "time") }
    var value by remember { mutableStateOf(initial?.value ?: "") }
    var not by remember { mutableStateOf(initial?.not ?: false) }
    val needsValue = Conditions.Types[type]?.second.orEmpty().isNotEmpty()
    EditSheet(if (initial == null) "Add condition" else "Edit condition", onDismiss, conditionIcon(type), Accent.Logic, "Only when", primary = "Save",
        onPrimary = { onSave(Conditions.Condition(type, value.trim(), not)) }) {
        FieldGroup("Condition") {
            Choice("Type", type, Conditions.Types.map { (k, v) -> k to v.first }) { t -> if (t != type) { type = t; value = defaultValue(t) } }
        }
        if (needsValue) FieldGroup("Value", Conditions.Types[type]?.second) {
            when (type) {
                "days" -> {
                    val chosen = value.split(',').mapNotNull { it.trim().toIntOrNull() }.toSet()
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf("M", "T", "W", "T", "F", "S", "S").forEachIndexed { i, l ->
                            FilterChip(i + 1 in chosen, { value = (if (i + 1 in chosen) chosen - (i + 1) else chosen + (i + 1)).sorted().joinToString(",") }, label = { Text(l) })
                        }
                    }
                }
                "ringer" -> Choice("Mode", value.ifEmpty { "normal" }, listOf("normal" to "Normal", "vibrate" to "Vibrate", "silent" to "Silent")) { value = it }
                else -> OutlinedTextField(value, { value = it.take(80) }, Modifier.fillMaxWidth(), singleLine = true,
                    placeholder = { Text(when (type) { "time" -> "08:00-17:30"; "wifi" -> "Any Wi-Fi"; "data" -> "AtWork=true"; else -> "20" }) })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text("Reverse it", style = MaterialTheme.typography.bodyLarge); Text("Run only when this is NOT true", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Switch(not, { not = it })
        }
    }
}

private fun defaultValue(type: String) = when (type) { "time" -> "08:00-17:00"; "days" -> "1,2,3,4,5"; "battery_below" -> "20"; "battery_above" -> "50"; "ringer" -> "normal"; else -> "" }
