package com.example.nagivator.domain

import com.example.nagivator.data.repository.RouteWeatherRepository
import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.RouteResult
import com.example.nagivator.domain.model.TravelMode
import com.example.nagivator.domain.model.WeatherHazardLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteWeatherTest {

    private fun makeRoute(
        distanceMeters: Double,
        durationSeconds: Double = distanceMeters / 28.0,
        mode: TravelMode = TravelMode.CAR,
        isOfflineFallback: Boolean = false
    ): RouteResult {
        // Straight line north-south from 51.73, 6.29 (approx 111 km per degree of latitude)
        val degDelta = (distanceMeters / 1000.0) / 111.0
        val points = (0..10).map { i ->
            LocationPoint(51.73 - degDelta * (i / 10.0), 6.29)
        }
        return RouteResult(
            waypoints = listOf(points.first(), points.last()),
            geometryPoints = points,
            totalDistanceMeters = distanceMeters,
            totalDurationSeconds = durationSeconds,
            mode = mode,
            isOfflineFallback = isOfflineFallback
        )
    }

    @Test
    fun `shouldFetchWeather activates only for online CAR routes at or above 100 km`() {
        assertFalse(RouteWeatherSampler.shouldFetchWeather(makeRoute(99_000.0)))
        assertTrue(RouteWeatherSampler.shouldFetchWeather(makeRoute(100_000.0)))
        assertTrue(RouteWeatherSampler.shouldFetchWeather(makeRoute(350_000.0)))
        assertFalse(RouteWeatherSampler.shouldFetchWeather(makeRoute(150_000.0, mode = TravelMode.FOOT)))
        assertFalse(RouteWeatherSampler.shouldFetchWeather(makeRoute(150_000.0, isOfflineFallback = true)))
    }

    @Test
    fun `sampleRoutePoints scales adaptively between 4 and 10 points with monotonic ETAs`() {
        val medium = RouteWeatherSampler.sampleRoutePoints(makeRoute(135_000.0))
        assertTrue("135 km should have 4..5 points, got ${medium.size}", medium.size in 4..5)
        assertEquals("Start", medium.first().label)
        assertEquals("Ziel", medium.last().label)
        assertEquals(0.0, medium.first().etaOffsetSeconds, 1.0)
        assertTrue(medium.last().etaOffsetSeconds > 3_000.0)

        val veryLong = RouteWeatherSampler.sampleRoutePoints(makeRoute(1_100_000.0))
        assertEquals(RouteWeatherSampler.MAX_SAMPLE_POINTS, veryLong.size)
        for (i in 1 until veryLong.size) {
            assertTrue(veryLong[i].kmFromStart > veryLong[i - 1].kmFromStart)
            assertTrue(veryLong[i].etaOffsetSeconds >= veryLong[i - 1].etaOffsetSeconds)
        }
    }

    @Test
    fun `evaluateHazard flags freezing rain, thunderstorm, fog and storm gusts accurately`() {
        val (iceLevel, iceLabel) = RouteWeatherRepository.evaluateHazard(61, 0.5, 1.2, 20.0)
        assertEquals(WeatherHazardLevel.WARNING, iceLevel)
        assertNotNull(iceLabel)

        val (stormLevel, _) = RouteWeatherRepository.evaluateHazard(95, 18.0, 5.0, 45.0)
        assertEquals(WeatherHazardLevel.WARNING, stormLevel)

        val (fogLevel, _) = RouteWeatherRepository.evaluateHazard(45, 6.0, 0.0, 10.0)
        assertEquals(WeatherHazardLevel.ADVISORY, fogLevel)

        val (gustLevel, _) = RouteWeatherRepository.evaluateHazard(3, 12.0, 0.0, 72.0)
        assertEquals(WeatherHazardLevel.WARNING, gustLevel)

        val (clearLevel, clearLabel) = RouteWeatherRepository.evaluateHazard(0, 19.0, 0.0, 15.0)
        assertEquals(WeatherHazardLevel.NONE, clearLevel)
        assertEquals(null, clearLabel)
    }

    @Test
    fun `findClosestHourIndex picks exact nearest hourly slot`() {
        val hours = listOf(1000L, 4600L, 8200L, 11800L)
        assertEquals(1, RouteWeatherRepository.findClosestHourIndex(hours, 4900L))
        assertEquals(2, RouteWeatherRepository.findClosestHourIndex(hours, 8100L))
    }
}
