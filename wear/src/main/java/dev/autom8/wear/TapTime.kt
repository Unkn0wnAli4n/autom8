package dev.autom8.wear

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import org.json.JSONObject
import java.util.Calendar

/**
 * The time, buzzed on the wrist when the watch is lifted, for when the face is under a sleeve.
 *
 * Both hands are read off the dial the same way: a long buzz is a quarter turn (three hours, or fifteen minutes), a
 * short buzz is one number on (one hour, or five minutes). The hour comes first, then a pause, then the minutes.
 *   3:00 = long · (zero)        7:20 = long long short · long short        11:55 = long long long short short · long long long short short
 * With exact minutes a third group of quick ticks adds the one to four minutes left over. A group that is zero is
 * either skipped or, if asked, marked with one extra-long buzz. Everything here runs on the watch: nothing is sent.
 */
object TapTime {
    class Pattern(val timings: LongArray, val amplitudes: IntArray, val text: String)

    /** The buzzes for a time of day, under the settings the phone sent ([cfg] is the "tapTime" part of the config). */
    fun pattern(hour: Int, minute: Int, cfg: JSONObject): Pattern {
        val precision = cfg.optString("precision", "five")
        var h = hour; var m = minute.coerceIn(0, 59)
        val step = if (precision == "quarter") 15 else if (precision == "exact") 1 else 5
        if (step > 1) { m = if (cfg.optString("round", "nearest") == "down") m / step * step else (m + step / 2) / step * step; if (m == 60) { m = 0; h += 1 } }
        h %= 12; if (h == 0) h = 12
        val short = cfg.optLong("short", 110).coerceIn(30, 600); val long = cfg.optLong("long", 350).coerceIn(short + 40, 1500)
        val gap = cfg.optLong("gap", 170).coerceIn(60, 800); val pause = cfg.optLong("pause", 650).coerceIn(gap + 100, 3000)
        val zero = (long * 5 / 2).coerceAtMost(2000); val tick = (short * 2 / 5).coerceIn(25, 80)
        val strong = (cfg.optInt("strength", 100).coerceIn(10, 100) * 255 / 100).coerceIn(1, 255)
        // Each group is a list of buzz lengths; the letters are how it reads ("L" long, "s" short, "t" tick, "0" zero).
        val groups = ArrayList<Pair<List<Long>, String>>()
        fun dial(n: Int) = List(n / 3) { long } + List(n % 3) { short } to "L".repeat(n / 3) + "s".repeat(n % 3)
        groups += dial(h)
        val fives = m / 5; val ones = m % 5; val markZero = cfg.optBoolean("zero", true)
        // The minutes: nothing at all on the hour unless zero is marked; with ticks to follow, an empty group must be marked or the ticks would read as minutes.
        if (fives > 0) groups += dial(fives) else if (ones > 0 || markZero) groups += listOf(zero) to "0"
        if (ones > 0) groups += List(ones) { tick } to "t".repeat(ones)
        val t = ArrayList<Long>(); val a = ArrayList<Int>()
        t += cfg.optLong("lead", 250).coerceIn(0, 2000); a += 0
        groups.forEachIndexed { g, (buzzes, _) ->
            buzzes.forEachIndexed { i, ms -> t += ms; a += strong; if (i < buzzes.lastIndex) { t += if (ms == tick) (gap * 3 / 4) else gap; a += 0 } }
            if (g < groups.lastIndex) { t += pause; a += 0 }
        }
        return Pattern(t.toLongArray(), a.toIntArray(), groups.joinToString(" | ") { it.second })
    }

    /** Buzzes a time now (the current one unless [hour] is given). Returns how it reads. */
    fun buzz(c: Context, cfg: JSONObject, hour: Int? = null, minute: Int? = null): String {
        val now = Calendar.getInstance()
        val p = pattern(hour ?: now.get(Calendar.HOUR_OF_DAY), minute ?: now.get(Calendar.MINUTE), cfg)
        val v = c.getSystemService(Vibrator::class.java)
        runCatching { v.vibrate(if (v.hasAmplitudeControl()) VibrationEffect.createWaveform(p.timings, p.amplitudes, -1) else VibrationEffect.createWaveform(p.timings, -1)) }
        return p.text
    }

    @Volatile private var lastAt = 0L
    private val thread by lazy { HandlerThread("taptime").apply { start() } }
    private val handler by lazy { Handler(thread.looper) }

    /**
     * The wrist was lifted ([source] says how that was noticed). Buzzes the time unless it did so a moment ago, the
     * wearer is asleep and asked for quiet then, or the face can be seen (when asked to keep to a covered watch).
     */
    fun lifted(c: Context, source: String) {
        val app = c.applicationContext; val cfg = Link.config(app).optJSONObject("tapTime") ?: return
        if (!cfg.optBoolean("on")) return
        val now = System.currentTimeMillis()
        if (now - lastAt < cfg.optLong("every", 8).coerceIn(2, 600) * 1000) return
        val p = app.getSharedPreferences("autom8", Context.MODE_PRIVATE)
        if (cfg.optBoolean("notAsleep", true) && p.getString("activity", "") == "asleep") { note(app, source, null, "asleep"); return }
        lastAt = now
        val wake = app.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "autom8:taptime").apply { acquire(12_000) }
        fun go(lux: Float?) {
            val limit = cfg.optDouble("lux", 3.0).toFloat()
            if (cfg.optBoolean("covered", true) && lux != null && lux > limit) { note(app, source, lux, "in view"); lastAt = 0; runCatching { wake.release() }; return }
            val text = buzz(app, cfg); note(app, source, lux, text)
            handler.postDelayed({ runCatching { wake.release() } }, 9_000)
        }
        if (!cfg.optBoolean("covered", true)) { go(null); return }
        // Is the face under something? The light sensor is asked for a third of a second and the darkest reading counts
        // (a sleeve lets a little through); no answer at all is taken as covered, so a silent sensor never mutes this.
        val sm = app.getSystemService(SensorManager::class.java); val light = sm.getDefaultSensor(Sensor.TYPE_LIGHT)
        if (light == null) { go(null); return }
        var lowest: Float? = null; var done = false
        val l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) { val x = e.values[0]; if (lowest == null || x < lowest!!) lowest = x }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        sm.registerListener(l, light, SensorManager.SENSOR_DELAY_FASTEST, handler)
        handler.postDelayed({ if (!done) { done = true; sm.unregisterListener(l); go(lowest) } }, 350)
    }

    /** What happened at the last lift, kept for the phone to show (so "it didn't buzz" can be explained). */
    private fun note(c: Context, source: String, lux: Float?, result: String) {
        c.getSharedPreferences("autom8", Context.MODE_PRIVATE).edit().putString("lift", JSONObject().put("at", System.currentTimeMillis()).put("by", source).put("lux", lux?.toDouble() ?: JSONObject.NULL).put("result", result).toString()).apply()
    }
    fun last(c: Context): JSONObject? = runCatching { JSONObject(c.getSharedPreferences("autom8", Context.MODE_PRIVATE).getString("lift", null)!!) }.getOrNull()
}
