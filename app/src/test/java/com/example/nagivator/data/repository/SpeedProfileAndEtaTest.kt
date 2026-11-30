package com.example.nagivator.data.repository

import com.example.nagivator.car.CarNavigationHelper
import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.RouteResult
import com.example.nagivator.domain.model.RouteStep
import com.example.nagivator.domain.model.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedProfileAndEtaTest {

    @Test
    fun `baseline motorway calibration reduces conservative OSRM 107 kmh to 120 kmh`() {
        // 100 km Autobahn at OSRM's ~107.1 km/h -> 3360 s (56 min)
        val motorwayStep = RouteStep(
            instruction = "Weiter auf A57",
            distanceMeters = 100_000.0,
            durationSeconds = 3_360.0,
            maneuverLocation = LocationPoint(51.5, 6.4),
            roadRef = "A 57"
        )

        assertEquals(RoadSpeedClass.MOTORWAY, SpeedProfileRepository.classifyStep(motorwayStep))

        val calibratedSec = SpeedProfileRepository.calibrateStepDurationSeconds(
            step = motorwayStep,
            carTimeFactor = 1.0,
            useLearnedProfile = false
        )

        // At 120 km/h, 100 km takes exactly 3000 s (50 min) -> 6 min faster than OSRM's 56 min
        assertEquals(3_000.0, calibratedSec, 5.0)
    }

    @Test
    fun `learned speed profile applies only when opted in and at least 8 samples recorded`() {
        val motorwayStep = RouteStep(
            instruction = "Weiter auf A3",
            distanceMeters = 100_000.0,
            durationSeconds = 3_360.0,
            maneuverLocation = LocationPoint(51.2, 6.8),
            roadRef = "A 3"
        )

        val tooFewSamples = LearnedSpeedProfile(motorwayKmh = 135.0, motorwaySamples = 5)
        val enoughSamples = LearnedSpeedProfile(motorwayKmh = 135.0, motorwaySamples = 12)

        val baseline = SpeedProfileRepository.calibrateStepDurationSeconds(
            step = motorwayStep,
            useLearnedProfile = false,
            profile = enoughSamples
        )
        val notEnoughYet = SpeedProfileRepository.calibrateStepDurationSeconds(
            step = motorwayStep,
            useLearnedProfile = true,
            profile = tooFewSamples
        )
        val withLearned = SpeedProfileRepository.calibrateStepDurationSeconds(
            step = motorwayStep,
            useLearnedProfile = true,
            profile = enoughSamples
        )

        assertEquals(baseline, notEnoughYet, 0.5)
        // 120 / 135 = 0.8889 -> ~2667 s (~44.4 min for 100 km at 135 km/h)
        assertTrue("Learned 135 km/h should reduce duration below 120 km/h baseline", withLearned < baseline - 250.0)
        assertEquals(3_000.0 * (120.0 / 135.0), withLearned, 10.0)
    }

    @Test
    fun `applyEmaSample smoothly shifts road class speed towards user preference`() {
        var profile = LearnedSpeedProfile()
        repeat(20) {
            profile = SpeedProfileRepository.applyEmaSample(profile, RoadSpeedClass.MOTORWAY, 132.0)
        }
        assertEquals(20, profile.motorwaySamples)
        assertTrue("Motorway speed should rise above 126 km/h after 20 samples at 132", profile.motorwayKmh > 126.0)
        assertEquals(RoadSpeedClass.RURAL.defaultKmh, profile.ruralKmh, 0.01)
    }

    @Test
    fun `step based remaining ETA avoids linear ratio drift across urban and motorway segments`() {
        // Mixed trip:
        // Step 0: 5 km city at 30 km/h -> 600 s (10 min)
        // Step 1: 100 km motorway at 120 km/h -> 3000 s (50 min)
        // Step 2: 5 km destination city at 30 km/h -> 600 s (10 min)
        // Total: 110 km, 4200 s (70 min)
        val steps = listOf(
            RouteStep(
                instruction = "Stadt Start",
                distanceMeters = 5_000.0,
                durationSeconds = 600.0,
                maneuverLocation = LocationPoint(51.66, 6.28)
            ),
            RouteStep(
                instruction = "Autobahn A57",
                distanceMeters = 100_000.0,
                durationSeconds = 3_000.0,
                maneuverLocation = LocationPoint(51.00, 7.00),
                roadRef = "A 57"
            ),
            RouteStep(
                instruction = "Stadt Ziel",
                distanceMeters = 5_000.0,
                durationSeconds = 600.0,
                maneuverLocation = LocationPoint(50.99, 7.13)
            )
        )
        val route = RouteResult(
            geometryPoints = listOf(LocationPoint(51.66, 6.28), LocationPoint(51.00, 7.00), LocationPoint(50.99, 7.13)),
            totalDistanceMeters = 110_000.0,
            totalDurationSeconds = 4_200.0,
            steps = steps,
            waypoints = listOf(LocationPoint(51.66, 6.28), LocationPoint(50.99, 7.13)),
            mode = TravelMode.CAR
        )

        // Just finished Step 0 (entering motorway, 105 km remaining):
        // True remaining time = 3000 + 600 = 3600 s (60 min).
        // Old linear ratio would predict 4200 * (105/110) = 4009 s (66.8 min -> almost 7 min too late!)
        val stepBasedAtMotorwayEntry = CarNavigationHelper.estimateRemainingSecondsBySteps(
            route = route,
            currentStepIndex = 1,
            currentLoc = LocationPoint(51.66, 6.28),
            fallbackRemainingMeters = 105_000.0
        )
        val stepBasedMidMotorway = CarNavigationHelper.estimateRemainingSecondsBySteps(
            route = route,
            currentStepIndex = 1,
            currentLoc = LocationPoint(51.30, 6.60),
            fallbackRemainingMeters = 55_000.0
        )
        val linearAtMotorwayEntry = CarNavigationHelper.estimateRemainingSeconds(route, 105_000.0)

        assertEquals(3_600.0, stepBasedAtMotorwayEntry, 1.0)
        assertEquals(2_100.0, stepBasedMidMotorway, 1.0)
        assertTrue("Old linear estimate had huge positive drift", linearAtMotorwayEntry > 3_950.0)
    }

    @Test
    fun `buildOsrmBearingsParam includes heading only for moving CAR trips with reliable bearing`() {
        val movingStart = LocationPoint(51.73, 6.29, bearing = 142.4f, speedMps = 23.8f, bearingAccuracyDegrees = 10f)
        val stationaryStart = LocationPoint(51.73, 6.29, bearing = 142f, speedMps = 0.5f)
        val noisyStart = LocationPoint(51.73, 6.29, bearing = 142f, speedMps = 15f, bearingAccuracyDegrees = 80f)
        val dest = LocationPoint(51.66, 6.28)

        assertEquals("142,45;", RoutingRepository.buildOsrmBearingsParam(listOf(movingStart, dest), TravelMode.CAR))
        assertEquals("142,45;;", RoutingRepository.buildOsrmBearingsParam(listOf(movingStart, dest, dest), TravelMode.CAR))
        assertEquals(null, RoutingRepository.buildOsrmBearingsParam(listOf(movingStart, dest), TravelMode.FOOT))
        assertEquals(null, RoutingRepository.buildOsrmBearingsParam(listOf(stationaryStart, dest), TravelMode.CAR))
        assertEquals(null, RoutingRepository.buildOsrmBearingsParam(listOf(noisyStart, dest), TravelMode.CAR))
    }
}
