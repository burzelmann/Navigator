package com.example.nagivator.data.repository

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

data class FuelStation(
    val id: String,
    val name: String,
    val brand: String,
    val street: String,
    val houseNumber: String,
    val postCode: String,
    val place: String,
    val latitude: Double,
    val longitude: Double,
    val distanceKm: Double,
    val priceEur: Double?,
    val isOpen: Boolean,
    val fuelType: FuelType,
    val routeDetourKm: Double? = null
) {
    val displayTitle: String
        get() = brand.ifBlank { name }.ifBlank { "Tankstelle" }

    val formattedAddress: String
        get() = buildString {
            val streetLine = listOf(street, houseNumber).filter { it.isNotBlank() }.joinToString(" ")
            if (streetLine.isNotBlank()) append(streetLine)
            if (place.isNotBlank()) {
                if (isNotEmpty()) append(", ")
                append(place)
            }
        }
}

@Serializable
private data class TankerkoenigStationDto(
    val id: String = "",
    val name: String = "",
    val brand: String = "",
    val street: String = "",
    val houseNumber: String = "",
    val postCode: Int? = null,
    val place: String = "",
    val lat: Double = 0.0,
    val lng: Double = 0.0,
    val dist: Double = 0.0,
    val price: Double? = null,
    val isOpen: Boolean = false
)

@Serializable
private data class TankerkoenigListResponse(
    val ok: Boolean = false,
    val message: String? = null,
    val stations: List<TankerkoenigStationDto> = emptyList()
)

private data class FuelCacheEntry(
    val timestampMs: Long,
    val stations: List<FuelStation>
)

/**
 * Fetches live German fuel prices from Tankerkönig (MTS-K, CC BY 4.0) using the user's
 * personal API key and chosen [FuelType]. Enforces a 5-minute fair-use cache per ~2 km grid cell
 * and strictly respects [UserSettingsRepository.isOfflineModeEnabled].
 */
class FuelPriceRepository {

    private val okHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS)
        .callTimeout(9, TimeUnit.SECONDS)
        .build()

    suspend fun fetchNearbyStations(
        latitude: Double,
        longitude: Double,
        radiusKm: Int,
        fuelType: FuelType,
        apiKey: String,
        forceRefresh: Boolean = false
    ): Result<List<FuelStation>> = withContext(Dispatchers.IO) {
        runCatching {
            if (UserSettingsRepository.isOfflineModeEnabled) {
                throw IOException("Offline-Modus aktiv")
            }
            val cleanedKey = apiKey.trim()
            if (cleanedKey.isEmpty()) {
                throw IllegalStateException("Kein Tankerkönig API-Key hinterlegt")
            }

            val clampedRadius = radiusKm.coerceIn(1, 25)
            val key = cacheKey(latitude, longitude, clampedRadius, fuelType)
            val now = System.currentTimeMillis()
            if (!forceRefresh) {
                val cached = cache[key]
                if (cached != null && (now - cached.timestampMs) < CACHE_TTL_MS) {
                    return@runCatching cached.stations
                }
            }

            val encodedKey = URLEncoder.encode(cleanedKey, "UTF-8")
            val url = String.format(
                Locale.US,
                "https://creativecommons.tankerkoenig.de/json/list.php?lat=%.5f&lng=%.5f&rad=%d&sort=price&type=%s&apikey=%s",
                latitude,
                longitude,
                clampedRadius,
                fuelType.apiValue,
                encodedKey
            )

            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "Nagivator/1.0 (Android App; com.verhuelsdonk.navigator)")
                .build()

            val body = okHttpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("Tankerkönig HTTP ${resp.code()}")
                resp.body()?.string() ?: throw IOException("Leere Tankerkönig-Antwort")
            }

            val stations = parseStationsJson(body, fuelType)
            cache[key] = FuelCacheEntry(timestampMs = now, stations = stations)
            Log.i(TAG, "Fetched ${stations.size} ${fuelType.label} stations within ${clampedRadius}km")
            stations
        }
    }

    /**
     * Searches open fuel stations along the remaining [route] corridor (up to 3 sample points ahead:
     * current position, ~20 km, ~45 km), filtering to stations within [maxDetourKm] of the route
     * polyline and sorting cheapest-first.
     */
    suspend fun fetchStationsAlongRoute(
        route: com.example.nagivator.domain.model.RouteResult,
        fuelType: FuelType,
        apiKey: String,
        maxDetourKm: Double = 3.5,
        forceRefresh: Boolean = false
    ): Result<List<FuelStation>> = withContext(Dispatchers.IO) {
        runCatching {
            val samplePoints = sampleRouteSearchCenters(route.geometryPoints)
            if (samplePoints.isEmpty()) {
                throw IllegalArgumentException("Keine Routengeometrie für Tankstellensuche")
            }

            val allById = LinkedHashMap<String, FuelStation>()
            var lastError: Throwable? = null
            for (pt in samplePoints) {
                val res = fetchNearbyStations(
                    latitude = pt.latitude,
                    longitude = pt.longitude,
                    radiusKm = 8,
                    fuelType = fuelType,
                    apiKey = apiKey,
                    forceRefresh = forceRefresh
                )
                res.onSuccess { list ->
                    list.forEach { st -> allById.putIfAbsent(st.id, st) }
                }.onFailure { err ->
                    lastError = err
                }
            }
            if (allById.isEmpty() && lastError != null) {
                throw lastError!!
            }

            val filtered = filterStationsAlongRoute(
                stations = allById.values.toList(),
                routeGeometry = route.geometryPoints,
                maxDetourKm = maxDetourKm
            )
            Log.i(TAG, "Fetched ${filtered.size} ${fuelType.label} stations along route (from ${allById.size} candidates)")
            filtered
        }
    }

    companion object {
        private const val TAG = "FuelPriceRepo"
        const val CACHE_TTL_MS = 5L * 60 * 1000L // 5 minutes (Tankerkönig fair-use recommendation)

        private val json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
        }

        private val cache = ConcurrentHashMap<String, FuelCacheEntry>()

        fun cacheKey(latitude: Double, longitude: Double, radiusKm: Int, fuelType: FuelType): String {
            // ~2 km grid quantization (0.02°)
            val latBucket = (latitude * 50.0).roundToInt()
            val lonBucket = (longitude * 50.0).roundToInt()
            return "$latBucket|$lonBucket|$radiusKm|${fuelType.apiValue}"
        }

        /**
         * Picks up to 3 search centers along the remaining route geometry (~0 km, ~20 km, ~45 km)
         * so a single route fuel search covers the upcoming ~55 km without hammering the API.
         */
        fun sampleRouteSearchCenters(
            geometry: List<com.example.nagivator.domain.model.LocationPoint>,
            offsetsKm: List<Double> = listOf(0.0, 20.0, 45.0)
        ): List<com.example.nagivator.domain.model.LocationPoint> {
            if (geometry.isEmpty()) return emptyList()
            val result = mutableListOf<com.example.nagivator.domain.model.LocationPoint>()
            var cumKm = 0.0
            var nextTargetIdx = 0

            for (i in geometry.indices) {
                if (i > 0) {
                    cumKm += com.example.nagivator.car.CarNavigationHelper.haversineMeters(
                        geometry[i - 1].latitude, geometry[i - 1].longitude,
                        geometry[i].latitude, geometry[i].longitude
                    ) / 1000.0
                }
                while (nextTargetIdx < offsetsKm.size && cumKm >= offsetsKm[nextTargetIdx]) {
                    result.add(geometry[i])
                    nextTargetIdx++
                }
                if (nextTargetIdx >= offsetsKm.size) break
            }
            if (result.isEmpty()) {
                result.add(geometry.first())
            }
            return result
        }

        /**
         * Filters open stations to those within [maxDetourKm] of [routeGeometry], attaches
         * [FuelStation.routeDetourKm], and sorts cheapest-first (then smallest detour).
         */
        fun filterStationsAlongRoute(
            stations: List<FuelStation>,
            routeGeometry: List<com.example.nagivator.domain.model.LocationPoint>,
            maxDetourKm: Double = 3.5
        ): List<FuelStation> {
            if (routeGeometry.size < 2) return stations
            return stations
                .filter { it.isOpen }
                .mapNotNull { st ->
                    val (distMeters, _) = com.example.nagivator.car.CarNavigationHelper.distanceToPolyline(
                        com.example.nagivator.domain.model.LocationPoint(st.latitude, st.longitude),
                        routeGeometry
                    )
                    val detourKm = distMeters / 1000.0
                    if (detourKm <= maxDetourKm) {
                        st.copy(routeDetourKm = detourKm)
                    } else null
                }
                .sortedWith(
                    compareBy<FuelStation>(
                        { it.priceEur ?: Double.MAX_VALUE },
                        { it.routeDetourKm ?: it.distanceKm }
                    )
                )
        }

        fun parseStationsJson(body: String, fuelType: FuelType): List<FuelStation> {
            val parsed = json.decodeFromString<TankerkoenigListResponse>(body)
            if (!parsed.ok) {
                throw IOException(parsed.message?.ifBlank { null } ?: "Tankerkönig API-Fehler")
            }
            return parsed.stations
                .filter { it.lat != 0.0 && it.lng != 0.0 && it.price != null && it.price > 0.0 }
                .map { dto ->
                    FuelStation(
                        id = dto.id,
                        name = dto.name.trim(),
                        brand = dto.brand.trim(),
                        street = dto.street.trim(),
                        houseNumber = dto.houseNumber.trim(),
                        postCode = dto.postCode?.toString().orEmpty(),
                        place = dto.place.trim(),
                        latitude = dto.lat,
                        longitude = dto.lng,
                        distanceKm = dto.dist,
                        priceEur = dto.price,
                        isOpen = dto.isOpen,
                        fuelType = fuelType
                    )
                }
                // Open stations sorted cheapest-first, closed stations excluded
                .filter { it.isOpen }
                .sortedWith(compareBy<FuelStation>({ it.priceEur ?: Double.MAX_VALUE }, { it.distanceKm }))
        }

        /**
         * Formats a German fuel price with superscript tenth-cent digit: `1.689` -> `"1,68⁹ €"`.
         */
        fun formatGermanFuelPrice(priceEur: Double?): String {
            if (priceEur == null || priceEur <= 0.0) return "– €"
            val milli = (priceEur * 1000.0).roundToInt()
            val euros = milli / 1000
            val cents = (milli % 1000) / 10
            val tenth = milli % 10
            val superDigit = when (tenth) {
                0 -> "⁰"
                1 -> "¹"
                2 -> "²"
                3 -> "³"
                4 -> "⁴"
                5 -> "⁵"
                6 -> "⁶"
                7 -> "⁷"
                8 -> "⁸"
                9 -> "⁹"
                else -> tenth.toString()
            }
            return String.format(Locale.GERMANY, "%d,%02d%s €", euros, cents, superDigit)
        }
    }
}
