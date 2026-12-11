package com.example.nagivator.domain

import com.example.nagivator.car.CarNavigationHelper
import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.RouteResult
import com.example.nagivator.domain.model.RouteWeatherSamplePoint
import com.example.nagivator.domain.model.TravelMode
import kotlin.math.roundToInt

/**
 * Pure JVM sampler that selects 4..10 spatially and temporally distributed weather sample points
 * along long-distance CAR routes (>= 100 km).
 */
object RouteWeatherSampler {

    const val MIN_ROUTE_DISTANCE_METERS = 100_000.0
    const val MAX_SAMPLE_POINTS = 10

    fun shouldFetchWeather(route: RouteResult?): Boolean {
        if (route == null) return false
        return route.mode == TravelMode.CAR &&
            !route.isOfflineFallback &&
            route.totalDistanceMeters >= MIN_ROUTE_DISTANCE_METERS &&
            route.geometryPoints.size >= 2
    }

    /**
     * Adaptive point count (including Start & Destination):
     * - 100..200 km -> 4..5 points (~40–50 km spacing)
     * - 200..450 km -> 5..7 points (~65–75 km spacing)
     * - 450..800 km -> 7..9 points (~90–100 km spacing)
     * - > 800 km    -> capped at 10 points evenly spaced
     */
    fun targetPointCount(totalDistanceMeters: Double): Int {
        val km = totalDistanceMeters / 1000.0
        val raw = when {
            km < 100.0 -> 0
            km <= 200.0 -> ((km / 45.0).roundToInt() + 1).coerceIn(4, 5)
            km <= 450.0 -> ((km / 70.0).roundToInt() + 1).coerceIn(5, 7)
            km <= 800.0 -> ((km / 95.0).roundToInt() + 1).coerceIn(7, 9)
            else -> MAX_SAMPLE_POINTS
        }
        return raw.coerceAtMost(MAX_SAMPLE_POINTS)
    }

    fun sampleRoutePoints(route: RouteResult): List<RouteWeatherSamplePoint> {
        if (!shouldFetchWeather(route)) return emptyList()
        val geom = route.geometryPoints
        val count = targetPointCount(route.totalDistanceMeters)
        if (count < 2) return emptyList()

        // Build cumulative polyline distances
        val cumDist = DoubleArray(geom.size)
        for (i in 1 until geom.size) {
            cumDist[i] = cumDist[i - 1] + CarNavigationHelper.haversineMeters(
                geom[i - 1].latitude, geom[i - 1].longitude,
                geom[i].latitude, geom[i].longitude
            )
        }
        val polyTotal = cumDist.last().takeIf { it > 1.0 } ?: return emptyList()
        val routeTotalDist = route.totalDistanceMeters.coerceAtLeast(polyTotal)

        val result = ArrayList<RouteWeatherSamplePoint>(count)
        for (idx in 0 until count) {
            val fraction = idx.toDouble() / (count - 1).toDouble()
            val targetPolyDist = polyTotal * fraction
            val targetRouteDist = routeTotalDist * fraction
            val point = interpolateAlongPolyline(geom, cumDist, targetPolyDist)

            // Estimate arrival time at this point using calibrated step accumulation
            val remainingMeters = (routeTotalDist - targetRouteDist).coerceAtLeast(0.0)
            val remainingSec = CarNavigationHelper.estimateRemainingSecondsBySteps(
                route = route,
                currentStepIndex = 0,
                currentLoc = null,
                fallbackRemainingMeters = remainingMeters
            )
            val etaOffsetSec = (route.totalDurationSeconds - remainingSec).coerceIn(0.0, route.totalDurationSeconds)

            val kmFromStart = targetRouteDist / 1000.0
            val label = when (idx) {
                0 -> "Start"
                count - 1 -> "Ziel"
                else -> "${kmFromStart.roundToInt()} km"
            }

            result.add(
                RouteWeatherSamplePoint(
                    kmFromStart = kmFromStart,
                    etaOffsetSeconds = etaOffsetSec,
                    latitude = point.latitude,
                    longitude = point.longitude,
                    label = label
                )
            )
        }
        return result
    }

    private fun interpolateAlongPolyline(
        geom: List<LocationPoint>,
        cumDist: DoubleArray,
        targetDist: Double
    ): LocationPoint {
        if (targetDist <= 0.0) return geom.first()
        if (targetDist >= cumDist.last()) return geom.last()

        var lo = 0
        var hi = cumDist.lastIndex
        while (lo + 1 < hi) {
            val mid = (lo + hi) ushr 1
            if (cumDist[mid] <= targetDist) lo = mid else hi = mid
        }
        val segStart = cumDist[lo]
        val segLen = (cumDist[hi] - segStart).coerceAtLeast(1e-6)
        val t = ((targetDist - segStart) / segLen).coerceIn(0.0, 1.0)
        val p1 = geom[lo]
        val p2 = geom[hi]
        return LocationPoint(
            latitude = p1.latitude + (p2.latitude - p1.latitude) * t,
            longitude = p1.longitude + (p2.longitude - p1.longitude) * t
        )
    }
}
