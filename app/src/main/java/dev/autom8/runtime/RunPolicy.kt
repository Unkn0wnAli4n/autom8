package dev.autom8.runtime

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import dev.autom8.autom8
import dev.autom8.data.Automation
import java.time.LocalDate

/**
 * Per-automation reliability and budget settings (settings → policy.<id>):
 *   retries (0–5), retryDelay (seconds, doubles each attempt), notifyOnFailure (default true)
 *   minBattery (%), chargingOnly, wifiOnly, maxRunsPerDay, maxDataMb (per day)
 * Limits apply to automatic runs; Run / tests started by the person always go ahead.
 */
object RunPolicy {
    data class Policy(val retries: Int = 0, val retryDelay: Int = 60, val notifyOnFailure: Boolean = true, val minBattery: Int = 0, val chargingOnly: Boolean = false,
                      val wifiOnly: Boolean = false, val maxRunsPerDay: Int = 0, val maxDataMb: Double = 0.0,
                      /** AI budgets in US$ (0 = none); overBudget: "stop" fails the AI step, "free" uses on-device / free models instead. */
                      val maxUsdDay: Double = 0.0, val maxUsdMonth: Double = 0.0, val overBudget: String = "free")

    fun get(context: Context, id: String): Policy {
        val m = context.autom8.db.get("settings", "policy.$id") as? Map<*, *> ?: return Policy()
        fun i(k: String, d: Int) = (m[k] as? Number)?.toInt() ?: d
        return Policy(i("retries", 0).coerceIn(0, 5), i("retryDelay", 60).coerceIn(5, 3600), m["notifyOnFailure"] != false, i("minBattery", 0).coerceIn(0, 100), m["chargingOnly"] == true,
            m["wifiOnly"] == true, i("maxRunsPerDay", 0).coerceAtLeast(0), (m["maxDataMb"] as? Number)?.toDouble() ?: 0.0,
            (m["maxUsdDay"] as? Number)?.toDouble() ?: 0.0, (m["maxUsdMonth"] as? Number)?.toDouble() ?: 0.0, if (m["overBudget"] == "stop") "stop" else "free")
    }
    fun set(context: Context, id: String, p: Policy) = context.autom8.db.set("settings", "policy.$id", mapOf("retries" to p.retries, "retryDelay" to p.retryDelay, "notifyOnFailure" to p.notifyOnFailure,
        "minBattery" to p.minBattery, "chargingOnly" to p.chargingOnly, "wifiOnly" to p.wifiOnly, "maxRunsPerDay" to p.maxRunsPerDay, "maxDataMb" to p.maxDataMb,
        "maxUsdDay" to p.maxUsdDay, "maxUsdMonth" to p.maxUsdMonth, "overBudget" to p.overBudget))

    data class Usage(val runs: Int, val bytes: Long)
    private fun key(id: String) = "usage.$id.${LocalDate.now()}"
    fun usage(context: Context, id: String): Usage = (context.autom8.db.get("engine", key(id)) as? Map<*, *>).let { Usage((it?.get("runs") as? Number)?.toInt() ?: 0, (it?.get("bytes") as? Number)?.toLong() ?: 0L) }
    fun record(context: Context, id: String, bytes: Long) { val u = usage(context, id); context.autom8.db.set("engine", key(id), mapOf("runs" to u.runs + 1, "bytes" to u.bytes + bytes.coerceAtLeast(0))) }

    /** Why an automatic run shouldn't start now, or null if it may. */
    fun blocked(context: Context, a: Automation): String? {
        val p = get(context, a.id)
        val bm = context.getSystemService(BatteryManager::class.java)
        val battery = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if (p.minBattery > 0 && battery in 0 until p.minBattery && !bm.isCharging) return "battery is $battery% (needs ${p.minBattery}%)"
        if (p.chargingOnly && !bm.isCharging) return "the phone isn't charging"
        if (p.wifiOnly) {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) return "not on Wi-Fi"
        }
        val u = usage(context, a.id)
        if (p.maxRunsPerDay > 0 && u.runs >= p.maxRunsPerDay) return "it already ran ${u.runs} times today (limit ${p.maxRunsPerDay})"
        if (p.maxDataMb > 0 && u.bytes >= p.maxDataMb * 1_000_000) return "it used ${"%.1f".format(u.bytes / 1e6)} MB today (limit ${p.maxDataMb} MB)"
        return null
    }

    /** "<name> failed" notification that opens Autom8's Activity. */
    fun notifyFailure(context: Context, a: Automation, error: String, attempts: Int) {
        val nm = context.getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel("failures", "Automation failures", android.app.NotificationManager.IMPORTANCE_DEFAULT))
        val open = android.app.PendingIntent.getActivity(context, a.id.hashCode(), android.content.Intent(context, dev.autom8.MainActivity::class.java).putExtra("activity", true)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP), android.app.PendingIntent.FLAG_IMMUTABLE)
        nm.notify("failure:${a.id}".hashCode(), androidx.core.app.NotificationCompat.Builder(context, "failures").setSmallIcon(dev.autom8.R.drawable.ic_autom8)
            .setContentTitle("${a.name} failed" + if (attempts > 1) " ($attempts tries)" else "").setContentText(error).setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(error))
            .setContentIntent(open).setAutoCancel(true).build())
    }
}
