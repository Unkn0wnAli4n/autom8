package dev.autom8.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import dev.autom8.system.Inbox
import dev.autom8.system.Library
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The bell in the top bar: a dot with how many things are new (updates and notes). */
@Composable internal fun InboxButton(app: Autom8App, onOpen: () -> Unit) {
    val tick = Inbox.changed.value
    val updates = Library.updates.value.size
    val unread by produceState(0, tick) { value = withContext(Dispatchers.IO) { runCatching { Inbox.unread(app) }.getOrDefault(0) } }
    val appUpdate by produceState(false, tick) { value = withContext(Dispatchers.IO) { runCatching { dev.autom8.system.Updater.state(app).latest != null }.getOrDefault(false) } }
    val count = unread + updates + if (appUpdate) 1 else 0
    IconButton(onClick = onOpen) {
        BadgedBox(badge = { if (count > 0) Badge { Text(if (count > 9) "9+" else "$count") } }) {
            Icon(if (count > 0) Icons.Outlined.NotificationsActive else Icons.Outlined.Notifications, if (count > 0) "Notifications, $count new" else "Notifications")
        }
    }
}

/** Where a note leads. */
internal sealed interface InboxTarget { data class Tab(val tab: Int) : InboxTarget; data class Settings(val page: String) : InboxTarget; data class Automation(val id: String) : InboxTarget; data class LibraryItem(val id: String) : InboxTarget }

/** Updates first, then notes, newest first; each can be dismissed, or all at once. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun InboxSheet(app: Autom8App, onDismiss: () -> Unit, onGo: (InboxTarget) -> Unit) {
    val tick = Inbox.changed.value
    val notes by produceState(emptyList<Inbox.Note>(), tick) { value = withContext(Dispatchers.IO) { runCatching { Inbox.all(app) }.getOrDefault(emptyList()) } }
    val release by produceState<dev.autom8.system.Updater.Release?>(null) { value = withContext(Dispatchers.IO) { runCatching { dev.autom8.system.Updater.state(app).latest }.getOrNull() } }
    val updates = Library.updates.value
    // Seen once the sheet is open.
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { runCatching { Library.check(app, now = true) }; runCatching { Inbox.markRead(app) } } }
    ModalBottomSheet(sheetState = sheetState(), onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Notifications", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (notes.isNotEmpty()) TextButton(onClick = { Thread { Inbox.clear(app) }.start() }) { Text("Clear all") }
            }
            if (release != null || updates.isNotEmpty()) {
                SectionHeader(listOf(if (release != null) 1 else 0, updates.size).sum().let { if (it == 1) "1 update" else "$it updates" })
                RowGroup {
                    release?.let { r -> ListRow("Autom8 ${r.version}", "You have ${dev.autom8.BuildConfig.VERSION_NAME}. Tap to update.", Icons.Outlined.SystemUpdate, MaterialTheme.colorScheme.primary, onClick = { onGo(InboxTarget.Settings("")) }) }
                    updates.forEachIndexed { i, u ->
                        if (i > 0 || release != null) RowDivider()
                        ListRow(u.name, listOfNotNull(u.version.takeIf { it.isNotBlank() }?.let { "Version $it" }, u.notes.takeIf { it.isNotBlank() }).joinToString(" · ").ifBlank { "New version" },
                            Icons.Outlined.Download, MaterialTheme.colorScheme.primary, onClick = { onGo(InboxTarget.LibraryItem(u.id)) })
                    }
                }
            }
            if (notes.isNotEmpty()) {
                SectionHeader("Recent")
                RowGroup { notes.forEachIndexed { i, n ->
                    if (i > 0) RowDivider()
                    ListRow(n.title, n.text + "\n" + relativeTime(n.at), when (n.kind) { "problem" -> Icons.Outlined.ErrorOutline; "battery" -> Icons.Outlined.BatterySaver; else -> Icons.Outlined.Info },
                        if (n.kind == "problem") MaterialTheme.colorScheme.error else Accent.Trigger,
                        onClick = n.open?.let { o -> { onGo(when { o == "activity" -> InboxTarget.Tab(2); o == "addons" -> InboxTarget.Tab(1); o.startsWith("automation:") -> InboxTarget.Automation(o.removePrefix("automation:")); else -> InboxTarget.Settings(o) }) } },
                        trailing = { IconButton(onClick = { Thread { Inbox.remove(app, n.id) }.start() }) { Icon(Icons.Outlined.Close, "Dismiss") } })
                } }
            }
            if (notes.isEmpty() && release == null && updates.isEmpty())
                EmptyState(Icons.Outlined.NotificationsNone, "Nothing new", "Updates for Autom8 and what you got from the Library show up here, and anything that needs a look.")
        }
    }
}
