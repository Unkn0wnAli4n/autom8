package dev.autom8.system

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The phone's built-in sensors for Lua: read one value, sample for a while, or wait for a reading to cross a line. */
object Sensors {
    val Types = linkedMapOf(
        "accelerometer" to Sensor.TYPE_ACCELEROMETER, "gyroscope" to Sensor.TYPE_GYROSCOPE, "gravity" to Sensor.TYPE_GRAVITY,
        "linear" to Sensor.TYPE_LINEAR_ACCELERATION, "rotation" to Sensor.TYPE_GAME_ROTATION_VECTOR, "magnetometer" to Sensor.TYPE_MAGNETIC_FIELD,
        "light" to Sensor.TYPE_LIGHT, "proximity" to Sensor.TYPE_PROXIMITY, "pressure" to Sensor.TYPE_PRESSURE, "temperature" to Sensor.TYPE_AMBIENT_TEMPERATURE,
        "humidity" to Sensor.TYPE_RELATIVE_HUMIDITY, "steps" to Sensor.TYPE_STEP_COUNTER,
    )
    private fun type(name: String) = Types[name.lowercase()] ?: error("Unknown sensor “$name”. Try: ${Types.keys.joinToString()}")

    /** What the phone has: {name, available, vendor, range}. */
    fun list(context: Context): List<Map<String, Any?>> {
        val sm = context.getSystemService(SensorManager::class.java)
        return Types.map { (n, t) -> val s = sm.getDefaultSensor(t); mapOf("name" to n, "available" to (s != null), "vendor" to s?.vendor, "model" to s?.name, "range" to s?.maximumRange?.toDouble()) }
    }

    /** One reading as a table: x, y, z (motion sensors), value (light, proximity, pressure…), plus pitch / roll / azimuth for rotation. */
    fun describe(type: Int, v: FloatArray): Map<String, Any?> = when (type) {
        Sensor.TYPE_GAME_ROTATION_VECTOR -> { val m = FloatArray(9); val o = FloatArray(3); SensorManager.getRotationMatrixFromVector(m, v); SensorManager.getOrientation(m, o)
            mapOf("azimuth" to Math.toDegrees(o[0].toDouble()), "pitch" to Math.toDegrees(o[1].toDouble()), "roll" to Math.toDegrees(o[2].toDouble())) }
        Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GYROSCOPE, Sensor.TYPE_GRAVITY, Sensor.TYPE_LINEAR_ACCELERATION, Sensor.TYPE_MAGNETIC_FIELD ->
            mapOf("x" to v[0].toDouble(), "y" to v[1].toDouble(), "z" to v[2].toDouble(), "magnitude" to Math.sqrt((v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).toDouble()))
        else -> mapOf("value" to v[0].toDouble())
    }

    /** Readings for [seconds] (at most [max]), each with t = ms since the start. */
    fun sample(context: Context, name: String, seconds: Double, max: Int = 600, cancelled: () -> Unit = {}): List<Map<String, Any?>> {
        val sm = context.getSystemService(SensorManager::class.java)
        val t = type(name); val sensor = sm.getDefaultSensor(t) ?: error("This phone has no $name sensor")
        val out = java.util.Collections.synchronizedList(ArrayList<Map<String, Any?>>()); val start = System.currentTimeMillis()
        val l = object : SensorEventListener {
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
            override fun onSensorChanged(e: SensorEvent) { if (out.size < max) out += describe(t, e.values) + ("t" to System.currentTimeMillis() - start) }
        }
        sm.registerListener(l, sensor, SensorManager.SENSOR_DELAY_GAME)
        try {
            val until = start + (seconds.coerceIn(0.05, 60.0) * 1000).toLong()
            while (System.currentTimeMillis() < until && out.size < max) { cancelled(); Thread.sleep(20) }
        } finally { sm.unregisterListener(l) }
        return out.toList()
    }

    /** The first reading (waits up to 2 s; slow sensors like steps only report on change). */
    fun read(context: Context, name: String): Map<String, Any?>? {
        val sm = context.getSystemService(SensorManager::class.java)
        val t = type(name); val sensor = sm.getDefaultSensor(t) ?: error("This phone has no $name sensor")
        var got: Map<String, Any?>? = null; val latch = CountDownLatch(1)
        val l = object : SensorEventListener {
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
            override fun onSensorChanged(e: SensorEvent) { if (got == null) { got = describe(t, e.values); latch.countDown() } }
        }
        sm.registerListener(l, sensor, SensorManager.SENSOR_DELAY_UI)
        try { latch.await(2, TimeUnit.SECONDS) } finally { sm.unregisterListener(l) }
        return got
    }

    /** Waits until [field] of the sensor goes above / below a value; returns the reading, or null after [seconds]. */
    fun waitFor(context: Context, name: String, field: String, above: Double?, below: Double?, seconds: Double, cancelled: () -> Unit): Map<String, Any?>? {
        require(above != null || below != null) { "Give above = … or below = …" }
        val sm = context.getSystemService(SensorManager::class.java)
        val t = type(name); val sensor = sm.getDefaultSensor(t) ?: error("This phone has no $name sensor")
        val box = java.util.concurrent.atomic.AtomicReference<Map<String, Any?>?>(null)
        val l = object : SensorEventListener {
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
            override fun onSensorChanged(e: SensorEvent) {
                val d = describe(t, e.values); val v = (d[field] as? Number)?.toDouble() ?: return
                if (box.get() == null && ((above != null && v > above) || (below != null && v < below))) box.compareAndSet(null, d)
            }
        }
        sm.registerListener(l, sensor, SensorManager.SENSOR_DELAY_GAME)
        try {
            val until = System.currentTimeMillis() + (seconds.coerceIn(0.1, 3600.0) * 1000).toLong()
            while (box.get() == null && System.currentTimeMillis() < until) { cancelled(); Thread.sleep(25) }
        } finally { sm.unregisterListener(l) }
        return box.get()
    }
}
