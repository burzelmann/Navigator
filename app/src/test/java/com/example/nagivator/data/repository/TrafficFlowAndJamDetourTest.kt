package com.example.nagivator.data.repository

import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.RouteResult
import com.example.nagivator.domain.model.TrafficIncident
import com.example.nagivator.domain.model.TrafficIncidentType
import com.example.nagivator.domain.model.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrafficFlowAndJamDetourTest {

    @Test
    fun `buildTomTomFlowTileUrl selects day and night styles and hides without key`() {
        assertNull(TrafficRepository.buildTomTomFlowTileUrl("", isDark = false))
        assertNull(TrafficRepository.buildTomTomFlowTileUrl("   ", isDark = true))

        val dayUrl = TrafficRepository.buildTomTomFlowTileUrl("abc123", isDark = false)
        assertEquals(
            "https://api.tomtom.com/traffic/map/4/tile/flow/relative0/{z}/{x}/{y}.png?key=abc123",
            dayUrl
        )
        val nightUrl = TrafficRepository.buildTomTomFlowTileUrl("abc123", isDark = true)
        assertEquals(
            "https://api.tomtom.com/traffic/map/4/tile/flow/relative0-dark/{z}/{x}/{y}.png?key=abc123",
            nightUrl
        )
    }

    @Test
    fun `UserSettings isTrafficFlowActive respects key, toggle, and offline mode`() {
        assertFalse(UserSettings(tomtomApiKey = "", showTrafficFlowLayer = true, offlineModeEnabled = false).isTrafficFlowActive)
        assertFalse(UserSettings(tomtomApiKey = "key", showTrafficFlowLayer = false, offlineModeEnabled = false).isTrafficFlowActive)
        assertFalse(UserSettings(tomtomApiKey = "key", showTrafficFlowLayer = true, offlineModeEnabled = true).isTrafficFlowActive)
        assertTrue(UserSettings(tomtomApiKey = "key", showTrafficFlowLayer = true, offlineModeEnabled = false).isTrafficFlowActive)
    }

    @Test
    fun `computeTotalRouteDelaySeconds deduplicates overlapping jams and caps total`() {
        val jamA = TrafficIncident(
            id = "j1",
            roadId = "A57",
            type = TrafficIncidentType.WARNING,
            title = "Stau",
            latitude = 51.5000,
            longitude = 6.6000,
            delaySeconds = 300,
            source = "Autobahn"
        )
        // Within ~200 m of jamA, higher delay -> should replace jamA rather than double-count
        val jamADup = jamA.copy(id = "j2", latitude = 51.5015, delaySeconds = 420, source = "TomTom")
        // Separate jam far away (~20 km south)
        val jamB = jamA.copy(id = "j3", latitude = 51.3000, delaySeconds = 180)
        // Closure entry should NOT be counted in delay sum
        val closure = jamA.copy(id = "c1", type = TrafficIncidentType.CLOSURE, latitude = 51.1000, delaySeconds = 900)

        assertEquals(600, TrafficRepository.computeTotalRouteDelaySeconds(listOf(jamA, jamADup, jamB, closure)))
        assertEquals(500, TrafficRepository.computeTotalRouteDelaySeconds(listOf(jamA, jamADup, jamB), maxCapSeconds = 500))
    }

    @Test
    fun `evaluateJamDetourSavingSeconds requires at least 5 minutes net saving`() {
        assertNull(TrafficRepository.evaluateJamDetourSavingSeconds(1800.0, 1550.0)) // 250 s < 300 s
        assertEquals(300, TrafficRepository.evaluateJamDetourSavingSeconds(1800.0, 1500.0))
        assertEquals(660, TrafficRepository.evaluateJamDetourSavingSeconds(2400.0, 1740.0))
    }

    @Test
    fun `RouteResult formattedDuration and effectiveDurationSeconds include trafficDelaySeconds`() {
        val route = RouteResult(
            waypoints = listOf(LocationPoint(51.7, 6.2), LocationPoint(51.2, 6.7)),
            geometryPoints = emptyList(),
            totalDistanceMeters = 80_000.0,
            totalDurationSeconds = 3_600.0, // 60 min
            mode = TravelMode.CAR,
            trafficDelaySeconds = 900 // +15 min
        )
        assertEquals(4_500.0, route.effectiveDurationSeconds, 1e-6)
        assertEquals(15, route.trafficDelayMinutes)
        assertEquals("1 Std. 15 Min.", route.formattedDuration)
    }
}
