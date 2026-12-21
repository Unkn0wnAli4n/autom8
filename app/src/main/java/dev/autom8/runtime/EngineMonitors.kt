package dev.autom8.runtime

import dev.autom8.system.BluetoothDevices
import android.Manifest
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import dev.autom8.autom8
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/**
 * Optional monitors run by the engine (RuntimeService). Each one only runs while an enabled automation uses its trigger,
 * and [refresh] (called every minute) starts or stops them as automations change.
 */
class EngineMonitors(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private fun used(vararg t: String) = TriggerOptions.using(context, *t).isNotEmpty()
    private fun granted(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    fun refresh() {
        toggle(used("bluetooth.connected", "bluetooth.disconnected") || PhoneWatch.needsBluetooth(context), ::startBluetooth, ::stopBluetooth, bluetooth != null)
        toggle(used("headphones.connected", "headphones.disconnected"), ::startHeadphones, ::stopHeadphones, audioCallback != null)
        toggle(used("location.enter", "location.exit", "sun.rise", "sun.set"), ::startLocation, ::stopLocation, location != null)
        toggle(used("device.shake", "device.faceDown", "device.faceUp"), ::startSensors, ::stopSensors, sensors != null)
        toggle(used("call.ringing", "call.answered", "call.ended"), ::startCalls, ::stopCalls, calls != null)
        nudgeLocation()
        syncWebhooks()
        runCatching { BridgeMonitors.sync(context) }
    }
    fun stopAll() { runCatching { BridgeMonitors.stop(context) }; stopBluetooth(); stopHeadphones(); stopLocation(); stopSensors(); stopCalls(); webhooks.values.forEach { it.interrupt() }; webhooks.clear() }
    private fun toggle(want: Boolean, start: () -> Unit, stop: () -> Unit, running: Boolean) { if (want && !running) runCatching(start) else if (!want && running) stop() }

    // ------------------------------------------------------------ Bluetooth
    private var bluetooth: BroadcastReceiver? = null
    private fun startBluetooth() {
        if (Build.VERSION.SDK_INT >= 31 && !granted(Manifest.permission.BLUETOOTH_CONNECT)) return
        bluetooth = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val dev = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) else @Suppress("DEPRECATION") i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                val name = runCatching { @Suppress("MissingPermission") (dev?.alias ?: dev?.name) }.getOrNull() ?: dev?.address
                Scheduler.dispatch(c, if (i.action == BluetoothDevice.ACTION_ACL_CONNECTED) "bluetooth.connected" else "bluetooth.disconnected", mapOf("device" to name, "address" to dev?.address, "kind" to BluetoothDevices.kind(dev)))
                if (i.action == BluetoothDevice.ACTION_ACL_DISCONNECTED) runCatching { PhoneWatch.onBluetoothGone(c.applicationContext, name) }
                // The car's Bluetooth: Driving mode while it's connected (when modes are set to switch by themselves).
            }
        }.also { ContextCompat.registerReceiver(context, it, IntentFilter().apply { addAction(BluetoothDevice.ACTION_ACL_CONNECTED); addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED) }, ContextCompat.RECEIVER_EXPORTED) }
    }
    private fun stopBluetooth() { bluetooth?.let { runCatching { context.unregisterReceiver(it) } }; bluetooth = null }

    // ------------------------------------------------------------ Headphones (wired, USB, Bluetooth audio)
    private var audioCallback: AudioDeviceCallback? = null
    private val headphoneTypes = setOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET)
    private fun startHeadphones() {
        var primed = false
        audioCallback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) { if (primed) added.filter { it.isSink && it.type in headphoneTypes }.forEach { Scheduler.dispatch(context, "headphones.connected", mapOf("device" to it.productName?.toString())) }; primed = true }
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) { removed.filter { it.isSink && it.type in headphoneTypes }.forEach { Scheduler.dispatch(context, "headphones.disconnected", mapOf("device" to it.productName?.toString())) } }
        }
        context.getSystemService(AudioManager::class.java).registerAudioDeviceCallback(audioCallback, main)
    }
    private fun stopHeadphones() { audioCallback?.let { context.getSystemService(AudioManager::class.java).unregisterAudioDeviceCallback(it) }; audioCallback = null }

    // ------------------------------------------------------------ Location (places and the sun)
    private var location: LocationListener? = null
    @Volatile private var lastFixAt = 0L
    private fun startLocation() {
        if (!granted(Manifest.permission.ACCESS_FINE_LOCATION) && !granted(Manifest.permission.ACCESS_COARSE_LOCATION)) return
        val lm = context.getSystemService(LocationManager::class.java)
        location = LocationListener { l -> onLocation(l) }
        // Every provider that's on (fused first), plus "passive" so fixes other apps get (Maps, the system) count too.
        val providers = listOf(LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER).filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }.take(2) + LocationManager.PASSIVE_PROVIDER
        var any = false
        providers.forEach { p -> runCatching { @Suppress("MissingPermission") lm.requestLocationUpdates(p, 60_000L, 25f, location!!, Looper.getMainLooper()); any = true } }
        if (!any) { location = null; return }
        Thread { runCatching { TriggerOptions.currentLocation(context, 15_000, 0)?.let { check(it.lat, it.lon, it.accuracy) } } }.start()
    }
    private fun stopLocation() { location?.let { context.getSystemService(LocationManager::class.java).removeUpdates(it) }; location = null }
    /** Android can go quiet while the phone dozes: if nothing came for a few minutes, ask once (called every half minute by refresh). */
    private fun nudgeLocation() {
        if (location == null || System.currentTimeMillis() - lastFixAt < nudgeGap) return
        lastFixAt = System.currentTimeMillis()
        armMotion()
        Thread { runCatching {
            val before = TriggerOptions.lastFix(context)
            // Network and fused are enough to notice the phone has gone somewhere; the satellites aren't woken for a check-up.
            val now = TriggerOptions.currentLocation(context, 15_000, 0, precise = false) ?: return@runCatching
            check(now.lat, now.lon, now.accuracy)
            // Still in the same spot: each check-up waits twice as long as the last (4 minutes up to half an hour). Moving resets it.
            val d = FloatArray(1); if (before != null) Location.distanceBetween(before.lat, before.lon, now.lat, now.lon, d)
            nudgeGap = if (before != null && d[0] < 80f + now.accuracy) (nudgeGap * 2).coerceAtMost(30 * 60_000L) else 4 * 60_000L
        } }.start()
    }
    @Volatile private var nudgeGap = 4 * 60_000L
    private var motionArmed = false
    /** The phone's own "it has started moving" sensor (it sleeps until that happens and costs next to nothing): back to frequent check-ups. */
    private fun armMotion() {
        if (motionArmed) return
        val sm = context.getSystemService(SensorManager::class.java); val s = sm.getDefaultSensor(Sensor.TYPE_SIGNIFICANT_MOTION) ?: return
        motionArmed = runCatching { sm.requestTriggerSensor(object : android.hardware.TriggerEventListener() {
            override fun onTrigger(e: android.hardware.TriggerEvent?) { motionArmed = false; nudgeGap = 4 * 60_000L; if (System.currentTimeMillis() - lastFixAt > 90_000) lastFixAt = 0 }
        }, s) }.getOrDefault(false)
    }
    private fun onLocation(l: Location) {
        nudgeGap = 4 * 60_000L
        context.autom8.db.set("engine", "location", mapOf("lat" to l.latitude, "lon" to l.longitude, "accuracy" to l.accuracy.toDouble(), "time" to l.time))
        check(l.latitude, l.longitude, l.accuracy)
    }
    @Synchronized private fun check(latitude: Double, longitude: Double, accuracy: Float) {
        if (accuracy > 400f) return                       // too rough to say anything about a place
        lastFixAt = System.currentTimeMillis()
        val db = context.autom8.db
        for (a in TriggerOptions.using(context, "location.enter", "location.exit")) {
            val o = TriggerOptions.get(context, a.optionsId)
            // A named place follows the saved place (so saving "Work" again fixes every automation that uses it).
            val named = Places.find(context, o["place"]?.toString())
            val lat = named?.lat ?: (o["lat"] as? Number)?.toDouble() ?: continue; val lon = named?.lon ?: (o["lon"] as? Number)?.toDouble() ?: continue
            val radius = TriggerOptions.num(o, "radius", named?.radius ?: 150.0).coerceAtLeast(50.0)
            val d = FloatArray(1); Location.distanceBetween(latitude, longitude, lat, lon, d)
            // A little hysteresis so GPS jitter at the edge doesn't fire repeatedly.
            val inside = d[0] <= radius + minOf(accuracy, 100f) / 2
            val outside = d[0] > radius + 30 + minOf(accuracy, 100f) / 2
            val key = "inside.${a.optionsId}"; val was = db.get("trigger_state", key) as? Boolean
            val now = if (inside) true else if (outside) false else was ?: false
            if (was != null && now != was) {
                if (now && a.trigger == "location.enter" || !now && a.trigger == "location.exit")
                    TriggerOptions.fire(context, a, a.trigger, mapOf("place" to o["place"], "distance" to d[0].toDouble(), "lat" to latitude, "lon" to longitude))
            }
            db.set("trigger_state", key, now)
        }
        // Coming and going from saved places, whether or not an automation uses them.
        val here = Places.at(context, latitude, longitude)?.name
        val before = db.get("engine", "place.now") as? String
        if (here != before && accuracy <= 120f) {
            db.set("engine", "place.now", here)
        }
    }

    // ------------------------------------------------------------ Motion: shake and face down/up
    private var sensors: SensorEventListener? = null
    private fun startSensors() {
        val sm = context.getSystemService(SensorManager::class.java)
        val acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        var lastShake = 0L; var shakes = 0; var faceDown: Boolean? = null; var faceSince = 0L
        sensors = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val (x, y, z) = Triple(e.values[0], e.values[1], e.values[2])
                val g = sqrt(x * x + y * y + z * z) / SensorManager.GRAVITY_EARTH
                val now = System.currentTimeMillis()
                if (g > 2.6f) { if (now - lastShake < 600) shakes++ else shakes = 1; lastShake = now; if (shakes >= 3) { shakes = 0; Scheduler.dispatch(context, "device.shake", mapOf("force" to g.toDouble()), "shake:${now / 2000}") } }
                val down = z < -8.5f && g in 0.8f..1.2f; val up = z > 8.5f && g in 0.8f..1.2f
                val state = if (down) true else if (up) false else null
                if (state != null && state != faceDown) { if (now - faceSince > 1500) { faceDown = state; Scheduler.dispatch(context, if (state) "device.faceDown" else "device.faceUp", emptyMap(), "face:$state:${now / 3000}") }; } else faceSince = now
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        sm.registerListener(sensors, acc, SensorManager.SENSOR_DELAY_NORMAL)
    }
    private fun stopSensors() { sensors?.let { context.getSystemService(SensorManager::class.java).unregisterListener(it) }; sensors = null }

    // ------------------------------------------------------------ Phone calls
    private var calls: Any? = null
    private fun startCalls() {
        if (!granted(Manifest.permission.READ_PHONE_STATE)) return
        val tm = context.getSystemService(android.telephony.TelephonyManager::class.java)
        var last = android.telephony.TelephonyManager.CALL_STATE_IDLE
        fun on(state: Int) {
            when (state) {
                android.telephony.TelephonyManager.CALL_STATE_RINGING -> Scheduler.dispatch(context, "call.ringing")
                android.telephony.TelephonyManager.CALL_STATE_OFFHOOK -> if (last == android.telephony.TelephonyManager.CALL_STATE_RINGING) Scheduler.dispatch(context, "call.answered")
                android.telephony.TelephonyManager.CALL_STATE_IDLE -> if (last != android.telephony.TelephonyManager.CALL_STATE_IDLE) { val missed = last == android.telephony.TelephonyManager.CALL_STATE_RINGING
                    // Who it was comes from the call log, which Android writes a moment after the call ends.
                    Thread { Thread.sleep(1500); Scheduler.dispatch(context, "call.ended", mapOf("missed" to missed) + lastCall()) }.apply { isDaemon = true }.start() }
            }
            last = state
        }
        if (Build.VERSION.SDK_INT >= 31) {
            val cb = object : android.telephony.TelephonyCallback(), android.telephony.TelephonyCallback.CallStateListener { override fun onCallStateChanged(state: Int) = on(state) }
            tm.registerTelephonyCallback(context.mainExecutor, cb); calls = cb
        }
    }
    /** The latest call log entry (number, name if it's a contact), if Autom8 may read the call log and it's from the last minute. */
    private fun lastCall(): Map<String, Any?> {
        if (!granted(Manifest.permission.READ_CALL_LOG)) return emptyMap()
        return runCatching {
            context.contentResolver.query(android.provider.CallLog.Calls.CONTENT_URI, arrayOf(android.provider.CallLog.Calls.NUMBER, android.provider.CallLog.Calls.CACHED_NAME, android.provider.CallLog.Calls.DATE, android.provider.CallLog.Calls.DURATION), null, null, android.provider.CallLog.Calls.DATE + " DESC")?.use { c ->
                if (!c.moveToFirst() || System.currentTimeMillis() - (c.getLong(2) + c.getLong(3) * 1000) > 60_000) emptyMap()
                else mapOf("number" to c.getString(0).orEmpty(), "name" to c.getString(1).orEmpty(), "seconds" to c.getLong(3))
            }
        }.getOrNull() ?: emptyMap()
    }
    private fun stopCalls() {
        if (Build.VERSION.SDK_INT >= 31) (calls as? android.telephony.TelephonyCallback)?.let { context.getSystemService(android.telephony.TelephonyManager::class.java).unregisterTelephonyCallback(it) }
        calls = null
    }

    // ------------------------------------------------------------ Incoming webhooks (ntfy.sh topics)
    private val webhooks = java.util.concurrent.ConcurrentHashMap<String, Thread>()
    /** One streaming connection per topic used by an enabled "Webhook" automation. Anything POSTed to ntfy.sh/<topic> runs it. */
    private fun syncWebhooks() {
        val wanted = TriggerOptions.using(context, "webhook").mapNotNull { a -> TriggerOptions.text(TriggerOptions.get(context, a.optionsId), "topic").ifEmpty { null } }.toSet()
        webhooks.keys.filter { it !in wanted }.forEach { webhooks.remove(it)?.interrupt() }
        wanted.filter { !webhooks.containsKey(it) }.forEach { topic ->
            webhooks[topic] = Thread {
                val client = OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).build()
                while (!Thread.currentThread().isInterrupted) {
                    runCatching {
                        client.newCall(Request.Builder().url("https://ntfy.sh/$topic/json").build()).execute().use { r ->
                            r.body.source().let { src ->
                                while (!Thread.currentThread().isInterrupted) {
                                    val line = src.readUtf8Line() ?: break
                                    val o = runCatching { JSONObject(line) }.getOrNull() ?: continue
                                    if (o.optString("event") != "message") continue
                                    for (a in TriggerOptions.using(context, "webhook").filter { TriggerOptions.text(TriggerOptions.get(context, it.optionsId), "topic") == topic })
                                        TriggerOptions.fire(context, a, "webhook", mapOf("text" to o.optString("message"), "title" to o.optString("title").ifEmpty { null }, "topic" to topic, "id" to o.optString("id")))
                                }
                            }
                        }
                    }
                    if (!Thread.currentThread().isInterrupted) runCatching { Thread.sleep(15_000) }
                }
            }.apply { name = "webhook-$topic"; isDaemon = true; start() }
        }
    }
}
