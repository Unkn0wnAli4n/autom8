package dev.autom8.system

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Finds movement in the echo of a steady tone (Doppler). Something moving towards the phone reflects the tone slightly
 * higher, something moving away slightly lower. Each frame compares the energy just above and just below the tone
 * with what is normal in this room, and a run of moving frames becomes one [Motion].
 *
 * Pure arithmetic with no Android parts, so it is tested on its own.
 */
class SonarDsp(val rate: Int, hz: Double, sensitivity: Double = 5.0) {
    /** One movement: "toward", "away" or "wave" (towards then away, or back and forth). */
    data class Motion(val gesture: String, val strength: Double, val seconds: Double, val speed: Double, val passes: Int)

    val size = 8192
    val hop = 1024
    private val binHz = rate.toDouble() / size
    val hz = hz
    private val k0 = (hz / binHz).roundToInt()
    // Bins next to the tone belong to the tone itself (window leakage); movement is looked for beyond them.
    private val guard = 6
    private val reach = (hz * 2 * 2.5 / 343.0 / binHz).roundToInt().coerceIn(guard + 8, 120)   // up to about 2.5 m/s
    private val threshold = (13.0 - sensitivity.coerceIn(1.0, 10.0)).coerceIn(3.0, 12.0)     // dB above normal

    private val window = DoubleArray(size) { i -> val x = 2 * PI * i / (size - 1); 0.35875 - 0.48829 * cos(x) + 0.14128 * cos(2 * x) - 0.01168 * cos(3 * x) }
    private val ring = FloatArray(size)
    private var filled = 0
    private var pending = 0
    private val re = DoubleArray(size); private val im = DoubleArray(size)

    private var floorUp = Double.NaN; private var floorDown = Double.NaN
    private var frames = 0
    /** How loud the tone is in the recording, in dB below full scale (null before the first frame). */
    var toneLevel: Double? = null; private set
    /** True once the tone is loud enough in the recording to see movement in its echo. */
    val hearing get() = (toneLevel ?: -200.0) > -75.0

    // The movement being followed.
    private var active = false; private var quiet = 0; private var startFrame = 0
    private var upFrames = 0; private var downFrames = 0; private var noiseFrames = 0; private var movingFrames = 0
    private var peak = 0.0; private var top = 0.0
    private val sides = ArrayList<Int>()

    /** Adds recorded samples (-1..1); returns the movements that finished. */
    fun feed(samples: FloatArray, count: Int = samples.size): List<Motion> {
        val out = ArrayList<Motion>(0)
        for (i in 0 until count) {
            ring[filled % size] = samples[i]; filled++; pending++
            if (filled >= size && pending >= hop) { pending = 0; frame()?.let(out::add) }
        }
        return out
    }

    private fun frame(): Motion? {
        frames++
        val start = filled % size
        for (i in 0 until size) { re[i] = ring[(start + i) % size] * window[i]; im[i] = 0.0 }
        fft(re, im)
        fun power(k: Int) = re[k] * re[k] + im[k] * im[k]
        var tone = 0.0
        for (k in k0 - 2..k0 + 2) tone = max(tone, power(k))
        // Full scale through this window: amplitude 1 gives (sum of window / 2)^2.
        val full = (size * 0.35875 / 2).let { it * it }
        toneLevel = 10 * log10(max(tone, 1e-30) / full)
        if (!hearing) { end(); return null }
        var up = 0.0; var down = 0.0; var upSpread = 0.0; var downSpread = 0.0
        for (d in guard..reach) {
            val pu = power(k0 + d); val pd = power(k0 - d)
            up += pu; down += pd; upSpread += pu * d; downSpread += pd * d
        }
        val ru = up / tone; val rd = down / tone
        if (floorUp.isNaN()) { floorUp = ru; floorDown = rd }
        val eu = 10 * log10(max(ru, 1e-30) / floorUp); val ed = 10 * log10(max(rd, 1e-30) / floorDown)
        val learning = frames < 30   // the first ~0.6 s learns what this room sounds like
        val movingUp = !learning && eu > threshold; val movingDown = !learning && ed > threshold
        // What's normal follows the room slowly (and quickly downwards), but not while something is moving.
        fun follow(floor: Double, v: Double, moving: Boolean) = when { learning -> floor * 0.8 + v * 0.2; v < floor -> floor * 0.8 + v * 0.2; moving -> floor; else -> floor * 0.97 + v * 0.03 }
        floorUp = follow(floorUp, ru, movingUp || movingDown); floorDown = follow(floorDown, rd, movingUp || movingDown)
        if (learning) return null

        val moving = movingUp || movingDown
        if (moving) {
            if (!active) { active = true; startFrame = frames; upFrames = 0; downFrames = 0; noiseFrames = 0; movingFrames = 0; peak = 0.0; top = 0.0; sides.clear() }
            quiet = 0; movingFrames++
            // Both sides up by about the same: a clap, keys or rustling, not movement.
            if (movingUp && movingDown && abs(eu - ed) < 4) noiseFrames++
            else {
                val side = if (eu >= ed) 1 else -1
                if (side > 0) upFrames++ else downFrames++
                if (sides.isEmpty() || sides.last() != side) sides.add(side)
                val spread = if (side > 0) upSpread / max(up, 1e-30) else downSpread / max(down, 1e-30)
                top = max(top, spread * binHz * 343.0 / (2 * hz))
            }
            peak = max(peak, max(eu, ed))
        } else if (active) {
            quiet++
        }
        val seconds = (frames - startFrame) * hop.toDouble() / rate
        if (active && (quiet >= 12 || seconds > 4)) return end()
        return null
    }

    private fun end(): Motion? {
        if (!active) return null
        active = false
        val seconds = ((frames - startFrame - quiet) * hop.toDouble() / rate).coerceAtLeast(hop.toDouble() / rate)
        quiet = 0
        val real = upFrames + downFrames
        if (real < 3 || noiseFrames * 2 > movingFrames) return null
        // Short changes of side (one frame) are wobble, not a change of direction.
        val turns = sides.size - 1
        val gesture = when {
            upFrames >= 2 && downFrames >= 2 && turns >= 1 && min(upFrames, downFrames) * 4 >= max(upFrames, downFrames) -> "wave"
            upFrames >= downFrames -> "toward"
            else -> "away"
        }
        return Motion(gesture, (peak * 10).roundToInt() / 10.0, (seconds * 100).roundToInt() / 100.0, (top * 100).roundToInt() / 100.0, if (gesture == "wave") max(2, sides.size) else 1)
    }

    companion object {
        /** In-place radix-2 FFT (size must be a power of two). */
        fun fft(re: DoubleArray, im: DoubleArray) {
            val n = re.size
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
                j = j xor bit
                if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
            }
            var len = 2
            while (len <= n) {
                val ang = -2 * PI / len; val wr = cos(ang); val wi = sin(ang)
                var i = 0
                while (i < n) {
                    var cr = 1.0; var ci = 0.0
                    for (k in 0 until len / 2) {
                        val a = i + k; val b = a + len / 2
                        val tr = re[b] * cr - im[b] * ci; val ti = re[b] * ci + im[b] * cr
                        re[b] = re[a] - tr; im[b] = im[a] - ti; re[a] += tr; im[a] += ti
                        val nr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = nr
                    }
                    i += len
                }
                len = len shl 1
            }
        }

        /** The tone's frequency, rounded so a whole number of waves fits the [loop] buffer (it repeats without a click). */
        fun snap(hz: Double, rate: Int, loop: Int) = (hz * loop / rate).roundToInt() * rate.toDouble() / loop
    }
}
