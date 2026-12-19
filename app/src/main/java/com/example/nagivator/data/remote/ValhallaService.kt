package com.example.nagivator.data.remote

import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.RouteAvoidanceOptions
import com.example.nagivator.domain.model.RouteResult
import com.example.nagivator.domain.model.RouteStep
import com.example.nagivator.domain.model.RouteTimePlan
import com.example.nagivator.domain.model.SpeedPreference
import com.example.nagivator.domain.model.TravelMode
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import retrofit2.http.Body
import retrofit2.http.POST

@Serializable
data class ValhallaLocation(
    val lat: Double,
    val lon: Double,
    val type: String = "break"
)

@Serializable
data class ValhallaAutoOptions(
    @SerialName("use_highways") val useHighways: Double = 1.0,
    @SerialName("use_tolls") val useTolls: Double = 1.0,
    @SerialName("use_ferry") val useFerry: Double = 1.0
)

@Serializable
data class ValhallaCostingOptions(
    val auto: ValhallaAutoOptions = ValhallaAutoOptions()
)

@Serializable
data class ValhallaDateTime(
    val type: Int,
    val value: String
)

@Serializable
data class ValhallaDirectionsOptions(
    val units: String = "kilometers"
)

@Serializable
data class ValhallaRouteRequest(
    val locations: List<ValhallaLocation>,
    val costing: String = "auto",
    @SerialName("costing_options") val costingOptions: ValhallaCostingOptions = ValhallaCostingOptions(),
    @SerialName("date_time") val dateTime: ValhallaDateTime? = null,
    val alternates: Int = 0,
    val language: String = "de-DE",
    @SerialName("directions_options") val directionsOptions: ValhallaDirectionsOptions = ValhallaDirectionsOptions()
)

@Serializable
data class ValhallaSummary(
    val length: Double = 0.0,
    val time: Double = 0.0,
    @SerialName("has_toll") val hasToll: Boolean = false,
    @SerialName("has_highway") val hasHighway: Boolean = false,
    @SerialName("has_ferry") val hasFerry: Boolean = false
)

@Serializable
data class ValhallaManeuver(
    val type: Int = 0,
    val instruction: String = "",
    @SerialName("street_names") val streetNames: List<String> = emptyList(),
    val time: Double = 0.0,
    val length: Double = 0.0,
    @SerialName("begin_shape_index") val beginShapeIndex: Int = 0,
    @SerialName("roundabout_exit_count") val roundaboutExitCount: Int? = null
)

@Serializable
data class ValhallaLeg(
    val maneuvers: List<ValhallaManeuver> = emptyList(),
    val shape: String = "",
    val summary: ValhallaSummary = ValhallaSummary()
)

@Serializable
data class ValhallaTrip(
    val legs: List<ValhallaLeg> = emptyList(),
    val summary: ValhallaSummary = ValhallaSummary()
)

@Serializable
data class ValhallaAlternate(
    val trip: ValhallaTrip? = null
)

@Serializable
data class ValhallaRouteResponse(
    val trip: ValhallaTrip? = null,
    val alternates: List<ValhallaAlternate> = emptyList()
)

interface ValhallaApi {
    @POST("route")
    suspend fun getRoute(@Body request: ValhallaRouteRequest): ValhallaRouteResponse
}

object ValhallaParser {

    private val ROAD_REF_REGEX = Regex("""^(A|B|L|K|S|E|N)\s?\d+[a-z]?$""", RegexOption.IGNORE_CASE)

    fun buildRequest(
        waypoints: List<LocationPoint>,
        avoidance: RouteAvoidanceOptions,
        timePlan: RouteTimePlan,
        alternates: Int = 0
    ): ValhallaRouteRequest {
        val dateTime = timePlan.toValhallaDateTimeValue()?.let { (type, value) ->
            ValhallaDateTime(type = type, value = value)
        }
        val autoOptions = ValhallaAutoOptions(
            useHighways = if (avoidance.avoidMotorways) 0.0 else 1.0,
            useTolls = if (avoidance.avoidTolls) 0.0 else 1.0,
            useFerry = if (avoidance.avoidFerries) 0.0 else 1.0
        )
        return ValhallaRouteRequest(
            locations = waypoints.map { ValhallaLocation(lat = it.latitude, lon = it.longitude) },
            costing = "auto",
            costingOptions = ValhallaCostingOptions(auto = autoOptions),
            dateTime = dateTime,
            alternates = alternates.coerceIn(0, 3),
            language = "de-DE"
        )
    }

    /**
     * Decodes a Valhalla polyline6 string (1e6 precision) into WGS84 [LocationPoint]s.
     */
    fun decodePolyline6(encoded: String): List<LocationPoint> {
        if (encoded.isEmpty()) return emptyList()
        val out = ArrayList<LocationPoint>(encoded.length / 4)
        var index = 0
        var lat = 0L
        var lon = 0L
        val len = encoded.length

        while (index < len) {
            var result = 0L
            var shift = 0
            var b: Int
            do {
                if (index >= len) return out
                b = encoded[index++].code - 63
                result = result or ((b and 0x1F).toLong() shl shift)
                shift += 5
            } while (b >= 0x20)
            val dLat = if ((result and 1L) != 0L) (result shr 1).inv() else (result shr 1)
            lat += dLat

            result = 0L
            shift = 0
            do {
                if (index >= len) return out
                b = encoded[index++].code - 63
                result = result or ((b and 0x1F).toLong() shl shift)
                shift += 5
            } while (b >= 0x20)
            val dLon = if ((result and 1L) != 0L) (result shr 1).inv() else (result shr 1)
            lon += dLon

            out.add(LocationPoint(latitude = lat / 1_000_000.0, longitude = lon / 1_000_000.0))
        }
        return out
    }

    fun mapManeuverToOsrmTypeModifier(type: Int): Pair<String, String> = when (type) {
        1, 2, 3 -> "depart" to "straight"
        4, 5, 6 -> "arrive" to "straight"
        7, 8 -> "continue" to "straight"
        9 -> "turn" to "slight right"
        10 -> "turn" to "right"
        11 -> "turn" to "sharp right"
        12, 13 -> "turn" to "uturn"
        14 -> "turn" to "sharp left"
        15 -> "turn" to "left"
        16 -> "turn" to "slight left"
        17 -> "continue" to "straight"
        18, 20 -> "off ramp" to "right"
        19, 21 -> "off ramp" to "left"
        22, 23, 24 -> "fork" to "straight"
        25 -> "merge" to "straight"
        26, 27 -> "roundabout" to "right"
        28, 29 -> "continue" to "straight"
        else -> "turn" to "straight"
    }

    fun parseTrip(
        trip: ValhallaTrip,
        waypoints: List<LocationPoint>,
        carSpeedPref: SpeedPreference = SpeedPreference.NORMAL
    ): RouteResult {
        val allPoints = mutableListOf<LocationPoint>()
        val steps = mutableListOf<RouteStep>()

        for ((legIdx, leg) in trip.legs.withIndex()) {
            val legPoints = decodePolyline6(leg.shape)
            val baseOffset = if (legIdx == 0 || allPoints.isEmpty()) {
                allPoints.size
            } else {
                // Skip repeated junction coordinate between consecutive legs
                (allPoints.size - 1).coerceAtLeast(0)
            }
            if (legIdx == 0 || allPoints.isEmpty()) {
                allPoints.addAll(legPoints)
            } else if (legPoints.size > 1) {
                allPoints.addAll(legPoints.subList(1, legPoints.size))
            }

            for (m in leg.maneuvers) {
                val (mType, mMod) = mapManeuverToOsrmTypeModifier(m.type)
                val pointIdx = (baseOffset + m.beginShapeIndex).coerceIn(0, (allPoints.size - 1).coerceAtLeast(0))
                val mLoc = allPoints.getOrNull(pointIdx)
                val roadRef = m.streetNames.firstOrNull { ROAD_REF_REGEX.matches(it.trim()) }?.trim().orEmpty()
                val roadName = m.streetNames.firstOrNull { !ROAD_REF_REGEX.matches(it.trim()) }?.trim().orEmpty()
                val instructionText = m.instruction.trim().trimEnd('.').ifBlank {
                    when {
                        roadName.isNotBlank() -> "Weiter auf $roadName"
                        roadRef.isNotBlank() -> "Weiter auf $roadRef"
                        else -> "Dem Weg folgen"
                    }
                }
                steps.add(
                    RouteStep(
                        instruction = instructionText,
                        distanceMeters = (m.length * 1000.0).coerceAtLeast(0.0),
                        durationSeconds = (m.time * carSpeedPref.carTimeFactor).coerceAtLeast(0.0),
                        maneuverType = mType,
                        maneuverModifier = mMod,
                        maneuverLocation = mLoc,
                        roadName = roadName,
                        roadRef = roadRef,
                        roundaboutExit = m.roundaboutExitCount
                    )
                )
            }
        }

        val totalDistMeters = (trip.summary.length * 1000.0).coerceAtLeast(0.0)
        val totalDurSec = (trip.summary.time * carSpeedPref.carTimeFactor).coerceAtLeast(0.0)
        return RouteResult(
            waypoints = waypoints,
            geometryPoints = allPoints,
            totalDistanceMeters = totalDistMeters,
            totalDurationSeconds = totalDurSec,
            mode = TravelMode.CAR,
            steps = steps,
            hasToll = trip.summary.hasToll,
            hasHighway = trip.summary.hasHighway,
            hasFerry = trip.summary.hasFerry
        )
    }
}
