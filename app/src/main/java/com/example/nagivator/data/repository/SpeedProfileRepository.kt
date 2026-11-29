package com.example.nagivator.data.repository

import android.content.Context
import com.example.nagivator.domain.model.RouteStep
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class RoadSpeedClass(
    val label: String,
    val defaultKmh: Double,
    val minSampleKmh: Double,
    val maxSampleKmh: Double
) {
    MOTORWAY("Autobahn", defaultKmh = 120.0, minSampleKmh = 80.0, maxSampleKmh = 175.0),
    RURAL("Landstraße", defaultKmh = 75.0, minSampleKmh = 48.0, maxSampleKmh = 115.0),
    URBAN("Innerorts", defaultKmh = 38.0, minSampleKmh = 20.0, maxSampleKmh = 65.0)
}

data class LearnedSpeedProfile(
    val motorwayKmh: Double = RoadSpeedClass.MOTORWAY.defaultKmh,
    val ruralKmh: Double = RoadSpeedClass.RURAL.defaultKmh,
    val urbanKmh: Double = RoadSpeedClass.URBAN.defaultKmh,
    val motorwaySamples: Int = 0,
    val ruralSamples: Int = 0,
    val urbanSamples: Int = 0
) {
    val totalSamples: Int get() = motorwaySamples + ruralSamples + urbanSamples

    fun effectiveSpeedKmh(roadClass: RoadSpeedClass): Double = when (roadClass) {
        RoadSpeedClass.MOTORWAY -> motorwayKmh
        RoadSpeedClass.RURAL -> ruralKmh
        RoadSpeedClass.URBAN -> urbanKmh
    }
}

/**
 * Pure on-device EMA learner for personal driving speeds per road class (Motorway / Rural / Urban).
 * Only active when the user explicitly opts in (`UserSettings.learnSpeedProfileEnabled == true`).
 *
 * Even when learning is disabled, [calibrateStepDurationSeconds] provides a realistic baseline
 * calibration for German motorways (~120 km/h instead of OSRM's overly conservative ~107 km/h).
 */
class SpeedProfileRepository private constructor(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _profile = MutableStateFlow(loadProfile())
    val profile: StateFlow<LearnedSpeedProfile> = _profile.asStateFlow()

    private var lastSampleMs = 0L

    private fun loadProfile(): LearnedSpeedProfile {
        return LearnedSpeedProfile(
            motorwayKmh = prefs.getFloat("motorway_kmh", RoadSpeedClass.MOTORWAY.defaultKmh.toFloat()).toDouble(),
            ruralKmh = prefs.getFloat("rural_kmh", RoadSpeedClass.RURAL.defaultKmh.toFloat()).toDouble(),
            urbanKmh = prefs.getFloat("urban_kmh", RoadSpeedClass.URBAN.defaultKmh.toFloat()).toDouble(),
            motorwaySamples = prefs.getInt("motorway_samples", 0),
            ruralSamples = prefs.getInt("rural_samples", 0),
            urbanSamples = prefs.getInt("urban_samples", 0)
        )
    }

    /**
     * Records a live driving speed sample (throttled to 1 sample per 5 seconds) when opt-in is active.
     * Ignores traffic jams / stops below [RoadSpeedClass.minSampleKmh] so congestion never skews the profile.
     */
    fun recordLiveSpeedSample(
        step: RouteStep,
        speedMps: Float,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (!UserSettingsRepository.isLearnSpeedProfileEnabled) return
        if (nowMs - lastSampleMs < SAMPLE_INTERVAL_MS) return

        val speedKmh = speedMps * 3.6
        val roadClass = classifyStep(step)
        if (speedKmh < roadClass.minSampleKmh || speedKmh > roadClass.maxSampleKmh) return

        lastSampleMs = nowMs
        val current = _profile.value
        val updated = applyEmaSample(current, roadClass, speedKmh)
        persist(updated)
        _profile.value = updated
    }

    fun reset() {
        prefs.edit().clear().apply()
        val fresh = LearnedSpeedProfile()
        _profile.value = fresh
        latestSnapshot = fresh
    }

    private fun persist(p: LearnedSpeedProfile) {
        latestSnapshot = p
        prefs.edit()
            .putFloat("motorway_kmh", p.motorwayKmh.toFloat())
            .putFloat("rural_kmh", p.ruralKmh.toFloat())
            .putFloat("urban_kmh", p.urbanKmh.toFloat())
            .putInt("motorway_samples", p.motorwaySamples)
            .putInt("rural_samples", p.ruralSamples)
            .putInt("urban_samples", p.urbanSamples)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "learned_speed_profile_prefs"
        private const val SAMPLE_INTERVAL_MS = 5_000L
        private const val EMA_ALPHA = 0.04 // Smooth adaptation (~25 free-flow samples to shift noticeably)
        private const val MIN_SAMPLES_TO_APPLY = 8
        private val MOTORWAY_REF_REGEX = Regex("""\bA\s?\d{1,3}\b""")

        @Volatile
        private var INSTANCE: SpeedProfileRepository? = null

        @Volatile
        var latestSnapshot: LearnedSpeedProfile = LearnedSpeedProfile()
            private set

        fun getInstance(context: Context): SpeedProfileRepository {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: SpeedProfileRepository(context.applicationContext).also {
                    INSTANCE = it
                    latestSnapshot = it.profile.value
                }
            }
        }

        fun classifyStep(step: RouteStep): RoadSpeedClass {
            val ref = step.roadRef.trim()
            val instr = step.instruction
            val osrmKmh = if (step.durationSeconds > 1.0 && step.distanceMeters > 20.0) {
                (step.distanceMeters / step.durationSeconds) * 3.6
            } else {
                0.0
            }

            if (MOTORWAY_REF_REGEX.containsMatchIn(ref) ||
                MOTORWAY_REF_REGEX.containsMatchIn(instr) ||
                osrmKmh >= 92.0
            ) {
                return RoadSpeedClass.MOTORWAY
            }
            if (osrmKmh >= 55.0) {
                return RoadSpeedClass.RURAL
            }
            return RoadSpeedClass.URBAN
        }

        fun applyEmaSample(
            current: LearnedSpeedProfile,
            roadClass: RoadSpeedClass,
            sampleKmh: Double
        ): LearnedSpeedProfile {
            val clamped = sampleKmh.coerceIn(roadClass.minSampleKmh, roadClass.maxSampleKmh)
            return when (roadClass) {
                RoadSpeedClass.MOTORWAY -> {
                    val next = if (current.motorwaySamples == 0) {
                        current.motorwayKmh * 0.8 + clamped * 0.2
                    } else {
                        current.motorwayKmh * (1.0 - EMA_ALPHA) + clamped * EMA_ALPHA
                    }
                    current.copy(motorwayKmh = next, motorwaySamples = current.motorwaySamples + 1)
                }
                RoadSpeedClass.RURAL -> {
                    val next = if (current.ruralSamples == 0) {
                        current.ruralKmh * 0.8 + clamped * 0.2
                    } else {
                        current.ruralKmh * (1.0 - EMA_ALPHA) + clamped * EMA_ALPHA
                    }
                    current.copy(ruralKmh = next, ruralSamples = current.ruralSamples + 1)
                }
                RoadSpeedClass.URBAN -> {
                    val next = if (current.urbanSamples == 0) {
                        current.urbanKmh * 0.8 + clamped * 0.2
                    } else {
                        current.urbanKmh * (1.0 - EMA_ALPHA) + clamped * EMA_ALPHA
                    }
                    current.copy(urbanKmh = next, urbanSamples = current.urbanSamples + 1)
                }
            }
        }

        /**
         * Calibrates an OSRM step duration (in seconds) using:
         * 1. Baseline German motorway correction (~120 km/h instead of OSRM's ~107 km/h)
         * 2. Optional learned user speed per road class when [useLearnedProfile] is true and
         *    at least [MIN_SAMPLES_TO_APPLY] free-flow samples were recorded for that road class.
         */
        fun calibrateStepDurationSeconds(
            step: RouteStep,
            carTimeFactor: Double = 1.0,
            useLearnedProfile: Boolean = UserSettingsRepository.isLearnSpeedProfileEnabled,
            profile: LearnedSpeedProfile = latestSnapshot
        ): Double {
            if (step.durationSeconds <= 0.0) return 0.0
            val roadClass = classifyStep(step)
            val osrmKmh = if (step.distanceMeters > 20.0) {
                (step.distanceMeters / step.durationSeconds) * 3.6
            } else {
                0.0
            }

            // 1. Baseline German motorway calibration (OSRM car.lua averages ~105-108 km/h on Autobahn)
            var adjustedSec = step.durationSeconds
            if (roadClass == RoadSpeedClass.MOTORWAY && osrmKmh in 90.0..116.0 && step.distanceMeters >= 500.0) {
                val targetBaselineKmh = RoadSpeedClass.MOTORWAY.defaultKmh // 120 km/h Richtgeschwindigkeit
                adjustedSec = step.durationSeconds * (osrmKmh / targetBaselineKmh)
            }

            // 2. Apply learned personal speed factor if opted-in and enough samples exist
            if (useLearnedProfile) {
                val samples = when (roadClass) {
                    RoadSpeedClass.MOTORWAY -> profile.motorwaySamples
                    RoadSpeedClass.RURAL -> profile.ruralSamples
                    RoadSpeedClass.URBAN -> profile.urbanSamples
                }
                if (samples >= MIN_SAMPLES_TO_APPLY) {
                    val learnedKmh = profile.effectiveSpeedKmh(roadClass)
                    val ratio = (roadClass.defaultKmh / learnedKmh).coerceIn(0.75, 1.30)
                    adjustedSec *= ratio
                }
            }

            return (adjustedSec * carTimeFactor).coerceAtLeast(0.0)
        }
    }
}
