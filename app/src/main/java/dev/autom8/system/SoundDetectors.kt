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

    /** Sonar's Doppler detector, given the long frames it needs. */
    class Doppler(val name: String, val rate: Int, val hz: Double, sensitivity: Double) {
        val dsp = SonarDsp(rate, hz, sensitivity)
        fun feed(samples: FloatArray, count: Int): List<Map<String, Any?>> = dsp.feed(samples, count).map { m ->
            mapOf("kind" to "doppler", "gesture" to m.gesture, "strength" to m.strength, "seconds" to m.seconds, "speed" to m.speed, "passes" to m.passes)
        }
        fun now() = mapOf("hearing" to dsp.hearing, "level" to dsp.toneLevel?.let { r1(it) })
    }
}
