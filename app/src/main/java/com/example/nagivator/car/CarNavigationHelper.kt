package com.example.nagivator.car

import androidx.car.app.model.Distance
import com.example.nagivator.data.repository.AppThemeMode
import com.example.nagivator.data.repository.MapColorScheme
import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.RouteResult
import com.example.nagivator.domain.model.RouteStep
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure math and navigation helpers for Android Auto map rendering and turn-by-turn guidance.
 */
object CarNavigationHelper {

    private const val EARTH_RADIUS_METERS = 6_371_000.0

    /**
     * Interpolates between two compass bearings (in degrees) along the shortest angular path.
     */
    fun interpolateAngle(fromDeg: Float, toDeg: Float, fraction: Float): Float {
        val t = fraction.coerceIn(0f, 1f)
        var delta = ((toDeg - fromDeg) % 360f + 540f) % 360f - 180f
        if (delta == -180f) delta = 180f
        return ((fromDeg + delta * t) % 360f + 360f) % 360f
    }

    /**
     * Linearly interpolates coordinates and bearing between two [LocationPoint]s.
     */
    fun interpolateLocation(from: LocationPoint, to: LocationPoint, fraction: Float): LocationPoint {
        val t = fraction.coerceIn(0f, 1f)
        return to.copy(
            latitude = from.latitude + (to.latitude - from.latitude) * t,
            longitude = from.longitude + (to.longitude - from.longitude) * t,
            bearing = interpolateAngle(from.bearing, to.bearing, t)
        )
    }

    /**
     * Preserves the last valid car heading while stationary/creeping (< 2.0 m/s ≈ 7.2 km/h)
     * or when GPS reports low bearing accuracy (> 45°), preventing 90°/random GPS-drift spins
     * at red lights.
     */
    fun preserveBearingIfStationary(previous: LocationPoint?, incoming: LocationPoint): LocationPoint {
        if (previous == null) return incoming
        val isSlowOrStationary = incoming.speedMps < 2.0f
        val hasPoorBearingAccuracy =
            incoming.bearingAccuracyDegrees != null && incoming.bearingAccuracyDegrees > 45f
        return if (isSlowOrStationary || hasPoorBearingAccuracy) {
            incoming.copy(bearing = previous.bearing)
        } else {
            incoming
        }
    }

    /**
     * Skips the initial "depart" step if a following maneuver step exists so the first real turn is shown immediately.
     */
    fun initialStepIndex(steps: List<RouteStep>): Int {
        return if (steps.size > 1 && steps[0].maneuverType.equals("depart", ignoreCase = true)) {
            1
        } else {
            0
        }
    }

    /**
     * Formats a distance in meters into an Android Auto [Distance] using meters below 1 km and 0.1 km precision above.
     */
    fun createCarDistance(meters: Double): Distance {
        val safeMeters = meters.coerceAtLeast(0.0)
        return if (safeMeters < 1000.0) {
            val rounded = ((safeMeters / 10.0).roundToInt() * 10).toDouble()
            Distance.create(rounded, Distance.UNIT_METERS)
        } else {
            Distance.create(safeMeters / 1000.0, Distance.UNIT_KILOMETERS_P1)
        }
    }

    /**
     * Computes great-circle distance in meters between two WGS84 coordinates.
     */
    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)

        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(rLat1) * cos(rLat2) * sin(dLon / 2) * sin(dLon / 2)
        val c = 2 * asin(sqrt(a.coerceIn(0.0, 1.0)))
        return EARTH_RADIUS_METERS * c
    }

    /**
     * Computes the remaining distance in meters along [geometryPoints], optionally starting from [currentLoc].
     */
    fun remainingPolylineMeters(
        currentLoc: LocationPoint?,
        geometryPoints: List<LocationPoint>
    ): Double {
        if (geometryPoints.isEmpty()) return 0.0
        var total = 0.0
        if (currentLoc != null) {
            total += haversineMeters(
                currentLoc.latitude, currentLoc.longitude,
                geometryPoints[0].latitude, geometryPoints[0].longitude
            )
        }
        for (i in 0 until geometryPoints.size - 1) {
            val p1 = geometryPoints[i]
            val p2 = geometryPoints[i + 1]
            total += haversineMeters(p1.latitude, p1.longitude, p2.latitude, p2.longitude)
        }
        return total
    }

    /**
     * Estimates remaining travel time in seconds proportionally from the route's original total distance and duration.
     */
    fun estimateRemainingSeconds(route: RouteResult, remainingMeters: Double): Double {
        if (route.totalDistanceMeters <= 0.0) return route.totalDurationSeconds.coerceAtLeast(0.0)
        val ratio = (remainingMeters / route.totalDistanceMeters).coerceIn(0.0, 1.0)
        return (route.totalDurationSeconds * ratio).coerceAtLeast(0.0)
    }

    /**
     * Computes accurate, jump-free remaining travel time by accumulating [RouteStep.durationSeconds]
     * backwards from the destination over [fallbackRemainingMeters] (the remaining road polyline distance).
     *
     * Because each step represents an actual road segment (urban, rural, motorway) with its own
     * calibrated speed, this eliminates both linear-ratio ETA drift across city/motorway transitions
     * and straight-line haversine underestimation on curved highways.
     */
    fun estimateRemainingSecondsBySteps(
        route: RouteResult,
        currentStepIndex: Int,
        currentLoc: LocationPoint?,
        fallbackRemainingMeters: Double
    ): Double {
        val steps = route.steps
        if (steps.isEmpty()) return estimateRemainingSeconds(route, fallbackRemainingMeters)
        val totalStepDur = steps.sumOf { it.durationSeconds.coerceAtLeast(0.0) }
        val totalStepDist = steps.sumOf { it.distanceMeters.coerceAtLeast(0.0) }
        if (totalStepDur <= 1.0 || totalStepDist <= 1.0) {
            return estimateRemainingSeconds(route, fallbackRemainingMeters)
        }

        // Normalize remaining polyline distance into the step-distance coordinate frame
        val routeDist = route.totalDistanceMeters.takeIf { it > 1.0 } ?: totalStepDist
        var remainingDist = (fallbackRemainingMeters * (totalStepDist / routeDist))
            .coerceIn(0.0, totalStepDist)

        var remainingSec = 0.0
        for (i in steps.lastIndex downTo 0) {
            if (remainingDist <= 0.0) break
            val step = steps[i]
            val stepDist = step.distanceMeters.coerceAtLeast(0.0)
            val stepDur = step.durationSeconds.coerceAtLeast(0.0)
            if (stepDist <= 0.0) {
                remainingSec += stepDur
                continue
            }
            if (remainingDist >= stepDist) {
                remainingSec += stepDur
                remainingDist -= stepDist
            } else {
                remainingSec += stepDur * (remainingDist / stepDist)
                remainingDist = 0.0
            }
        }

        return remainingSec.coerceAtLeast(0.0)
    }

    /**
     * Formats a search result subtitle with straight-line distance (when GPS is available) and address.
     */
    fun formatSearchSubtitle(currentLoc: LocationPoint?, destination: LocationPoint): String {
        val addr = destination.address.ifBlank { "Gefundener Ort" }
        if (currentLoc == null) return addr
        val distMeters = haversineMeters(
            currentLoc.latitude, currentLoc.longitude,
            destination.latitude, destination.longitude
        )
        val distStr = if (distMeters < 1000.0) {
            "${((distMeters / 10.0).roundToInt() * 10)} m"
        } else {
            "%.1f km".format(distMeters / 1000.0)
        }
        return "$distStr • $addr"
    }

    /**
     * Computes the shortest distance in meters from [loc] to any segment of [geometryPoints],
     * returning `(distanceMeters, closestSegmentStartIndex)`.
     *
     * Projecting onto line segments (rather than measuring distance to vertices only) avoids false
     * off-route triggers on long straight rural/forest roads where OSRM vertices are far apart.
     */
    fun distanceToPolyline(
        loc: LocationPoint,
        geometryPoints: List<LocationPoint>
    ): Pair<Float, Int> {
        if (geometryPoints.isEmpty()) return Pair(Float.MAX_VALUE, 0)
        if (geometryPoints.size == 1) {
            val d = haversineMeters(
                loc.latitude, loc.longitude,
                geometryPoints[0].latitude, geometryPoints[0].longitude
            ).toFloat()
            return Pair(d, 0)
        }

        val cosLat = cos(Math.toRadians(loc.latitude)).coerceAtLeast(0.01)
        var minDist = Float.MAX_VALUE
        var minIdx = 0

        for (i in 0 until geometryPoints.size - 1) {
            val a = geometryPoints[i]
            val b = geometryPoints[i + 1]

            // Local equirectangular projection relative to A
            val bx = (b.longitude - a.longitude) * cosLat
            val by = b.latitude - a.latitude
            val px = (loc.longitude - a.longitude) * cosLat
            val py = loc.latitude - a.latitude

            val lenSq = bx * bx + by * by
            val t = if (lenSq > 0.0) {
                ((px * bx + py * by) / lenSq).coerceIn(0.0, 1.0)
            } else {
                0.0
            }

            val projLat = a.latitude + t * by
            val projLon = a.longitude + t * (b.longitude - a.longitude)
            val dist = haversineMeters(loc.latitude, loc.longitude, projLat, projLon).toFloat()
            if (dist < minDist) {
                minDist = dist
                minIdx = i
            }
        }
        return Pair(minDist, minIdx)
    }

    /**
     * Cycles through theme modes in the order SYSTEM -> LIGHT -> DARK -> SYSTEM.
     */
    fun nextThemeMode(current: AppThemeMode): AppThemeMode = when (current) {
        AppThemeMode.SYSTEM -> AppThemeMode.AMBIENT_LIGHT
        AppThemeMode.AMBIENT_LIGHT -> AppThemeMode.LIGHT
        AppThemeMode.LIGHT -> AppThemeMode.DARK
        AppThemeMode.DARK -> AppThemeMode.SYSTEM
    }

    /**
     * Cycles through night map color schemes.
     */
    fun nextMapColorScheme(current: MapColorScheme): MapColorScheme {
        val entries = MapColorScheme.entries
        return entries[(entries.indexOf(current) + 1) % entries.size]
    }

    /**
     * Computes speed-dependent target zoom level (15..17) with hysteresis deadbands to avoid oscillation.
     */
    fun targetZoomForSpeed(speedMps: Float, currentZoom: Int): Int {
        val kmh = speedMps * 3.6f
        return when {
            kmh < 32f -> 17
            kmh in 38f..78f -> 16
            kmh > 85f -> 15
            else -> currentZoom.coerceIn(15, 17)
        }
    }

    /**
     * Combines speed-based zoom with maneuver-approach zoom-in so junctions, roundabouts,
     * highway interchanges (fork/ramp/merge), and turns are shown in high detail.
     */
    fun targetZoomForNavigation(
        speedMps: Float,
        currentZoom: Int,
        maneuverType: String?,
        distanceToManeuverMeters: Double?
    ): Int {
        val baseZoom = targetZoomForSpeed(speedMps, currentZoom)
        val typeNorm = maneuverType?.lowercase()?.trim() ?: return baseZoom
        val dist = distanceToManeuverMeters ?: return baseZoom
        if (dist < 0.0) return baseZoom

        val isComplexJunction = typeNorm in setOf(
            "roundabout", "rotary", "roundabout_exit",
            "fork", "off ramp", "on ramp", "merge"
        )
        val isTurn = typeNorm in setOf("turn", "end of road", "uturn")

        val maneuverZoom = when {
            isComplexJunction && dist <= 120.0 -> 18
            isComplexJunction && dist <= 280.0 -> 17
            isComplexJunction && dist <= 550.0 -> 16
            isTurn && dist <= 220.0 -> 17
            else -> baseZoom
        }
        return maxOf(baseZoom, maneuverZoom)
    }

    /**
     * Finds a point approximately [aheadMeters] forward along [polyline] starting from
     * the vertex closest to [currentLocation]. Falls back to a bearing projection when
     * the polyline ends earlier or is empty.
     */
    fun pointAheadOnPolyline(
        currentLocation: LocationPoint,
        polyline: List<LocationPoint>,
        aheadMeters: Double = 280.0
    ): LocationPoint {
        if (polyline.size >= 2) {
            var closestIdx = 0
            var minDist = Double.POSITIVE_INFINITY
            for (i in polyline.indices) {
                val d = haversineMeters(
                    currentLocation.latitude, currentLocation.longitude,
                    polyline[i].latitude, polyline[i].longitude
                )
                if (d < minDist) {
                    minDist = d
                    closestIdx = i
                }
            }
            if (closestIdx < polyline.lastIndex) {
                var accumulated = 0.0
                for (i in closestIdx until polyline.lastIndex) {
                    val segStart = polyline[i]
                    val segEnd = polyline[i + 1]
                    val segLen = haversineMeters(
                        segStart.latitude, segStart.longitude,
                        segEnd.latitude, segEnd.longitude
                    )
                    if (accumulated + segLen >= aheadMeters && segLen > 1.0) {
                        val frac = ((aheadMeters - accumulated) / segLen).coerceIn(0.0, 1.0)
                        return LocationPoint(
                            latitude = segStart.latitude + (segEnd.latitude - segStart.latitude) * frac,
                            longitude = segStart.longitude + (segEnd.longitude - segStart.longitude) * frac
                        )
                    }
                    accumulated += segLen
                }
                return polyline.last()
            }
        }
        val rad = Math.toRadians(currentLocation.bearing.toDouble())
        val dLatDeg = (aheadMeters * cos(rad)) / 111_320.0
        val cosLat = cos(Math.toRadians(currentLocation.latitude)).coerceAtLeast(0.2)
        val dLonDeg = (aheadMeters * sin(rad)) / (111_320.0 * cosLat)
        return LocationPoint(
            latitude = currentLocation.latitude + dLatDeg,
            longitude = currentLocation.longitude + dLonDeg
        )
    }

    private val SYNTHETIC_BYPASS_WAYPOINT_NAMES = setOf(
        "Ausweichpunkt",
        "Umleitung 1",
        "Umleitung 2",
        "Bevorzugter Korridor",
        "Bevorzugter Korridor 2"
    )

    /**
     * Builds the remaining waypoints for a reroute starting from [currentLoc]:
     * - Replaces the start with [currentLoc] (`"Mein Standort"`).
     * - Drops synthetic detour/corridor via-points so reroutes never force U-turns back to old bypasses.
     * - Drops real intermediate waypoints that are already reached (`<= 250 m`) or behind [currentLoc]
     *   along [route]'s geometry polyline.
     * - Always preserves the final destination.
     */
    fun pruneRemainingWaypoints(
        currentLoc: LocationPoint,
        route: RouteResult
    ): List<LocationPoint> {
        val start = currentLoc.copy(name = "Mein Standort")
        if (route.waypoints.size < 2) {
            val dest = route.waypoints.lastOrNull() ?: route.geometryPoints.lastOrNull() ?: return listOf(start)
            return listOf(start, dest)
        }
        val dest = route.waypoints.last()
        val hasPolyline = route.geometryPoints.size >= 2
        val currentProgress = if (hasPolyline) {
            progressOnPolyline(currentLoc, route.geometryPoints)
        } else {
            -1.0
        }

        val keptIntermediates = route.waypoints.subList(1, route.waypoints.lastIndex).filter { wp ->
            if (wp.name.trim() in SYNTHETIC_BYPASS_WAYPOINT_NAMES) {
                return@filter false
            }
            val distToCurrent = haversineMeters(
                currentLoc.latitude, currentLoc.longitude,
                wp.latitude, wp.longitude
            )
            if (distToCurrent <= 250.0) {
                return@filter false
            }
            if (hasPolyline) {
                val wpProgress = progressOnPolyline(wp, route.geometryPoints)
                if (wpProgress <= currentProgress) {
                    return@filter false
                }
            }
            true
        }

        return buildList {
            add(start)
            addAll(keptIntermediates)
            add(dest)
        }
    }

    /**
     * Returns continuous progress (`segmentIndex + t`, where `t in 0.0..1.0`) of the closest
     * projection of [loc] onto [geometryPoints]. Accurately distinguishes points at the start
     * vs. end of the same segment (avoiding vertex-boundary ties).
     */
    private fun progressOnPolyline(
        loc: LocationPoint,
        geometryPoints: List<LocationPoint>
    ): Double {
        if (geometryPoints.size < 2) return 0.0
        val cosLat = cos(Math.toRadians(loc.latitude)).coerceAtLeast(0.01)
        var minDist = Float.MAX_VALUE
        var bestProgress = 0.0

        for (i in 0 until geometryPoints.size - 1) {
            val a = geometryPoints[i]
            val b = geometryPoints[i + 1]
            val bx = (b.longitude - a.longitude) * cosLat
            val by = b.latitude - a.latitude
            val px = (loc.longitude - a.longitude) * cosLat
            val py = loc.latitude - a.latitude
            val lenSq = bx * bx + by * by
            val t = if (lenSq > 0.0) ((px * bx + py * by) / lenSq).coerceIn(0.0, 1.0) else 0.0
            val projLat = a.latitude + t * by
            val projLon = a.longitude + t * (b.longitude - a.longitude)
            val dist = haversineMeters(loc.latitude, loc.longitude, projLat, projLon).toFloat()
            if (dist < minDist) {
                minDist = dist
                bestProgress = i + t
            }
        }
        return bestProgress
    }
}

