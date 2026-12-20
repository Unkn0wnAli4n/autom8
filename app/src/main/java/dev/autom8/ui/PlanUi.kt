package dev.autom8.ui

import android.app.Activity
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App
import dev.autom8.billing.Plan
import dev.autom8.billing.Store
import dev.autom8.data.UserAddons

/** Starts the purchase; [onDone] gets true once it's owned. Messages go through [onMessage]; a cancel says nothing. */
@Composable internal fun rememberBuy(app: Autom8App, onMessage: (String) -> Unit, onDone: (Boolean) -> Unit): () -> Unit {
    val activity = LocalContext.current as? Activity
    return remember(activity) { {
        if (activity == null) onDone(false)
        else Store.buy(activity) { r -> when (r) { null -> { onMessage("All add-ons unlocked"); onDone(true) }; "" -> onDone(false); else -> { onMessage(r); onDone(false) } } }
    } }
}

/** Shown when an add-on can't be switched on in the free version. [other]: a second choice, such as moving the free pick. */
@Composable internal fun PlanDialog(app: Autom8App, why: String, onDismiss: () -> Unit, other: String? = null, onOther: () -> Unit = {}, onUnlocked: () -> Unit, onMessage: (String) -> Unit) {
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val buy = rememberBuy(app, { if (it == "All add-ons unlocked") onMessage(it) else problem = it }) { busy = false; if (it) onUnlocked() }
    val price = remember { Store.price(app) }
    AppDialog(onDismissRequest = onDismiss, icon = { Icon(Icons.Outlined.LockOpen, null) }, title = { Text("Unlock all add-ons") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(why, style = MaterialTheme.typography.bodyMedium)
            Text("A one-time purchase${price?.let { " of $it" } ?: ""} lets any number of add-ons run. Automations, the editor and trying add-ons stay free.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            problem?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }, confirmButton = { Button(enabled = !busy, onClick = { busy = true; problem = null; buy() }) { Text(price?.let { "Unlock for $it" } ?: "Unlock") } },
        dismissButton = { if (other != null) OutlinedButton(onClick = onOther) { Text(other) } else OutlinedButton(onClick = onDismiss) { Text("Not now") } })
}

/** The Add-ons tab's note in the free Play version: which add-on is the free one, and the unlock. Nothing once unlocked. */
@Composable internal fun PlanCard(app: Autom8App, onMessage: (String) -> Unit, modifier: Modifier = Modifier) {
    var owned by remember { mutableStateOf(Plan.unlocked(app)) }
    LaunchedEffect(Unit) { if (!owned) Store.refresh(app) { owned = it } }
    if (owned) return
    var busy by remember { mutableStateOf(false) }
    val buy = rememberBuy(app, onMessage) { busy = false; owned = it }
    val free = Plan.chosen(app.db)?.let { UserAddons.get(app.db, it) }
    val days = Plan.daysLeft(app.db)
    val price = Store.price(app)
    Callout(
        when {
            free == null -> "The free version runs one add-on at a time, with the add-ons it needs. The first one you switch on becomes your free add-on."
            days > 0 -> "Your free add-on is ${free.name}. You can pick a different one in $days day${if (days == 1) "" else "s"}."
            else -> "Your free add-on is ${free.name}. Switching another one on makes that your free add-on instead."
        } + " Unlock to run any number.",
        modifier, icon = Icons.Outlined.LockOpen, action = if (busy) null else price?.let { "Unlock for $it" } ?: "Unlock", onAction = { busy = true; buy() })
}
