package dev.autom8.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App

/**
 * What Autom8 reads with a sensitive permission, why, and where it goes: shown once, before Android's own page for it.
 * Keys match the setup step ids.
 */
internal object Disclosure {
    class Text(val title: String, val icon: ImageVector, val what: String, val use: String, val stays: String)
    val TEXTS = mapOf(
        "screen" to Text("Screen control", Icons.Outlined.Accessibility,
            "Autom8 uses Android's Accessibility service to read what is on the screen and to tap, type and swipe for you.",
            "It does this only for automations and add-ons you switch on: for example to work an app for you, or to fit what it draws around the camera.",
            "What it reads stays on your phone. It is sent somewhere only when an automation you set up does that, for example to an AI model you added."),
        "listener" to Text("Notification access", Icons.Outlined.NotificationsActive,
            "Autom8 reads the notifications your apps show, including messages in them.",
            "Your automations can start when a notification arrives and can reply to messages for you.",
            "Notifications stay on your phone. They are sent somewhere only when an automation you set up does that."),
        "locationAlways" to Text("Location all the time", Icons.Outlined.MyLocation,
            "Autom8 collects your location in the background, even when the app is closed or not in use.",
            "Your automations can start when you arrive at or leave a place you saved.",
            "Your location stays on your phone. It is sent somewhere only when an automation you set up does that."),
        "usage" to Text("Usage access", Icons.Outlined.QueryStats,
            "Autom8 reads which app is open and how long you use your apps.",
            "Your automations can start when you open an app, and you can see your screen time.",
            "This stays on your phone."),
    )
    fun agreed(app: Autom8App, key: String) = app.db.get("settings", "disclosure.$key") == true
    fun agree(app: Autom8App, key: String) = app.db.set("settings", "disclosure.$key", true)
}

/**
 * Returns `gate(key) { action }`: runs [action] straight away if the person already agreed to [key]'s disclosure (or it
 * has none), else shows it first and runs [action] only on Agree.
 */
@Composable internal fun rememberDisclosure(app: Autom8App): (String, () -> Unit) -> Unit {
    var pending by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    pending?.let { (key, action) ->
        val t = Disclosure.TEXTS.getValue(key)
        AppDialog(onDismissRequest = { pending = null }, icon = { Icon(t.icon, null) }, title = { Text(t.title) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(t.what, style = MaterialTheme.typography.bodyMedium)
                Text(t.use, style = MaterialTheme.typography.bodyMedium)
                Text(t.stays, style = MaterialTheme.typography.bodyMedium)
                Text("You can turn this off at any time in Android's settings.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } },
            confirmButton = { Button(onClick = { Disclosure.agree(app, key); pending = null; action() }) { Text("Agree") } },
            dismissButton = { OutlinedButton(onClick = { pending = null }) { Text("No thanks") } })
    }
    return remember { { key, action -> if (key !in Disclosure.TEXTS || Disclosure.agreed(app, key)) action() else pending = key to action } }
}
