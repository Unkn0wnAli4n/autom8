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

    /** The sweep as the microphone hears it: straight across after [latency] samples, still echoes, and a moving one. */
    private fun echoes(seconds: Double, sweep: SoundDetectors.Sweep, latency: Int, still: List<Pair<Double, Double>>, moving: (Double) -> Double?, movingAmp: Double = 0.01): FloatArray {
        val n = (seconds * rate).toInt(); val w = sweep.wave; val p = sweep.period
        fun at(i: Double): Double { if (i < 0) return 0.0; val k = i.toInt(); val f = i - k; return w[k % p] * (1 - f) + w[(k + 1) % p] * f }
        fun delay(m: Double) = m * 2 / 343.0 * rate
        return FloatArray(n) { i ->
            val t = i.toDouble() / rate
            var v = 0.3 * at(i - latency.toDouble())
            for ((m, amp) in still) v += amp * at(i - latency - delay(m))
            moving(t)?.let { m -> v += movingAmp * at(i - latency - delay(m)) }
            (v + 2e-4 * rnd.nextGaussian()).toFloat()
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
