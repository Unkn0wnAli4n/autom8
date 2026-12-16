package dev.autom8.core

import dev.autom8.system.SoundDetectors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class SoundDetectorsTest {
    private val rate = 48000
    private val rnd = java.util.Random(5)

    /** Room noise plus whatever [add] makes at each sample time. */
    private fun sound(seconds: Double, noise: Double = 3e-4, add: (Double) -> Double = { 0.0 }) =
        FloatArray((seconds * rate).toInt()) { i -> (noise * rnd.nextGaussian() + add(i.toDouble() / rate)).toFloat() }

    private fun run(x: FloatArray, d: SoundDetectors.Detector): List<Map<String, Any?>> {
        val f = SoundDetectors.Frames(rate); val out = ArrayList<Map<String, Any?>>()
        var i = 0
        while (i < x.size) { val n = minOf(960, x.size - i); f.feed(x.copyOfRange(i, i + n), n) { p -> out += d.frame(p, f.binHz, f.frameMs) }; i += n }
        return out
    }

    private fun burst(t: Double, at: Double, ms: Double, amp: Double) = if (t >= at && t < at + ms / 1000) amp * rnd.nextGaussian() * (1 - (t - at) * 1000 / ms) else 0.0

    @Test fun clapsAreShortBursts() {
        val x = sound(4.0) { t -> burst(t, 1.5, 40.0, 0.3) + burst(t, 2.5, 40.0, 0.3) }
        val got = run(x, SoundDetectors.Band("clap", 1000.0, 8000.0, above = 15.0, maxMs = 200.0))
        assertEquals(got.toString(), 2, got.size)
        assertTrue(got.toString(), got.all { it["phase"] == "end" && (it["ms"] as Int) < 200 })
    }

    @Test fun aQuietRoomSaysNothing() {
        assertEquals(emptyList<Any>(), run(sound(4.0), SoundDetectors.Band("clap", 1000.0, 8000.0)))
    }

    @Test fun longSoundIsNotAClapButCanBeTold() {
        val hum = { t: Double -> if (t in 1.0..3.0) 0.05 * sin(2 * PI * 120 * t) + 0.02 * sin(2 * PI * 240 * t) else 0.0 }
        assertEquals(emptyList<Any>(), run(sound(4.0, add = hum), SoundDetectors.Band("clap", 80.0, 400.0, maxMs = 200.0)))
        // A fixed level instead: the machine starting and stopping, however long it runs.
        val got = run(sound(4.0, add = hum), SoundDetectors.Band("machine", 80.0, 400.0, above = null, level = -50.0, minMs = 500.0, starts = true))
        assertEquals(got.toString(), listOf("start", "end"), got.map { it["phase"] })
        assertTrue(got.toString(), abs((got[1]["ms"] as Int) - 2000) < 150)
    }

    @Test fun threeBeepsAreThreeTones() {
        val beeps = { t: Double -> if (listOf(1.0, 1.5, 2.0).any { t >= it && t < it + 0.2 }) 0.1 * sin(2 * PI * 2730 * t) else 0.0 }
        val got = run(sound(3.0, add = beeps), SoundDetectors.Tone("beep", 2000.0, 4000.0))
        assertEquals(got.toString(), 3, got.size)
        assertTrue(got.toString(), got.all { abs((it["hz"] as Int) - 2730) < 20 && abs((it["ms"] as Int) - 200) < 40 })
    }

    @Test fun chirpsComeBackAsOneSequence() {
        // Data by sound: four tones of 80 ms each, a different pitch per symbol.
        val pitches = listOf(17000.0, 17400.0, 17200.0, 17800.0)
        val chirps = { t: Double -> val k = ((t - 1.0) / 0.08).toInt(); if (t >= 1.0 && k in pitches.indices) 0.05 * sin(2 * PI * pitches[k] * t) else 0.0 }
        val got = run(sound(2.5, add = chirps), SoundDetectors.Tone("data", 16500.0, 18500.0, minMs = 30.0, sequence = true))
        assertEquals(got.toString(), 1, got.size)
        @Suppress("UNCHECKED_CAST") val notes = got[0]["notes"] as List<Map<String, Any?>>
        assertEquals(got.toString(), pitches.size, notes.size)
        notes.zip(pitches).forEach { (n, p) -> assertTrue(got.toString(), abs((n["hz"] as Int) - p) < 30) }
    }

    @Test fun noiseIsNotATone() {
        val x = sound(3.0) { t -> burst(t, 1.0, 300.0, 0.2) }
        assertEquals(emptyList<Any>(), run(x, SoundDetectors.Tone("beep", 500.0, 8000.0)))
    }

    /** The sweep at any moment, not just on a sample: one repeat upsampled 16 times (band-limited), then read in between. */
    private val fine = HashMap<SoundDetectors.Sweep, DoubleArray>()
    private fun exact(sweep: SoundDetectors.Sweep): (Double) -> Double {
        val p = sweep.period; val up = 16
        val t = fine.getOrPut(sweep) {
            val re = DoubleArray(p) { sweep.wave[it] }; val im = DoubleArray(p)
            dev.autom8.system.SonarDsp.fft(re, im)
            val bre = DoubleArray(p * up); val bim = DoubleArray(p * up)
            for (k in 0 until p / 2) { bre[k] = re[k]; bim[k] = im[k]; if (k > 0) { bre[p * up - k] = re[p - k]; bim[p * up - k] = im[p - k] } }
            for (k in bim.indices) bim[k] = -bim[k]; dev.autom8.system.SonarDsp.fft(bre, bim)
            DoubleArray(p * up) { bre[it] / p }
        }
        return { i -> if (i < 0) 0.0 else { val x = i * up; val k = x.toLong(); val f = x - k; t[(k % t.size).toInt()] * (1 - f) + t[((k + 1) % t.size).toInt()] * f } }
    }

    /** The sweep as the microphone hears it: straight across after [latency] samples, still echoes, and a moving one. */
    private fun echoes(seconds: Double, sweep: SoundDetectors.Sweep, latency: Int, still: List<Pair<Double, Double>>, moving: (Double) -> Double?, movingAmp: Double = 0.01, parts: Int = 1, wobble: Double = 0.0): FloatArray {
        // A person isn't one point: [parts] reflections spread over 60 cm (body, arms, the walls behind) with their own strengths.
        val spread = java.util.Random(7).let { g -> List(parts) { j -> (if (parts == 1) 0.0 else j * 0.6 / (parts - 1)) to (0.3 + g.nextDouble()) } }
        val norm = spread.sumOf { it.second }
        val n = (seconds * rate).toInt(); val at = exact(sweep)
        fun delay(m: Double) = m * 2 / 343.0 * rate
        return FloatArray(n) { i ->
            val t = i.toDouble() / rate
            var v = 0.3 * at(i - latency.toDouble())
            for ((m, amp) in still) v += amp * at(i - latency - delay(m))
            moving(t)?.let { m -> for ((o, a) in spread) v += movingAmp * a / norm * at(i - latency - delay(m + o)) }
            // The phone's own level control nudging the whole recording up and down a little.
            (v * (1 + wobble * kotlin.math.sin(2 * PI * 3 * t)) + 2e-4 * rnd.nextGaussian()).toFloat()
        }
    }

    private fun runEcho(x: FloatArray, d: SoundDetectors.Echo, every: (Double, Map<String, Any?>) -> Unit = { _, _ -> }): List<Map<String, Any?>> {
        val out = ArrayList<Map<String, Any?>>(); var i = 0
        while (i < x.size) { val n = minOf(960, x.size - i); out += d.feed(x.copyOfRange(i, i + n), n); i += n; every(i.toDouble() / rate, d.now()) }
        return out
    }

    @Test fun echoFindsSomeoneWalkingUp() {
        val sweep = SoundDetectors.Sweep(rate, 17000.0, 19500.0)
        // Walking from 1.6 m to 0.4 m between 1.5 s and 4.5 s, past a table at 0.5 m and a wall at 1.2 m.
        val walk = { t: Double -> if (t in 1.5..4.5) 1.6 - (t - 1.5) * 0.4 else null }
        val x = echoes(7.0, sweep, latency = 371, still = listOf(0.5 to 0.05, 1.2 to 0.03), moving = walk)
        val seen = ArrayList<Pair<Double, Double>>()
        val events = runEcho(x, SoundDetectors.Echo("radar", rate, sweep, range = 2.0, near = 0.6)) { t, now ->
            (now["nearest"] as? Double)?.let { seen += t to it }
        }
        // While walking, the nearest thing it reports is the walker, within 10 cm.
        val during = seen.filter { it.first in 2.0..4.4 }
        assertTrue("saw ${during.size}", during.size > 50)
        val off = during.map { (t, d) -> abs(d - walk(t - 0.05)!!) }
        assertTrue("median off ${off.sorted()[off.size / 2]}", off.sorted()[off.size / 2] < 0.1)
        assertEquals(events.toString(), listOf("enter", "near", "leave"), events.map { it["phase"] })
    }

    @Test fun echoSaysWhatItHears() {
        val sweep = SoundDetectors.Sweep(rate, 17000.0, 19500.0)
        val walk = { t: Double -> if (t in 1.5..4.5) 1.6 - (t - 1.5) * 0.4 else null }
        var mid: Map<String, Any?>? = null
        runEcho(echoes(5.0, sweep, latency = 371, still = listOf(0.5 to 0.05), moving = walk), SoundDetectors.Echo("radar", rate, sweep, range = 2.0)) { t, now -> if (abs(t - 3.0) < 0.011) mid = now }
        val m = mid!!
        assertTrue(m.toString(), (m["hearing"] as Double) > 20)
        assertEquals(m.toString(), SoundDetectors.Echo.PROFILE, (m["profile"] as List<*>).size)
        assertTrue(m.toString(), abs((m["peak_at"] as Double) - walk(3.0)!!) < 0.15)
    }

    @Test fun echoFollowsSomeoneWalkingAway() {
        // Nothing may show nearer than the walker: a trace of where they just were would read as someone closer.
        val sweep = SoundDetectors.Sweep(rate, 17000.0, 19500.0)
        val away = { t: Double -> if (t in 1.5..4.5) 0.4 + (t - 1.5) * 0.4 else null }
        val off = ArrayList<Double>()
        runEcho(echoes(5.0, sweep, latency = 371, still = listOf(0.5 to 0.05, 1.2 to 0.03), moving = away), SoundDetectors.Echo("radar", rate, sweep, range = 2.0)) { t, now ->
            if (t in 2.0..4.4) (now["nearest"] as? Double)?.let { off += it - away(t - 0.05)!! }
        }
        assertTrue("saw ${off.size}", off.size > 50)
        assertTrue("median off ${off.map(::abs).sorted()[off.size / 2]}", off.map(::abs).sorted()[off.size / 2] < 0.1)
        assertTrue("nearer than the walker: ${off.min()}", off.min() > -0.15)
    }

    @Test fun echoFindsAPersonNotJustAPoint() {
        // A person: reflections spread over 60 cm (body, arms, the walls behind), 40 dB under the speaker's own sound.
        val sweep = SoundDetectors.Sweep(rate, 17000.0, 19500.0)
        val walk = { t: Double -> if (t in 1.5..4.5) 1.6 - (t - 1.5) * 0.4 else null }
        var seen = 0
        runEcho(echoes(5.0, sweep, latency = 371, still = listOf(0.5 to 0.05, 1.2 to 0.03), moving = walk, movingAmp = 0.003, parts = 12), SoundDetectors.Echo("radar", rate, sweep, range = 2.0)) { t, now ->
            if (t in 2.0..4.4 && (now["targets"] as List<*>).isNotEmpty()) seen++
        }
        assertTrue("seen in $seen of 121", seen > 100)
    }

    /**
     * Two microphones on a phone lying along x: the speaker at 0, one microphone beside it and one 15 cm away at the top.
     * Someone walks in towards the phone along a line at [deg] from the top end. Returns the angles it reported.
     */
    private fun twoMics(deg: Double, swap: Boolean): List<Int> {
        val sweep = SoundDetectors.Sweep(rate, 17000.0, 19500.0)
        val at = exact(sweep)
        val speaker = 0.0 to 0.0; val mics = listOf(0.01 to 0.0, 0.16 to 0.0)
        fun dist(a: Pair<Double, Double>, b: Pair<Double, Double>) = kotlin.math.hypot(a.first - b.first, a.second - b.second)
        val rad = Math.toRadians(deg)
        val person = { t: Double -> if (t in 1.5..4.5) (1.6 - (t - 1.5) * 0.3).let { d -> (0.085 + d * kotlin.math.cos(rad)) to d * kotlin.math.sin(rad) } else null }
        val wall = 0.2 to 1.2
        val n = (5.0 * rate).toInt(); val latency = 371.0
        val chans = mics.map { m ->
            val g = java.util.Random(3)
            FloatArray(n) { i ->
                val t = i.toDouble() / rate
                fun via(pt: Pair<Double, Double>) = (dist(speaker, pt) + dist(pt, m)) / 343.0 * rate
                var v = 0.3 * at(i - latency - dist(speaker, m) / 343.0 * rate) + 0.03 * at(i - latency - via(wall))
                person(t)?.let { v += 0.003 * at(i - latency - via(it)) }
                (v + 2e-4 * g.nextGaussian()).toFloat()
            }
        }
        val (a, b) = if (swap) chans[1] to chans[0] else chans[0] to chans[1]
        val d = SoundDetectors.Echo("radar", rate, sweep, range = 2.0, direction = true)
        val angles = ArrayList<Int>(); var i = 0
        while (i < n) { val c = minOf(960, n - i); d.feed(a.copyOfRange(i, i + c), b.copyOfRange(i, i + c), c); i += c
            val now = d.now(); if (i.toDouble() / rate in 2.5..4.4) @Suppress("UNCHECKED_CAST") (now["targets"] as List<Map<String, Any?>>).minByOrNull { it["distance"] as Double }?.get("angle")?.let { angles += it as Int } }
        assertEquals(true, d.now()["directions"])
        return angles
    }

    @Test fun echoFindsTheDirectionWithTwoMicrophones() {
        for (deg in listOf(30.0, 90.0, 150.0)) for (swap in listOf(false, true)) {
            val got = twoMics(deg, swap)
            assertTrue("$deg swap=$swap: only ${got.size}", got.size > 40)
            val median = got.sorted()[got.size / 2]
            println("ANGLE true=$deg swap=$swap median=$median spread=${got.sorted()[got.size / 10]}..${got.sorted()[got.size * 9 / 10]}")
            assertTrue("$deg swap=$swap: median $median", abs(median - deg) < 20)
        }
    }

    @Test fun oneMicrophoneTwiceHasNoDirection() {
        val sweep = SoundDetectors.Sweep(rate, 17000.0, 19500.0)
        val walk = { t: Double -> if (t in 1.5..4.5) 1.6 - (t - 1.5) * 0.4 else null }
        val x = echoes(5.0, sweep, latency = 371, still = listOf(0.5 to 0.05), moving = walk)
        val d = SoundDetectors.Echo("radar", rate, sweep, direction = true)
        var i = 0; while (i < x.size) { val c = minOf(960, x.size - i); val part = x.copyOfRange(i, i + c); d.feed(part, part, c); i += c }
        assertEquals(false, d.now()["directions"])
    }

    @Test fun echoIgnoresTheLevelWobbling() {
        // The recording's level going up and down by 5% (a phone's voice processing does this) must not look like movement
        // next to the phone, nor hide someone a metre away.
        val sweep = SoundDetectors.Sweep(rate, 17000.0, 19500.0)
        val walk = { t: Double -> if (t in 1.5..4.5) 1.6 - (t - 1.5) * 0.3 else null }
        val x = echoes(5.0, sweep, latency = 371, still = listOf(0.3 to 0.08, 1.2 to 0.03), moving = walk, movingAmp = 0.003, wobble = 0.05)
        val seen = ArrayList<Double>(); var still = 0
        runEcho(x, SoundDetectors.Echo("radar", rate, sweep, range = 2.0)) { t, now ->
            val near = now["nearest"] as? Double
            if (t in 2.0..4.4 && near != null) seen += abs(near - walk(t - 0.05)!!)
            if (t in 1.1..1.45 && near != null) still++
        }
        assertEquals("targets before anyone moved", 0, still)
        assertTrue("saw ${seen.size}", seen.size > 50)
        assertTrue("median off ${seen.sorted()[seen.size / 2]}", seen.sorted()[seen.size / 2] < 0.1)
    }

    @Test fun echoIgnoresAStillRoom() {
        val sweep = SoundDetectors.Sweep(rate, 17000.0, 19500.0)
        val x = echoes(4.0, sweep, latency = 900, still = listOf(0.5 to 0.05, 1.2 to 0.03, 1.8 to 0.02), moving = { null })
        assertEquals(emptyList<Any>(), runEcho(x, SoundDetectors.Echo("radar", rate, sweep)))
    }

    @Test fun sweepRepeatsWithoutAClick() {
        val s = SoundDetectors.Sweep(rate, 17000.0, 19500.0)
        // The last sample leads smoothly into the first: the step between them is no bigger than any other step.
        val steps = (1 until s.period).map { abs(s.wave[it] - s.wave[it - 1]) }
        assertTrue(abs(s.wave[0] - s.wave[s.period - 1]) <= steps.max() * 1.05)
    }
}
