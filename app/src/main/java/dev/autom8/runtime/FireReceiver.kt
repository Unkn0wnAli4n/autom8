package dev.autom8.runtime

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Lets other apps (Tasker, MacroDroid, adb) fire a Custom trigger:
 *   am broadcast -a dev.autom8.action.FIRE -p dev.autom8 --es name "Shift found" --es data "anything"
 * Only Custom triggers with "Allow other apps" on are reached (TriggerOptions.matches checks external).
 */
class FireReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val name = intent.getStringExtra("name")?.trim()?.take(60)?.ifEmpty { null } ?: return
        val data = intent.extras?.get("data")?.toString()?.take(10_000)
        Scheduler.dispatch(context, "custom", mapOf("name" to name, "data" to data, "from" to "another app", "external" to true))
    }
    companion object { const val ACTION = "dev.autom8.action.FIRE" }
}
