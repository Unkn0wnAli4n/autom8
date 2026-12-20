package dev.autom8.runtime

import android.content.Context
import android.content.pm.PackageManager
import dev.autom8.autom8
import dev.autom8.data.Automation

/**
 * A check-up for your automations: the ones that keep failing, the ones that can't run because something they need is
 * switched off or not allowed, and the ones that are on but have never run. Each finding says what's wrong in plain
 * words and, where there's somewhere to go to fix it, where.
 */
object Doctor {
    /** [fix]: a settings page id (see the app's Settings), "engine" to switch the engine on, or null. */
    data class Finding(val automation: Automation, val problem: String, val detail: String, val fix: String? = null, val serious: Boolean = true)

    private fun allowed(c: Context, vararg p: String) = p.all { c.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** What the trigger needs that isn't there (or null when it has everything). */
    private fun missing(c: Context, trigger: String, optionsId: String = ""): Pair<String, String?>? = when {
        trigger == "manual" || trigger == Modules.TRIGGER -> null
        trigger == Chains.TRIGGER -> TriggerOptions.text(TriggerOptions.get(c, optionsId), "automation").let { src ->
            if (src.isEmpty()) "It doesn't say which automation it runs after." to null else if (c.autom8.db.automation(src) == null) "The automation it runs after was deleted." to null else null }
        !RuntimeService.running && trigger !in setOf("interval", "time.daily", "webhook", "custom", "nfc.tag", "voice.command", "qr.scanned", Chains.TRIGGER, dev.autom8.system.Sound.TRIGGER) -> "Autom8's background engine is off, so this trigger is never noticed." to "engine"
        trigger.startsWith("notification.") || trigger == "messages.received" -> if (c.packageName !in androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(c)) "Autom8 doesn't have notification access." to "permissions" else null
        trigger == "screen.text" || trigger == "fingerprint.swipe" -> if (android.provider.Settings.Secure.getString(c.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)?.contains(c.packageName + "/") != true) "Autom8's UI automation (accessibility) is switched off." to "permissions" else null
        trigger.startsWith("location.") || trigger == "car.parked" -> if (!allowed(c, android.Manifest.permission.ACCESS_FINE_LOCATION)) "Location isn't allowed." to "permissions"
            else if (android.os.Build.VERSION.SDK_INT >= 29 && !allowed(c, android.Manifest.permission.ACCESS_BACKGROUND_LOCATION)) "Location is only allowed while Autom8 is open; it needs “Allow all the time”." to "permissions" else null
        trigger.startsWith("call.") -> if (!allowed(c, android.Manifest.permission.READ_PHONE_STATE)) "The Phone permission isn't allowed." to "permissions" else null
        trigger == "steps.goal" -> if (!allowed(c, android.Manifest.permission.ACTIVITY_RECOGNITION)) "Physical activity isn't allowed." to "permissions" else null
        trigger == "clipboard.changed" -> if (dev.autom8.system.ShizukuClient.status()["authorized"] != true) "It needs Shizuku, which isn't connected." to "permissions" else null
        trigger.startsWith("bluetooth.") -> if (android.os.Build.VERSION.SDK_INT >= 31 && !allowed(c, android.Manifest.permission.BLUETOOTH_CONNECT)) "Nearby devices isn't allowed." to "permissions" else null
        else -> null
    }

    fun check(c: Context): List<Finding> {
        val db = c.autom8.db; val runs = db.runs(); val now = System.currentTimeMillis(); val out = ArrayList<Finding>()
        for (a in db.automations().filter { !Modules.isModule(it) }) {
            val mine = runs.filter { it.automationId == a.id && it.state != "running" }
            // Failing: the last three runs all failed (it worked before, or never has).
            val recent = mine.take(3)
            if (recent.size == 3 && recent.all { it.state == "failed" } && now - recent.first().started < 14 * 86_400_000L)
                out += Finding(a, "Keeps failing", "The last ${mine.takeWhile { it.state == "failed" }.size} runs failed: ${recent.first().error.lineSequence().firstOrNull().orEmpty().take(140).ifBlank { "no reason was recorded" }}")
            if (!a.enabled) continue
            // Can't start: something its trigger needs is missing.
            for (slot in TriggerSlots.of(c, a)) missing(c, slot.trigger, slot.optionsId)?.let { (why, fix) -> if (out.none { it.automation.id == a.id && it.detail == why }) out += Finding(a, "Can't run by itself", why, fix) }
            // On for more than a week and never run (an event trigger that never comes, or a mistake in its settings).
            if (a.trigger != "manual" && mine.isEmpty() && runs.none { it.automationId == a.id } && now - a.updated > 7 * 86_400_000L && out.none { it.automation.id == a.id })
                out += Finding(a, "Has never run", "It's been switched on for more than a week without its trigger happening. Check the trigger's settings, or test it with a made-up event.", null, serious = false)
        }
        // Two with the same name: "run Name", require("Name") and the assistant use the older one, which is easy to miss.
        db.automations().groupBy { it.name.trim().lowercase() }.values.filter { it.size > 1 }.forEach { group ->
            val ordered = dev.autom8.data.AutomationRefs.ordered(db, group)
            ordered.drop(1).forEach { a -> out += Finding(a, "Same name as another", "Another automation is also called “${a.name}”. Scripts, add-on buttons and the assistant that ask for it by name get the other one. Rename one of them.", serious = false) }
        }
        return out.sortedByDescending { it.serious }
    }
}
