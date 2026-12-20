package dev.autom8.runtime

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.ApplicationExitInfo
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import dev.autom8.autom8

/**
 * Whether the phone lets Autom8 do its job: phones close or slow down apps that run in the background, and an automation
 * app is the first to suffer. Each check says what's wrong in plain words and opens the page that fixes it.
 */
object Reliability {
    class Check(val id: String, val ok: Boolean, val title: String, val detail: String, val fix: String?, val open: (Context) -> Intent?, val serious: Boolean = true)

    private fun page(action: String, uri: Uri? = null) = Intent(action, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    private fun details(c: Context) = page(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${c.packageName}"))
    val samsung get() = Build.MANUFACTURER.equals("samsung", true)

    /** Samsung's battery page (where Sleeping apps and Never sleeping apps live), or the app's own page elsewhere. */
    private fun deviceCare(c: Context): Intent {
        if (samsung) listOf("com.samsung.android.lool/com.samsung.android.sm.battery.ui.BatteryActivity", "com.samsung.android.sm/com.samsung.android.sm.battery.ui.BatteryActivity").forEach { comp ->
            val i = Intent().setComponent(android.content.ComponentName.unflattenFromString(comp)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (c.packageManager.resolveActivity(i, 0) != null) return i
        }
        return details(c)
    }

    /** Closes Autom8 on purpose (after a restore, or to drop a permission), so the exit isn't counted as the phone closing it. */
    fun closeSelf(c: Context, afterMs: Long = 1500) {
        runCatching { c.autom8.db.set("engine", "closed.self", System.currentTimeMillis() + afterMs) }
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, afterMs)
    }
    /** Whether an exit at [at] was Autom8 closing itself. */
    fun selfClosed(c: Context, at: Long) = runCatching { ((c.autom8.db.get("engine", "closed.self") as? Number)?.toLong() ?: 0L).let { at in (it - 2_000)..(it + 10_000) } }.getOrDefault(false)

    /** Times Android closed Autom8 in the last [days] days other than for updates or errors (swiped away, memory, battery). */
    fun closures(c: Context, days: Int = 7): Int {
        if (Build.VERSION.SDK_INT < 30) return 0
        val since = System.currentTimeMillis() - days * 86_400_000L
        return runCatching { c.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(c.packageName, 0, 32)
            .count { it.processName == c.packageName && it.timestamp > since && !selfClosed(c, it.timestamp) && it.reason in setOf(ApplicationExitInfo.REASON_SIGNALED, ApplicationExitInfo.REASON_LOW_MEMORY,
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE, ApplicationExitInfo.REASON_FREEZER, ApplicationExitInfo.REASON_OTHER) } }.getOrDefault(0)
    }

    fun checks(c: Context): List<Check> {
        val out = mutableListOf<Check>()
        val pm = c.getSystemService(PowerManager::class.java)
        val free = pm.isIgnoringBatteryOptimizations(c.packageName)
        out += Check("battery", free, "Battery optimisation", if (free) "Off for Autom8, so it can run whenever it's needed" else "On for Autom8, so Android may pause it and automations run late or not at all",
            "Turn off", { page(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${it.packageName}")) })
        if (Build.VERSION.SDK_INT >= 28) {
            val restricted = c.getSystemService(ActivityManager::class.java).isBackgroundRestricted
            out += Check("background", !restricted, "Background use", if (restricted) "Restricted, so Autom8 can't run while you're not using it" else "Allowed, so Autom8 runs while you use other apps",
                "Allow", { details(it) })
            val bucket = runCatching { c.getSystemService(UsageStatsManager::class.java).appStandbyBucket }.getOrDefault(UsageStatsManager.STANDBY_BUCKET_ACTIVE)
            val asleep = bucket >= UsageStatsManager.STANDBY_BUCKET_RARE
            out += Check("sleeping", !asleep, if (samsung) "Sleeping apps" else "App standby",
                if (!asleep) (if (samsung) "Autom8 isn't asleep. To keep it that way, add it to Never sleeping apps in Battery" else "Autom8 isn't being held back as a rarely used app")
                else if (samsung) "Autom8 is being put to sleep. Add it to Never sleeping apps in Battery, Background usage limits"
                else "Android treats Autom8 as rarely used and holds back its work",
                if (samsung) "Open" else "Settings", { deviceCare(it) })
        }
        if (Build.VERSION.SDK_INT >= 31) {
            val exact = c.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
            out += Check("alarms", exact, "Alarms and reminders", if (exact) "Timed automations run on the minute" else "Timed automations may run a few minutes late",
                "Allow", { page(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${it.packageName}")) }, serious = false)
        }
        val needsEngine = runCatching { c.autom8.db.automations().any { it.enabled && it.trigger !in setOf("manual", "module") } }.getOrDefault(false)
        if (needsEngine) out += Check("engine", RuntimeService.enabled(c), "Background engine", if (RuntimeService.enabled(c)) "On, watching for your automations' triggers" else "Off, so automations that wait for something won't start",
            "Turn on", { null })
        val closed = closures(c)
        out += Check("closures", closed == 0, "Stopped by the phone", if (closed == 0) "Not in the last week" else "$closed time${if (closed == 1) "" else "s"} in the last week, by swiping it away or to save battery or memory. Runs that were going stopped part-way",
            if (samsung) "Open" else null, { deviceCare(it) }, serious = closed >= 2)
        return out
    }

    /** The serious problems, or empty when nothing is holding automations back. */
    fun problems(list: List<Check>) = list.filter { !it.ok && it.serious }

    /** After the phone closed Autom8: a note in the bell (once a day) when something here would help. */
    fun afterClosure(c: Context) {
        val today = java.time.LocalDate.now().toString()
        if (c.autom8.db.get("engine", "reliability.told") == today) return
        val bad = checks(c).filter { !it.ok && it.id != "closures" && it.serious }
        if (bad.isEmpty()) return
        c.autom8.db.set("engine", "reliability.told", today)
        dev.autom8.system.Inbox.add(c, "reliability:$today", "problem", "Autom8 was stopped",
            "If you didn't close it yourself, the phone did, and automations may have been missed. Changing ${bad.joinToString(" and ") { it.title.lowercase() }} in Permissions makes it happen less.", "permissions")
    }
}
