package dev.autom8.wear

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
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
    /** [kinds] says what each step is: 0 silence, 1 a 0 (or a short buzz), 2 a 1 (or a long buzz). */
    class Pattern(val timings: LongArray, val amplitudes: IntArray, val text: String, val kinds: IntArray = IntArray(timings.size) { if (amplitudes[it] > 0) 2 else 0 })

    /** The buzzes for a time of day, under the settings the phone sent ([cfg] is the "tapTime" part of the config). */
    fun pattern(hour: Int, minute: Int, cfg: JSONObject): Pattern {
        if (cfg.optString("code") == "binary") return binary(hour, minute, cfg)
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
        return Pattern(t.toLongArray(), a.toIntArray(), groups.joinToString(" | ") { it.second }, IntArray(t.size) { i -> if (a[i] == 0) 0 else if (t[i] >= long) 2 else 1 })
    }

    /**
     * The same time as a binary clock: every place is one buzz, a short soft one for 0 and a longer, harder one for 1,
     * and the wait after a 1 is longer than after a 0, so the two differ in three ways at once. Hours are four places
     * (8 4 2 1; five with a 24-hour clock), then a pause, then the minutes: six places (32 16 8 4 2 1) when exact, four
     * when counted in fives, two in quarters. The number of buzzes never changes, so a place is known by counting.
     *   7:20 exact = 0111 | 01 0100        7:20 in fives = 0111 | 0100
     */
    private fun binary(hour: Int, minute: Int, cfg: JSONObject): Pattern {
        var h = hour; var m = minute.coerceIn(0, 59)
        val step = when (cfg.optString("precision", "exact")) { "quarter" -> 15; "five" -> 5; else -> 1 }
        if (step > 1) { m = if (cfg.optString("round", "nearest") == "down") m / step * step else (m + step / 2) / step * step; if (m == 60) { m = 0; h += 1 } }
        val day = cfg.optBoolean("day24")
        h = if (day) h % 24 else (h % 12).let { if (it == 0) 12 else it }
        val zeroMs = cfg.optLong("zeroMs", 60).coerceIn(20, 400); val oneMs = cfg.optLong("oneMs", 240).coerceIn(zeroMs + 30, 1200)
        val zeroGap = cfg.optLong("zeroGap", 130).coerceIn(40, 1000); val oneGap = cfg.optLong("oneGap", 260).coerceIn(40, 1500)
        val pause = cfg.optLong("pause", 700).coerceIn(maxOf(zeroGap, oneGap) + 100, 3000)
        val inner = (pause / 2).coerceAtLeast(maxOf(zeroGap, oneGap) + 60)
        val strong = (cfg.optInt("strength", 100).coerceIn(10, 100) * 255 / 100).coerceIn(1, 255)
        val soft = (strong * cfg.optInt("zeroStrength", 45).coerceIn(10, 100) / 100).coerceIn(1, 255)
        val low = cfg.optString("order", "high") == "low"
        fun places(n: Int, width: Int) = (width - 1 downTo 0).map { (n shr it) and 1 }.let { if (low) it.reversed() else it }
        // Chunks of places, each with the silence that follows it (0 after the last).
        val chunks = ArrayList<Pair<List<Int>, Long>>()
        chunks += places(h, if (day) 5 else 4) to pause
        val minutes = places(m / step, when (step) { 15 -> 2; 5 -> 4; else -> 6 })
        if (minutes.size == 6 && cfg.optBoolean("split", true)) { val cut = if (low) 4 else 2; chunks += minutes.take(cut) to inner; chunks += minutes.drop(cut) to 0L }
        else chunks += minutes to 0L
        val t = ArrayList<Long>(); val a = ArrayList<Int>(); val k = ArrayList<Int>()
        t += cfg.optLong("lead", 250).coerceIn(0, 2000); a += 0; k += 0
        chunks.forEach { (bits, after) ->
            bits.forEachIndexed { i, b -> t += if (b == 1) oneMs else zeroMs; a += if (b == 1) strong else soft; k += b + 1; if (i < bits.lastIndex) { t += if (b == 1) oneGap else zeroGap; a += 0; k += 0 } }
            if (after > 0) { t += after; a += 0; k += 0 }
        }
        val text = StringBuilder(); chunks.forEach { (bits, after) -> text.append(bits.joinToString("")); if (after == pause) text.append(" | ") else if (after > 0) text.append(' ') }
        return Pattern(t.toLongArray(), a.toIntArray(), text.toString(), k.toIntArray())
    }

    /** Buzzes a time now (the current one unless [hour] is given), with its sound if asked. Returns how it reads. */
    fun buzz(c: Context, cfg: JSONObject, hour: Int? = null, minute: Int? = null): String = play(c, cfg, hour, minute).text

    private fun play(c: Context, cfg: JSONObject, hour: Int? = null, minute: Int? = null): Pattern {
        val now = Calendar.getInstance()
        val p = pattern(hour ?: now.get(Calendar.HOUR_OF_DAY), minute ?: now.get(Calendar.MINUTE), cfg)
        stop(c)
        if (cfg.optBoolean("sound")) runCatching { sound(p, cfg.optInt("soundVolume", 60).coerceIn(5, 100)) }
        val v = c.getSystemService(Vibrator::class.java)
        runCatching { v.vibrate(if (v.hasAmplitudeControl()) VibrationEffect.createWaveform(p.timings, p.amplitudes, -1) else VibrationEffect.createWaveform(p.timings, -1)) }
        return p
    }

    // ------------------------------------------------------------ The sound: one tone per place, as long as its buzz

    @Volatile private var track: AudioTrack? = null
    private const val RATE = 22_050

    /**
     * The whole pattern as one sound, laid out on the same timings as the buzzes: a lower, softer tone for a 0 and a
     * higher, fuller one for a 1, each exactly as long as its buzz, silence in between. Faded in and out over a few
     * milliseconds so the tones don't click.
     */
    private fun sound(p: Pattern, volume: Int) {
        val total = p.timings.sum(); if (total <= 0) return
        val pcm = ShortArray((total * RATE / 1000).toInt() + 1)
        var at = 0
        p.timings.forEachIndexed { i, ms ->
            val n = (ms * RATE / 1000).toInt()
            val kind = p.kinds.getOrElse(i) { 0 }
            if (kind > 0) {
                val hz = if (kind == 2) 1046.5 else 659.3          // C6 for a 1, E5 for a 0
                val peak = 32767 * volume / 100.0 * (if (kind == 2) 1.0 else 0.7)
                val fade = minOf(RATE * 4 / 1000, n / 3)
                for (j in 0 until n) {
                    if (at + j >= pcm.size) break
                    val env = when { j < fade -> j.toDouble() / fade; j >= n - fade -> (n - j).toDouble() / fade; else -> 1.0 }
                    pcm[at + j] = (Math.sin(2 * Math.PI * hz * j / RATE) * peak * env).toInt().toShort()
                }
            }
            at += n
        }
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size * 2).build()
        t.write(pcm, 0, pcm.size); t.play(); track = t
        handler.postDelayed({ if (track === t) { track = null; runCatching { t.release() } } }, total + 500)
    }

    /** Stops the buzzing and its sound at once. */
    fun stop(c: Context) {
        runCatching { c.getSystemService(Vibrator::class.java).cancel() }
        track?.let { t -> track = null; runCatching { t.stop(); t.release() } }
        lowered?.let { (sm, l) -> lowered = null; runCatching { sm.unregisterListener(l) } }
    }

    // ------------------------------------------------------------ Lowering the wrist stops it

    @Volatile private var lowered: Pair<SensorManager, SensorEventListener>? = null

    /**
     * While a lift's buzzing lasts, watches which way the face points. Held up to be read, the face points mostly at the
     * sky; with the arm lowered it turns to the side or down. Once it has been turned away for a fifth of a second, the
     * buzzing and the sound stop.
     */
    private fun stopWhenLowered(c: Context, lasts: Long) {
        val sm = c.getSystemService(SensorManager::class.java)
        val sensor = sm.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        val started = System.currentTimeMillis(); var awaySince = 0L; var z = 9.8f; var g = 9.8f
        val l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                // Smoothed, so a shake or a tap on the wrist isn't taken for a lowered arm.
                z += (e.values[2] - z) * 0.3f
                val m = Math.sqrt((e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2]).toDouble()).toFloat()
                g += (m - g) * 0.3f
                val now = System.currentTimeMillis()
                if (now - started < 250) return
                val up = if (g > 1f) z / g else 1f
                if (up < 0.35f) { if (awaySince == 0L) awaySince = now else if (now - awaySince >= 200) { note(c, "lowered", null, "stopped: wrist lowered"); stop(c) } }
                else awaySince = 0L
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        lowered = sm to l
        sm.registerListener(l, sensor, SensorManager.SENSOR_DELAY_GAME, handler)
        handler.postDelayed({ if (lowered?.second === l) { lowered = null; runCatching { sm.unregisterListener(l) } } }, lasts + 200)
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
            val p = play(app, cfg); note(app, source, lux, p.text)
            if (cfg.optBoolean("cancelOnLower", true)) stopWhenLowered(app, p.timings.sum())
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
