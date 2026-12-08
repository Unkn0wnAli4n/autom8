package dev.autom8.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App

/** Saved versions of an automation's script (settings namespace versions, key <id>.<time>); the newest 30 are kept. */
internal object Versions {
    private const val NS = "versions"
    data class Version(val time: Long, val source: String)
    fun list(app: Autom8App, id: String): List<Version> = app.db.values(NS).filterKeys { it.startsWith("$id.") }
        .mapNotNull { (k, v) -> k.substringAfter("$id.").toLongOrNull()?.let { Version(it, v.toString()) } }.sortedByDescending { it.time }
    /** Records [source] if it differs from the newest version and that one is over 2 minutes old (or [force]). */
    fun record(app: Autom8App, id: String, source: String, force: Boolean = false) {
        if (source.isBlank()) return
        val all = list(app, id); val newest = all.firstOrNull()
        if (newest?.source == source) return
        if (!force && newest != null && System.currentTimeMillis() - newest.time < 120_000) { app.db.removeValue(NS, "$id.${newest.time}") }
        app.db.set(NS, "$id.${System.currentTimeMillis()}", source)
        list(app, id).drop(30).forEach { app.db.removeValue(NS, "$id.${it.time}") }
    }
}

@Composable internal fun VersionHistoryDialog(app: Autom8App, id: String, current: String, onDismiss: () -> Unit, onRestore: (String) -> Unit) {
    val versions = remember { Versions.list(app, id) }
    var preview by remember { mutableStateOf<Versions.Version?>(null) }
    AppDialog(onDismissRequest = onDismiss, icon = { Icon(Icons.Outlined.History, null) }, title = { Text(preview?.let { "Version from ${relativeTime(it.time)}" } ?: "Version history") }, text = {
        val p = preview
        if (p == null) Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
            if (versions.isEmpty()) Text("No earlier versions yet. Versions are saved automatically as you edit (one every couple of minutes).", style = MaterialTheme.typography.bodySmall)
            versions.forEach { v ->
                val now = current.lines().toSet(); val then = v.source.lines().toSet()
                val added = (now - then).size; val removed = (then - now).size
                ListRow(relativeTime(v.time), if (v.source == current) "Same as now" else "${v.source.lines().size} lines · differs by +$added / −$removed", Icons.Outlined.Schedule, onClick = { preview = v })
            }
        } else Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())) {
            Text(p.source, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = {
        preview?.let { v -> TextButton(onClick = { Versions.record(app, id, current, force = true); onRestore(v.source) }) { Text("Restore this version") } }
    }, dismissButton = { TextButton(onClick = { if (preview != null) preview = null else onDismiss() }) { Text(if (preview != null) "Back" else "Close") } })
}
