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
     * The sweep the phone plays for [Echo]: up from [from] to [to] Hz, repeating every [period] samples (about 43 ms).
     */
    class Sweep(rate: Int, from: Double, to: Double, val period: Int = 2048) {
        val from: Double; val to: Double
        init {
            val band = (to - from).coerceAtLeast(500.0)
            val centre = ((from + to) / 2 * period / rate).roundToInt() * rate.toDouble() / period
            this.from = centre - band / 2; this.to = centre + band / 2
        }
        /**
         * One repeat of the sweep, -1..1: rising from [from] to [to], faded in and out over ~1.3 ms at each end so the
         * repeats join without a click. Rising only: a sweep that also comes back down smears every echo across all
         * distances, which hides people behind their own echo.
         */
        val wave: DoubleArray = run {
            var phase = 0.0; val edge = 64
            DoubleArray(period) { i ->
                val f = this.from + (this.to - this.from) * i / period
                val fade = when { i < edge -> 0.5 - 0.5 * cos(PI * i / edge); i >= period - edge -> 0.5 - 0.5 * cos(PI * (period - 1 - i) / edge); else -> 1.0 }
                val v = kotlin.math.sin(phase) * fade; phase += 2 * PI * f / rate; v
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
    class Echo(val name: String, val rate: Int, val sweep: Sweep, val range: Double = 2.0, sensitivity: Double = 5.0, val near: Double = 0.0, val endMs: Double = 600.0,
               val direction: Boolean = false, closest: Double = 0.15) {
        private val n = sweep.period
        private val tRe = DoubleArray(n); private val tIm = DoubleArray(n)
        /** One microphone's recording, its echoes, and what it heard last time. */
        private inner class Mic {
            val re = DoubleArray(n); val im = DoubleArray(n); val bgRe = DoubleArray(n); val bgIm = DoubleArray(n)
            val ring = FloatArray(n); val smooth = DoubleArray(n); var direct = -1
            fun correlate() {
                for (i in 0 until n) { re[i] = ring[i].toDouble(); im[i] = 0.0 }
                SonarDsp.fft(re, im)
                for (k in 0 until n) { val a = re[k]; val b = im[k]; re[k] = a * tRe[k] + b * tIm[k]; im[k] = b * tRe[k] - a * tIm[k] }   // X · conj(T)
                for (k in 0 until n) im[k] = -im[k]; SonarDsp.fft(re, im); for (k in 0 until n) { re[k] /= n; im[k] = -im[k] / n }      // inverse
            }
            /**
             * Evens out the recording's level and timing against the speaker's own sound, which never changes: phones adjust
             * their microphone level by themselves, and every such nudge would otherwise look like movement near the phone.
             */
            fun steady() {
                if (direct < 0) return
                val a = re[direct]; val b = im[direct]; val m2 = a * a + b * b
                if (m2 <= 1e-30) return
                // Divided by the straight path: it comes out as exactly 1 every time, and everything else in proportion.
                val cr = a / m2; val ci = -b / m2
                for (k in 0 until n) { val x = re[k]; val y = im[k]; re[k] = x * cr - y * ci; im[k] = x * ci + y * cr }
            }
            fun strongest(): Int { var best = 0; var bp = -1.0; for (k in 0 until n) { val p = re[k] * re[k] + im[k] * im[k]; if (p > bp) { bp = p; best = k } }; return best }
            /** What changed since last time, [r] samples after the straight path of [from], averaged over a few repeats. */
            fun change(from: Int, r: Int): Double {
                val k = ((from + r) % n + n) % n
                val dr = re[k] - bgRe[k]; val di = im[k] - bgIm[k]
                smooth[k] = smooth[k] * 0.5 + kotlin.math.sqrt(dr * dr + di * di) * 0.5
                return smooth[k]
            }
            fun remember() { System.arraycopy(re, 0, bgRe, 0, n); System.arraycopy(im, 0, bgIm, 0, n) }
        }
        private val one = Mic(); private var two: Mic? = null
        private var filled = 0
        private var frames = 0; private var floor = -1.0
        // With a second microphone: whether it really is a different one, and how far apart the two are along the phone.
        private var separate = false; private var spacing = 0.15; private var farIsTwo = true
        private val reach = (0.3 / 343.0 * rate).roundToInt() + 3   // the most an echo can arrive earlier or later at the other one
        private val factor = Math.pow(10.0, (19.0 - sensitivity.coerceIn(1.0, 10.0)) / 20.0)   // how far above the noise a target must be
        private val nearest = (closest.coerceIn(0.1, 3.0) * 2 / 343.0 * rate).roundToInt()   // closer than this is the speaker's own sound, or the hand holding the phone
        private val farthest = (range.coerceIn(0.3, 7.0) * 2 / 343.0 * rate).roundToInt().coerceAtMost(n / 2)
        private var targets: List<Map<String, Any?>> = emptyList()
        private class Track(val d: Double, val speed: Double, val angle: Double?)
        private var tracks: List<Track> = emptyList()   // each target's distance as measured, smoothed speed and angle
        // A rising sweep hears anything coming closer as nearer than it is, by this many seconds times its speed (Doppler).
        private val doppler = (sweep.from + sweep.to) / 2 * n / ((sweep.to - sweep.from) * rate)
        private var lastNear: Double? = null; private var quietMs = 0.0; private var present = false; private var warned = false
        // What it hears, for drawing and for finding out why nothing shows: how clearly it hears its own sweep (dB above
        // the rest of the recording), and how much changed at each distance (dB above the noise, one value per bin).
        private var hearing: Double? = null; private var profile: List<Int> = emptyList(); private var peak: Double? = null; private var peakAt: Double? = null
        val frameMs = n * 1000.0 / rate

        init {
            for (i in 0 until n) { tRe[i] = sweep.wave[i]; tIm[i] = 0.0 }
            SonarDsp.fft(tRe, tIm)
            // Only the sweep's own band counts: everything else in the recording (voices, the doppler tone) is ignored.
            for (k in 0 until n) {
                val f = (if (k <= n / 2) k else n - k) * rate.toDouble() / n
                // Positive frequencies only: the result is then a smooth envelope around each echo rather than a wave
                // wiggling at 18 kHz, so its peak can be timed to a fraction of a sample.
                if (k > n / 2 || f < sweep.from - 150 || f > sweep.to + 150) { tRe[k] = 0.0; tIm[k] = 0.0 }
                // Tapered across the band (Hann): an echo then leaves far fainter copies of itself at nearby distances.
                else { val w = 0.5 - 0.5 * kotlin.math.cos(2 * PI * (f - (sweep.from - 150)) / (sweep.to - sweep.from + 300)); tRe[k] *= w; tIm[k] *= w }
            }
        }

        /** One microphone's recording. */
        fun feed(samples: FloatArray, count: Int): List<Map<String, Any?>> = feed(samples, null, count)

        /** Two microphones recorded together ([second] null: just the one). Only with [direction] is the second used. */
        fun feed(first: FloatArray, second: FloatArray?, count: Int): List<Map<String, Any?>> {
            val other = if (direction && second != null) (two ?: Mic().also { two = it }) else null
            val out = ArrayList<Map<String, Any?>>(0)
            for (i in 0 until count) {
                one.ring[filled] = first[i]; other?.ring?.set(filled, second!![i]); filled++
                if (filled == n) { filled = 0; frame(other)?.let(out::addAll) }
            }
            return out
        }

        private fun frame(other: Mic?): List<Map<String, Any?>>? {
            frames++
            one.correlate(); other?.correlate()
            // The straight path: the strongest echo, found while learning and checked now and then.
            if (frames <= 20 || frames % 50 == 0 || one.direct < 0) {
                one.direct = one.strongest()
                other?.let { it.direct = it.strongest() }
            }
            one.steady(); other?.steady()
            if (frames % 12 == 0) {
                val pw = DoubleArray(n) { one.re[it] * one.re[it] + one.im[it] * one.im[it] }; val d = pw[one.direct]; pw.sort()
                hearing = r1(10 * log10(d.coerceAtLeast(1e-30) / pw[n / 2].coerceAtLeast(1e-30)))
                if (other != null) {
                    // A phone can hand over one microphone twice: then nothing differs, and there is no direction to find.
                    var dd = 0.0; var all = 0.0
                    for (k in 0 until n) { val a = one.re[k] - other.re[k]; val b = one.im[k] - other.im[k]; dd += a * a + b * b; all += one.re[k] * one.re[k] + one.im[k] * one.im[k] }
                    separate = dd > all * 1e-3
                    // The sweep reaches the microphone further from the speaker later: that one is the far end of the phone, and
                    // the difference is about how far apart they are.
                    var lag = other.direct - one.direct; if (lag > n / 2) lag -= n; if (lag < -n / 2) lag += n
                    farIsTwo = lag >= 0
                    val apart = kotlin.math.abs(lag) * 343.0 / rate
                    spacing = if (apart in 0.06..0.3) apart else 0.15
                }
            }
            val learning = frames <= 24   // about a second to learn the room
            val diff = DoubleArray(farthest + 1)
            // Averaged over a few repeats: noise comes and goes, a person stays about where they were.
            for (r in 0..farthest) diff[r] = one.change(one.direct, r)
            // The other microphone, timed from the same moment (the first one's straight path), so their echoes compare.
            val diff2 = if (other != null && separate) DoubleArray(farthest + 2 * reach + 1) { other.change(one.direct, it - reach) } else null
            // Each repeat is compared with the one before: what stays still cancels out, and a moving echo leaves no trace
            // behind (a slowly learnt room keeps a faint copy of where someone just was, which looks like a second person).
            one.remember(); other?.remember()
            if (learning) return null
            // The noise is learnt from the room over time: falling at once, rising only over many seconds. Measured from this
            // frame alone, a person (an echo spread over half a metre by body, arms and walls) would raise it and hide.
            val sorted = diff.copyOfRange(nearest, farthest + 1).sorted()
            val median = sorted[sorted.size / 2].coerceAtLeast(1e-12)
            floor = when { floor < 0 -> median; median < floor -> floor + (median - floor) * 0.05; else -> floor + (median - floor) * 0.004 }
            val noise = floor
            val bins = IntArray(PROFILE); var top = 0.0; var topAt = 0
            for (r in nearest..farthest) {
                val db = 20 * log10(diff[r] / noise); val b = (r.toDouble() / farthest * (PROFILE - 1)).roundToInt()
                bins[b] = maxOf(bins[b], db.roundToInt().coerceIn(0, 60)); if (db > top) { top = db; topAt = r }
            }
            profile = bins.toList(); peak = r1(top); peakAt = (topAt / rate.toDouble() * 343.0 / 2 * 100).roundToInt() / 100.0
            val found = ArrayList<Pair<Int, Double>>()
            // Above the noise, and not just the shadow of a much stronger echo close by (within half a metre and 14 dB
            // weaker): only close by, so a hand moving next to the phone can't hide someone across the room.
            val bar = noise * factor
            for (r in nearest + 1 until farthest) if (diff[r] > bar && diff[r] >= diff[r - 1] && diff[r] >= diff[r + 1]) found += r to diff[r]
            val shade = (0.5 * 2 / 343.0 * rate).roundToInt()
            found.retainAll { (r, v) -> found.none { (q, w) -> w * 0.2 > v && kotlin.math.abs(q - r) <= shade } }
            // Peaks closer together than ~15 cm are one thing.
            val apart = (0.15 * 2 / 343.0 * rate).roundToInt()
            val picked = ArrayList<Pair<Int, Double>>()
            for (f in found.sortedByDescending { it.second }) if (picked.none { kotlin.math.abs(it.first - f.first) < apart }) { picked += f; if (picked.size == 3) break }
            val measured = picked.sortedBy { it.first }.map { (r, v) ->
                val d = r / rate.toDouble() * 343.0 / 2
                val before = tracks.minByOrNull { kotlin.math.abs(it.d - d) }?.takeIf { kotlin.math.abs(it.d - d) < 0.3 }
                // Positive: coming closer. Smoothed, since one frame moves a few millimetres.
                val speed = before?.let { (it.speed + ((it.d - d) * 1000 / frameMs - it.speed) * 0.25).coerceIn(-3.0, 3.0) } ?: 0.0
                // Which way: the same echo arrives a little earlier at the microphone nearer to it. 0° is straight out past the
                // far end of the phone (away from the speaker), 90° out to the side, 180° past the speaker's end.
                val angle = diff2?.let { a2 ->
                    val at = peakNear(a2, r + reach, reach) ?: return@let null
                    if (kotlin.math.abs(at - (r + reach)) >= reach - 1.5) return@let null   // its best match is at the edge: not this echo
                    if (a2[at.toInt().coerceIn(0, a2.size - 1)] < v * 0.25) return@let null   // not clearly heard there too
                    val shift = (at - reach) - refine(diff, r)   // samples later at the second microphone
                    val raw = (if (farIsTwo) -shift else shift) * 343.0 / rate / spacing
                    if (kotlin.math.abs(raw) > 1.2) return@let null   // further apart than the microphones are: a mismatch
                    val cos = raw.coerceIn(-1.0, 1.0)
                    val deg = Math.toDegrees(kotlin.math.acos(cos))
                    before?.angle?.let { it + (deg - it) * 0.3 } ?: deg
                }
                Track(d, speed, angle) to v
            }
            tracks = measured.map { it.first }
            val now = measured.map { (t, v) ->
                mapOf("distance" to ((t.d + doppler * t.speed).coerceAtLeast(0.0) * 100).roundToInt() / 100.0, "strength" to r1(20 * log10(v / noise)),
                    "speed" to (t.speed * 100).roundToInt() / 100.0, "angle" to t.angle?.roundToInt())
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

        fun now() = mapOf("targets" to targets, "nearest" to lastNear, "range" to range, "hearing" to hearing, "profile" to profile, "peak" to peak, "peak_at" to peakAt,
            "needs" to r1(20 * log10(factor)), "directions" to (direction && two != null && separate), "spacing" to if (two != null && separate) r1(spacing * 100) / 100 else null)

        /** The highest point within [reach] of [at], to a fraction of a sample. */
        private fun peakNear(a: DoubleArray, at: Int, reach: Int): Double? {
            var best = -1; for (i in (at - reach).coerceAtLeast(1)..(at + reach).coerceAtMost(a.size - 2)) if (best < 0 || a[i] > a[best]) best = i
            return if (best < 0) null else refine(a, best)
        }
        private fun refine(a: DoubleArray, i: Int): Double {
            if (i <= 0 || i >= a.size - 1) return i.toDouble()
            val l = a[i - 1]; val c = a[i]; val r = a[i + 1]; val den = l - 2 * c + r
            return if (den == 0.0) i.toDouble() else i + (0.5 * (l - r) / den).coerceIn(-0.5, 0.5)
        }

        companion object { const val PROFILE = 40 }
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
