package dev.autom8.runtime

import android.content.Context
import android.os.health.SystemHealthManager
import android.os.health.UidHealthStats
import dev.autom8.autom8
import dev.autom8.data.UserAddons

/**
 * How much battery each automation and add-on uses, estimated from what Autom8 measures itself: CPU time on the run's
 * thread, how long the phone was kept awake for it, location fixes it waited for, time its overlays were on screen and
 * data it moved. Android doesn't split an app's battery use any finer, so these are estimates with typical phone
 * figures, good for comparing one automation with another.
 */
object Energy {
    // Typical draw while each is in use, in mA.
    private const val CPU_MA = 180.0
    private const val AWAKE_MA = 10.0
    private const val GPS_MA = 60.0
    private const val SCREEN_MA = 30.0
    /** Mobile data, per MB moved (radio wake-up and transfer). */
    private const val MAH_PER_MB = 0.4

    /** What the run on this thread waited for outside its own CPU time. */
    class Sample { @Volatile var gpsMs = 0L }
    private val current = ThreadLocal<Sample?>()
    fun begin(): Sample = Sample().also { current.set(it) }
    fun end() = current.remove()
    /** A location fix the current run waited [ms] for. */
    fun gps(ms: Long) { current.get()?.let { it.gpsMs += ms } }

    fun record(c: Context, owner: String, runs: Int, cpuMs: Long, awakeMs: Long, gpsMs: Long = 0, screenMs: Long = 0, bytes: Long = 0) {
        if (cpuMs + awakeMs + gpsMs + screenMs + bytes <= 0 && runs == 0) return
        runCatching {
            c.autom8.db.writableDatabase.insert("energy", null, android.content.ContentValues().apply {
                put("owner", owner); put("at", System.currentTimeMillis()); put("runs", runs); put("cpu_ms", cpuMs); put("awake_ms", awakeMs)
                put("gps_ms", gpsMs); put("screen_ms", screenMs); put("bytes", bytes)
            })
        }
    }

    data class Use(val id: String, val name: String, val addon: Boolean, val runs: Int, val cpuMs: Long, val awakeMs: Long, val gpsMs: Long, val screenMs: Long, val bytes: Long) {
        val mah: Double get() = (cpuMs * CPU_MA + awakeMs * AWAKE_MA + gpsMs * GPS_MA + screenMs * SCREEN_MA) / 3_600_000.0 + bytes / 1_048_576.0 * MAH_PER_MB
        /** The biggest part of it, in words. */
        val mostly: String get() = listOf("work on the processor" to cpuMs * CPU_MA, "keeping the phone awake" to awakeMs * AWAKE_MA, "finding your location" to gpsMs * GPS_MA,
            "drawing on the screen" to screenMs * SCREEN_MA, "using data" to bytes / 1_048_576.0 * MAH_PER_MB * 3_600_000.0).maxBy { it.second }.first
    }

    /** Use since [since], one line per add-on (its scripts together) or own automation, biggest first. */
    fun breakdown(c: Context, since: Long): List<Use> {
        val db = c.autom8.db
        val owners = UserAddons.owners(db); val addons = UserAddons.all(db).associateBy { it.id }
        val names = db.automations().associate { it.id to it.name }
        val rows = runCatching { db.readableDatabase.rawQuery("SELECT owner,SUM(runs),SUM(cpu_ms),SUM(awake_ms),SUM(gps_ms),SUM(screen_ms),SUM(bytes) FROM energy WHERE at>=? GROUP BY owner", arrayOf(since.toString()))
            .use { q -> buildList { while (q.moveToNext()) add(listOf<Any>(q.getString(0), q.getInt(1), q.getLong(2), q.getLong(3), q.getLong(4), q.getLong(5), q.getLong(6))) } } }.getOrDefault(emptyList())
        // Everything since removed counts as one line.
        return rows.groupBy { r -> val o = r[0] as String; owners[o] ?: (o.takeIf { it in addons }) ?: o.takeIf { it in names } ?: "" }.map { (key, list) ->
            val addon = addons[key]
            Use(key, addon?.name ?: names[key] ?: "No longer installed", addon != null, list.sumOf { it[1] as Int }, list.sumOf { it[2] as Long }, list.sumOf { it[3] as Long },
                list.sumOf { it[4] as Long }, list.sumOf { it[5] as Long }, list.sumOf { it[6] as Long })
        }.sortedByDescending { it.mah }
    }

    /** The phone's battery size in mAh (from the current charge and level), or a typical size. */
    fun capacity(c: Context): Double = runCatching {
        val bm = c.getSystemService(android.os.BatteryManager::class.java)
        val uah = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER).toDouble(); val level = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY).toDouble()
        (uah / 1000.0 / (level / 100.0)).takeIf { it in 1000.0..20000.0 }
    }.getOrNull() ?: 4500.0

    fun percent(c: Context, mah: Double) = mah / capacity(c) * 100.0

    /** All of Autom8 since the phone was last unplugged, from Android: (CPU ms, time on battery ms), or null. */
    fun whole(c: Context): Pair<Long, Long>? = runCatching {
        val s = c.getSystemService(SystemHealthManager::class.java).takeMyUidSnapshot()
        fun m(k: Int) = if (s.hasMeasurement(k)) s.getMeasurement(k) else 0L
        (m(UidHealthStats.MEASUREMENT_USER_CPU_TIME_MS) + m(UidHealthStats.MEASUREMENT_SYSTEM_CPU_TIME_MS)) to m(UidHealthStats.MEASUREMENT_REALTIME_BATTERY_MS)
    }.getOrNull()
    fun wholeMah(cpuMs: Long) = cpuMs * CPU_MA / 3_600_000.0

    /**
     * How much battery an automation is likely to use, in words: measured from its last week of runs when it has any,
     * otherwise guessed from what it does (the screen agent, AI, location) and how often its trigger fires.
     */
    fun estimate(c: Context, a: dev.autom8.data.Automation): String? {
        if (a.trigger == "module") return null
        val week = runCatching { c.autom8.db.readableDatabase.rawQuery("SELECT SUM(runs),SUM(cpu_ms),SUM(awake_ms),SUM(gps_ms),SUM(screen_ms),SUM(bytes),MIN(at) FROM energy WHERE owner=? AND at>=?", arrayOf(a.id, (System.currentTimeMillis() - 7 * 86_400_000L).toString()))
            .use { q -> if (q.moveToFirst() && q.getInt(0) > 0) Use(a.id, a.name, false, q.getInt(0), q.getLong(1), q.getLong(2), q.getLong(3), q.getLong(4), q.getLong(5)) to q.getLong(6) else null } }.getOrNull()
        // "about 1.2%", or "under 0.1%" (no "about" in front of "under").
        fun pct(p: Double) = if (p < 0.1) "under 0.1%" else "about " + if (p < 10) "%.1f%%".format(p) else "%.0f%%".format(p)
        if (week != null) {
            val (u, first) = week
            val days = ((System.currentTimeMillis() - first) / 86_400_000.0).coerceIn(1.0, 7.0)
            return "Battery: ${pct(percent(c, u.mah / days))} a day, from its recent runs"
        }
        val src = a.source
        var perRun = 0.03
        if (Regex("""\bagent\.(run|check)\b""").containsMatchIn(src)) perRun += 4.0
        if (Regex("""\bai\.\w+""").containsMatchIn(src)) perRun += 0.3
        if (Regex("""\b(location|places)\.\w+""").containsMatchIn(src)) perRun += 0.5
        if (Regex("""\boverlay\.(show|effect)\b""").containsMatchIn(src)) perRun += 0.2
        val o = c.autom8.db.get("settings", "trigger.${a.id}") as? Map<*, *>
        val perDay = when (a.trigger) {
            "manual" -> return "Battery: ${pct(percent(c, perRun))} each time you run it"
            "interval" -> { val every = (o?.get("every") as? Number)?.toDouble() ?: 15.0
                val minutes = every * when (o?.get("unit")?.toString()) { "hours" -> 60.0; "days" -> 1440.0; "seconds" -> 1.0 / 60; else -> 1.0 }
                1440.0 / minutes.coerceAtLeast(1.0) }
            "time.daily", "sun" -> 1.0
            else -> return "Battery: ${pct(percent(c, perRun))} each time it runs"
        }
        return "Battery: likely ${pct(percent(c, perRun * perDay))} a day"
    }

    /** Warn above this share of the battery in a day; 0 = never. */
    fun warnAt(c: Context): Int = (c.autom8.db.get("settings", "battery.warnPercent") as? Number)?.toInt() ?: 5
    fun setWarnAt(c: Context, percent: Int) = c.autom8.db.set("settings", "battery.warnPercent", percent)

    /** Once an hour or so: a notification for anything past the warning level over the last 24 hours, at most once a day each. */
    @Volatile private var lastCheck = 0L
    fun check(c: Context) {
        val limit = warnAt(c); if (limit <= 0) return
        if (android.os.SystemClock.elapsedRealtime() - lastCheck < 3_600_000L && lastCheck > 0) return
        lastCheck = android.os.SystemClock.elapsedRealtime()
        val db = c.autom8.db; val now = System.currentTimeMillis()
        breakdown(c, now - 86_400_000L).filter { it.id.isNotEmpty() && percent(c, it.mah) >= limit }.forEach { u ->
            val key = "battery.warned.${u.id}"
            if (now - ((db.get("settings", key) as? Number)?.toLong() ?: 0L) < 86_400_000L) return@forEach
            db.set("settings", key, now)
            notify(c, u, percent(c, u.mah))
        }
    }

    private fun notify(c: Context, u: Use, pct: Double) {
        val nm = c.getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel("battery", "Battery use", android.app.NotificationManager.IMPORTANCE_DEFAULT))
        val open = android.app.PendingIntent.getActivity(c, "battery".hashCode(), android.content.Intent(c, dev.autom8.MainActivity::class.java).putExtra("settings", "battery")
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP), android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        val text = "${u.name} used about ${"%.0f".format(pct)}% of your battery in the last day, mostly ${u.mostly}. Tap to see what uses the most."
        nm.notify("battery:${u.id}".hashCode(), androidx.core.app.NotificationCompat.Builder(c, "battery").setSmallIcon(dev.autom8.R.drawable.ic_autom8)
            .setContentTitle("${u.name} is using a lot of battery").setContentText(text).setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open).setAutoCancel(true).build())
    }
}

/**
 * Battery saver: below a battery level, while not charging, automations and add-ons that use a lot of battery wait (each
 * has its own switch). They stay on: clock-triggered runs are run once when the phone is plugged in again, ones started by
 * an event don't run meanwhile. Anything marked "keep running" always runs.
 */
object BatterySaver {
    /** Triggers that fire by the clock: a run held back from one of these is caught up on charge. */
    val CLOCK = setOf("interval", "time.daily", "sun.rise", "sun.set")
    fun on(c: Context) = c.autom8.db.get("settings", "battery.saver") == true
    fun level(c: Context) = (c.autom8.db.get("settings", "battery.saverAt") as? Number)?.toInt() ?: 20
    fun addons(c: Context) = c.autom8.db.get("settings", "battery.saverAddons") == true
    fun kept(c: Context): Set<String> = (c.autom8.db.get("settings", "battery.keep") as? List<*>).orEmpty().map { it.toString() }.toSet()
    fun keep(c: Context, id: String, on: Boolean) = c.autom8.db.set("settings", "battery.keep", (if (on) kept(c) + id else kept(c) - id).toList())

    /** Typical cost of one run, from the last week: more than this (mAh) or more than [DAY_SHARE] % of the battery a day counts as heavy. */
    private const val RUN_MAH = 0.4
    private const val DAY_SHARE = 0.5
    @Volatile private var heavyAt = 0L
    @Volatile private var heavyIds: Set<String> = emptySet()
    /** Ids (automations and add-ons) that use a lot of battery, worked out at most every 30 minutes. */
    fun heavy(c: Context): Set<String> {
        val now = System.currentTimeMillis()
        if (now - heavyAt < 30 * 60_000L) return heavyIds
        heavyAt = now
        heavyIds = runCatching {
            Energy.breakdown(c, now - 7 * 86_400_000L).filter { u -> (u.runs > 0 && u.mah / u.runs >= RUN_MAH) || Energy.percent(c, u.mah / 7) >= DAY_SHARE }.map { it.id }.toSet()
        }.getOrDefault(emptySet())
        return heavyIds
    }

    /** True while the saver is holding runs back (on, battery at or under its level, not charging). */
    fun active(c: Context): Boolean {
        if (!on(c) && !addons(c)) return false
        val b = c.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED)) ?: return false
        val plugged = b.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0
        val scale = b.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val pct = b.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1) * 100 / scale
        return !plugged && pct in 0..level(c)
    }

    /** Whether this automatic run of [a] should wait; [owner] is the add-on it belongs to, if any. */
    fun holds(c: Context, a: dev.autom8.data.Automation, owner: String?): Boolean {
        if (!active(c)) return false
        val id = owner ?: a.id
        if (if (owner != null) !addons(c) else !on(c)) return false
        if (id in kept(c) || a.id in kept(c)) return false
        return id in heavy(c)
    }

    /** Whether [id] (an automation or add-on) is waiting for the charger right now, for showing it as paused rather than off. */
    fun waitingNow(c: Context, id: String, addon: Boolean): Boolean =
        active(c) && (if (addon) addons(c) else on(c)) && id !in kept(c) && id in heavy(c)

    /** A scheduled run that waited: it runs once when the phone is plugged in. */
    fun missed(c: Context, id: String) {
        val m = (c.autom8.db.get("engine", "battery.missed") as? Map<*, *>).orEmpty().mapKeys { it.key.toString() } + (id to System.currentTimeMillis())
        c.autom8.db.set("engine", "battery.missed", m)
    }
    fun waiting(c: Context): Int = (c.autom8.db.get("engine", "battery.missed") as? Map<*, *>)?.size ?: 0

    /** Plugged in: what waited runs now, once each. */
    fun catchUp(c: Context) {
        val m = (c.autom8.db.get("engine", "battery.missed") as? Map<*, *>).orEmpty()
        if (m.isEmpty()) return
        c.autom8.db.removeValue("engine", "battery.missed")
        m.keys.forEach { id -> c.autom8.db.automation(id.toString())?.takeIf { it.enabled }?.let { a ->
            Runner.submit(c.applicationContext, a.id, "scheduled", "{}", java.util.UUID.randomUUID().toString(), 0, true)
        } }
    }

    /** One notice when the saver starts holding things back, until the phone is charged again. */
    fun told(c: Context) {
        if (c.autom8.db.get("engine", "battery.told") == true) return
        c.autom8.db.set("engine", "battery.told", true)
        val nm = c.getSystemService(android.app.NotificationManager::class.java)
        nm.createNotificationChannel(android.app.NotificationChannel("battery", "Battery use", android.app.NotificationManager.IMPORTANCE_DEFAULT))
        val open = android.app.PendingIntent.getActivity(c, "saver".hashCode(), android.content.Intent(c, dev.autom8.MainActivity::class.java).putExtra("settings", "battery")
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP), android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
        val text = "Automations that use a lot of battery are waiting until you charge. Scheduled ones run as soon as you plug in."
        nm.notify("battery:saver".hashCode(), androidx.core.app.NotificationCompat.Builder(c, "battery").setSmallIcon(dev.autom8.R.drawable.ic_autom8)
            .setContentTitle("Battery saver is on").setContentText(text).setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open).setAutoCancel(true).setSilent(true).build())
    }
    fun plugged(c: Context) {
        c.autom8.db.removeValue("engine", "battery.told")
        // The charging state can lag the plug-in broadcast by a moment; held runs would be held again.
        Thread.sleep(4000)
        runCatching { c.getSystemService(android.app.NotificationManager::class.java).cancel("battery:saver".hashCode()) }
        catchUp(c)
    }
}
