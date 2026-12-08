package dev.autom8.runtime

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import dev.autom8.autom8
import java.time.LocalDate
import java.time.ZoneId

/**
 * Watchers behind the newer triggers, each running only while something needs it:
 *  - app used for X minutes, screen time over a limit (from Android's usage log),
 *  - steps (the phone's step counter) and the step goal,
 *  - the car's Bluetooth going away (where you parked),
 *  - the clipboard changing (through Shizuku: Android hides the clipboard from apps in the background).
 */
object PhoneWatch {
    private fun used(context: Context, vararg t: String) = TriggerOptions.using(context, *t)
    private fun label(context: Context, pkg: String) = runCatching { context.packageManager.let { pm -> pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } }.getOrDefault(pkg)
    private fun isApp(context: Context, want: String, pkg: String) = want.isBlank() || want.equals(pkg, true) || label(context, pkg).contains(want, true)

    // ------------------------------------------------------------ App in front for X minutes

    @Volatile private var front = ""; @Volatile private var frontSince = 0L
    private val firedFor = HashMap<String, Long>()
    /** Whether the engine should follow which app is in front (it polls Android's usage log every 2 s while this is true). */
    fun needsFront(context: Context) = used(context, "app.used").isNotEmpty()
    /** Called every 2 s with the app in front ("" when unknown) and whether the screen is on. */
    fun onFront(context: Context, pkg: String, screenOn: Boolean) {
        val now = System.currentTimeMillis()
        if (!screenOn || pkg.isEmpty()) { front = ""; return }
        if (pkg != front) { front = pkg; frontSince = now; return }
        for (a in used(context, "app.used")) {
            val o = TriggerOptions.get(context, a.optionsId)
            if (TriggerOptions.text(o, "app").isBlank() || !isApp(context, TriggerOptions.text(o, "app"), pkg)) continue
            val minutes = TriggerOptions.num(o, "minutes", 20.0)
            if (now - frontSince >= minutes * 60_000 && firedFor[a.optionsId] != frontSince) {
                firedFor[a.optionsId] = frontSince
                TriggerOptions.fire(context, a, "app.used", mapOf("package" to pkg, "appName" to label(context, pkg), "minutes" to ((now - frontSince) / 60_000).toInt(),
                    "app" to context.autom8.registry.symbols().firstOrNull { it.path.startsWith("apps.") && it.canonical == pkg }?.let { mapOf("__symbol" to it.path) }))
            }
        }
    }

    // ------------------------------------------------------------ Screen time

    /** Minutes each app has been in front today (from midnight), from Android's usage events. Needs Usage access. */
    fun screenTime(context: Context, since: Long = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()): Map<String, Int> {
        val usage = context.getSystemService(android.app.usage.UsageStatsManager::class.java)
        val events = usage.queryEvents(since, System.currentTimeMillis()); val e = android.app.usage.UsageEvents.Event()
        val total = HashMap<String, Long>(); val started = HashMap<String, Long>()
        while (events.hasNextEvent()) {
            events.getNextEvent(e); val p = e.packageName ?: continue
            when (e.eventType) {
                android.app.usage.UsageEvents.Event.ACTIVITY_RESUMED -> started[p] = e.timeStamp
                android.app.usage.UsageEvents.Event.ACTIVITY_PAUSED, android.app.usage.UsageEvents.Event.ACTIVITY_STOPPED -> started.remove(p)?.let { s -> total[p] = (total[p] ?: 0) + (e.timeStamp - s).coerceIn(0, 6 * 3_600_000L) }
            }
        }
        val now = System.currentTimeMillis()
        if (context.getSystemService(android.os.PowerManager::class.java).isInteractive) started.forEach { (p, s) -> total[p] = (total[p] ?: 0) + (now - s).coerceIn(0, 3 * 3_600_000L) }
        val skip = setOf("com.sec.android.app.launcher", "com.android.systemui", "com.google.android.apps.nexuslauncher", "com.samsung.android.app.aodservice")
        return total.filterKeys { it !in skip }.mapValues { (it.value / 60_000).toInt() }.filterValues { it > 0 }
    }
    fun screenTimeSummary(context: Context): String = runCatching {
        val t = screenTime(context)
        if (t.isEmpty()) "No screen time recorded today (Autom8 needs Usage access for this)."
        else "Screen time today: ${t.values.sum() / 60} h ${t.values.sum() % 60} min. Most used: " + t.entries.sortedByDescending { it.value }.take(6).joinToString { "${label(context, it.key)} ${it.value} min" } + "."
    }.getOrElse { "Screen time isn't available: ${it.message}" }

    /** Once a minute from the engine: time-based checks for these triggers. */
    fun tick(context: Context) {
        val limits = used(context, "screentime.limit")
        if (limits.isNotEmpty()) runCatching {
            val t = screenTime(context); val today = LocalDate.now().toString()
            for (a in limits) {
                val o = TriggerOptions.get(context, a.optionsId); val app = TriggerOptions.text(o, "app"); val limit = TriggerOptions.num(o, "minutes", 120.0).toInt()
                val minutes = if (app.isBlank()) t.values.sum() else t.filterKeys { isApp(context, app, it) }.values.sum()
                val key = "screentime.${a.optionsId}"
                if (minutes >= limit && context.autom8.db.get("trigger_state", key) != today) {
                    context.autom8.db.set("trigger_state", key, today)
                    TriggerOptions.fire(context, a, "screentime.limit", mapOf("minutes" to minutes, "limit" to limit, "appName" to app.ifBlank { null }))
                }
            }
        }
        syncSteps(context); syncClipboard(context)
    }

    // ------------------------------------------------------------ Steps

    private var steps: SensorEventListener? = null
    fun canCountSteps(context: Context) = android.os.Build.VERSION.SDK_INT < 29 || context.checkSelfPermission(android.Manifest.permission.ACTIVITY_RECOGNITION) == android.content.pm.PackageManager.PERMISSION_GRANTED
    fun hasStepSensor(context: Context) = context.getSystemService(SensorManager::class.java).getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null
    @Synchronized fun syncSteps(context: Context) {
        val want = used(context, "steps.goal").isNotEmpty() && canCountSteps(context)
        val sm = context.getSystemService(SensorManager::class.java)
        if (!want) { steps?.let { sm.unregisterListener(it) }; steps = null; return }
        if (steps != null) return
        val sensor = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return
        val app = context.applicationContext
        steps = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val today = countSteps(app, e.values[0])
                for (a in used(app, "steps.goal")) {
                    val goal = TriggerOptions.num(TriggerOptions.get(app, a.optionsId), "steps", 8000.0).toInt()
                    val key = "steps.${a.optionsId}"; val day = LocalDate.now().toString()
                    if (today >= goal && app.autom8.db.get("trigger_state", key) != day) { app.autom8.db.set("trigger_state", key, day); TriggerOptions.fire(app, a, "steps.goal", mapOf("steps" to today, "goal" to goal)) }
                }
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        // Batched: Android delivers the count every few minutes at most, so this costs next to nothing.
        sm.registerListener(steps, sensor, SensorManager.SENSOR_DELAY_NORMAL, 180_000_000)
    }

    // ------------------------------------------------------------ The car

    fun needsBluetooth(context: Context) = used(context, "car.parked").isNotEmpty()
    /** A Bluetooth device disconnected: if it's the car, note where and run "Car parked" automations. */
    fun onBluetoothGone(context: Context, device: String?) {
        val name = device ?: return
        val autos = used(context, "car.parked").filter { a -> TriggerOptions.text(TriggerOptions.get(context, a.optionsId), "device").let { it.isNotBlank() && name.contains(it, true) } }
        if (autos.isEmpty()) return
        Thread({
            val spot = runCatching { TriggerOptions.currentLocation(context, 15_000, 30_000)?.let { p -> mapOf("lat" to p.lat, "lon" to p.lon, "address" to TriggerOptions.address(context, p.lat, p.lon)) } }.getOrNull()
            Scheduler.dispatch(context, "car.parked", mapOf("device" to name, "lat" to spot?.get("lat"), "lon" to spot?.get("lon"), "address" to spot?.get("address")))
        }, "car-parked").start()
    }

    // ------------------------------------------------------------ Clipboard (through Shizuku)

    @Volatile private var clipThread: Thread? = null
    @Volatile var clipboardError: String? = null; private set
    @Synchronized private fun syncClipboard(context: Context) {
        val want = used(context, "clipboard.changed").isNotEmpty()
        if (!want) { clipThread?.interrupt(); clipThread = null; return }
        if (clipThread?.isAlive == true) return
        val app = context.applicationContext
        clipThread = Thread({
            var last: String? = null; var primed = false
            runCatching {
                dev.autom8.system.ShizukuClient.session(app) { call ->
                    while (!Thread.currentThread().isInterrupted && used(app, "clipboard.changed").isNotEmpty()) {
                        val text = (call("clipboard", emptyMap()) as? Map<*, *>)?.get("text") as? String
                        clipboardError = null
                        if (primed && text != null && text != last && text.isNotEmpty()) Scheduler.dispatch(app, "clipboard.changed", mapOf("text" to text.take(8000)))
                        last = text; primed = true
                        Thread.sleep(2500)
                    }
                }
            }.onFailure { if (it !is InterruptedException) clipboardError = it.message }
            // Shizuku not ready (or it dropped): try again in a while (the next tick restarts this).
            runCatching { Thread.sleep(60_000) }
        }, "clipboard-watch").apply { isDaemon = true; start() }
    }

    /** The phone's step counter (steps since it last restarted): the difference since the last reading is added to today. */
    @Synchronized private fun countSteps(context: Context, counter: Float): Int {
        val db = context.autom8.db
        val last = (db.get("engine", "steps.counter") as? Number)?.toFloat()
        db.set("engine", "steps.counter", counter.toDouble())
        val delta = when { last == null -> 0f; counter >= last -> counter - last; else -> counter }      // smaller = the phone restarted
        val key = "steps.${java.time.LocalDate.now()}"
        val total = ((db.get("engine", key) as? Number)?.toInt() ?: 0) + delta.toInt().coerceIn(0, 50_000)
        if (delta > 0) db.set("engine", key, total)
        return total
    }
}
