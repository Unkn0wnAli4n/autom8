package dev.autom8.wear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import androidx.health.services.client.HealthServices
import androidx.health.services.client.PassiveListenerService
import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.PassiveListenerConfig
import org.json.JSONObject
import kotlin.math.sqrt

/**
 * Watches the wrist for the triggers the phone's automations use, and only those: taking the watch off / putting it on,
 * a shake, the watch's battery and charger. It runs (with a small ongoing notification, as Wear OS requires) only while
 * an automation on the phone needs one of them.
 */
class SensorService : Service() {
    private var offbody: SensorEventListener? = null
    private var shake: SensorEventListener? = null
    private var battery: BroadcastReceiver? = null
    private var power: BroadcastReceiver? = null
    private var lift: SensorEventListener? = null
    private var screen: BroadcastReceiver? = null
    private var worn: Boolean? = null
    private fun prefs() = getSharedPreferences("autom8", Context.MODE_PRIVATE)
    private fun event(type: String, data: JSONObject = JSONObject()) { val c = applicationContext; Thread { Link.send(c, "event", data.put("type", type).put("time", System.currentTimeMillis())) }.start() }

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("sensors", "Watching for your automations", NotificationManager.IMPORTANCE_MIN))
        val n = Notification.Builder(this, "sensors").setSmallIcon(R.drawable.ic_autom8).setContentTitle("Autom8").setContentText("Watching the wrist for your automations").setOngoing(true).build()
        runCatching { if (Build.VERSION.SDK_INT >= 34) startForeground(11, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(11, n) }.onFailure { stopSelf(); return START_NOT_STICKY }
        apply(Link.config(this))
        return START_STICKY
    }

    private fun apply(config: JSONObject) {
        val sm = getSystemService(SensorManager::class.java)
        // On / off the wrist.
        val motionWanted = config.optBoolean("shake")
        // The on/off-wrist sensor costs almost nothing and also tells the movement sensor when it can rest.
        val tap = config.optJSONObject("tapTime")?.takeIf { it.optBoolean("on") }
        val wantWrist = config.optBoolean("wrist") || motionWanted || tap != null
        // Plugged in or taken off: nobody is shaking it, so the movement sensor (the costly one) is let go until it's worn again.
        if (power == null) power = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { apply(Link.config(this@SensorService)) } }
            .also { registerReceiver(it, IntentFilter().apply { addAction(Intent.ACTION_POWER_CONNECTED); addAction(Intent.ACTION_POWER_DISCONNECTED) }) }
        val plugged = runCatching { (registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0 }.getOrDefault(false)
        val resting = plugged || worn == false       // only on what the sensor has said since this started, never an old note
        if (wantWrist && offbody == null) sm.getDefaultSensor(Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT, true)?.let { s ->
            offbody = object : SensorEventListener {
                override fun onSensorChanged(e: SensorEvent) {
                    val on = e.values[0] >= 1f; val p = prefs()
                    val known = p.contains("onWrist"); val was = p.getBoolean("onWrist", true)
                    p.edit().putBoolean("onWrist", on).apply()
                    if (known && was != on && Link.config(this@SensorService).optBoolean("wrist")) event(if (on) "onWrist" else "offWrist")
                    if (worn != on) { worn = on; apply(Link.config(this@SensorService)) }
                }
                override fun onAccuracyChanged(s: Sensor?, a: Int) {}
            }.also { sm.registerListener(it, s, SensorManager.SENSOR_DELAY_NORMAL) }
        } else if (!wantWrist) { offbody?.let { sm.unregisterListener(it) }; offbody = null; worn = null }
        // A firm shake of the wrist (three sharp movements within a second or so).
        val wantShake = motionWanted && !resting
        if (wantShake && shake == null) sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { s ->
            var last = 0L; var count = 0; var fired = 0L
            shake = object : SensorEventListener {
                override fun onSensorChanged(e: SensorEvent) {
                    val g = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]) / SensorManager.GRAVITY_EARTH
                    val now = System.currentTimeMillis()
                    if (g > 2.8f) { count = if (now - last < 500) count + 1 else 1; last = now
                        if (count >= 3 && now - fired > 2500) { count = 0; fired = now
                            val cfg = Link.config(this@SensorService)
                            if (cfg.optBoolean("shake")) event("shake", JSONObject().put("force", g.toDouble()))
                        } }
                }
                override fun onAccuracyChanged(s: Sensor?, a: Int) {}
            // 25 readings a second, handed over in small batches: enough to catch a shake at a fraction of the wake-ups.
            }.also { sm.registerListener(it, s, 40_000, 300_000) }
        } else if (!wantShake) { shake?.let { sm.unregisterListener(it) }; shake = null }
        // The wrist lifted to look at the watch (the time is then buzzed, see TapTime). The watch's own wrist-tilt sensor
        // says so and costs next to nothing; a watch without one (or asked to) goes by the screen waking with the face turned up.
        val tilt = sm.getDefaultSensor(WRIST_TILT, true) ?: sm.getDefaultSensor(WRIST_TILT)
        val by = tap?.optString("source", "auto").let { if (it == "sensor" && tilt == null) "auto" else it }
        val wantTilt = tap != null && !resting && tilt != null && by != "screen"
        val wantScreen = tap != null && !resting && (by == "screen" || tilt == null)
        if (wantTilt && lift == null) lift = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) { TapTime.lifted(applicationContext, "sensor") }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }.also { sm.registerListener(it, tilt, SensorManager.SENSOR_DELAY_NORMAL) }
        else if (!wantTilt) { lift?.let { sm.unregisterListener(it) }; lift = null }
        if (wantScreen && screen == null) screen = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { faceUp { up -> if (up) TapTime.lifted(applicationContext, "screen") } }
        }.also { registerReceiver(it, IntentFilter(Intent.ACTION_SCREEN_ON)) }
        else if (!wantScreen) { screen?.let { runCatching { unregisterReceiver(it) } }; screen = null }
        prefs().edit().putString("liftBy", if (wantTilt) "sensor" else if (wantScreen) "screen" else if (tap != null) "resting" else "").apply()
        // The watch's battery and charger.
        if (config.optBoolean("battery") && battery == null) {
            var level = -1; var charging: Boolean? = null
            battery = object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    val l = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1); val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                    if (charging != null && charging != plugged) event(if (plugged) "charging" else "unplugged", JSONObject().put("percent", l))
                    if (level != -1 && l != level) event("battery", JSONObject().put("percent", l).put("charging", plugged))
                    level = l; charging = plugged
                }
            }.also { registerReceiver(it, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }
        } else if (!config.optBoolean("battery")) { battery?.let { runCatching { unregisterReceiver(it) } }; battery = null }
    }

    /** Is the face turned up towards the wearer right now? (A screen that woke for a notification with the arm hanging down isn't a look at the watch.) */
    private fun faceUp(then: (Boolean) -> Unit) {
        val sm = getSystemService(SensorManager::class.java); val s = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return then(true)
        val h = Handler(mainLooper); var done = false
        val l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) { if (done) return; done = true; sm.unregisterListener(this); then(e.values[2] > 4.5f) }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        sm.registerListener(l, s, SensorManager.SENSOR_DELAY_GAME)
        h.postDelayed({ if (!done) { done = true; sm.unregisterListener(l); then(true) } }, 300)
    }

    override fun onDestroy() {
        val sm = getSystemService(SensorManager::class.java)
        lift?.let { sm.unregisterListener(it) }; screen?.let { runCatching { unregisterReceiver(it) } }
        offbody?.let { sm.unregisterListener(it) }; shake?.let { sm.unregisterListener(it) }; battery?.let { runCatching { unregisterReceiver(it) } }; power?.let { runCatching { unregisterReceiver(it) } }
        super.onDestroy()
    }

    companion object {
        /** The wrist-tilt sensor (Sensor.TYPE_WRIST_TILT_GESTURE, not in the public list of names). */
        private const val WRIST_TILT = 26
        /** Starts, updates or stops the service to match what the phone asked for. */
        fun sync(c: Context) {
            val cfg = Link.config(c)
            val need = cfg.optBoolean("wrist") || cfg.optBoolean("shake") || cfg.optBoolean("battery") || cfg.optJSONObject("tapTime")?.optBoolean("on") == true
            runCatching { if (need) c.startForegroundService(Intent(c, SensorService::class.java)) else c.stopService(Intent(c, SensorService::class.java)) }
        }

        /** One heart-rate reading for the phone (watch.heartRate()): listens for up to 30 s, answers with the first steady value. */
        fun measure(c: Context, id: String) {
            val app = c.applicationContext
            val sm = app.getSystemService(SensorManager::class.java)
            val sensor = sm.getDefaultSensor(Sensor.TYPE_HEART_RATE)
            val wake = app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "autom8:hr").apply { acquire(35_000) }
            val thread = HandlerThread("hr").apply { start() }; val handler = Handler(thread.looper)
            var done = false
            fun finish(bpm: Int?, why: String? = null) {
                if (done) return; done = true
                Thread { Link.send(app, "measured", JSONObject().put("id", id).put("bpm", bpm ?: JSONObject.NULL).put("error", why ?: JSONObject.NULL)) ; runCatching { wake.release() }; thread.quitSafely() }.start()
            }
            if (sensor == null) { finish(null, "This watch has no heart-rate sensor"); return }
            val granted = listOf("android.permission.health.READ_HEART_RATE", android.Manifest.permission.BODY_SENSORS).any { app.checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED }
            if (!granted) { finish(null, "Open Autom8 on the watch and allow it to read your heart rate"); return }
            val l = object : SensorEventListener {
                override fun onSensorChanged(e: SensorEvent) {
                    val bpm = e.values[0].toInt()
                    if (bpm in 30..230 && e.accuracy >= SensorManager.SENSOR_STATUS_ACCURACY_LOW) {
                        app.getSharedPreferences("autom8", Context.MODE_PRIVATE).edit().putInt("hr", bpm).putLong("hrAt", System.currentTimeMillis()).apply()
                        sm.unregisterListener(this); finish(bpm)
                    }
                }
                override fun onAccuracyChanged(s: Sensor?, a: Int) {}
            }
            sm.registerListener(l, sensor, SensorManager.SENSOR_DELAY_NORMAL, handler)
            handler.postDelayed({ sm.unregisterListener(l); finish(null, "No reading: is the watch snug on the wrist?") }, 30_000)
        }
    }
}

/**
 * Heart rate and steps through Wear's own background health service: the system hands readings over every few minutes
 * without this app having to stay awake. Only asked for while an automation on the phone uses them as a trigger.
 */
class PassiveService : PassiveListenerService() {
    private fun prefs() = getSharedPreferences("autom8", Context.MODE_PRIVATE)
    override fun onNewDataPointsReceived(dataPoints: DataPointContainer) {
        val p = prefs(); val now = System.currentTimeMillis(); val cfg = Link.config(this); val c = applicationContext
        val bpm = runCatching { dataPoints.getData(DataType.HEART_RATE_BPM).lastOrNull()?.value?.toInt()?.takeIf { it in 30..230 } }.getOrNull()
        bpm?.let {
            p.edit().putInt("hr", it).putLong("hrAt", now).apply()
            if (cfg.optBoolean("heartRate") && now - p.getLong("hrSent", 0) > 45_000) { p.edit().putLong("hrSent", now).apply(); Thread { Link.send(c, "event", JSONObject().put("type", "heartRate").put("bpm", it).put("time", now)) }.start() }
        }
        val steps = runCatching { dataPoints.getData(DataType.STEPS_DAILY).lastOrNull()?.value?.toInt() }.getOrNull()
        steps?.let { s ->
            val sent = p.getInt("stepsSent", -1000); p.edit().putInt("steps", s).apply()
            if (cfg.optBoolean("steps") && (s < sent || s - sent >= 100)) { p.edit().putInt("stepsSent", s).apply(); Thread { Link.send(c, "event", JSONObject().put("type", "steps").put("steps", s).put("time", now)) }.start() }
        }
    }
    companion object {
        fun sync(c: Context) {
            val cfg = Link.config(c)
            val client = runCatching { HealthServices.getClient(c).passiveMonitoringClient }.getOrNull() ?: return
            fun granted(vararg perms: String) = perms.any { c.checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED }
            val types = buildSet<DataType<*, *>> {
                if (cfg.optBoolean("heartRate") && granted("android.permission.health.READ_HEART_RATE", android.Manifest.permission.BODY_SENSORS)) add(DataType.HEART_RATE_BPM)
                if (cfg.optBoolean("steps") && granted(android.Manifest.permission.ACTIVITY_RECOGNITION)) add(DataType.STEPS_DAILY)
            }
            runCatching {
                if (types.isEmpty()) client.clearPassiveListenerServiceAsync()
                else client.setPassiveListenerServiceAsync(PassiveService::class.java, PassiveListenerConfig.builder().setDataTypes(types).build())
            }.onFailure { android.util.Log.w("Autom8Watch", "passive: ${it.message}") }
        }
    }
}
