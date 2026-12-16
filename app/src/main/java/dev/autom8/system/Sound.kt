package dev.autom8.system

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import dev.autom8.runtime.Scheduler
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Sound for scripts: listening (sound.listen) and playing (sound.play).
 *
 * A listener is what one automation or add-on asked for: tones to play steadily (for sonar), and detectors to run on
 * what the microphone hears (Doppler movement, bursts of sound in a range, pure tones and sequences of them). Everything
 * they notice arrives as the "sound.heard" trigger. All listeners share one microphone and one speaker, in a small
 * foreground service, because Android only lets an app use the microphone in the background from one. Nothing is
 * recorded or kept: scripts only ever get what the detectors report.
 */
object Sound {
    const val TRIGGER = "sound.heard"
    const val RATE = 48000
    private const val LOOP = 4800
    private const val MAX_LISTENERS = 8
    private const val MAX_DETECTORS = 8
    private const val MAX_TONES = 4

    class Listener(val owner: String, val id: String, val tones: List<Pair<Double, Double>>, val alarm: Boolean, val detectors: List<Map<*, *>>,
                   @Volatile var paused: Boolean, val sweep: Triple<Double, Double, Double>? = null, val feed: String? = null, val feedMs: Long = 100) {
        val key get() = "$owner/$id"
        /** Filled in while listening. */
        @Volatile var reading: Map<String, Any?> = emptyMap()
        @Volatile var last: Map<String, Any?>? = null
    }

    internal val listeners = ConcurrentHashMap<String, Listener>()
    @Volatile var error: String? = null; internal set
    @Volatile var running = false; internal set
    @Volatile var silenced = false; internal set
    @Volatile var level: Double? = null; internal set
    @Volatile internal var generation = 0
    @Volatile internal var service: SoundService? = null

    private fun num(v: Any?, d: Double) = (v as? Number)?.toDouble() ?: (v as? String)?.toDoubleOrNull() ?: d
    private fun list(v: Any?): List<Any?> = when (v) { is List<*> -> v; is Map<*, *> -> v.entries.sortedBy { (it.key as? Number)?.toInt() ?: Int.MAX_VALUE }.map { it.value }; null -> emptyList(); else -> listOf(v) }

    /** A tone rounded so a whole number of waves fits the loop (it repeats without a click). */
    fun snap(hz: Double) = SonarDsp.snap(hz, RATE, LOOP)

    fun listen(context: Context, owner: String, args: Map<String, Any?>): Map<String, Any?> {
        check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) { "Listening needs the microphone. Allow it for Autom8 first." }
        val id = (args["id"] as? String)?.takeIf { it.isNotBlank() }?.take(40) ?: "main"
        val tones = list(args["tones"]).mapNotNull { t ->
            when (t) {
                is Number -> snap(t.toDouble().coerceIn(20.0, 23000.0)) to 0.5
                is Map<*, *> -> snap(num(t["hz"], 19000.0).coerceIn(20.0, 23000.0)) to (num(t["volume"], 50.0) / 100).coerceIn(0.0, 1.0)
                else -> null
            }
        }.take(MAX_TONES)
        val detectors = list(args["detectors"]).filterIsInstance<Map<*, *>>().take(MAX_DETECTORS)
        detectors.forEachIndexed { i, d ->
            val kind = d["kind"] as? String
            check(kind in setOf("doppler", "band", "tone", "echo")) { "Detector ${i + 1}: kind must be \"doppler\", \"echo\", \"band\" or \"tone\"" }
            if (kind == "doppler") check(tones.isNotEmpty() || d["hz"] != null) { "A doppler detector needs a tone to listen to: add tones = {19000}" }
        }
        val sweep = (args["sweep"] as? Map<*, *>)?.let { w ->
            val from = num(w["from"], 17000.0).coerceIn(1000.0, 22500.0); val to = num(w["to"], 19500.0).coerceIn(from + 500, 23500.0)
            Triple(from, to, (num(w["volume"], 50.0) / 100).coerceIn(0.0, 1.0))
        }
        detectors.forEachIndexed { i, d -> if (d["kind"] == "echo") check(sweep != null) { "Detector ${i + 1}: an echo detector needs a sweep to time: add sweep = {from = 17000, to = 19500}" } }
        val feed = (args["feed"] as? Map<*, *>)
        check(detectors.isNotEmpty()) { "Say what to listen for: detectors = {{kind = \"doppler\"}}, {kind = \"band\", from = 2000, to = 8000} or {kind = \"tone\", from = 1000, to = 4000}" }
        val l = Listener(owner, id, tones, args["stream"] == "alarm", detectors, args["paused"] == true, sweep,
            (feed?.get("to") as? String)?.takeIf { it.isNotBlank() }?.take(60), num(feed?.get("every_ms"), 100.0).toLong().coerceIn(50, 5000))
        val old = listeners[l.key]
        check(old != null || listeners.size < MAX_LISTENERS) { "Too many listeners at once (most is $MAX_LISTENERS)" }
        val same = old != null && old.tones == l.tones && old.alarm == l.alarm && old.detectors == l.detectors && old.paused == l.paused && old.sweep == l.sweep && old.feed == l.feed && old.feedMs == l.feedMs
        listeners[l.key] = if (same) old!! else l
        if (same && running) return state(owner, id)
        refresh(context)
        return state(owner, id)
    }

    /** Pausing keeps the right to listen, so resume works with Autom8 closed (starting again might not). */
    fun pause(context: Context, owner: String, id: String?, paused: Boolean): Map<String, Any?> {
        mine(owner, id).forEach { it.paused = paused }
        refresh(context)
        return state(owner, id)
    }

    fun stop(context: Context, owner: String, id: String?) { mine(owner, id).forEach { listeners.remove(it.key) }; refresh(context) }

    /** Stops what an automation or add-on started, when it is switched off, deleted or stopped. */
    fun stopOwned(context: Context, owner: String) { if (listeners.values.any { it.owner == owner }) stop(context, owner, null) }

    private fun mine(owner: String, id: String?) = listeners.values.filter { it.owner == owner && (id == null || it.id == id) }

    fun state(owner: String, id: String?): Map<String, Any?> {
        val ls = mine(owner, id)
        val one = id?.let { ls.firstOrNull() }
        fun of(l: Listener) = mapOf("id" to l.id, "paused" to l.paused, "listening" to (running && !l.paused), "last" to l.last) + l.reading
        return mapOf("on" to ls.isNotEmpty(), "listening" to (running && ls.any { !it.paused }), "paused" to (ls.isNotEmpty() && ls.all { it.paused }),
            "error" to error, "silenced" to silenced, "level" to level) +
            (if (one != null) of(one) else mapOf("listeners" to ls.map(::of)))
    }

    /** Starts, switches over or stops the service to match the listeners. */
    @Synchronized internal fun refresh(context: Context) {
        generation++
        if (listeners.isEmpty()) { runCatching { context.stopService(Intent(context, SoundService::class.java)) }; running = false; return }
        error = null
        // Already allowed the microphone: switch over in place (Android won't let it start again from the background).
        service?.let { it.restart(); return }
        ContextCompat.startForegroundService(context, Intent(context, SoundService::class.java))
    }

    internal fun heard(context: Context, l: Listener, detector: String, e: Map<String, Any?>) {
        val event = e + mapOf("id" to l.id, "detector" to detector, "at" to System.currentTimeMillis())
        l.last = event
        Scheduler.dispatch(context, TRIGGER, event)
    }

    internal fun builtIn(context: Context, flag: Int, type: Int): AudioDeviceInfo? =
        context.getSystemService(AudioManager::class.java).getDevices(flag).firstOrNull { it.type == type }

    /**
     * One loop of every steady tone and the sweep together. Tones repeat every 4800 samples and the sweep every 2048, so
     * with both the loop is as long as it takes them to line up again (3.2 s).
     */
    internal fun loop(tones: List<Pair<Double, Double>>, sweep: SoundDetectors.Sweep?, sweepVolume: Double): ShortArray {
        val length = when { sweep == null -> LOOP; tones.isEmpty() -> sweep.period; else -> lcm(LOOP, sweep.period) }
        val total = (tones.sumOf { it.second } + (if (sweep != null) sweepVolume else 0.0)).coerceAtLeast(1.0)
        return ShortArray(length) { i ->
            var v = tones.sumOf { (hz, vol) -> vol * sin(2 * PI * hz * i / RATE) }
            if (sweep != null) v += sweepVolume * sweep.wave[i % sweep.period]
            (v / total * Short.MAX_VALUE * 0.9).roundToInt().toShort()
        }
    }
    private fun lcm(a: Int, b: Int): Int { var x = a; var y = b; while (y != 0) { val t = x % y; x = y; y = t }; return a / x * b }

    // ------------------------------------------------------------ Playing

    @Volatile private var playing: AudioTrack? = null

    /**
     * Plays a score on the phone: the same code and symbols as watch.play ({ms, sound}), with tones up to 23000 Hz and
     * sound files. volume 0-100; stream "media" or "alarm"; speaker = true plays on the phone's own speaker even with
     * headphones in; wait = true returns once it has finished.
     */
    fun play(context: Context, registry: dev.autom8.core.Registry, args: Map<String, Any?>, cancelled: () -> Boolean): Map<String, Any?> {
        val prepared = dev.autom8.watch.WatchSounds.prepare(context, registry, args) as Map<*, *>
        val code = prepared["code"] as? String ?: error("Give the score as code, with symbols saying what each letter plays")
        val symbols = JSONObject(prepared["symbols"] as? Map<*, *> ?: error("Give symbols: what each letter in code plays"))
        val mix = Synth.render(context, code, symbols)
        if (mix.isEmpty()) return mapOf("played" to false, "ms" to 0)
        val gain = 32767f * num(args["volume"], 60.0).coerceIn(0.0, 100.0).toFloat() / 100f
        val pcm = ShortArray(mix.size) { (mix[it].coerceIn(-1f, 1f) * gain).toInt().toShort() }
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(if (args["stream"] == "alarm") AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(pcm.size * 2).build()
        if (args["speaker"] == true) builtIn(context, AudioManager.GET_DEVICES_OUTPUTS, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)?.let { t.setPreferredDevice(it) }
        t.write(pcm, 0, pcm.size)
        playing?.let { runCatching { it.stop(); it.release() } }
        playing = t; t.play()
        val ms = pcm.size * 1000L / RATE
        val release = { if (playing === t) playing = null; runCatching { t.stop(); t.release() }; Unit }
        if (args["wait"] == true) {
            val end = System.currentTimeMillis() + ms + 100
            try { while (System.currentTimeMillis() < end) { if (cancelled()) { release(); error("Execution cancelled") }; Thread.sleep(20) } } finally { release() }
        } else android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ release() }, ms + 500)
        return mapOf("played" to true, "ms" to ms)
    }

    fun stopPlaying() { playing?.let { playing = null; runCatching { it.stop(); it.release() } } }

    /** The score format of watch.play, rendered at the phone's rate. */
    object Synth {
        private const val MAX_STEPS = 600
        private const val MAX_MS = 60_000L

        fun render(c: Context, code: String, symbols: JSONObject): FloatArray {
            val steps = ArrayList<Pair<Long, JSONObject?>>(); var total = 0L
            for (ch in code) {
                val sym = symbols.optJSONObject(ch.toString()) ?: continue
                val ms = sym.optLong("ms", 0).coerceIn(0, 10_000); if (ms == 0L) continue
                if (steps.size >= MAX_STEPS || total + ms > MAX_MS) break
                steps += ms to sym.optJSONObject("sound"); total += ms
            }
            if (total <= 0 || steps.none { it.second != null }) return FloatArray(0)
            val out = FloatArray(((total + 3_000) * RATE / 1000).toInt())
            var at = 0; var end = 0
            for ((ms, s) in steps) { val n = (ms * RATE / 1000).toInt(); s?.let { end = maxOf(end, sound(c, it, n, out, at, 1f)) }; at += n }
            return out.copyOf(maxOf(end, at).coerceAtMost(out.size))
        }

        private fun sound(c: Context, s: JSONObject, n: Int, out: FloatArray, at: Int, gain: Float, depth: Int = 0): Int {
            val start = at + (s.optDouble("delay", 0.0).coerceIn(0.0, 10_000.0) * RATE / 1000).toInt()
            val volume = s.optDouble("volume", 1.0).coerceIn(0.0, 1.0).toFloat() * gain
            val length = (n - (start - at)).coerceAtLeast(0)
            s.optJSONArray("layers")?.let { layers ->
                var end = start
                if (depth < 3) for (k in 0 until minOf(layers.length(), 8)) layers.optJSONObject(k)?.let { end = maxOf(end, sound(c, it, length, out, start, volume, depth + 1)) }
                return end
            }
            if (s.has("clip")) return clip(c, s, length, out, start, volume)
            return tone(s, length, out, start, volume)
        }

        private fun tone(s: JSONObject, n: Int, out: FloatArray, at: Int, volume: Float): Int {
            if (n <= 0) return at
            val from = s.optDouble("hz", 880.0).coerceIn(20.0, 23_000.0); val to = s.optDouble("to", from).coerceIn(20.0, 23_000.0)
            val wave = s.optString("wave", "sine")
            val harmonics = s.optJSONArray("harmonics")?.let { h -> DoubleArray(minOf(h.length(), 16)) { h.optDouble(it, 0.0).coerceIn(0.0, 1.0) } }
            val top = maxOf(from, to); val nyquist = RATE / 2.05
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

        private val decoded = object : LinkedHashMap<String, FloatArray>(8, 0.75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<String, FloatArray>?) = size > 6 }

        private fun clip(c: Context, s: JSONObject, n: Int, out: FloatArray, at: Int, volume: Float): Int {
            val hash = s.optString("clip").lowercase().filter { it in "0123456789abcdef" }.take(64)
            val pcm = synchronized(decoded) { decoded[hash] } ?: runCatching { decode(dev.autom8.watch.WatchSounds.file(c, hash)) }.getOrNull()?.also { synchronized(decoded) { decoded[hash] = it } } ?: return at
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

        /** Any audio file Android can read, as mono samples at the phone's rate (up to 30 seconds). */
        private fun decode(f: File): FloatArray {
            val ex = MediaExtractor(); ex.setDataSource(f.path)
            val track = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(fmt, null, null, 0); codec.start()
            var rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE); var channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            val samples = ArrayList<Float>(); val info = MediaCodec.BufferInfo(); var inDone = false; var outDone = false
            try {
                while (!outDone && samples.size < 30 * rate) {
                    if (!inDone) { val i = codec.dequeueInputBuffer(10_000); if (i >= 0) { val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0); if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true } else { codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() } } }
                    val o = codec.dequeueOutputBuffer(info, 10_000)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { codec.outputFormat.let { rate = it.getInteger(MediaFormat.KEY_SAMPLE_RATE); channels = it.getInteger(MediaFormat.KEY_CHANNEL_COUNT) } }
                    else if (o >= 0) {
                        val b = codec.getOutputBuffer(o)!!.order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val frames = b.remaining() / channels
                        for (k in 0 until frames) { var sum = 0f; for (ch in 0 until channels) sum += b.get(k * channels + ch) / 32768f; samples += sum / channels }
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outDone = true
                    }
                }
            } finally { runCatching { codec.stop(); codec.release() }; ex.release() }
            if (rate == RATE) return samples.toFloatArray()
            val ratio = rate.toDouble() / RATE
            return FloatArray((samples.size / ratio).toInt()) { i -> val p = i * ratio; val k = p.toInt(); val f = (p - k).toFloat(); samples[k] * (1 - f) + samples[minOf(k + 1, samples.size - 1)] * f }
        }
    }

}

class SoundService : Service() {
    @Volatile private var worker: Thread? = null
    @Volatile private var mine = -1

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { Sound.listeners.clear(); Sound.refresh(this); return START_NOT_STICKY }
        if (Sound.service === this) { restart(); return START_NOT_STICKY }
        if (!foreground()) {
            Sound.error = "Android only lets listening start while Autom8 is open. Tap the notification to carry on."; Sound.running = false
            resumeLater(); stopSelf(); return START_NOT_STICKY
        }
        Sound.service = this
        restart()
        return START_NOT_STICKY
    }

    /** Listens for the current listeners, or goes quiet while they are all paused. */
    @Synchronized fun restart() {
        val gen = Sound.generation
        if (gen == mine && worker?.isAlive == true) return
        mine = gen
        worker?.interrupt()
        notice()
        val active = Sound.listeners.values.filter { !it.paused }
        worker = if (active.isEmpty()) null.also { Sound.running = false } else Thread({ listen(gen, active) }, "sound").apply { priority = Thread.MAX_PRIORITY; start() }
    }

    override fun onDestroy() { if (Sound.service === this) Sound.service = null; mine = -1; worker?.interrupt(); worker = null; Sound.running = false; super.onDestroy() }

    private fun note(): Notification {
        val paused = Sound.listeners.values.all { it.paused }
        val playing = Sound.listeners.values.any { !it.paused && (it.tones.isNotEmpty() || it.sweep != null) }
        val stop = PendingIntent.getService(this, 3, Intent(this, SoundService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, "sound").setSmallIcon(dev.autom8.R.drawable.ic_autom8)
            .setContentTitle(if (paused) "Listening is paused" else if (playing) "Sonar is on" else "Listening")
            .setContentText(if (paused) "Quiet until it is needed again." else "An add-on or automation is listening. Nothing is recorded.").setOngoing(true).setSilent(true)
            .addAction(0, "Turn off", stop).build()
    }
    private fun notice() { runCatching { getSystemService(NotificationManager::class.java).notify(ID, note()) } }

    private fun foreground(): Boolean {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("sound", "Listening (while on)", NotificationManager.IMPORTANCE_LOW))
        nm.cancel(RESUME_ID)
        val n = note()
        return runCatching {
            if (Build.VERSION.SDK_INT >= 30) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) else startForeground(ID, n); true
        }.getOrElse {
            // Not allowed to listen from the background: keep Android's promise (a foreground notification) and stop.
            runCatching { if (Build.VERSION.SDK_INT >= 34) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(ID, n) }
            stopForeground(STOP_FOREGROUND_REMOVE); false
        }
    }

    private fun resumeLater() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("sound_resume", "Listening needs a tap", NotificationManager.IMPORTANCE_DEFAULT))
        val go = PendingIntent.getForegroundService(this, 4, Intent(this, SoundService::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(RESUME_ID, NotificationCompat.Builder(this, "sound_resume").setSmallIcon(dev.autom8.R.drawable.ic_autom8).setContentTitle("Listening is paused")
            .setContentText("Tap to carry on.").setContentIntent(go).setAutoCancel(true).build())
    }

    private class Running(val l: Sound.Listener, val frames: List<SoundDetectors.Detector>, val doppler: List<SoundDetectors.Doppler>, val echo: List<SoundDetectors.Echo>,
                          var times: ArrayDeque<Long> = ArrayDeque(), var fed: Long = 0)

    private fun build(l: Sound.Listener, sweep: SoundDetectors.Sweep?): Running {
        fun n(d: Map<*, *>, k: String, def: Double) = (d[k] as? Number)?.toDouble() ?: def
        val frames = ArrayList<SoundDetectors.Detector>(); val doppler = ArrayList<SoundDetectors.Doppler>(); val echo = ArrayList<SoundDetectors.Echo>()
        l.detectors.forEachIndexed { i, d ->
            val name = (d["name"] as? String) ?: (d["kind"] as String) + if (l.detectors.count { it["kind"] == d["kind"] } > 1) "${i + 1}" else ""
            when (d["kind"]) {
                "echo" -> if (sweep != null) echo += SoundDetectors.Echo(name, Sound.RATE, sweep, range = n(d, "range", 2.0).coerceIn(0.3, 7.0),
                    sensitivity = n(d, "sensitivity", 5.0).coerceIn(1.0, 10.0), near = n(d, "near", 0.0).coerceIn(0.0, 7.0), endMs = n(d, "end_ms", 600.0).coerceIn(100.0, 60_000.0),
                    direction = d["direction"] == true, closest = n(d, "closest", 0.15).coerceIn(0.1, 3.0))
                "doppler" -> doppler += SoundDetectors.Doppler(name, Sound.RATE, Sound.snap(n(d, "hz", l.tones.firstOrNull()?.first ?: 19000.0)), n(d, "sensitivity", 5.0).coerceIn(1.0, 10.0))
                "band" -> frames += SoundDetectors.Band(name, n(d, "from", 20.0).coerceIn(0.0, 24000.0), n(d, "to", 20000.0).coerceIn(0.0, 24000.0),
                    above = if (d["level"] != null) null else n(d, "above", 12.0).coerceIn(1.0, 80.0), level = (d["level"] as? Number)?.toDouble()?.coerceIn(-140.0, 0.0),
                    minMs = n(d, "min_ms", 0.0).coerceIn(0.0, 600_000.0), maxMs = n(d, "max_ms", 0.0).coerceIn(0.0, 600_000.0), starts = d["starts"] == true,
                    endMs = n(d, "end_ms", 120.0).coerceIn(20.0, 60_000.0))
                "tone" -> frames += SoundDetectors.Tone(name, n(d, "from", 200.0).coerceIn(50.0, 23500.0), n(d, "to", 8000.0).coerceIn(50.0, 23500.0),
                    minMs = n(d, "min_ms", 40.0).coerceIn(10.0, 60_000.0), prominence = n(d, "prominence", 15.0).coerceIn(3.0, 60.0),
                    quietest = n(d, "quietest", -80.0).coerceIn(-140.0, 0.0), sequence = d["sequence"] == true, gapMs = n(d, "gap_ms", 200.0).coerceIn(30.0, 10_000.0))
            }
        }
        return Running(l, frames, doppler, echo)
    }

    @SuppressLint("MissingPermission")
    private fun listen(gen: Int, active: List<Sound.Listener>) {
        val rate = Sound.RATE
        var track: AudioTrack? = null; var rec: AudioRecord? = null
        try {
            val tones = active.flatMap { it.tones }.distinctBy { it.first }
            // One sweep at a time: the first listener that asks for one sets it.
            val sweepOf = active.firstNotNullOfOrNull { it.sweep }
            val sweep = sweepOf?.let { SoundDetectors.Sweep(rate, it.first, it.second) }
            val alarm = active.any { it.alarm && (it.tones.isNotEmpty() || it.sweep != null) }
            if (tones.isNotEmpty() || sweep != null) {
                val loop = Sound.loop(tones, sweep, sweepOf?.third ?: 0.0)
                track = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(if (alarm) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(loop.size * 2).build()
                track.write(loop, 0, loop.size); track.setLoopPoints(0, loop.size, -1)
                // The phone's own speaker and microphone, even with headphones or a car connected.
                Sound.builtIn(this, AudioManager.GET_DEVICES_OUTPUTS, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)?.let { track.setPreferredDevice(it) }
                track.setVolume(0f); track.play()
            }
            val am = getSystemService(AudioManager::class.java)
            val source = if (am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true") MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.VOICE_RECOGNITION
            // Two microphones at once when an echo detector wants to know which way things are; one if the phone can't.
            val two = active.any { l -> l.detectors.any { it["kind"] == "echo" && it["direction"] == true } }
            fun open(mask: Int): AudioRecord? {
                val min = AudioRecord.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_FLOAT)
                if (min <= 0) return null
                val r = runCatching { AudioRecord(source, rate, mask, AudioFormat.ENCODING_PCM_FLOAT, maxOf(min, 8192 * 8)) }.getOrNull() ?: return null
                if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); return null }
                return r
            }
            rec = (if (two) open(AudioFormat.CHANNEL_IN_STEREO) else null) ?: open(AudioFormat.CHANNEL_IN_MONO)
            check(rec != null) { "The microphone is busy or unavailable" }
            Sound.builtIn(this, AudioManager.GET_DEVICES_INPUTS, AudioDeviceInfo.TYPE_BUILTIN_MIC)?.let { rec.setPreferredDevice(it) }
            rec.startRecording()
            android.util.Log.i("Autom8Sound", "listening: channels=${rec.channelCount} source=${if (source == MediaRecorder.AudioSource.UNPROCESSED) "unprocessed" else "voice"} mic=${rec.routedDevice?.type} speaker=${track?.routedDevice?.type} " +
                "sweep=${sweep?.let { "${it.from.roundToInt()}-${it.to.roundToInt()}" }} volume=${sweepOf?.third} alarm=$alarm")
            Sound.running = true; Sound.error = null
            val running = active.map { build(it, sweep) }
            val frames = SoundDetectors.Frames(rate)
            val channels = rec.channelCount.coerceIn(1, 2)
            val buf = FloatArray(960 * channels); val first = FloatArray(960); val second = if (channels == 2) FloatArray(960) else null
            var read = 0L; var lastCheck = 0L; var lastLog = 0L
            val volume = 1f
            while (!Thread.currentThread().isInterrupted && gen == Sound.generation) {
                val got = rec.read(buf, 0, buf.size, AudioRecord.READ_BLOCKING)
                if (got < 0) error("The microphone stopped ($got)")
                val n = got / channels
                if (second == null) System.arraycopy(buf, 0, first, 0, n) else for (i in 0 until n) { first[i] = buf[2 * i]; second[i] = buf[2 * i + 1] }
                read += n
                // Fade the tones in over ~0.3 s: starting at full volume clicks.
                track?.let { t -> if (read < rate * 0.3) t.setVolume(volume * read / (rate * 0.3f)) else if (read - n < rate * 0.3) t.setVolume(volume) }
                val now = System.currentTimeMillis()
                fun tell(r: Running, name: String, e: Map<String, Any?>) {
                    // At most 10 a second for each listener, however noisy it gets.
                    while (r.times.isNotEmpty() && now - r.times.first() > 1000) r.times.removeFirst()
                    if (r.times.size >= 10) return
                    r.times.addLast(now); Sound.heard(applicationContext, r.l, name, e)
                }
                for (r in running) for (d in r.doppler) for (e in d.feed(first, n)) tell(r, d.name, e)
                for (r in running) for (d in r.echo) for (e in d.feed(first, second, n)) tell(r, d.name, e)
                // Live readings for whatever draws them (an overlay or a page view on that channel), without a script.
                for (r in running) if (r.l.feed != null && now - r.fed >= r.l.feedMs) {
                    r.fed = now
                    val ds = r.frames.associate { it.name to it.now() } + r.doppler.associate { it.name to it.now() } + r.echo.associate { it.name to it.now() }
                    Live.publish(r.l.feed, mapOf("id" to r.l.id, "level" to Sound.level, "detectors" to ds, "last" to r.l.last))
                }
                var loud = -200.0
                frames.feed(first, n) { p ->
                    var sum = 0.0; for (k in 1 until p.size) sum += p[k]; loud = SoundDetectors.db(sum)
                    for (r in running) for (d in r.frames) for (e in d.frame(p, frames.binHz, frames.frameMs)) tell(r, d.name, e)
                    // How loud each steady tone arrives back, so a script can tell whether it is heard.
                    if (now - lastCheck >= 500) for (r in running) if (r.l.tones.isNotEmpty()) {
                        r.l.reading = mapOf("tones" to r.l.tones.map { (hz, _) ->
                            val k = (hz / frames.binHz).roundToInt().coerceIn(1, p.size - 2)
                            val lvl = SoundDetectors.db(p[k - 1] + p[k] + p[k + 1])
                            mapOf("hz" to hz.roundToInt(), "level" to (lvl * 10).roundToInt() / 10.0, "heard" to (lvl > -75))
                        }, "hearing" to r.l.tones.all { (hz, _) -> val k = (hz / frames.binHz).roundToInt().coerceIn(1, p.size - 2); SoundDetectors.db(p[k - 1] + p[k] + p[k + 1]) > -75 })
                    }
                }
                if (now - lastCheck >= 500) {
                    lastCheck = now
                    Sound.level = if (loud > -199) (loud * 10).roundToInt() / 10.0 else null
                    for (r in running) {
                        val ds = r.frames.associate { it.name to it.now() } + r.doppler.associate { it.name to it.now() } + r.echo.associate { it.name to it.now() }
                        r.l.reading = (r.l.reading - "detectors") + ("detectors" to ds)
                    }
                    // A line now and then, so what the phone hears can be looked at when something doesn't show.
                    if (now - lastLog >= 2000) { lastLog = now
                        for (r in running) for (e in r.echo) { val m = e.now()
                            android.util.Log.i("Autom8Sound", "${r.l.id}: level=${Sound.level} hearing=${m["hearing"]} peak=${m["peak"]}dB at ${m["peak_at"]}m needs=${m["needs"]} targets=${(m["targets"] as List<*>).size} " +
                                "directions=${m["directions"]} spacing=${m["spacing"]} angle=${((m["targets"] as List<*>).firstOrNull() as? Map<*, *>)?.get("angle")}")
                        }
                    }
                    // Another app taking the microphone (a call, a voice assistant) silences this one until it lets go.
                    if (Build.VERSION.SDK_INT >= 29) Sound.silenced = runCatching { am.activeRecordingConfigurations.any { it.clientAudioSessionId == rec.audioSessionId && it.isClientSilenced } }.getOrDefault(false)
                }
            }
        } catch (_: InterruptedException) {
        } catch (t: Throwable) {
            if (gen == Sound.generation) { Sound.error = t.message ?: t.javaClass.simpleName; Sound.running = false }
        } finally {
            runCatching { rec?.stop() }; runCatching { rec?.release() }
            runCatching { track?.setVolume(0f); track?.stop() }; runCatching { track?.release() }
            if (gen == Sound.generation) { Sound.running = false; if (Sound.error != null) { Sound.service = null; stopSelf() } }
        }
    }

    companion object {
        const val ID = 4401
        const val RESUME_ID = 4402
        const val STOP = "dev.autom8.sound.STOP"
    }
}
