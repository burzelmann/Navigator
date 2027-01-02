package com.example.nagivator.car

import androidx.car.app.model.Distance
import com.example.nagivator.data.repository.AppThemeMode
import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.RouteResult
import com.example.nagivator.domain.model.RouteStep
import com.example.nagivator.domain.model.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CarNavigationHelperTest {

    @Test
    fun interpolateAngle_handlesWraparoundShortestPath() {
        assertEquals(0f, CarNavigationHelper.interpolateAngle(350f, 10f, 0.5f), 0.01f)
        assertEquals(0f, CarNavigationHelper.interpolateAngle(10f, 350f, 0.5f), 0.01f)
        assertEquals(90f, CarNavigationHelper.interpolateAngle(0f, 180f, 0.5f), 0.01f)
    }

    @Test
    fun interpolateLocation_interpolatesLatLonAndBearing() {
        val from = LocationPoint(latitude = 51.0, longitude = 6.0, bearing = 350f)
        val to = LocationPoint(latitude = 51.2, longitude = 6.4, bearing = 10f)

        val mid = CarNavigationHelper.interpolateLocation(from, to, 0.5f)
        assertEquals(51.1, mid.latitude, 0.0001)
        assertEquals(6.2, mid.longitude, 0.0001)
        assertEquals(0f, mid.bearing, 0.01f)
    }

    @Test
    fun preserveBearingIfStationary_keepsLastHeadingAtRedLight() {
        val prev = LocationPoint(latitude = 51.0, longitude = 6.0, bearing = 135f, speedMps = 10f)
        val stoppedZero = LocationPoint(latitude = 51.0, longitude = 6.0, bearing = 0f, speedMps = 0f)
        val stoppedDrift90 = LocationPoint(latitude = 51.0, longitude = 6.0, bearing = 225f, speedMps = 0.4f)
        val creepingDrift = LocationPoint(latitude = 51.0, longitude = 6.0, bearing = 45f, speedMps = 1.5f)
        val poorAccuracy = LocationPoint(
            latitude = 51.001,
            longitude = 6.001,
            bearing = 310f,
            speedMps = 6f,
            bearingAccuracyDegrees = 65f
        )
        val moving = LocationPoint(
            latitude = 51.001,
            longitude = 6.001,
            bearing = 90f,
            speedMps = 5f,
            bearingAccuracyDegrees = 10f
        )

        assertEquals(135f, CarNavigationHelper.preserveBearingIfStationary(prev, stoppedZero).bearing, 0.01f)
        assertEquals(135f, CarNavigationHelper.preserveBearingIfStationary(prev, stoppedDrift90).bearing, 0.01f)
        assertEquals(135f, CarNavigationHelper.preserveBearingIfStationary(prev, creepingDrift).bearing, 0.01f)
        assertEquals(135f, CarNavigationHelper.preserveBearingIfStationary(prev, poorAccuracy).bearing, 0.01f)
        assertEquals(90f, CarNavigationHelper.preserveBearingIfStationary(prev, moving).bearing, 0.01f)
    }

    @Test
    fun initialStepIndex_skipsDepartWhenTurnsFollow() {
        val stepsWithTurn = listOf(
            RouteStep("Losfahren", 200.0, 20.0, maneuverType = "depart"),
            RouteStep("Rechts abbiegen", 500.0, 40.0, maneuverType = "turn")
        )
        assertEquals(1, CarNavigationHelper.initialStepIndex(stepsWithTurn))

        val singleStep = listOf(
            RouteStep("Direkt", 200.0, 20.0, maneuverType = "depart")
        )
        assertEquals(0, CarNavigationHelper.initialStepIndex(singleStep))
    }

    @Test
    fun createCarDistance_usesMetersBelow1KmAndKilometersAbove() {
        val shortDist = CarNavigationHelper.createCarDistance(244.0)
        assertEquals(Distance.UNIT_METERS, shortDist.displayUnit)
        assertEquals(240.0, shortDist.displayDistance, 0.01)

        val longDist = CarNavigationHelper.createCarDistance(2450.0)
        assertEquals(Distance.UNIT_KILOMETERS_P1, longDist.displayUnit)
        assertEquals(2.45, longDist.displayDistance, 0.01)
    }

    @Test
    fun remainingPolylineAndEta_scaleProportionally() {
        val p1 = LocationPoint(51.0, 6.0)
        val p2 = LocationPoint(51.01, 6.0)
        val p3 = LocationPoint(51.02, 6.0)

        val fullDist = CarNavigationHelper.remainingPolylineMeters(null, listOf(p1, p2, p3))
        val halfDist = CarNavigationHelper.remainingPolylineMeters(null, listOf(p2, p3))
        assertTrue(fullDist > 2000.0)
        assertEquals(fullDist / 2.0, halfDist, 5.0)

        val route = RouteResult(
            waypoints = listOf(p1, p3),
            geometryPoints = listOf(p2, p3),
            totalDistanceMeters = fullDist,
            totalDurationSeconds = 120.0,
            mode = TravelMode.CAR
        )
        val remainingSec = CarNavigationHelper.estimateRemainingSeconds(route, halfDist)
        assertEquals(60.0, remainingSec, 1.0)
    }

    @Test
    fun remainingPolylineMeters_countsDownMonotonicallyWithoutSawtoothOrVertexJump() {
        val p1 = LocationPoint(51.7000, 6.3000)
        val p2 = LocationPoint(51.7100, 6.3000) // ~1.11 km north
        val p3 = LocationPoint(51.7200, 6.3000) // ~1.11 km further north
        val fullRoute = listOf(p1, p2, p3)
        val trimmedRoute = listOf(p2, p3)

        var prev = Double.MAX_VALUE
        for (step in 0..9) {
            val t = step * 0.1
            val loc = LocationPoint(51.7000 + 0.01 * t, 6.3000, bearing = 0f, speedMps = 20f)
            val rem = CarNavigationHelper.remainingPolylineMeters(loc, fullRoute)
            assertTrue("Expected strictly decreasing remaining distance at t=$t: prev=$prev, rem=$rem", rem < prev)
            prev = rem
        }

        // Crossing p2 from fullRoute into trimmedRoute must be seamless (no sawtooth jump)
        val justBeforeP2 = LocationPoint(51.7099, 6.3000, bearing = 0f, speedMps = 20f)
        val justAfterP2 = LocationPoint(51.7101, 6.3000, bearing = 0f, speedMps = 20f)
        val remBefore = CarNavigationHelper.remainingPolylineMeters(justBeforeP2, fullRoute)
        val remAfter = CarNavigationHelper.remainingPolylineMeters(justAfterP2, trimmedRoute)
        assertTrue("Expected small continuous decrease across vertex: before=$remBefore, after=$remAfter", remAfter < remBefore && (remBefore - remAfter) < 35.0)
    }

    @Test
    fun remainingPolylineMeters_ignoresSmallLateralGpsJitter() {
        val p1 = LocationPoint(51.7000, 6.3000)
        val p2 = LocationPoint(51.7100, 6.3000)
        val onCenter = LocationPoint(51.7050, 6.3000, bearing = 0f, speedMps = 15f)
        // ~0.00022 deg lon at 51.7 deg lat is ~15 m east
        val jitterEast = LocationPoint(51.7050, 6.30022, bearing = 0f, speedMps = 15f)
        val jitterWest = LocationPoint(51.7050, 6.29978, bearing = 0f, speedMps = 15f)

        val dCenter = CarNavigationHelper.remainingPolylineMeters(onCenter, listOf(p1, p2))
        val dEast = CarNavigationHelper.remainingPolylineMeters(jitterEast, listOf(p1, p2))
        val dWest = CarNavigationHelper.remainingPolylineMeters(jitterWest, listOf(p1, p2))
        assertEquals(dCenter, dEast, 1.0)
        assertEquals(dCenter, dWest, 1.0)
    }

    @Test
    fun remainingPolylineMeters_outAndBackRoute_respectsHeadingDirection() {
        val a = LocationPoint(51.7000, 6.3000)
        val b = LocationPoint(51.7100, 6.3000)
        val outAndBack = listOf(a, b, a)
        val fullLength = CarNavigationHelper.remainingPolylineMeters(null, outAndBack)

        // Heading north outbound halfway from A to B -> ~75% of full route remains
        val outboundMid = LocationPoint(51.7050, 6.3000, bearing = 0f, speedMps = 12f)
        val remOutbound = CarNavigationHelper.remainingPolylineMeters(outboundMid, outAndBack)
        assertEquals(fullLength * 0.75, remOutbound, 15.0)

        // Heading south returning halfway from B to A -> ~25% of full route remains
        val returnMid = LocationPoint(51.7050, 6.3000, bearing = 180f, speedMps = 12f)
        val remReturn = CarNavigationHelper.remainingPolylineMeters(returnMid, outAndBack)
        assertEquals(fullLength * 0.25, remReturn, 15.0)
    }

    @Test
    fun formatRemainingDistanceAndDuration_useGermanFormatting() {
        assertEquals("0 m", CarNavigationHelper.formatRemainingDistance(0.0))
        assertEquals("240 m", CarNavigationHelper.formatRemainingDistance(244.0))
        assertEquals("12,5 km", CarNavigationHelper.formatRemainingDistance(12_450.0))
        assertEquals("< 1 Minute", CarNavigationHelper.formatRemainingDuration(0.0))
        assertEquals("< 1 Minute", CarNavigationHelper.formatRemainingDuration(25.0))
        assertEquals("< 1 Minute", CarNavigationHelper.formatRemainingDuration(59.4))
        assertEquals("1 Min.", CarNavigationHelper.formatRemainingDuration(60.0))
        assertEquals("45 Min.", CarNavigationHelper.formatRemainingDuration(45 * 60.0))
        assertEquals("1 Std. 15 Min.", CarNavigationHelper.formatRemainingDuration(75 * 60.0))
    }

    @Test
    fun formatSearchSubtitle_includesDistanceWhenGpsAvailable() {
        val current = LocationPoint(51.466, 6.45, name = "Start")
        val dest = LocationPoint(51.466, 6.45, name = "Aldi", address = "Rheurdt, Deutschland")
        val subtitleWithGps = CarNavigationHelper.formatSearchSubtitle(current, dest)
        assertEquals("0 m • Rheurdt, Deutschland", subtitleWithGps)

        val subtitleWithoutGps = CarNavigationHelper.formatSearchSubtitle(null, dest)
        assertEquals("Rheurdt, Deutschland", subtitleWithoutGps)
    }

    @Test
    fun nextThemeMode_cyclesSystemAmbientLightDark() {
        assertEquals(AppThemeMode.AMBIENT_LIGHT, CarNavigationHelper.nextThemeMode(AppThemeMode.SYSTEM))
        assertEquals(AppThemeMode.LIGHT, CarNavigationHelper.nextThemeMode(AppThemeMode.AMBIENT_LIGHT))
        assertEquals(AppThemeMode.DARK, CarNavigationHelper.nextThemeMode(AppThemeMode.LIGHT))
        assertEquals(AppThemeMode.SYSTEM, CarNavigationHelper.nextThemeMode(AppThemeMode.DARK))
    }

    @Test
    fun distanceToPolyline_midpointOnLongStraightRoad_isNearZero() {
        // Two vertices ~1.1 km apart along a straight north-south rural road
        val p1 = LocationPoint(51.7000, 6.3000)
        val p2 = LocationPoint(51.7100, 6.3000)
        val midpoint = LocationPoint(51.7050, 6.3000)

        val (dist, idx) = CarNavigationHelper.distanceToPolyline(midpoint, listOf(p1, p2))
        assertEquals(0, idx)
        assertTrue("Expected < 2m on segment midpoint, got $dist", dist < 2f)
    }

    @Test
    fun distanceToPolyline_offRoutePoint_returnsPerpendicularDistance() {
        val p1 = LocationPoint(51.7000, 6.3000)
        val p2 = LocationPoint(51.7100, 6.3000)
        // ~0.0015 deg lon at 51.7 deg lat is ~103 m east of the road
        val offRoute = LocationPoint(51.7050, 6.3015)

        val (dist, _) = CarNavigationHelper.distanceToPolyline(offRoute, listOf(p1, p2))
        assertTrue("Expected ~103m off-route, got $dist", dist in 90f..120f)
    }

    @Test
    fun targetZoomForSpeed_appliesSpeedTiersAndHysteresis() {
        assertEquals(17, CarNavigationHelper.targetZoomForSpeed(5.0f, 16)) // 18 km/h -> 17
        assertEquals(16, CarNavigationHelper.targetZoomForSpeed(15.0f, 17)) // 54 km/h -> 16
        assertEquals(15, CarNavigationHelper.targetZoomForSpeed(28.0f, 16)) // 100.8 km/h -> 15
        // Deadband at 35 km/h (~9.7 m/s) preserves currentZoom
        assertEquals(17, CarNavigationHelper.targetZoomForSpeed(9.7f, 17))
        assertEquals(16, CarNavigationHelper.targetZoomForSpeed(9.7f, 16))
    }

    @Test
    fun nextMapColorScheme_cyclesAllSchemes() {
        val first = com.example.nagivator.data.repository.MapColorScheme.GRAPHITE
        val second = CarNavigationHelper.nextMapColorScheme(first)
        val third = CarNavigationHelper.nextMapColorScheme(second)
        val fourth = CarNavigationHelper.nextMapColorScheme(third)
        val back = CarNavigationHelper.nextMapColorScheme(fourth)
        assertEquals(com.example.nagivator.data.repository.MapColorScheme.MIDNIGHT_BLUE, second)
        assertEquals(com.example.nagivator.data.repository.MapColorScheme.WARM_AMBER, third)
        assertEquals(com.example.nagivator.data.repository.MapColorScheme.HIGH_CONTRAST, fourth)
        assertEquals(first, back)
    }

    @Test
    fun targetZoomForNavigation_zoomsInBeforeRoundaboutsJunctionsAndTurns() {
        // Highway speed (108 km/h = 30 m/s) -> base zoom 15
        assertEquals(15, CarNavigationHelper.targetZoomForNavigation(30f, 15, "turn", 900.0))
        // Complex junction (fork / off ramp / roundabout) zooms in early: 16 at 450m, 17 at 200m, 18 at 100m
        assertEquals(16, CarNavigationHelper.targetZoomForNavigation(30f, 15, "fork", 450.0))
        assertEquals(17, CarNavigationHelper.targetZoomForNavigation(30f, 16, "off ramp", 200.0))
        assertEquals(18, CarNavigationHelper.targetZoomForNavigation(16f, 17, "roundabout", 90.0))
        // Regular turn within 220m zooms to at least 17 even at rural speed (60 km/h)
        assertEquals(17, CarNavigationHelper.targetZoomForNavigation(16.6f, 16, "turn", 180.0))
    }

    @Test
    fun pruneRemainingWaypoints_dropsSyntheticBypassesAndPassedIntermediates() {
        val start = LocationPoint(51.7732, 6.2923, "Kalkar")
        val bypass1 = LocationPoint(51.7500, 6.3200, "Umleitung 1")
        val bypass2 = LocationPoint(51.7450, 6.3250, "Umleitung 2")
        val synth = LocationPoint(51.7400, 6.3100, "Ausweichpunkt")
        val passedStop = LocationPoint(51.7200, 6.2600, "Tankstelle Passed")
        val aheadStop = LocationPoint(51.6700, 6.2200, "Bäcker Ahead")
        val dest = LocationPoint(51.6195, 6.1990, "Weeze")

        val route = RouteResult(
            waypoints = listOf(start, bypass1, bypass2, synth, passedStop, aheadStop, dest),
            geometryPoints = listOf(start, passedStop, LocationPoint(51.7000, 6.2400), aheadStop, dest),
            totalDistanceMeters = 25_000.0,
            totalDurationSeconds = 1_500.0,
            mode = com.example.nagivator.domain.model.TravelMode.CAR
        )
        val currentLoc = LocationPoint(51.6950, 6.2380)

        val pruned = CarNavigationHelper.pruneRemainingWaypoints(currentLoc, route)
        assertEquals(3, pruned.size)
        assertEquals("Mein Standort", pruned[0].name)
        assertEquals("Bäcker Ahead", pruned[1].name)
        assertEquals("Weeze", pruned[2].name)
    }

    @Test
    fun pruneRemainingWaypoints_dropsIntermediateWithin250m() {
        val start = LocationPoint(51.7732, 6.2923, "Start")
        val nearStop = LocationPoint(51.7008, 6.2400, "Zwischenstopp")
        val dest = LocationPoint(51.6195, 6.1990, "Ziel")
        val route = RouteResult(
            waypoints = listOf(start, nearStop, dest),
            geometryPoints = listOf(start, nearStop, dest),
            totalDistanceMeters = 20_000.0,
            totalDurationSeconds = 1_200.0,
            mode = com.example.nagivator.domain.model.TravelMode.CAR
        )
        // ~90 m away from nearStop
        val pruned = CarNavigationHelper.pruneRemainingWaypoints(LocationPoint(51.7000, 6.2400), route)
        assertEquals(2, pruned.size)
        assertEquals("Ziel", pruned[1].name)
    }
}

