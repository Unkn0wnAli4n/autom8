package dev.autom8.core

import dev.autom8.system.SonarDsp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * The sonar detector against synthesised recordings: the phone's own tone, a still echo from the room, background
 * noise, and an echo from something moving (its frequency shifted by the Doppler effect, 2v/c of the tone).
 */
class SonarDspTest {
    private val rate = 48000
    private val hz = SonarDsp.snap(19000.0, rate, 4800)

    /** [moves]: (seconds, speed in m/s, positive = towards the phone). */
    private fun record(moves: List<Pair<Double, Double>>, tone: Double = 0.2, echo: Double = 0.01, noise: Double = 1e-4, seed: Int = 1, extra: (Int, Double) -> Double = { _, _ -> 0.0 }): FloatArray {
        val total = (moves.sumOf { it.first } * rate).toInt()
        val out = FloatArray(total); val rnd = java.util.Random(seed.toLong())
        var phase = 0.0; var i = 0
        for ((seconds, v) in moves) {
            val n = (seconds * rate).toInt()
            val f = hz * (1 + 2 * v / 343.0)
            for (j in 0 until n) {
                val t = i.toDouble() / rate
                phase += 2 * PI * f / rate
                val s = tone * sin(2 * PI * hz * t) + tone * 0.3 * sin(2 * PI * hz * t + 1.0) +   // the tone straight across, and a still echo
                    (if (v != 0.0) tone * echo * sin(phase) else 0.0) + noise * rnd.nextGaussian() + extra(i, t)
                out[i] = s.toFloat(); i++
            }
        }
        return out.copyOf(i)
    }

    private fun run(x: FloatArray, sensitivity: Double = 5.0): Pair<SonarDsp, List<SonarDsp.Motion>> {
        val d = SonarDsp(rate, hz, sensitivity); val got = ArrayList<SonarDsp.Motion>()
        var i = 0
        while (i < x.size) { val n = minOf(960, x.size - i); got += d.feed(x.copyOfRange(i, i + n)); i += n }
        return d to got
    }

    @Test fun stillRoomIsQuiet() {
        val (d, got) = run(record(listOf(6.0 to 0.0)))
        assertTrue(d.hearing); assertEquals(emptyList<SonarDsp.Motion>(), got)
    }

    @Test fun handWaveIsOneWave() {
        val (_, got) = run(record(listOf(1.2 to 0.0, 0.35 to 0.5, 0.35 to -0.5, 1.0 to 0.0)))
        assertEquals(got.toString(), 1, got.size); assertEquals("wave", got[0].gesture)
        assertTrue(got.toString(), got[0].speed in 0.3..0.8)
    }

    @Test fun waveBackAndForthCountsPasses() {
        val (_, got) = run(record(listOf(1.2 to 0.0, 0.25 to 0.6, 0.25 to -0.6, 0.25 to 0.6, 0.25 to -0.6, 1.0 to 0.0)))
        assertEquals(got.toString(), 1, got.size); assertEquals("wave", got[0].gesture); assertTrue(got.toString(), got[0].passes >= 3)
    }

    @Test fun walkingUpIsToward() {
        val (_, got) = run(record(listOf(1.2 to 0.0, 1.5 to 0.9, 1.0 to 0.0)))
        assertEquals(got.toString(), listOf("toward"), got.map { it.gesture })
    }

    @Test fun walkingOffIsAway() {
        val (_, got) = run(record(listOf(1.2 to 0.0, 1.5 to -0.9, 1.0 to 0.0)))
        assertEquals(got.toString(), listOf("away"), got.map { it.gesture })
    }

    @Test fun twoSeparateMovementsAreTwoEvents() {
        val (_, got) = run(record(listOf(1.2 to 0.0, 0.6 to 0.7, 1.0 to 0.0, 0.6 to -0.7, 1.0 to 0.0)))
        assertEquals(got.toString(), listOf("toward", "away"), got.map { it.gesture })
    }

    @Test fun aClapIsNotMovement() {
        val rnd = java.util.Random(9)
        val clapAt = (2.0 * rate).toInt()
        val (_, got) = run(record(listOf(4.0 to 0.0)) { i, _ -> if (i in clapAt until clapAt + 1500) 0.3 * rnd.nextGaussian() * (1 - (i - clapAt) / 1500.0) else 0.0 })
        assertEquals(emptyList<SonarDsp.Motion>(), got)
    }

    @Test fun quietToneStillWorks() {
        val (d, got) = run(record(listOf(1.2 to 0.0, 0.35 to 0.5, 0.35 to -0.5, 1.0 to 0.0), tone = 0.02, noise = 1e-5))
        assertTrue(d.hearing); assertEquals(got.toString(), listOf("wave"), got.map { it.gesture })
    }

    @Test fun faintEchoAtHighSensitivity() {
        // An echo 50 dB under the tone (a hand further away).
        val x = record(listOf(1.2 to 0.0, 0.35 to 0.5, 0.35 to -0.5, 1.0 to 0.0), echo = 0.0032)
        assertEquals(listOf("wave"), run(x, sensitivity = 8.0).second.map { it.gesture })
    }

    @Test fun noToneMeansNotHearing() {
        val rnd = java.util.Random(3)
        val x = FloatArray(rate * 2) { (1e-4 * rnd.nextGaussian()).toFloat() }
        val (d, got) = run(x)
        assertFalse(d.hearing); assertEquals(emptyList<SonarDsp.Motion>(), got)
    }

    @Test fun toneSnapsToWholeWaves() {
        assertEquals(19000.0, SonarDsp.snap(19003.0, 48000, 4800), 0.0)
        assertEquals(0.0, (SonarDsp.snap(18777.0, 48000, 4800) * 4800 / 48000) % 1.0, 1e-9)
    }
}
