package com.example.nagivator.domain

import com.example.nagivator.car.CarNavigationHelper
import com.example.nagivator.data.repository.AmbientLightHysteresis
import com.example.nagivator.data.repository.AppThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class AmbientLightThemeTest {

    private fun utcMillis(year: Int, monthZeroBased: Int, day: Int, hourUtc: Int, minute: Int = 0): Long {
        return Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            set(year, monthZeroBased, day, hourUtc, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    @Test
    fun `solar elevation correctly distinguishes day and night in Kalkar Germany`() {
        val lat = 51.7388
        val lon = 6.2927

        // Dec 12, 12:00 UTC (13:00 CET) -> sun clearly above horizon (~15°)
        val winterNoon = utcMillis(2026, Calendar.DECEMBER, 12, 12, 0)
        assertTrue(SolarPositionHelper.solarElevationDegrees(lat, lon, winterNoon) > 10.0)
        assertFalse(SolarPositionHelper.isAstronomicallyDark(lat, lon, winterNoon))

        // Dec 12, 16:30 UTC (17:30 CET) -> well after winter sunset (~16:25 CET)
        val winterEvening = utcMillis(2026, Calendar.DECEMBER, 12, 16, 30)
        assertTrue(SolarPositionHelper.solarElevationDegrees(lat, lon, winterEvening) < -5.0)
        assertTrue(SolarPositionHelper.isAstronomicallyDark(lat, lon, winterEvening))

        // Jun 21, 18:00 UTC (20:00 CEST) -> summer evening, sun still well above horizon
        val summerEvening = utcMillis(2026, Calendar.JUNE, 21, 18, 0)
        assertTrue(SolarPositionHelper.solarElevationDegrees(lat, lon, summerEvening) > 8.0)
        assertFalse(SolarPositionHelper.isAstronomicallyDark(lat, lon, summerEvening))

        // Jun 21, 00:00 UTC (02:00 CEST) -> midnight, dark
        val summerNight = utcMillis(2026, Calendar.JUNE, 21, 0, 0)
        assertTrue(SolarPositionHelper.isAstronomicallyDark(lat, lon, summerNight))
    }

    @Test
    fun `ambient light hysteresis ignores brief shadows and switches cleanly in tunnels`() {
        val h = AmbientLightHysteresis(
            darkThresholdLux = 25f,
            lightThresholdLux = 120f,
            darkConfirmMs = 2_000L,
            lightConfirmMs = 2_500L
        )

        // Bright daylight
        assertFalse(h.onLuxSample(500f, 0L))

        // Brief shadow under a bridge (1.2 s) -> must NOT switch to dark
        assertFalse(h.onLuxSample(10f, 1_000L))
        assertFalse(h.onLuxSample(8f, 2_200L))
        assertFalse(h.onLuxSample(400f, 2_500L))

        // Entering a tunnel (>= 2.0 s below 25 lux) -> switches to dark
        assertFalse(h.onLuxSample(12f, 5_000L))
        assertFalse(h.onLuxSample(10f, 6_500L))
        assertTrue(h.onLuxSample(9f, 7_100L))

        // Tunnel ceiling lamps (~80 lux, still below 120 lux) -> stays dark!
        assertTrue(h.onLuxSample(80f, 10_000L))
        assertTrue(h.onLuxSample(95f, 15_000L))

        // Exiting tunnel into bright daylight (>= 2.5 s above 120 lux) -> switches back to light
        assertTrue(h.onLuxSample(300f, 20_000L))
        assertTrue(h.onLuxSample(350f, 22_000L))
        assertFalse(h.onLuxSample(400f, 22_600L))
    }

    @Test
    fun `nextThemeMode cycles through all 4 modes including AMBIENT_LIGHT`() {
        assertEquals(AppThemeMode.AMBIENT_LIGHT, CarNavigationHelper.nextThemeMode(AppThemeMode.SYSTEM))
        assertEquals(AppThemeMode.LIGHT, CarNavigationHelper.nextThemeMode(AppThemeMode.AMBIENT_LIGHT))
        assertEquals(AppThemeMode.DARK, CarNavigationHelper.nextThemeMode(AppThemeMode.LIGHT))
        assertEquals(AppThemeMode.SYSTEM, CarNavigationHelper.nextThemeMode(AppThemeMode.DARK))
    }
}
