package com.example.nagivator.data.repository

import com.example.nagivator.car.CarNavigationHelper
import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.RouteResult
import com.example.nagivator.domain.model.TrafficIncident
import com.example.nagivator.domain.model.TrafficIncidentType
import com.example.nagivator.domain.model.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalClosuresAndTomTomTest {

    @Test
    fun `parseTomTomIncidentsJson parses closures, roadworks, jams and LineString geometry`() {
        val sampleJson = """
            {
              "incidents": [
                {
                  "type": "Feature",
                  "geometry": { "type": "Point", "coordinates": [6.269, 51.756] },
                  "properties": {
                    "id": "tt-closure-1",
                    "iconCategory": 8,
                    "events": [{"description": "Gesperrt", "code": 401}],
                    "from": "Berk'sche Straße",
                    "to": "B 57",
                    "roadNumbers": ["L18"]
                  }
                },
                {
                  "type": "Feature",
                  "geometry": {
                    "type": "LineString",
                    "coordinates": [[6.250, 51.740], [6.255, 51.745], [6.260, 51.750]]
                  },
                  "properties": {
                    "id": "tt-roadwork-2",
                    "iconCategory": 9,
                    "events": [{"description": "Baustelle, Vollsperrung wegen Brückenbau", "code": 701}],
                    "from": "Hauptstraße",
                    "roadNumbers": ["K8"]
                  }
                },
                {
                  "type": "Feature",
                  "geometry": { "type": "Point", "coordinates": [6.700, 51.400] },
                  "properties": {
                    "id": "tt-jam-3",
                    "iconCategory": 6,
                    "delay": 420,
                    "roadNumbers": ["A3"]
                  }
                }
              ]
            }
        """.trimIndent()

        val parsed = TrafficRepository.parseTomTomIncidentsJson(sampleJson)
        assertEquals(3, parsed.size)

        val first = parsed[0]
        assertEquals(TrafficIncidentType.CLOSURE, first.type)
        assertTrue(first.isBlocked)
        assertEquals("L18", first.roadId)
        assertEquals("TomTom", first.source)
        assertEquals(51.756, first.latitude, 1e-4)

        val second = parsed[1]
        assertEquals(TrafficIncidentType.CLOSURE, second.type)
        assertTrue(second.isBlocked)
        assertEquals("K8", second.roadId)
        // LineString middle coordinate
        assertEquals(51.745, second.latitude, 1e-4)
        assertEquals(6.255, second.longitude, 1e-4)

        val third = parsed[2]
        assertEquals(TrafficIncidentType.WARNING, third.type)
        assertFalse(third.isBlocked)
        assertEquals("Stau (+7 Min.)", third.title)
        assertEquals(420, third.delaySeconds)
    }

    @Test
    fun `parseVerkehrNrwGeoJson supports LineString and MultiLineString and upgrades Vollsperrung`() {
        val sampleJson = """
            {
              "type": "FeatureCollection",
              "features": [
                {
                  "type": "Feature",
                  "id": "f1",
                  "geometry": {
                    "type": "LineString",
                    "coordinates": [[6.260, 51.750], [6.269, 51.756], [6.275, 51.760]]
                  },
                  "properties": {
                    "identifier": "L18-work",
                    "display_type": "ROADWORKS",
                    "future": false,
                    "info": "Vollsperrung wegen Deckensanierung|"
                  }
                },
                {
                  "type": "Feature",
                  "id": "f2",
                  "geometry": {
                    "type": "MultiLineString",
                    "coordinates": [[[6.210, 51.720], [6.220, 51.725], [6.230, 51.730]]]
                  },
                  "properties": {
                    "identifier": "K8-work",
                    "display_type": "ROADWORKS",
                    "future": false,
                    "info": "Halbseitige Sperrung"
                  }
                }
              ]
            }
        """.trimIndent()

        val parsed = TrafficRepository.parseVerkehrNrwGeoJson(
            rawJson = sampleJson,
            layerName = "vipnrw:traffic_roadworks_lines"
        )
        assertEquals(2, parsed.size)

        assertEquals(TrafficIncidentType.CLOSURE, parsed[0].type)
        assertTrue(parsed[0].isBlocked)
        assertEquals(51.756, parsed[0].latitude, 1e-4)

        assertEquals(TrafficIncidentType.ROADWORK, parsed[1].type)
        assertFalse(parsed[1].isBlocked)
        assertEquals(51.725, parsed[1].latitude, 1e-4)
    }

    @Test
    fun `pointAheadOnPolyline moves forward along polyline by requested distance`() {
        val p0 = LocationPoint(51.7500, 6.2600, bearing = 0f)
        val p1 = LocationPoint(51.7545, 6.2600) // ~500 m north
        val p2 = LocationPoint(51.7590, 6.2600) // ~1000 m north

        val ahead = CarNavigationHelper.pointAheadOnPolyline(
            currentLocation = p0,
            polyline = listOf(p0, p1, p2),
            aheadMeters = 280.0
        )

        val dist = CarNavigationHelper.haversineMeters(p0.latitude, p0.longitude, ahead.latitude, ahead.longitude)
        assertEquals(280.0, dist, 15.0)
        assertTrue(ahead.latitude > p0.latitude && ahead.latitude < p1.latitude)
    }

    @Test
    fun `filterIncidentsOnRoute allows 120m radius for Eigene Sperrung and keeps 55m for TomTom closures`() {
        val route = RouteResult(
            waypoints = listOf(LocationPoint(51.7500, 6.2600), LocationPoint(51.7600, 6.2600)),
            geometryPoints = listOf(LocationPoint(51.7500, 6.2600), LocationPoint(51.7600, 6.2600)),
            totalDistanceMeters = 1_100.0,
            totalDurationSeconds = 60.0,
            mode = TravelMode.CAR
        )

        // ~90 m east of polyline -> included for Eigene Sperrung (<= 120 m), excluded for TomTom closure (> 55 m)
        val userNear = TrafficIncident(
            id = "u1",
            roadId = "Berk'sche Straße",
            type = TrafficIncidentType.CLOSURE,
            title = "Eigene Sperrung",
            latitude = 51.7550,
            longitude = 6.2613,
            isBlocked = true,
            source = "Eigene Sperrung"
        )
        val tomTomSideStreet = TrafficIncident(
            id = "t1",
            roadId = "Nebenstraße",
            type = TrafficIncidentType.CLOSURE,
            title = "Sperrung",
            latitude = 51.7550,
            longitude = 6.2613,
            isBlocked = true,
            source = "TomTom"
        )
        val tomTomOnRoad = TrafficIncident(
            id = "t2",
            roadId = "L18",
            type = TrafficIncidentType.CLOSURE,
            title = "Sperrung",
            latitude = 51.7550,
            longitude = 6.2602, // ~14 m
            isBlocked = true,
            source = "TomTom"
        )

        val filtered = TrafficRepository.filterIncidentsOnRoute(
            listOf(userNear, tomTomSideStreet, tomTomOnRoad),
            route
        )
        val ids = filtered.map { it.id }.toSet()
        assertTrue("u1" in ids)
        assertTrue("t2" in ids)
        assertFalse("t1" in ids)
    }

    @Test
    fun `computeBypassCorridorPoints flanks blocked point perpendicular to travel vector`() {
        val start = LocationPoint(51.7732, 6.2924)
        val dest = LocationPoint(51.7305, 6.2285)
        val blocked = LocationPoint(51.7515, 6.2636)

        val (v1, v2) = RoutingRepository.computeBypassCorridorPoints(
            start = start,
            dest = dest,
            blocked = blocked,
            sideSign = 1.0,
            offsetDeg = 0.012,
            spanDeg = 0.004
        )

        val d1 = CarNavigationHelper.haversineMeters(blocked.latitude, blocked.longitude, v1.latitude, v1.longitude)
        val d2 = CarNavigationHelper.haversineMeters(blocked.latitude, blocked.longitude, v2.latitude, v2.longitude)
        assertTrue(d1 > 500.0 && d2 > 500.0)
        // v1 should be closer to start, v2 closer to dest
        assertTrue(
            CarNavigationHelper.haversineMeters(start.latitude, start.longitude, v1.latitude, v1.longitude) <
                CarNavigationHelper.haversineMeters(start.latitude, start.longitude, v2.latitude, v2.longitude)
        )
    }

    @Test
    fun `isPlausibleClosureDetour permits local village bypass for user closures`() {
        assertTrue(TrafficRepository.isPlausibleClosureDetour(11_100.0, 6_900.0, isUserReportedClosure = true))
        assertFalse(TrafficRepository.isPlausibleClosureDetour(18_000.0, 6_900.0, isUserReportedClosure = true))
        assertFalse(TrafficRepository.isPlausibleClosureDetour(11_500.0, 6_900.0, isUserReportedClosure = false))
    }
}
