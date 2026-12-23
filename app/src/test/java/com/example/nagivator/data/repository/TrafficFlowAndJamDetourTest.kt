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

    @Test
    fun `computeTotalRouteDelaySeconds caps per-incident outliers, roadworks, and relative to route duration`() {
        val hugeJam = TrafficIncident(
            id = "j_huge",
            roadId = "B57",
            type = TrafficIncidentType.WARNING,
            title = "Stau",
            latitude = 51.70,
            longitude = 6.25,
            delaySeconds = 9_999,
            source = "TomTom"
        )
        val hugeRoadwork = TrafficIncident(
            id = "rw_huge",
            roadId = "B67",
            type = TrafficIncidentType.ROADWORK,
            title = "Baustelle",
            latitude = 51.62,
            longitude = 6.20,
            delaySeconds = 5_000,
            source = "TomTom"
        )
        // Without route duration: hugeJam capped at 45 min (2700s), hugeRoadwork capped at 30 min (1800s) -> 4500s
        assertEquals(4_500, TrafficRepository.computeTotalRouteDelaySeconds(listOf(hugeJam, hugeRoadwork)))
        // With 25 min commute (1500s): total cap = max(1800, 1500 * 1.5) = 2250s
        assertEquals(
            2_250,
            TrafficRepository.computeTotalRouteDelaySeconds(
                incidents = listOf(hugeJam, hugeRoadwork),
                routeBaseDurationSeconds = 1_500.0
            )
        )
    }

    @Test
    fun `TripDiagnosticLogger formatCombinedLogs includes all trips with readable headers`() {
        val trips = listOf(
            "trip_20261222_171500.log" to "[17:15:00] START source=AA\n[17:40:00] END reason=ARRIVED\n",
            "trip_20261222_071000.log" to "[07:10:00] START source=AA\n",
            "trip_20261221_163000.log" to "[16:30:00] START source=AA\n",
            "trip_20261221_070500.log" to "[07:05:00] START source=AA\n",
            "trip_20261220_190000.log" to "[19:00:00] START source=PHONE\n"
        )
        val combined = TripDiagnosticLogger.formatCombinedLogs(trips)
        assertTrue(combined.contains("=== Fahrt 1/5 — 22.12.2026 17:15 (trip_20261222_171500.log) ==="))
        assertTrue(combined.contains("=== Fahrt 5/5 — 20.12.2026 19:00 (trip_20261220_190000.log) ==="))
        assertTrue(combined.contains("END reason=ARRIVED"))
        assertTrue(combined.contains("START source=PHONE"))
        assertEquals("22.12.2026 07:10", TripDiagnosticLogger.formatLogDisplayLabel("trip_20261222_071000.log"))
        assertEquals("custom.log", TripDiagnosticLogger.formatLogDisplayLabel("custom.log"))
    }
}
