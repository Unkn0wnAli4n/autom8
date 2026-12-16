package dev.autom8.runtime

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.PowerManager
import dev.autom8.autom8
import java.time.LocalDateTime

/**
 * "Only when…" conditions on an automation's triggers, set without code (editor → settings → Conditions).
 * Stored as settings conditions.<id> = {mode = "all" | "any", list = [{type, value, not}]}. Checked before every
 * automatic run (runs you start yourself always go ahead); a run that's held back is logged as skipped.
 * wait (minutes, optional, 0 = off): when the trigger fires and the conditions hold, look again that much later (with the
 * same event) and run only if they still hold. A newer firing replaces a look that is still waiting.
 */
object Conditions {
    data class Condition(val type: String, val value: String = "", val not: Boolean = false)
    data class Set(val mode: String = "all", val list: List<Condition> = emptyList(), val wait: Int = 0)

    /** What to do with an automatic run: go ahead, not run, or look again in a while. */
    enum class Decision { Run, Skip, Wait }

    /** [holds]: the conditions hold now (true when there are none). [recheck]: this is the second look. */
    fun decide(s: Set, holds: Boolean, recheck: Boolean): Decision = when {
        s.list.isEmpty() -> Decision.Run
        !holds -> Decision.Skip
        s.wait > 0 && !recheck -> Decision.Wait
        else -> Decision.Run
    }

    /** type → (label, what value means). */
    val Types = linkedMapOf(
        "time" to ("Time of day" to "Between two times, e.g. 08:00-17:30 (can cross midnight)"),
        "days" to ("Days of the week" to "1 = Monday … 7 = Sunday, e.g. 1,2,3,4,5"),
        "wifi" to ("On Wi-Fi" to "A network name, or empty for any Wi-Fi"),
        "mobile" to ("On mobile data" to ""),
        "offline" to ("No internet" to ""),
        "charging" to ("Charging" to ""),
        "battery_below" to ("Battery below" to "Percent, e.g. 20"),
        "battery_above" to ("Battery above" to "Percent, e.g. 50"),
        "screen_on" to ("Screen on" to ""),
        "headphones" to ("Headphones connected" to ""),
        "vpn" to ("VPN connected" to ""),
        "ringer" to ("Ringer mode" to "normal, vibrate or silent"),
        "dnd" to ("Do Not Disturb on" to ""),
        "data" to ("Shared value equals" to "key=value, e.g. AtWork=true"),
    )

    fun get(context: Context, id: String): Set {
        val m = context.autom8.db.get("settings", "conditions.$id") as? Map<*, *> ?: return Set()
        val list = (m["list"] as? List<*>).orEmpty().mapNotNull { (it as? Map<*, *>)?.let { c -> Condition(c["type"].toString(), c["value"]?.toString().orEmpty(), c["not"] == true) } }
        return Set(if (m["mode"] == "any") "any" else "all", list, ((m["wait"] as? Number)?.toInt() ?: 0).coerceIn(0, MAX_WAIT))
    }

    fun set(context: Context, id: String, s: Set) = context.autom8.db.set("settings", "conditions.$id",
        if (s.list.isEmpty() && s.wait <= 0) null else mapOf("mode" to s.mode, "list" to s.list.map { mapOf("type" to it.type, "value" to it.value, "not" to it.not) }) + (if (s.wait > 0) mapOf("wait" to s.wait) else emptyMap()))

    /** The longest wait, in minutes (a day). */
    const val MAX_WAIT = 1440

    fun describe(c: Condition): String {
        val (label, _) = Types[c.type] ?: (c.type to "")
        val v = c.value.trim()
        val text = when (c.type) {
            "time" -> "Between ${v.replace("-", " and ")}"
            "days" -> v.split(',').mapNotNull { it.trim().toIntOrNull() }.joinToString { listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun").getOrElse(it - 1) { "?" } }.ifEmpty { "No days" }
            "wifi" -> if (v.isEmpty()) "On Wi-Fi" else "On Wi-Fi “$v”"
            "battery_below", "battery_above" -> "$label $v%"
            "ringer" -> "Ringer is $v"
            "data" -> "Shared ${v.substringBefore('=')} is ${v.substringAfter('=', "")}"
            else -> label
        }
        return if (c.not) "Not: $text" else text
    }

    /** Whether one condition holds now. Unknown or unreadable conditions count as not met. */
    fun holds(context: Context, c: Condition): Boolean {
        val raw = runCatching { check(context, c) }.getOrDefault(false)
        return if (c.not) !raw else raw
    }

    private fun minutes(t: String): Int? = Regex("(\\d{1,2})[:.](\\d{2})").find(t)?.let { m -> m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt() }

    private fun check(context: Context, c: Condition): Boolean {
        val v = c.value.trim()
        return when (c.type) {
            "time" -> {
                val parts = v.split('-', '–')
                val from = minutes(parts.getOrElse(0) { "" }) ?: return false
                val to = minutes(parts.getOrElse(1) { "" }) ?: return false
                val now = LocalDateTime.now().let { it.hour * 60 + it.minute }
                if (from <= to) now in from until to else now >= from || now < to
            }
            "days" -> LocalDateTime.now().dayOfWeek.value in v.split(',').mapNotNull { it.trim().toIntOrNull() }
            "wifi", "mobile", "offline" -> {
                val cm = context.getSystemService(ConnectivityManager::class.java)
                val caps = cm.getNetworkCapabilities(cm.activeNetwork)
                when (c.type) {
                    "offline" -> caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != true
                    "mobile" -> caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
                    else -> caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true && (v.isEmpty() || ssid(context)?.equals(v, true) == true)
                }
            }
            "charging" -> context.getSystemService(BatteryManager::class.java).isCharging
            "battery_below" -> context.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) < (v.toIntOrNull() ?: return false)
            "battery_above" -> context.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) > (v.toIntOrNull() ?: return false)
            "screen_on" -> context.getSystemService(PowerManager::class.java).isInteractive
            "headphones" -> context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
                it.type in setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET) }
            "vpn" -> dev.autom8.system.Vpn.status(context)["connected"] == true
            "ringer" -> context.getSystemService(AudioManager::class.java).ringerMode == when (v.lowercase()) { "silent" -> AudioManager.RINGER_MODE_SILENT; "vibrate" -> AudioManager.RINGER_MODE_VIBRATE; else -> AudioManager.RINGER_MODE_NORMAL }
            "dnd" -> context.getSystemService(android.app.NotificationManager::class.java).currentInterruptionFilter > android.app.NotificationManager.INTERRUPTION_FILTER_ALL
            "data" -> {
                val key = v.substringBefore('=').trim(); val want = v.substringAfter('=', "").trim()
                val value = context.autom8.db.sharedData().firstOrNull { it.name.equals(key, true) || it.id.equals(key, true) }?.value
                value?.toString()?.removeSuffix(".0").equals(want, true)
            }
            else -> false
        }
    }

    @Suppress("DEPRECATION")
    private fun ssid(context: Context): String? = RuntimeService.currentSsid ?: runCatching {
        context.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java).connectionInfo?.ssid?.trim('"')?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
    }.getOrNull()

    /** Why the conditions block a run now, or null when they're met (or there are none). */
    fun blocked(context: Context, id: String): String? = blocked(context, get(context, id))
    fun blocked(context: Context, s: Set): String? {
        if (s.list.isEmpty()) return null
        val failing = s.list.filterNot { holds(context, it) }
        return when {
            s.mode == "any" && failing.size == s.list.size -> "none of its conditions are met (${s.list.joinToString(", ") { describe(it) }})"
            s.mode != "any" && failing.isNotEmpty() -> "condition not met: ${failing.joinToString(", ") { describe(it) }}"
            else -> null
        }
    }
}
