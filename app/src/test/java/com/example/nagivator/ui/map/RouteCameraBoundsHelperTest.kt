package com.example.nagivator.ui.map

import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.RouteResult
import com.example.nagivator.domain.model.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteCameraBoundsHelperTest {

    private fun route(
        waypoints: List<LocationPoint>,
        geometry: List<LocationPoint>
    ) = RouteResult(
        waypoints = waypoints,
        geometryPoints = geometry,
        totalDistanceMeters = 10_000.0,
        totalDurationSeconds = 600.0,
        mode = TravelMode.CAR
    )

    @Test
    fun `returns empty list when active route is null`() {
        val alt = route(
            waypoints = listOf(LocationPoint(51.0, 6.0)),
            geometry = listOf(LocationPoint(51.0, 6.0), LocationPoint(51.1, 6.1))
        )
        assertTrue(RouteCameraBoundsHelper.collectPreviewPoints(null, listOf(alt)).isEmpty())
    }

    @Test
    fun `includes geometry and waypoints of active and alternative routes without duplicating active route`() {
        val start = LocationPoint(51.7732, 6.2924)
        val end = LocationPoint(50.9375, 6.9603)
        val viaWest = LocationPoint(51.3500, 6.1000)
        val viaEast = LocationPoint(51.3500, 7.2000)

        val primary = route(
            waypoints = listOf(start, end),
            geometry = listOf(start, viaWest, end)
        )
        val alternative = route(
            waypoints = listOf(start, end),
            geometry = listOf(start, viaEast, end)
        )

        val collected = RouteCameraBoundsHelper.collectPreviewPoints(
            activeRoute = primary,
            alternativeRoutes = listOf(primary, alternative)
        )

        assertTrue(collected.contains(start))
        assertTrue(collected.contains(end))
        assertTrue(collected.contains(viaWest))
        assertTrue(collected.contains(viaEast))
        // primary (3 geo + 2 wp) + alternative (3 geo + 2 wp) = 10, primary not duplicated
        assertEquals(10, collected.size)
    }
}
