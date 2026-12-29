package com.example.nagivator.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class TouristChimeGeneratorTest {

    @Test
    fun `generateChimePcm has expected length, pleasant peak, energy in both notes and click-free edges`() {
        val pcm = TouristChimeGenerator.generateChimePcm()
        val expectedLength = (TouristChimeGenerator.CHIME_DURATION_MS * TouristChimeGenerator.SAMPLE_RATE_HZ) / 1_000
        assertEquals(expectedLength, pcm.size)

        val peak = pcm.maxOf { abs(it.toInt()) }
        assertTrue("Peak should be audible (> 4000), was $peak", peak > 4_000)
        assertTrue(
            "Peak should stay gentle (<= 55% full scale), was $peak",
            peak <= (Short.MAX_VALUE * 0.55).toInt()
        )

        // Verify both note 1 (0..120 ms) and note 2 (160..340 ms) carry clear energy
        val sr = TouristChimeGenerator.SAMPLE_RATE_HZ
        val rmsNote1 = rms(pcm, 0, (0.120 * sr).toInt())
        val rmsNote2 = rms(pcm, (0.160 * sr).toInt(), (0.340 * sr).toInt())
        assertTrue("Note 1 RMS should be non-trivial, was $rmsNote1", rmsNote1 > 1_000.0)
        assertTrue("Note 2 RMS should be non-trivial, was $rmsNote2", rmsNote2 > 1_000.0)

        // Smooth fade-in and fade-out at buffer edges prevent clicks/pops
        assertTrue("Start sample should be near zero, was ${pcm.first()}", abs(pcm.first().toInt()) < 50)
        assertTrue("End sample should be near zero, was ${pcm.last()}", abs(pcm.last().toInt()) < 50)
    }

    private fun rms(samples: ShortArray, start: Int, endExclusive: Int): Double {
        var sumSq = 0.0
        val count = (endExclusive - start).coerceAtLeast(1)
        for (i in start until endExclusive.coerceAtMost(samples.size)) {
            val v = samples[i].toDouble()
            sumSq += v * v
        }
        return sqrt(sumSq / count)
    }
}
