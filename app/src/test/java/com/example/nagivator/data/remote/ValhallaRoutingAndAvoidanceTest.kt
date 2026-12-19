package com.example.nagivator.data.remote

import com.example.nagivator.data.repository.UserSettings
import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.RouteAvoidanceOptions
import com.example.nagivator.domain.model.RouteTimeMode
import com.example.nagivator.domain.model.RouteTimePlan
import com.example.nagivator.domain.model.SpeedPreference
import com.example.nagivator.ui.profile.SettingsSummaryFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class ValhallaRoutingAndAvoidanceTest {

    @Test
    fun `decodePolyline6 decodes known Valhalla coordinates accurately`() {
        // Encode (51.773200, 6.292400) -> (51.738900, 6.292200) at 1e6 precision
        val encoded = encodePolyline6(
            listOf(
                51.7732 to 6.2924,
                51.7550 to 6.2800,
                51.7389 to 6.2922
            )
        )
        val decoded = ValhallaParser.decodePolyline6(encoded)
        assertEquals(3, decoded.size)
        assertEquals(51.7732, decoded[0].latitude, 1e-6)
        assertEquals(6.2924, decoded[0].longitude, 1e-6)
        assertEquals(51.7550, decoded[1].latitude, 1e-6)
        assertEquals(6.2800, decoded[1].longitude, 1e-6)
        assertEquals(51.7389, decoded[2].latitude, 1e-6)
        assertEquals(6.2922, decoded[2].longitude, 1e-6)
    }

    @Test
    fun `parseTrip maps German Valhalla maneuvers, roadRef, summary flags and duration`() {
        val shape = encodePolyline6(listOf(51.7732 to 6.2924, 51.7600 to 6.2700, 51.7389 to 6.2922))
        val trip = ValhallaTrip(
            summary = ValhallaSummary(
                length = 94.5,
                time = 3600.0,
                hasToll = true,
                hasHighway = false,
                hasFerry = true
            ),
            legs = listOf(
                ValhallaLeg(
                    shape = shape,
                    maneuvers = listOf(
                        ValhallaManeuver(
                            type = 2,
                            instruction = "Richtung Süden fahren.",
                            streetNames = emptyList(),
                            time = 10.0,
                            length = 0.2,
                            beginShapeIndex = 0
                        ),
                        ValhallaManeuver(
                            type = 10,
                            instruction = "Rechts auf B 57 abbiegen.",
                            streetNames = listOf("B 57", "Kalkarer Straße"),
                            time = 350.0,
                            length = 5.4,
                            beginShapeIndex = 1
                        ),
                        ValhallaManeuver(
                            type = 4,
                            instruction = "Sie haben Ihr Ziel erreicht.",
                            time = 0.0,
                            length = 0.0,
                            beginShapeIndex = 2
                        )
                    )
                )
            )
        )

        val waypoints = listOf(LocationPoint(51.7732, 6.2924), LocationPoint(51.7389, 6.2922))
        val parsed = ValhallaParser.parseTrip(trip, waypoints, SpeedPreference.NORMAL)

        assertEquals(94_500.0, parsed.totalDistanceMeters, 1e-2)
        assertEquals(3600.0, parsed.totalDurationSeconds, 1e-2)
        assertTrue(parsed.hasToll)
        assertFalse(parsed.hasHighway)
        assertTrue(parsed.hasFerry)
        assertEquals(3, parsed.steps.size)
        assertEquals("depart", parsed.steps[0].maneuverType)
        assertEquals("turn", parsed.steps[1].maneuverType)
        assertEquals("right", parsed.steps[1].maneuverModifier)
        assertEquals("B 57", parsed.steps[1].roadRef)
        assertEquals("Kalkarer Straße", parsed.steps[1].roadName)
        assertEquals(5400.0, parsed.steps[1].distanceMeters, 1e-2)
        assertEquals("arrive", parsed.steps[2].maneuverType)
    }

    @Test
    fun `buildRequest sets Valhalla costing_options and date_time correctly`() {
        val wps = listOf(LocationPoint(51.77, 6.29), LocationPoint(51.23, 6.77))
        val tz = TimeZone.getTimeZone("Europe/Berlin")
        val cal = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 21, 9, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val plan = RouteTimePlan(RouteTimeMode.ARRIVE_BY, cal.timeInMillis)
        val dt = plan.toValhallaDateTimeValue(tz)
        assertNotNull(dt)
        assertEquals(2, dt!!.first)
        assertEquals("2026-12-21T09:30", dt.second)

        val nowPlan = RouteTimePlan()
        assertNull(nowPlan.toValhallaDateTimeValue(tz))

        val req = ValhallaParser.buildRequest(
            waypoints = wps,
            avoidance = RouteAvoidanceOptions(avoidMotorways = true, avoidTolls = true, avoidFerries = false),
            timePlan = plan,
            alternates = 2
        )
        assertEquals(0.0, req.costingOptions.auto.useHighways, 1e-6)
        assertEquals(0.0, req.costingOptions.auto.useTolls, 1e-6)
        assertEquals(1.0, req.costingOptions.auto.useFerry, 1e-6)
        assertEquals(2, req.alternates)
        assertEquals("de-DE", req.language)

        // Ensure encodeDefaults=true serializes costing, language, and units for Valhalla API
        val json = kotlinx.serialization.json.Json { encodeDefaults = true }
        val encoded = json.encodeToString(ValhallaRouteRequest.serializer(), req)
        assertTrue(encoded.contains("\"costing\":\"auto\""))
        assertTrue(encoded.contains("\"language\":\"de-DE\""))
        assertTrue(encoded.contains("\"units\":\"kilometers\""))
        assertTrue(encoded.contains("\"type\":\"break\""))
    }

    @Test
    fun `RouteTimePlan resolves departure and arrival timestamps accurately`() {
        val nowMs = 1_000_000_000L
        val targetMs = nowMs + 7_200_000L // +2 hours
        val durSec = 1_800.0 // 30 minutes

        val departPlan = RouteTimePlan(RouteTimeMode.DEPART_AT, targetMs)
        assertEquals(targetMs, departPlan.resolveDepartureMillis(durSec, nowMs))
        assertEquals(targetMs + 1_800_000L, departPlan.resolveArrivalMillis(durSec, nowMs))

        val arrivePlan = RouteTimePlan(RouteTimeMode.ARRIVE_BY, targetMs)
        assertEquals(targetMs - 1_800_000L, arrivePlan.resolveDepartureMillis(durSec, nowMs))
        assertEquals(targetMs, arrivePlan.resolveArrivalMillis(durSec, nowMs))
    }

    @Test
    fun `navigationSummary appends avoidances only when enabled`() {
        val base = UserSettings(carSpeed = SpeedPreference.NORMAL, footSpeed = SpeedPreference.NORMAL)
        assertEquals("Auto: Normal • Zu Fuß: Normal", SettingsSummaryFormatter.navigationSummary(base))

        val avoided = base.copy(avoidMotorways = true, avoidTolls = true)
        assertEquals(
            "Auto: Normal • Zu Fuß: Normal • Ohne Autobahn, Maut",
            SettingsSummaryFormatter.navigationSummary(avoided)
        )
    }

    private fun encodePolyline6(coords: List<Pair<Double, Double>>): String {
        val sb = StringBuilder()
        var prevLat = 0L
        var prevLon = 0L
        for ((lat, lon) in coords) {
            val lLat = kotlin.math.round(lat * 1_000_000.0).toLong()
            val lLon = kotlin.math.round(lon * 1_000_000.0).toLong()
            encodeSigned(lLat - prevLat, sb)
            encodeSigned(lLon - prevLon, sb)
            prevLat = lLat
            prevLon = lLon
        }
        return sb.toString()
    }

    private fun encodeSigned(value: Long, sb: StringBuilder) {
        var v = if (value < 0) (value shl 1).inv() else (value shl 1)
        while (v >= 0x20) {
            sb.append((((0x20 or (v.toInt() and 0x1F)) + 63)).toChar())
            v = v shr 5
        }
        sb.append((v.toInt() + 63).toChar())
    }
}
