package dev.autom8.wear

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.VibrationEffect
import android.os.Vibrator
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.DataMap
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

/**
 * A general player for buzzes and sounds. What it plays is decided entirely by whoever asks (an add-on on the phone),
 * so a new rhythm, code or sound never needs a new watch app.
 *
 * What to play is a score: a line of symbols, one step each, and a table saying what each symbol is.
 *   code    "0a1b1b1|0a1 0a1b0a0"
 *   symbols {"0": {"ms": 60, "buzz": 45, "sound": {…}}, "a": {"ms": 130}, "|": {"ms": 700, "text": " | "}, …}
 * A symbol's ms is how long the step lasts; buzz is how hard it buzzes, 0 to 100 (0 or missing: still); sound is what
 * it sounds like for that long (missing: silent); text is how it reads in a note of what was played (default: itself;
 * "" for a gap). Symbols not in the table are skipped.
 *
 * A sound is a tone made here or a clip (a sound file the phone sent across):
 *   {"hz": 900, "to": 720}                      a tone gliding from one pitch to another (to: default hz)
 *   "wave": "sine" | "triangle" | "square" | "saw" | "noise"
 *   "harmonics": [1, 0, 0.35, 0, 0.2]           overtones by strength, instead of a named wave
 *   "volume": 0.8                               0 to 1
 *   "attack": 4, "release": 4                   fade in and out, in ms
 *   "decay": 40                                 dies away, halving every 40 ms, like a pluck (0: holds)
 *   "delay": 20                                 starts this many ms into the step
 *   "layers": [sound, sound]                    several at once, mixed
 *   {"clip": "<sha-256>", "fit": "cut" | "loop" | "whole" | "stretch", "rate": 1.0, "volume": 1}
 *       cut: plays from the start and stops with the step; loop: repeats to fill it; whole: plays to its end even past
 *       the step; stretch: sped up or slowed to fit exactly. rate plays it faster or slower (and higher or lower).
 */
object Sound {
    const val RATE = 44_100
    /** The highest version of the score format this watch understands; the phone sees it in the watch's status. */
    const val VERSION = 1
    private const val MAX_STEPS = 600
    private const val MAX_MS = 60_000L

    class Score(val timings: LongArray, val amplitudes: IntArray, val sounds: List<JSONObject?>, val text: String) {
        val length get() = timings.sum()
    }

    /** Reads a score. [strength] (0 to 100) scales every buzz, so one setting can soften the lot. */
    fun score(code: String, symbols: JSONObject, strength: Int = 100): Score {
        val t = ArrayList<Long>(); val a = ArrayList<Int>(); val s = ArrayList<JSONObject?>(); val text = StringBuilder()
        var total = 0L
        for (ch in code) {
            val sym = symbols.optJSONObject(ch.toString()) ?: continue
            val ms = sym.optLong("ms", 0).coerceIn(0, 10_000); if (ms == 0L) continue
            if (t.size >= MAX_STEPS || total + ms > MAX_MS) break
            val buzz = sym.optDouble("buzz", 0.0).coerceIn(0.0, 100.0) * strength.coerceIn(0, 100) / 100
            t += ms; a += if (buzz <= 0) 0 else (buzz * 255 / 100).toInt().coerceIn(1, 255); s += sym.optJSONObject("sound"); total += ms
            text.append(if (sym.has("text")) sym.optString("text") else if (buzz > 0 || sym.has("sound")) ch.toString() else "")
        }
        return Score(t.toLongArray(), a.toIntArray(), s, text.toString())
    }

    // ------------------------------------------------------------ Playing

    @Volatile private var track: AudioTrack? = null
    @Volatile private var lowered: Pair<SensorManager, SensorEventListener>? = null
    private val thread by lazy { HandlerThread("sound").apply { start() } }
    val handler by lazy { Handler(thread.looper) }

    /**
     * Buzzes and sounds a score together, from the same timings. [volume] (0 to 100) scales the sound; [stopWhenLowered]
     * stops both as soon as the wrist is lowered; [onLowered] is told when that happens.
     */
    fun perform(c: Context, score: Score, volume: Int = 60, sound: Boolean = true, stopWhenLowered: Boolean = false, onLowered: (() -> Unit)? = null) {
        // On a thread of its own: making the sound can mean reading or fetching a sound file, never done on the main thread.
        handler.post { performNow(c, score, volume, sound, stopWhenLowered, onLowered) }
    }

    private fun performNow(c: Context, score: Score, volume: Int, sound: Boolean, stopWhenLowered: Boolean, onLowered: (() -> Unit)?) {
        stop(c)
        if (sound && volume > 0 && score.sounds.any { it != null }) runCatching { play(c, score, volume) }
        buzz(c, score)
        if (stopWhenLowered) watchLowering(c, score.length, onLowered)
    }

    /** Stops whatever is buzzing or sounding at once. */
    fun stop(c: Context) {
        runCatching { c.getSystemService(Vibrator::class.java).cancel() }
        track?.let { t -> track = null; runCatching { t.stop(); t.release() } }
        lowered?.let { (sm, l) -> lowered = null; runCatching { sm.unregisterListener(l) } }
    }

    private fun buzz(c: Context, score: Score) {
        if (score.amplitudes.none { it > 0 }) return
        val v = c.getSystemService(Vibrator::class.java)
        runCatching {
            if (v.hasAmplitudeControl()) v.vibrate(VibrationEffect.createWaveform(score.timings, score.amplitudes, -1))
            else {
                // Without strengths a waveform is off, on, off, on…: steps that are both on (or both off) are joined.
                val alt = ArrayList<Long>(); var on = false
                score.timings.forEachIndexed { i, ms -> val now = score.amplitudes[i] > 0
                    if (alt.isEmpty() && now) alt += 0L
                    if (alt.isNotEmpty() && now == on) alt[alt.lastIndex] = alt.last() + ms else { alt += ms; on = now } }
                v.vibrate(VibrationEffect.createWaveform(alt.toLongArray(), -1))
            }
        }
    }

    private fun play(c: Context, score: Score, volume: Int) {
        val total = score.length; if (total <= 0) return
        val mix = FloatArray(((total + 3_000) * RATE / 1000).toInt())          // room for a clip played whole past the end
        var at = 0; var end = 0
        score.timings.forEachIndexed { i, ms ->
            val n = (ms * RATE / 1000).toInt()
            score.sounds[i]?.let { end = maxOf(end, render(c, it, n, mix, at, 1f)) }
            at += n
        }
        end = maxOf(end, at).coerceAtMost(mix.size)
        val gain = 32767f * volume.coerceIn(0, 100) / 100f
        val pcm = ShortArray(end) { (mix[it].coerceIn(-1f, 1f) * gain).toInt().toShort() }
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size * 2).build()
        t.write(pcm, 0, pcm.size); t.play(); track = t
        handler.postDelayed({ if (track === t) { track = null; runCatching { t.release() } } }, end * 1000L / RATE + 500)
    }

    /** Adds one sound, [n] samples long, into [out] from [at]. Returns where it ends. */
    private fun render(c: Context, s: JSONObject, n: Int, out: FloatArray, at: Int, gain: Float, depth: Int = 0): Int {
        val start = at + (s.optDouble("delay", 0.0).coerceIn(0.0, 10_000.0) * RATE / 1000).toInt()
        val volume = s.optDouble("volume", 1.0).coerceIn(0.0, 1.0).toFloat() * gain
        val length = (n - (start - at)).coerceAtLeast(0)
        s.optJSONArray("layers")?.let { layers ->
            var end = start
            if (depth < 3) for (k in 0 until minOf(layers.length(), 8)) layers.optJSONObject(k)?.let { end = maxOf(end, render(c, it, length, out, start, volume, depth + 1)) }
            return end
        }
        if (s.has("clip")) return clip(c, s, length, out, start, volume)
        return tone(s, length, out, start, volume)
    }

    private fun tone(s: JSONObject, n: Int, out: FloatArray, at: Int, volume: Float): Int {
        if (n <= 0) return at
        val from = s.optDouble("hz", 880.0).coerceIn(20.0, 16_000.0); val to = s.optDouble("to", from).coerceIn(20.0, 16_000.0)
        val wave = s.optString("wave", "sine")
        val harmonics = s.optJSONArray("harmonics")?.let { h -> DoubleArray(minOf(h.length(), 16)) { h.optDouble(it, 0.0).coerceIn(0.0, 1.0) } }
        val top = maxOf(from, to); val nyquist = RATE / 2.2
        // Overtones above what the sample rate can carry would fold back as noise: they are left out.
        val parts = harmonics ?: when (wave) {
            "square" -> DoubleArray(15) { k -> if (k % 2 == 0) 1.0 / (k + 1) else 0.0 }
            "saw" -> DoubleArray(15) { k -> 1.0 / (k + 1) }
            "triangle" -> DoubleArray(15) { k -> if (k % 2 == 0) (if ((k / 2) % 2 == 0) 1.0 else -1.0) / ((k + 1) * (k + 1)) else 0.0 }
            else -> doubleArrayOf(1.0)
        }
        val usable = parts.indices.filter { top * (it + 1) < nyquist }
        val norm = usable.sumOf { Math.abs(parts[it]) }.takeIf { it > 0 } ?: 1.0
        val attack = (s.optDouble("attack", 4.0).coerceIn(0.0, 5_000.0) * RATE / 1000).toInt().coerceIn(0, n / 2)
        val release = (s.optDouble("release", 4.0).coerceIn(0.0, 5_000.0) * RATE / 1000).toInt().coerceIn(0, n / 2)
        val decay = s.optDouble("decay", 0.0).coerceIn(0.0, 60_000.0)
        val halfLife = if (decay > 0) decay * RATE / 1000 else 0.0
        var phase = 0.0; var seed = 0x2545F491
        for (j in 0 until n) {
            val i = at + j; if (i >= out.size) break
            phase += 2 * Math.PI * (from + (to - from) * j / n) / RATE
            val w = if (wave == "noise" && harmonics == null) { seed = seed xor (seed shl 13); seed = seed xor (seed ushr 17); seed = seed xor (seed shl 5); (seed % 10_000) / 10_000.0 }
                else usable.sumOf { k -> parts[k] * Math.sin((k + 1) * phase) } / norm
            var env = 1.0
            if (j < attack) env *= j.toDouble() / attack
            if (j >= n - release) env *= (n - j).toDouble() / release.coerceAtLeast(1)
            if (halfLife > 0) env *= Math.pow(0.5, j / halfLife)
            out[i] += (w * env * volume).toFloat()
        }
        return at + n
    }

    private fun clip(c: Context, s: JSONObject, n: Int, out: FloatArray, at: Int, volume: Float): Int {
        val pcm = Clips.pcm(c, s.optString("clip")) ?: return at
        if (pcm.isEmpty()) return at
        val fit = s.optString("fit", "cut")
        val rate = if (fit == "stretch" && n > 0) pcm.size.toDouble() / n else s.optDouble("rate", 1.0).coerceIn(0.25, 4.0)
        val length = when (fit) { "whole" -> (pcm.size / rate).toInt(); else -> n }
        val fade = minOf(RATE * 4 / 1000, length / 3)
        for (j in 0 until length) {
            val i = at + j; if (i >= out.size) break
            var p = j * rate
            if (p >= pcm.size) { if (fit == "loop") p %= pcm.size else break }
            val k = p.toInt(); val f = (p - k).toFloat()
            val v = pcm[k] * (1 - f) + pcm[minOf(k + 1, pcm.size - 1)] * f
            val env = if (fit != "whole" && j >= length - fade) (length - j).toFloat() / fade.coerceAtLeast(1) else 1f
            out[i] += v * env * volume
        }
        return minOf(at + length, out.size)
    }

    // ------------------------------------------------------------ Lowering the wrist

    /**
     * For as long as a score lasts, watches which way the face points. Held up to be read it points mostly at the sky;
     * with the arm lowered it turns to the side or down. Turned away for a fifth of a second, everything stops.
     */
    private fun watchLowering(c: Context, lasts: Long, onLowered: (() -> Unit)?) {
        val sm = c.getSystemService(SensorManager::class.java)
        // The accelerometer itself: it answers at once, where a gravity sensor worked out from several can lag by seconds.
        val sensor = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: sm.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: return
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
                if (up < 0.35f) { if (awaySince == 0L) awaySince = now else if (now - awaySince >= 200) { stop(c); onLowered?.invoke() } }
                else awaySince = 0L
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        lowered = sm to l
        sm.registerListener(l, sensor, SensorManager.SENSOR_DELAY_GAME, handler)
        handler.postDelayed({ if (lowered?.second === l) { lowered = null; runCatching { sm.unregisterListener(l) } } }, lasts + 200)
    }

    // ------------------------------------------------------------ Clips: sound files sent from the phone

    /**
     * Sound files the phone sent, kept by their SHA-256 so each crosses only once. They arrive as assets of the "/a8/sounds"
     * data item; one asked for before it has been saved here is fetched from that item there and then.
     */
    object Clips {
        private val decoded = object : LinkedHashMap<String, FloatArray>(8, 0.75f, true) {
            override fun removeEldestEntry(e: MutableMap.MutableEntry<String, FloatArray>?) = size > 6
        }
        private val missing = HashMap<String, Long>()
        private fun dir(c: Context) = File(c.filesDir, "sounds").apply { mkdirs() }
        private fun safe(hash: String) = hash.lowercase().filter { it in "0123456789abcdef" }.take(64)

        /** The phone's list of clips changed: saves new ones and forgets ones no longer listed. */
        fun sync(c: Context, map: DataMap) {
            val keep = map.keySet().filter { it.startsWith("c_") }.map { safe(it.removePrefix("c_")) }.toSet()
            dir(c).listFiles()?.forEach { if (it.name !in keep) it.delete() }
            for (h in keep) if (!File(dir(c), h).isFile) map.getAsset("c_$h")?.let { save(c, h, it) }
        }

        private fun save(c: Context, hash: String, asset: com.google.android.gms.wearable.Asset) = runCatching {
            val input = Tasks.await(Wearable.getDataClient(c).getFdForAsset(asset), 20, TimeUnit.SECONDS).inputStream
            val part = File(dir(c), "$hash.part"); input.use { i -> part.outputStream().use { i.copyTo(it) } }
            part.renameTo(File(dir(c), hash))
        }

        private fun fetch(c: Context, hash: String) = runCatching {
            val items = Tasks.await(Wearable.getDataClient(c).getDataItems(Uri.parse("wear://*/a8/sounds")), 10, TimeUnit.SECONDS)
            try { for (item in items) DataMapItem.fromDataItem(item).dataMap.getAsset("c_$hash")?.let { save(c, hash, it) } } finally { items.release() }
        }

        /** A clip as mono samples at [RATE], or null when it isn't here and can't be fetched. */
        fun pcm(c: Context, hash: String): FloatArray? {
            val h = safe(hash); if (h.length != 64) return null
            synchronized(decoded) { decoded[h]?.let { return it } }
            val f = File(dir(c), h)
            if (!f.isFile && System.currentTimeMillis() - (missing[h] ?: 0L) > 60_000) fetch(c, h)
            if (!f.isFile) { if (System.currentTimeMillis() - (missing[h] ?: 0L) > 60_000) { missing[h] = System.currentTimeMillis(); android.util.Log.w("autom8", "Sound file $h isn't on the watch") }; return null }
            val pcm = runCatching { decode(f) }.onFailure { android.util.Log.w("autom8", "Can't read sound file $h: $it") }.getOrNull() ?: return null
            android.util.Log.i("autom8", "Sound file $h read: ${pcm.size} samples")
            synchronized(decoded) { decoded[h] = pcm }
            return pcm
        }

        /** Any sound file Android can read, as mono samples at [RATE] (at most 30 seconds). */
        private fun decode(f: File): FloatArray {
            val ex = MediaExtractor(); ex.setDataSource(f.path)
            val track = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(fmt, null, null, 0); codec.start()
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE); var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var float = false
            val samples = ArrayList<Float>(); val info = MediaCodec.BufferInfo(); var inDone = false
            try {
                while (samples.size < 30 * rate) {
                    if (!inDone) { val i = codec.dequeueInputBuffer(10_000); if (i >= 0) { val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true } else { codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() } } }
                    val o = codec.dequeueOutputBuffer(info, 10_000)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { val nf = codec.outputFormat; rate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE); channels = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        float = nf.containsKey(MediaFormat.KEY_PCM_ENCODING) && nf.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT }
                    if (o >= 0) {
                        val b = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder())
                        if (float) { val fb = b.asFloatBuffer(); while (fb.remaining() >= channels) { var sum = 0f; repeat(channels) { sum += fb.get() }; samples += sum / channels } }
                        else { val sb = b.asShortBuffer(); while (sb.remaining() >= channels) { var sum = 0f; repeat(channels) { sum += sb.get() / 32768f }; samples += sum / channels } }
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            } finally { runCatching { codec.stop() }; codec.release(); ex.release() }
            if (rate == RATE) return samples.toFloatArray()
            val step = rate.toDouble() / RATE; val out = FloatArray((samples.size / step).toInt())
            for (i in out.indices) { val p = i * step; val k = p.toInt(); val fr = (p - k).toFloat(); out[i] = samples[k] * (1 - fr) + samples[minOf(k + 1, samples.size - 1)] * fr }
            return out
        }
    }

    /** A score sent from the phone to play now: {code, symbols, strength, volume, sound, stopWhenLowered}. */
    fun fromPhone(c: Context, o: JSONObject): String {
        val symbols = o.optJSONObject("symbols") ?: JSONObject()
        val s = score(o.optString("code"), symbols, o.optInt("strength", 100))
        perform(c, s, o.optInt("volume", 60), o.optBoolean("sound", true), o.optBoolean("stopWhenLowered", false))
        return s.text
    }

    /** The settings' list of scores, one per minute of the day (a JSON list, or one string split by new lines). */
    fun perMinute(o: JSONObject, key: String): List<String>? = when (val v = o.opt(key)) {
        is JSONArray -> (0 until v.length()).map { v.optString(it) }
        is String -> v.split('\n')
        else -> null
    }
}
