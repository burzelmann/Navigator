package com.example.nagivator.data.repository

import com.example.nagivator.domain.model.CorridorPoiResult
import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.PoiSearchCategory
import com.example.nagivator.domain.model.RouteResult
import com.example.nagivator.domain.model.RouteStep
import com.example.nagivator.domain.model.TravelMode
import com.example.nagivator.service.NavigationForegroundService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteCorridorPoiTest {

    @Test
    fun `sampleCorridorAnchors picks evenly spaced points from remaining route`() {
        val geom = (0..10).map { i -> LocationPoint(51.70 + i * 0.01, 6.25) }
        val route = RouteResult(
            waypoints = listOf(geom.first(), geom.last()),
            geometryPoints = geom,
            totalDistanceMeters = 11_000.0,
            totalDurationSeconds = 900.0,
            mode = TravelMode.CAR
        )
        val anchors = RouteCorridorPoiRepository.sampleCorridorAnchors(
            route = route,
            currentLocation = geom[2],
            maxAnchors = 3
        )
        assertEquals(3, anchors.size)
        assertEquals(geom[2].latitude, anchors.first().latitude, 1e-4)
        assertEquals(geom.last().latitude, anchors.last().latitude, 1e-4)
    }

    @Test
    fun `estimateDetour computes rounded round-trip km and minimum 1 min`() {
        val (km0, min0) = RouteCorridorPoiRepository.estimateDetour(0.0)
        assertEquals(0.0, km0, 1e-6)
        assertEquals(1, min0)

        val (km1, min1) = RouteCorridorPoiRepository.estimateDetour(500.0)
        assertEquals(1.2, km1, 1e-6)
        assertEquals(2, min1)
    }

    @Test
    fun `parseOverpassPoisJson handles node and way center with address and opening hours`() {
        val json = """
            {
              "elements": [
                {
                  "type": "node",
                  "id": 101,
                  "lat": 51.741,
                  "lon": 6.291,
                  "tags": {
                    "name": "Rewe Kalkar",
                    "shop": "supermarket",
                    "addr:street": "Gocher Straße",
                    "addr:housenumber": "12",
                    "addr:city": "Kalkar",
                    "opening_hours": "Mo-Sa 07:00-22:00"
                  }
                },
                {
                  "type": "way",
                  "id": 202,
                  "center": { "lat": 51.745, "lon": 6.293 },
                  "tags": {
                    "operator": "Aldi Süd",
                    "shop": "supermarket"
                  }
                }
              ]
            }
        """.trimIndent()

        val parsed = RouteCorridorPoiRepository.parseOverpassPoisJson(json, PoiSearchCategory.SUPERMARKET)
        assertEquals(2, parsed.size)
        assertEquals("Rewe Kalkar", parsed[0].name)
        assertTrue(parsed[0].subtitle.contains("Gocher Straße 12, Kalkar"))
        assertTrue(parsed[0].subtitle.contains("Mo-Sa 07:00-22:00"))
        assertEquals("Aldi Süd", parsed[1].name)
        assertEquals(51.745, parsed[1].latitude, 1e-4)
    }

    @Test
    fun `rankAlongRoute filters out distant candidates, deduplicates and sorts by smallest detour`() {
        val route = RouteResult(
            waypoints = listOf(LocationPoint(51.70, 6.25), LocationPoint(51.80, 6.25)),
            geometryPoints = listOf(LocationPoint(51.70, 6.25), LocationPoint(51.80, 6.25)),
            totalDistanceMeters = 11_100.0,
            totalDurationSeconds = 600.0,
            mode = TravelMode.CAR
        )
        val candidates = listOf(
            CorridorPoiResult("far", "Far Café", "", PoiSearchCategory.FOOD, 51.75, 6.35, 0.0), // ~6.9 km east -> excluded
            CorridorPoiResult("mid", "Mid Café", "", PoiSearchCategory.FOOD, 51.75, 6.265, 0.0), // ~1.0 km east
            CorridorPoiResult("near1", "Near Café", "", PoiSearchCategory.FOOD, 51.74, 6.251, 0.0), // ~70 m east
            CorridorPoiResult("near2", "Near Café", "", PoiSearchCategory.FOOD, 51.7402, 6.2511, 0.0) // duplicate < 80 m
        )
        val ranked = RouteCorridorPoiRepository.rankAlongRoute(
            candidates = candidates,
            route = route,
            currentLocation = LocationPoint(51.70, 6.25),
            maxCorridorMeters = 2_500.0
        )
        assertEquals(2, ranked.size)
        assertEquals("Near Café", ranked[0].name)
        assertEquals("Mid Café", ranked[1].name)
        assertTrue((ranked[0].estimatedDetourKm ?: 99.0) < (ranked[1].estimatedDetourKm ?: 0.0))
    }

    @Test
    fun `NavigationForegroundService formatNotificationContent formats turn, ETA and jam suffix`() {
        val route = RouteResult(
            waypoints = listOf(LocationPoint(51.70, 6.25), LocationPoint(51.80, 6.25)),
            geometryPoints = listOf(LocationPoint(51.70, 6.25), LocationPoint(51.80, 6.25)),
            totalDistanceMeters = 10_000.0,
            totalDurationSeconds = 600.0,
            trafficDelaySeconds = 480, // +8 min
            mode = TravelMode.CAR,
            steps = listOf(
                RouteStep(
                    instruction = "Rechts abbiegen auf B 57",
                    distanceMeters = 350.0,
                    durationSeconds = 30.0,
                    maneuverType = "turn",
                    maneuverModifier = "right"
                ),
                RouteStep(
                    instruction = "Sie haben Ihr Ziel erreicht",
                    distanceMeters = 0.0,
                    durationSeconds = 0.0,
                    maneuverType = "arrive",
                    maneuverModifier = "straight"
                )
            )
        )
        val (title, body) = NavigationForegroundService.formatNotificationContent(
            route = route,
            stepIndex = 0,
            currentLoc = null,
            nowMs = 1_700_000_000_000L
        )
        assertEquals("In 350 m • Rechts abbiegen auf B 57", title)
        assertTrue(body.contains("18 Min."))
        assertTrue(body.contains("10,0 km"))
        assertTrue(body.contains("(+8 Min. Stau)"))
    }

    @Test
    fun `parseNominatimPoisJson extracts name, address, opening hours and rich details`() {
        val json = """
            [
              {
                "place_id": 113068841,
                "lat": "51.7337150",
                "lon": "6.2973397",
                "name": "ALDI Süd",
                "display_name": "ALDI Süd, 15, Xantener Straße, Kalkar",
                "address": {
                  "house_number": "15",
                  "road": "Xantener Straße",
                  "town": "Kalkar"
                },
                "extratags": {
                  "wheelchair": "limited",
                  "opening_hours": "Mo-Sa 08:00-20:00",
                  "contact:website": "https://filialen.aldi-sued.de/kalkar"
                }
              },
              {
                "place_id": 113068842,
                "lat": "51.7351",
                "lon": "6.2892",
                "name": "Lidl",
                "address": null,
                "extratags": null
              }
            ]
        """.trimIndent()
        val parsed = RouteCorridorPoiRepository.parseNominatimPoisJson(json, PoiSearchCategory.SUPERMARKET)
        assertEquals(2, parsed.size)
        assertEquals("ALDI Süd", parsed[0].name)
        assertEquals("Lidl", parsed[1].name)
        assertNull(parsed[1].richDetails)
        assertTrue(parsed[0].subtitle.contains("Xantener Straße 15, Kalkar"))
        assertEquals("Mo-Sa 08:00-20:00", parsed[0].richDetails?.openingHours)
        assertEquals("https://filialen.aldi-sued.de/kalkar", parsed[0].richDetails?.website)
    }
}
