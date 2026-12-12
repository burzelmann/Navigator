package com.example.nagivator.domain

import java.util.Calendar
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure JVM offline solar elevation calculator (NOAA simplified equation, < 0.5° accuracy).
 * Used by [AppThemeMode.AMBIENT_LIGHT] to switch automatically to dark mode after sunset
 * and back to light mode after sunrise without any network requests or permissions.
 */
object SolarPositionHelper {

    const val DARK_THRESHOLD_DEG = -2.0   // Just after sunset / before sunrise
    const val LIGHT_THRESHOLD_DEG = 1.0   // Hysteresis band to avoid twilight flickering

    /**
     * Returns the sun's elevation angle in degrees above the horizon at [latitude], [longitude]
     * for the given UTC [epochMillis]. Negative values mean the sun is below the horizon.
     */
    fun solarElevationDegrees(
        latitude: Double,
        longitude: Double,
        epochMillis: Long
    ): Double {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            timeInMillis = epochMillis
        }
        val dayOfYear = cal.get(Calendar.DAY_OF_YEAR)
        val utcHours = cal.get(Calendar.HOUR_OF_DAY) +
            cal.get(Calendar.MINUTE) / 60.0 +
            cal.get(Calendar.SECOND) / 3600.0

        // Fractional year gamma (radians)
        val gamma = (2.0 * PI / 365.0) * (dayOfYear - 1 + (utcHours - 12.0) / 24.0)

        // Equation of time (minutes)
        val eqTime = 229.18 * (
            0.000075 +
                0.001868 * cos(gamma) -
                0.032077 * sin(gamma) -
                0.014615 * cos(2.0 * gamma) -
                0.040849 * sin(2.0 * gamma)
            )

        // Solar declination angle (radians)
        val decl = 0.006918 -
            0.399912 * cos(gamma) +
            0.070257 * sin(gamma) -
            0.006758 * cos(2.0 * gamma) +
            0.000907 * sin(2.0 * gamma) -
            0.002697 * cos(3.0 * gamma) +
            0.00148 * sin(3.0 * gamma)

        // True solar time (minutes)
        val trueSolarTimeMin = (utcHours * 60.0 + eqTime + 4.0 * longitude + 1440.0) % 1440.0
        val hourAngleDeg = trueSolarTimeMin / 4.0 - 180.0
        val hourAngleRad = Math.toRadians(hourAngleDeg)
        val latRad = Math.toRadians(latitude)

        val sinElev = (sin(latRad) * sin(decl) + cos(latRad) * cos(decl) * cos(hourAngleRad))
            .coerceIn(-1.0, 1.0)
        return Math.toDegrees(asin(sinElev))
    }

    /**
     * Evaluates whether it is astronomically dark at [latitude], [longitude], [epochMillis],
     * applying a hysteresis band ([-2.0°, +1.0°]) when [previouslyDark] is supplied.
     */
    fun isAstronomicallyDark(
        latitude: Double,
        longitude: Double,
        epochMillis: Long,
        previouslyDark: Boolean = false
    ): Boolean {
        val elev = solarElevationDegrees(latitude, longitude, epochMillis)
        return if (previouslyDark) {
            elev < LIGHT_THRESHOLD_DEG
        } else {
            elev <= DARK_THRESHOLD_DEG
        }
    }
}
