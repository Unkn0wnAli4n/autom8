package dev.autom8.system

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The general listeners behind sound.listen. Each one is told about every short frame of sound (its spectrum) and
 * reports what it was asked to look for. Pure arithmetic with no Android parts, so they are tested on their own.
 */
object SoundDetectors {
    const val SIZE = 1024
    const val HOP = 512

    /** Cuts the recording into overlapping frames and gives each frame's power per frequency (SIZE / 2 + 1 values). */
    class Frames(val rate: Int) {
        private val window = DoubleArray(SIZE) { 0.5 - 0.5 * cos(2 * PI * it / (SIZE - 1)) }
        private val ring = FloatArray(SIZE); private var filled = 0; private var pending = 0
        private val re = DoubleArray(SIZE); private val im = DoubleArray(SIZE)
        val binHz = rate.toDouble() / SIZE
        val frameMs = HOP * 1000.0 / rate
        /** Full scale through the window, so powers can be read as dB below full scale. */
        private val full = (SIZE * 0.5 / 2).let { it * it }

        fun feed(samples: FloatArray, count: Int, each: (DoubleArray) -> Unit) {
            for (i in 0 until count) {
                ring[filled % SIZE] = samples[i]; filled++; pending++
                if (filled >= SIZE && pending >= HOP) {
                    pending = 0
                    val start = filled % SIZE
                    for (k in 0 until SIZE) { re[k] = ring[(start + k) % SIZE] * window[k]; im[k] = 0.0 }
                    SonarDsp.fft(re, im)
                    val p = DoubleArray(SIZE / 2 + 1) { k -> (re[k] * re[k] + im[k] * im[k]) / full }
                    each(p)
                }
            }
        }
    }

    fun db(power: Double) = 10 * log10(max(power, 1e-20))
    private fun r1(x: Double) = (x * 10).roundToInt() / 10.0

    interface Detector {
        val name: String
        /** One frame's power per bin; returns what it noticed (each a map of fields for the event). */
        fun frame(p: DoubleArray, binHz: Double, frameMs: Double): List<Map<String, Any?>>
        /** What it reads right now, for sound.state. */
        fun now(): Map<String, Any?>
    }

    /**
     * Sound in a range of frequencies getting louder: a clap, a knock, a doorbell, an alarm, a machine starting.
     * [above] is dB over what is normal in the room (learnt as it goes, and held still while something is heard);
     * [level] instead is a fixed loudness in dB below full scale, for sounds that last (a hum the room would get used to).
     * Each sound gives one event when it ends ("end", with how long it lasted); [starts] also reports it as it begins.
     */
    class Band(override val name: String, val from: Double, val to: Double, val above: Double? = 12.0, val level: Double? = null,
               val minMs: Double = 0.0, val maxMs: Double = 0.0, val starts: Boolean = false, val endMs: Double = 120.0) : Detector {
        private var floor = Double.NaN; private var frames = 0
        private var on = false; private var ms = 0.0; private var quietMs = 0.0; private var peak = -200.0; private var told = false
        private var current = -200.0

        override fun frame(p: DoubleArray, binHz: Double, frameMs: Double): List<Map<String, Any?>> {
            val a = (from / binHz).roundToInt().coerceIn(0, p.size - 1); val b = (to / binHz).roundToInt().coerceIn(a, p.size - 1)
            var sum = 0.0; for (k in a..b) sum += p[k]
            val now = db(sum); current = now; frames++
            if (floor.isNaN()) floor = now
            val learning = level == null && frames < 20
            val loud = !learning && if (level != null) now > level else now > floor + (above ?: 12.0)
            if (level == null && !(loud || on)) floor = if (now < floor) floor * 0.7 + now * 0.3 else floor * 0.98 + now * 0.02
            if (learning) { floor = floor * 0.7 + now * 0.3; return emptyList() }
            val out = ArrayList<Map<String, Any?>>(0)
            if (loud) {
                if (!on) { on = true; ms = 0.0; peak = now; told = false }
                ms += frameMs + quietMs; quietMs = 0.0; peak = max(peak, now)
                if (starts && !told && ms >= minMs) { told = true; out += mapOf("kind" to "band", "phase" to "start", "level" to r1(peak), "ms" to ms.roundToInt()) }
            } else if (on) {
                quietMs += frameMs
                if (quietMs >= endMs) {
                    on = false
                    val long = ms >= minMs && (maxMs <= 0 || ms <= maxMs)
                    if (long || told) out += mapOf("kind" to "band", "phase" to "end", "level" to r1(peak), "ms" to ms.roundToInt(), "above" to r1(peak - floor))
                    quietMs = 0.0
                }
            }
            return out
        }

        override fun now() = mapOf("level" to r1(current), "normal" to if (floor.isNaN()) null else r1(floor), "hearing" to on)
    }

    /**
     * Pure tones (a beep, a whistle, a chirp) between [from] and [to] Hz: a peak at least [prominence] dB above the sound
     * around it. Each tone lasting [minMs] is reported with its pitch and length. With [sequence] the tones are collected and
     * reported together once [gapMs] passes without one ("notes": [{hz, ms}, …]): a jingle, or data sent by sound.
     */
    class Tone(override val name: String, val from: Double, val to: Double, val minMs: Double = 40.0, val prominence: Double = 15.0,
               val quietest: Double = -80.0, val sequence: Boolean = false, val gapMs: Double = 200.0) : Detector {
        private var hz = 0.0; private var ms = 0.0; private var level = -200.0; private var silent = 0.0
        private val notes = ArrayList<Map<String, Any?>>(); private var sinceNote = 0.0
        private var current: Double? = null

        override fun frame(p: DoubleArray, binHz: Double, frameMs: Double): List<Map<String, Any?>> {
            val a = (from / binHz).toInt().coerceIn(2, p.size - 3); val b = (to / binHz).toInt().coerceIn(a, p.size - 3)
            var best = a; for (k in a..b) if (p[k] > p[best]) best = k
            // Around the peak, leaving out the peak's own few bins.
            var around = 0.0; var n = 0
            for (k in best - 12..best + 12) if (k in 0 until p.size && kotlin.math.abs(k - best) > 2) { around += p[k]; n++ }
            val peakDb = db(p[best - 1] + p[best] + p[best + 1]); val aroundDb = db(around / max(n, 1) * 3)
            // The pitch between bins, from the shape of the peak.
            val l = p[best - 1]; val c = p[best]; val r = p[best + 1]
            val shift = if (2 * c - l - r > 0) 0.5 * (r - l) / (2 * c - l - r) else 0.0
            val pitch = (best + shift.coerceIn(-0.5, 0.5)) * binHz
            val isTone = peakDb > quietest && peakDb - aroundDb >= prominence
            current = if (isTone) pitch else null
            val out = ArrayList<Map<String, Any?>>(0)
            fun finish() {
                if (ms >= minMs) {
                    val note = mapOf("hz" to hz.roundToInt(), "ms" to ms.roundToInt(), "level" to r1(level))
                    if (sequence) { if (notes.size < 64) notes += note } else out += note + ("kind" to "tone")
                    sinceNote = 0.0
                }
                ms = 0.0; silent = 0.0
            }
            if (isTone) {
                // The same tone carries on while the pitch stays within about two bins.
                if (ms > 0 && kotlin.math.abs(pitch - hz) > binHz * 2.5) finish()
                hz = if (ms == 0.0) pitch else (hz * ms + pitch * frameMs) / (ms + frameMs)
                ms += frameMs + silent; silent = 0.0; level = max(level, peakDb)
                if (ms == frameMs) level = peakDb
            } else if (ms > 0) {
                silent += frameMs
                if (silent >= frameMs * 2) finish()
            }
            if (sequence && notes.isNotEmpty() && ms == 0.0) {
                sinceNote += frameMs
                if (sinceNote >= gapMs) { out += mapOf("kind" to "tones", "notes" to notes.toList(), "count" to notes.size); notes.clear(); sinceNote = 0.0 }
            }
            return out
        }

        override fun now() = mapOf("hz" to current?.roundToInt(), "hearing" to (current != null))
    }

    /**
     * The sweep the phone plays for [Echo]: up from [from] to [to] Hz and back down, repeating every [period] samples
     * (about 43 ms). The centre is nudged so every repeat ends where it began (no clicks).
     */
    class Sweep(rate: Int, from: Double, to: Double, val period: Int = 2048) {
        val from: Double; val to: Double
        init {
            val band = (to - from).coerceAtLeast(500.0)
            val centre = ((from + to) / 2 * period / rate).roundToInt() * rate.toDouble() / period
            this.from = centre - band / 2; this.to = centre + band / 2
        }
        /** One repeat of the sweep, -1..1. */
        val wave: DoubleArray = run {
            var phase = 0.0; val half = period / 2
            DoubleArray(period) { i ->
                val f = if (i < half) this.from + (this.to - this.from) * i / half else this.to - (this.to - this.from) * (i - half) / half
                val v = kotlin.math.sin(phase); phase += 2 * PI * f / rate; v
            }
        }
    }

    /**
     * Distance to things that move, from the sweep's echo. Each repeat of the recording is compared with the sweep
     * (cross-correlation): every echo shows up as a peak at its delay, the strongest being the sound going straight from
     * speaker to microphone (distance zero). What stays still is learnt and taken away, so what is left is what moved.
     * Up to three targets are reported with their distance and speed. Events: "enter" when something starts moving in
     * range, "leave" when nothing has for [endMs], "near" when the nearest comes within [near] metres.
     */
    class Echo(val name: String, val rate: Int, val sweep: Sweep, val range: Double = 2.0, sensitivity: Double = 5.0, val near: Double = 0.0, val endMs: Double = 600.0) {
        private val n = sweep.period
        private val tRe = DoubleArray(n); private val tIm = DoubleArray(n)
        private val re = DoubleArray(n); private val im = DoubleArray(n)
        private val bgRe = DoubleArray(n); private val bgIm = DoubleArray(n)
        private val ring = FloatArray(n); private var filled = 0
        private var frames = 0; private var direct = -1
        private val factor = Math.pow(10.0, (22.0 - sensitivity.coerceIn(1.0, 10.0)) / 20.0)   // how far above the noise a target must be
        private val nearest = (0.15 * 2 / 343.0 * rate).roundToInt()   // closer than this is the speaker's own sound
        private val farthest = (range.coerceIn(0.3, 7.0) * 2 / 343.0 * rate).roundToInt().coerceAtMost(n / 2)
        private var targets: List<Map<String, Any?>> = emptyList()
        private var lastNear: Double? = null; private var quietMs = 0.0; private var present = false; private var warned = false
        val frameMs = n * 1000.0 / rate

        init {
            for (i in 0 until n) { tRe[i] = sweep.wave[i]; tIm[i] = 0.0 }
            SonarDsp.fft(tRe, tIm)
            // Only the sweep's own band counts: everything else in the recording (voices, the doppler tone) is ignored.
            for (k in 0 until n) {
                val f = (if (k <= n / 2) k else n - k) * rate.toDouble() / n
                if (f < sweep.from - 150 || f > sweep.to + 150) { tRe[k] = 0.0; tIm[k] = 0.0 }
            }
        }

        fun feed(samples: FloatArray, count: Int): List<Map<String, Any?>> {
            val out = ArrayList<Map<String, Any?>>(0)
            for (i in 0 until count) { ring[filled++] = samples[i]; if (filled == n) { filled = 0; frame()?.let(out::addAll) } }
            return out
        }

        private fun frame(): List<Map<String, Any?>>? {
            frames++
            for (i in 0 until n) { re[i] = ring[i].toDouble(); im[i] = 0.0 }
            SonarDsp.fft(re, im)
            for (k in 0 until n) { val a = re[k]; val b = im[k]; re[k] = a * tRe[k] + b * tIm[k]; im[k] = b * tRe[k] - a * tIm[k] }   // X · conj(T)
            for (k in 0 until n) im[k] = -im[k]; SonarDsp.fft(re, im); for (k in 0 until n) { re[k] /= n; im[k] = -im[k] / n }      // inverse
            // The straight path: the strongest echo, found while learning and checked now and then.
            if (frames <= 20 || frames % 50 == 0) { var best = 0; var bp = -1.0; for (k in 0 until n) { val p = re[k] * re[k] + im[k] * im[k]; if (p > bp) { bp = p; best = k } }; if (frames <= 20 || direct < 0) direct = best }
            val learning = frames <= 24   // about a second to learn the room
            val diff = DoubleArray(farthest + 1)
            for (r in 0..farthest) {
                val k = (direct + r) % n
                val dr = re[k] - bgRe[k]; val di = im[k] - bgIm[k]
                diff[r] = kotlin.math.sqrt(dr * dr + di * di)
            }
            // What is still becomes part of the room (slowly, so a person standing still fades out after a second or two).
            val a = when { frames == 24 -> 1.0; learning -> 0.3; else -> 0.15 }
            for (k in 0 until n) { bgRe[k] += (re[k] - bgRe[k]) * a; bgIm[k] += (im[k] - bgIm[k]) * a }
            if (learning) return null
            val sorted = diff.copyOfRange(nearest, farthest + 1).sorted()
            val noise = sorted[sorted.size / 2].coerceAtLeast(1e-12)
            val found = ArrayList<Pair<Int, Double>>()
            for (r in nearest + 1 until farthest) if (diff[r] > noise * factor && diff[r] >= diff[r - 1] && diff[r] >= diff[r + 1]) found += r to diff[r]
            // Peaks closer together than ~15 cm are one thing.
            val apart = (0.15 * 2 / 343.0 * rate).roundToInt()
            val picked = ArrayList<Pair<Int, Double>>()
            for (f in found.sortedByDescending { it.second }) if (picked.none { kotlin.math.abs(it.first - f.first) < apart }) { picked += f; if (picked.size == 3) break }
            val now = picked.sortedBy { it.first }.map { (r, v) ->
                val d = r / rate.toDouble() * 343.0 / 2
                val before = targets.minByOrNull { kotlin.math.abs((it["distance"] as Double) - d) }?.takeIf { kotlin.math.abs((it["distance"] as Double) - d) < 0.3 }
                val speed = before?.let { ((it["distance"] as Double) - d) * 1000 / frameMs } ?: 0.0   // positive: coming closer
                mapOf("distance" to (d * 100).roundToInt() / 100.0, "strength" to r1(20 * log10(v / noise)), "speed" to (speed * 100).roundToInt() / 100.0)
            }
            targets = now
            val out = ArrayList<Map<String, Any?>>(0)
            val closest = now.minOfOrNull { it["distance"] as Double }
            if (now.isNotEmpty()) {
                quietMs = 0.0
                if (!present) { present = true; out += mapOf("kind" to "echo", "phase" to "enter", "distance" to closest) }
                if (near > 0 && closest != null) { if (closest <= near && !warned) { warned = true; out += mapOf("kind" to "echo", "phase" to "near", "distance" to closest) } else if (closest > near + 0.1) warned = false }
            } else if (present) {
                quietMs += frameMs
                if (quietMs >= endMs) { present = false; warned = false; out += mapOf("kind" to "echo", "phase" to "leave") }
            }
            lastNear = closest
            return out
        }

        fun now() = mapOf("targets" to targets, "nearest" to lastNear, "range" to range)
    }

    /** Sonar's Doppler detector, given the long frames it needs. */
    class Doppler(val name: String, val rate: Int, val hz: Double, sensitivity: Double) {
        val dsp = SonarDsp(rate, hz, sensitivity)
        fun feed(samples: FloatArray, count: Int): List<Map<String, Any?>> = dsp.feed(samples, count).map { m ->
            mapOf("kind" to "doppler", "gesture" to m.gesture, "strength" to m.strength, "seconds" to m.seconds, "speed" to m.speed, "passes" to m.passes)
        }
        fun now() = mapOf("hearing" to dsp.hearing, "level" to dsp.toneLevel?.let { r1(it) })
    }
}
