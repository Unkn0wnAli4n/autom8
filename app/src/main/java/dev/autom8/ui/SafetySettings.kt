@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package dev.autom8.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Settings → Backup & privacy: encrypted backups, whether other apps may run automations, and where data goes. */
@Composable internal fun SafetySettings(modifier: Modifier, app: Autom8App, onMessage: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    Page(modifier) {
        var links by remember { mutableStateOf(app.db.get("settings", "safety.linksFromApps") == true) }
        ToggleRow("Let other apps run my automations", "Off: only your home screen, NFC tags, the phone's own apps and Autom8's tiles can run automations or send voice commands. On: any app or web link can.", links, Icons.Outlined.Link, Accent.Trigger) { links = it; app.db.set("settings", "safety.linksFromApps", it) }

        var habits by remember { mutableStateOf(dev.autom8.system.Habits.enabled(app)) }
        ToggleRow("Notice what I switch by hand", "When you switch Do Not Disturb or the sound mode at about the same time on most days, Autom8 offers an automation for it. Only the setting and the time are kept, on this phone, for four weeks.", habits, Icons.Outlined.AutoAwesome, Accent.Ai) {
            habits = it; app.db.set("settings", "habits", it); if (!it) app.db.set("engine", "habits.log", null) }

        SectionHeader("Google backup")
        Text("When backup is on in your phone's settings, your automations, add-ons, settings, stored values and files are saved to your Google account with the rest of your phone, and come back when you set up a new phone. Saved keys and passwords stay on this phone, so add them again after a restore, or use a backup file below to take them along.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = { runCatching { app.startActivity(android.content.Intent("android.settings.BACKUP_AND_RESET_SETTINGS").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .recoverCatching { app.startActivity(android.content.Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } }) { Text("Open the phone's backup settings") }

        SectionHeader("Backup file")
        var password by remember { mutableStateOf("") }
        val save = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
            if (uri != null) { val pw = password; scope.launch { val m = withContext(Dispatchers.IO) { runCatching { app.contentResolver.openOutputStream(uri)!!.use { "Backed up ${dev.autom8.safety.Backup.create(app, pw, it)}." } }.getOrElse { it.message ?: "The backup failed" } }; onMessage(m) } } }
        var restoring by remember { mutableStateOf<android.net.Uri?>(null) }
        val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri -> restoring = uri }
        Text("One file with everything Autom8 holds: automations, settings, data and your saved keys. It's locked with a password you choose; without it the file can't be read, by anyone. To keep it in Google Drive, choose Drive when you save it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val pwHidden = rememberHidden()
        OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text("Backup password (8 or more characters)") }, singleLine = true, visualTransformation = pwHidden.mask, trailingIcon = { Eye(pwHidden) })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = password.length >= 8, onClick = { save.launch("autom8-${java.time.LocalDate.now()}.a8backup") }) { Text("Save a backup…") }
            OutlinedButton(enabled = password.length >= 8, onClick = { pick.launch(arrayOf("*/*")) }) { Text("Restore…") }
        }
        Text("If you forget the password the backup is lost: there's no way round it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        // Once a week, by itself, into a folder you pick (the newest four are kept).
        var auto by remember(tick) { mutableStateOf(dev.autom8.safety.Backup.autoOn(app)) }
        val folder = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) { val pw = password; scope.launch { val m = withContext(Dispatchers.IO) { runCatching { dev.autom8.safety.Backup.setAuto(app, uri, pw); "First weekly backup saved: ${dev.autom8.safety.Backup.runAuto(app)}" }.getOrElse { dev.autom8.safety.Backup.setAuto(app, null, null); it.message ?: "That folder can't be used" } }; onMessage(m); tick++ } } }
        ToggleRow("Back up every week", if (auto) "Into the folder you picked, locked with the password you set" + (dev.autom8.safety.Backup.lastAuto(app).takeIf { it > 0 }?.let { " · last one ${java.text.SimpleDateFormat("d MMM", java.util.Locale.getDefault()).format(java.util.Date(it))}" } ?: "")
            else "Type a password above, switch this on and pick a folder (one that syncs to your cloud drive is a good choice).", auto, Icons.Outlined.Backup, Accent.Data) {
            if (it) { if (password.length < 8) onMessage("Type a backup password of 8 or more characters first") else folder.launch(null) } else { dev.autom8.safety.Backup.setAuto(app, null, null); tick++ } }
        (app.db.get("engine", "backup.error") as? String)?.let { e -> if (auto) Callout("The last weekly backup didn't work: $e", icon = Icons.Outlined.Warning, color = MaterialTheme.colorScheme.error) }
        restoring?.let { uri ->
            AlertDialog(onDismissRequest = { restoring = null }, title = { Text("Replace everything?") },
                text = { Text("Restoring replaces all your current automations, settings and keys with the ones in the backup. What's here now is copied aside on the phone first. Autom8 then closes.") },
                confirmButton = { TextButton(onClick = { val pw = password; restoring = null; scope.launch { val m = withContext(Dispatchers.IO) { runCatching { app.contentResolver.openInputStream(uri)!!.use { dev.autom8.safety.Backup.restore(app, pw, it) } }.getOrElse { it.message ?: "The restore failed" } }; onMessage(m) } }) { Text("Replace and restore") } },
                dismissButton = { TextButton(onClick = { restoring = null }) { Text("Cancel") } })
        }

        SectionHeader("Where your data goes")
        Text("• Your keys and passwords are encrypted with a key held by the phone's secure hardware; they never leave it except to the service they belong to.\n" +
            "• When an automation uses a cloud AI model, what it sends goes to that service and nowhere else. On-device models send nothing.\n" +
            "• An account is only needed for the library. Nothing is shared there unless you share it yourself. Autom8 checks GitHub for new versions of itself.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
