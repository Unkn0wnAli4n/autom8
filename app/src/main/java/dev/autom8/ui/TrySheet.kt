package dev.autom8.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import dev.autom8.runtime.PermissionUse
import dev.autom8.runtime.TryMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** "What it would do": tries something once with nothing done for real, then lists what it would have done. */
@Composable internal fun TrySheet(app: Autom8App, title: String, onDismiss: () -> Unit, tryIt: () -> List<TryMode.Outcome>) {
    var outcomes by remember { mutableStateOf<List<TryMode.Outcome>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { runCatching { withContext(Dispatchers.IO) { tryIt() } }.onSuccess { outcomes = it }.onFailure { problem = it.message ?: "It couldn't be tried" } }
    EditSheet("What it would do", onDismiss, Icons.Outlined.Visibility, Accent.Device, subtitle = title, dismissLabel = "Close") {
        val list = outcomes
        when {
            problem != null -> Callout(problem!!, icon = Icons.Outlined.ErrorOutline, color = MaterialTheme.colorScheme.error)
            list == null -> { Text("Trying it…", style = MaterialTheme.typography.bodyMedium); LinearProgressIndicator(Modifier.fillMaxWidth()) }
            list.isEmpty() -> Text("There is nothing here that runs by itself.", style = MaterialTheme.typography.bodyMedium)
            else -> {
                val wide = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 600
                val phone: @Composable () -> Unit = {
                    PhoneSim(remember(list) { simPreview(list) }, title, beside = wide)
                    Text("What it would look like, played with sample data. Tap the phone to look around.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val words: @Composable () -> Unit = {
                    TryResult(list)
                    Text("Nothing was done for real: nothing was sent, changed or saved.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                // Wide (sideways): the phone on one side, what it did on the other, both in view at once.
                if (wide && simShows(list)) Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) { phone() }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(14.dp)) { words(); list.forEach { o -> TryOutcome(o, showName = list.size > 1) } }
                } else {
                    words()
                    if (simShows(list)) phone()
                    list.forEach { o -> TryOutcome(o, showName = list.size > 1) }
                }
            }
        }
    }
}

/** How the try went, before anything else: the steps and the end are what people look for first. */
@Composable private fun TryResult(list: List<TryMode.Outcome>) {
    val failed = list.firstOrNull { it.error != null }
    val cut = list.firstOrNull { it.cut != null }
    val steps = list.sumOf { o -> o.effects.filterIndexed { i, c -> i == 0 || c != o.effects[i - 1] }.size + o.more }
    val things = if (steps == 1) "1 thing" else "$steps things"
    when {
        failed != null -> Callout("It would stop with a problem: ${failed.error}", icon = Icons.Outlined.ErrorOutline, color = MaterialTheme.colorScheme.error)
        cut != null -> Callout(if (steps > 0) "It would do $things before the test had to stop. Each one is listed below, with why it stopped." else "The test had to stop before it did anything. Why is explained below.", icon = Icons.Outlined.Info, color = Accent.Trigger)
        steps == 0 -> Callout("It runs to the end without changing anything.", icon = Icons.Outlined.CheckCircle, color = runColor("succeeded"))
        else -> Callout("It runs to the end and would do $things. Each one is listed below.", icon = Icons.Outlined.CheckCircle, color = runColor("succeeded"))
    }
}

@Composable private fun TryOutcome(o: TryMode.Outcome, showName: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (showName) Text(o.name, style = MaterialTheme.typography.titleSmall)
        Text("As if " + RunStory.because(o.trigger, o.event), style = MaterialTheme.typography.labelMedium, color = Accent.Trigger)
        val details = o.event.entries.filter { it.value != null && it.value !is Map<*, *> && it.value !is List<*> && it.value.toString().isNotBlank() }.take(6)
        if (details.isNotEmpty()) Text("Tried with " + details.joinToString(", ") { "${it.key} = ${it.value.toString().take(40)}" }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        RowGroup {
            val effects = o.effects.filterIndexed { i, c -> i == 0 || c != o.effects[i - 1] }
            if (effects.isEmpty()) ListRow(if (o.could.isEmpty()) "Nothing that changes anything" else "Nothing this time", if (o.could.isEmpty()) "It only reads things" else "With this example it only read things", Icons.Outlined.CheckCircle, runColor("succeeded"))
            effects.forEachIndexed { i, (path, summary) ->
                if (i > 0) RowDivider()
                ListRow("Would " + RunStory.todo(path, summary), null, actionIcon(path), actionColor(path))
            }
            if (o.more > 0) { RowDivider(); ListRow("And ${o.more} more", null, Icons.Outlined.MoreHoriz) }
        }
        if (o.could.isNotEmpty()) {
            Text("At other times it can also", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            RowGroup { o.could.forEachIndexed { i, path -> if (i > 0) RowDivider(); ListRow(RunStory.todo(path, "").replaceFirstChar { it.uppercase() }, null, actionIcon(path), actionColor(path)) } }
        }
        if (o.needs.isNotEmpty()) Callout("Turning it on asks for: " + o.needs.joinToString { AccessNames[it] ?: it }, icon = Icons.Outlined.Shield, color = Accent.Trigger)
        o.error?.let { Callout("It would stop here: $it", icon = Icons.Outlined.ErrorOutline, color = MaterialTheme.colorScheme.error) }
        o.cut?.let { Callout(it, icon = Icons.Outlined.Info, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        o.result?.takeIf { it.isNotBlank() && it != "nil" }?.let { Text("Returns: ${it.take(200)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (o.logs.isNotEmpty()) Text("Log: " + o.logs.takeLast(3).joinToString(" · ") { it.take(80) }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Names for what the use log counts: an automation's access switches, plus the phone permissions used without one. */
internal fun useName(permission: String) = AccessNames[permission] ?: when (permission) { "location" -> "Location"; else -> permission }

/** Who used it: an automation's or an add-on's name. */
internal fun useOwnerName(app: Autom8App, owner: String): String = when {
    owner.startsWith("x:") -> dev.autom8.data.UserAddons.get(app.db, owner.removePrefix("x:"))?.name ?: owner.removePrefix("x:")
    else -> app.db.automation(owner.removePrefix("a:"))?.name ?: "A deleted automation"
}

private fun times(n: Int) = if (n == 1) "once" else if (n == 2) "twice" else "$n times"

/**
 * "Recent use": how often access was actually used in the last two weeks. [owner] narrows it to one automation or
 * add-on (its rows then name only the permission); [onClear] adds a Clear action.
 */
@Composable internal fun RecentUse(app: Autom8App, owner: String?, onClear: (() -> Unit)?) {
    var tick by remember { mutableIntStateOf(0) }
    val uses = remember(tick, owner) { PermissionUse.recent(app, owner) }
    if (uses.isEmpty() && owner != null) return
    SectionHeader("Recent use", action = if (onClear != null && uses.isNotEmpty()) "Clear" else null, onAction = { PermissionUse.clear(app); onClear?.invoke(); tick++ })
    RowGroup {
        if (uses.isEmpty()) ListRow("Nothing yet", "Each time an automation or add-on uses one of these, it shows here", Icons.Outlined.History)
        uses.take(30).forEachIndexed { i, u ->
            if (i > 0) RowDivider()
            val who = if (owner == null) useOwnerName(app, u.owner) + " used " else "Used "
            val title = if (u.today > 0) who + useName(u.permission) + " " + times(u.today) + " today" else who + useName(u.permission) + " " + times(u.total) + " in the last ${PermissionUse.DAYS} days"
            ListRow(title, if (u.today > 0 && u.total > u.today) times(u.total) + " in the last ${PermissionUse.DAYS} days" else null, Icons.Outlined.Shield, Accent.Device)
        }
    }
}
