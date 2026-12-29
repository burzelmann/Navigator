package com.example.nagivator.car

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure JVM PCM synthesizer for a gentle, pleasant 2-note ascending major-third
 * notification chime (F5 -> A5) played before Tourist Guide announcements.
 */
object TouristChimeGenerator {
    const val SAMPLE_RATE_HZ = 22_050
    const val CHIME_DURATION_MS = 480
    const val POST_CHIME_PAUSE_MS = 140L

    private const val NOTE_1_FREQ_HZ = 698.46 // F5
    private const val NOTE_1_START_S = 0.0
    private const val NOTE_1_DURATION_S = 0.260
    private const val NOTE_1_DECAY = 9.0

    private const val NOTE_2_FREQ_HZ = 880.00 // A5
    private const val NOTE_2_START_S = 0.135
    private const val NOTE_2_DURATION_S = 0.345
    private const val NOTE_2_DECAY = 7.5

    private const val ATTACK_S = 0.012
    private const val TAIL_FADE_S = 0.015
    private const val TARGET_PEAK = 0.45

    fun generateChimePcm(sampleRateHz: Int = SAMPLE_RATE_HZ): ShortArray {
        val totalSamples = (CHIME_DURATION_MS * sampleRateHz) / 1_000
        val mix = DoubleArray(totalSamples)
        var maxAbs = 0.0

        for (i in 0 until totalSamples) {
            val t = i.toDouble() / sampleRateHz.toDouble()
            var sample = 0.0
            sample += renderNote(t, NOTE_1_START_S, NOTE_1_DURATION_S, NOTE_1_FREQ_HZ, NOTE_1_DECAY)
            sample += renderNote(t, NOTE_2_START_S, NOTE_2_DURATION_S, NOTE_2_FREQ_HZ, NOTE_2_DECAY)

            // Smooth cosine fade-out on the last 15 ms to prevent any click/pop
            val remaining = (totalSamples - 1 - i).toDouble() / sampleRateHz.toDouble()
            if (remaining < TAIL_FADE_S) {
                val u = (remaining / TAIL_FADE_S).coerceIn(0.0, 1.0)
                sample *= 0.5 * (1.0 - cos(PI * u))
            }

            mix[i] = sample
            val abs = kotlin.math.abs(sample)
            if (abs > maxAbs) maxAbs = abs
        }

        val scale = if (maxAbs > 1e-9) (TARGET_PEAK * Short.MAX_VALUE) / maxAbs else 0.0
        return ShortArray(totalSamples) { idx ->
            (mix[idx] * scale).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    private fun renderNote(
        globalTimeS: Double,
        startS: Double,
        durationS: Double,
        freqHz: Double,
        decayRate: Double
    ): Double {
        val localT = globalTimeS - startS
        if (localT < 0.0 || localT > durationS) return 0.0

        val attack = if (localT < ATTACK_S) {
            0.5 * (1.0 - cos(PI * (localT / ATTACK_S)))
        } else {
            1.0
        }
        val env = attack * exp(-localT * decayRate)
        val omega = 2.0 * PI * freqHz * localT
        // Fundamental + warm 2nd & subtle 3rd harmonic (marimba/bell character)
        return env * (sin(omega) + 0.18 * sin(2.0 * omega) + 0.05 * sin(3.0 * omega))
    }
}
