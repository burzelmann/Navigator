package com.example.nagivator.data.repository

import com.example.nagivator.car.CarNavigationHelper
import com.example.nagivator.domain.model.CorridorPoiResult
import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.PoiSearchCategory
import com.example.nagivator.domain.model.RouteResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Searches POIs along an active route corridor (categories or free-text) as well as
 * nearby categories around the current map center. Uses Tankerkönig live prices for
 * `FUEL` when configured, otherwise keyless OpenStreetMap Overpass data.
 */
class RouteCorridorPoiRepository {

    private val client = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val req = chain.request().newBuilder()
                .header("User-Agent", "Nagivator/1.0 (Android App; com.verhuelsdonk.navigator)")
                .build()
            chain.proceed(req)
        }
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(9, TimeUnit.SECONDS)
        .build()

    private data class CacheEntry(
        val timestampMs: Long,
        val results: List<CorridorPoiResult>
    )

    suspend fun searchCategoryAlongRoute(
        route: RouteResult,
        currentLocation: LocationPoint?,
        category: PoiSearchCategory,
        userSettings: UserSettings,
        fuelPriceRepository: FuelPriceRepository = FuelPriceRepository()
    ): Result<List<CorridorPoiResult>> = withContext(Dispatchers.IO) {
        runCatching {
            if (UserSettingsRepository.isOfflineModeEnabled) {
                throw IOException("Offline-Modus aktiv")
            }

            if (category == PoiSearchCategory.FUEL && userSettings.isFuelSearchConfigured) {
                val fuelType = userSettings.fuelType!!
                val stations = fuelPriceRepository.fetchStationsAlongRoute(
                    route = route,
                    fuelType = fuelType,
                    apiKey = userSettings.tankerkoenigApiKey
                ).getOrThrow()
                return@runCatching stations.map { st ->
                    val detourKm = st.routeDetourKm
                    val detourMin = detourKm?.let { (it / 40.0 * 60.0).roundToInt().coerceAtLeast(1) }
                    val pricePart = st.priceEur?.let {
                        String.format(Locale.GERMANY, "%.3f €", it)
                    }.orEmpty()
                    val subtitle = listOfNotNull(
                        pricePart.takeIf { it.isNotBlank() },
                        st.formattedAddress.takeIf { it.isNotBlank() }
                    ).joinToString(" • ")
                    CorridorPoiResult(
                        id = "tk_${st.id}",
                        name = st.displayTitle,
                        subtitle = subtitle.ifBlank { fuelType.label },
                        category = PoiSearchCategory.FUEL,
                        latitude = st.latitude,
                        longitude = st.longitude,
                        distanceMeters = st.distanceKm * 1_000.0,
                        estimatedDetourKm = detourKm,
                        estimatedDetourMinutes = detourMin,
                        priceEur = st.priceEur,
                        isOpen = st.isOpen
                    )
                }.take(20)
            }

            val anchors = sampleCorridorAnchors(route, currentLocation, maxAnchors = 4)
            if (anchors.isEmpty()) return@runCatching emptyList()

            val cacheKey = buildString {
                append("corridor|${category.name}|")
                anchors.forEach {
                    append(String.format(Locale.US, "%.2f,%.2f;", it.latitude, it.longitude))
                }
            }
            val now = System.currentTimeMillis()
            cache[cacheKey]?.let { entry ->
                if ((now - entry.timestampMs) < CACHE_TTL_MS) {
                    return@runCatching entry.results
                }
            }

            val nomBox = computeRemainingViewbox(route, currentLocation, padMeters = 2_500.0, maxLookaheadMeters = 30_000.0)
            if (nomBox != null) {
                val (left, top, right, bottom) = nomBox
                val nomBody = executeNominatimSearch(category.nominatimQuery, left, top, right, bottom, limit = 20)
                if (!nomBody.isNullOrBlank()) {
                    val nomParsed = parseNominatimPoisJson(nomBody, category)
                    val nomRanked = rankAlongRoute(
                        candidates = nomParsed,
                        route = route,
                        currentLocation = currentLocation,
                        maxCorridorMeters = 2_500.0
                    ).take(20)
                    if (nomRanked.isNotEmpty()) {
                        cache[cacheKey] = CacheEntry(now, nomRanked)
                        return@runCatching nomRanked
                    }
                }
            }

            val query = buildOverpassQueryForAnchors(anchors, category, radiusMeters = 1_800, limit = 40)
            val body = executeOverpassQuery(query) ?: return@runCatching emptyList()
            val parsed = parseOverpassPoisJson(body, category)
            val ranked = rankAlongRoute(
                candidates = parsed,
                route = route,
                currentLocation = currentLocation,
                maxCorridorMeters = 2_500.0
            ).take(20)
            cache[cacheKey] = CacheEntry(now, ranked)
            ranked
        }
    }

    suspend fun searchFreeTextAlongRoute(
        route: RouteResult,
        currentLocation: LocationPoint?,
        query: String,
        routingRepository: RoutingRepository = RoutingRepository()
    ): Result<List<CorridorPoiResult>> = withContext(Dispatchers.IO) {
        runCatching {
            val cleaned = query.trim()
            if (cleaned.isEmpty()) return@runCatching emptyList()
            if (UserSettingsRepository.isOfflineModeEnabled) {
                throw IOException("Offline-Modus aktiv")
            }

            val anchors = sampleCorridorAnchors(route, currentLocation, maxAnchors = 3)
            if (anchors.isEmpty()) return@runCatching emptyList()

            val candidates = coroutineScope {
                anchors.map { anchor ->
                    async {
                        routingRepository.searchPlaces(
                            query = cleaned,
                            biasLat = anchor.latitude,
                            biasLon = anchor.longitude,
                            limit = 8
                        ).getOrDefault(emptyList())
                    }
                }.awaitAll().flatten()
            }

            val mapped = candidates.mapIndexed { idx, pt ->
                CorridorPoiResult(
                    id = "ft_${idx}_${String.format(Locale.US, "%.4f_%.4f", pt.latitude, pt.longitude)}",
                    name = pt.name.ifBlank { cleaned },
                    subtitle = pt.address,
                    category = null,
                    latitude = pt.latitude,
                    longitude = pt.longitude,
                    distanceMeters = 0.0
                )
            }

            rankAlongRoute(
                candidates = mapped,
                route = route,
                currentLocation = currentLocation,
                maxCorridorMeters = 4_000.0
            ).take(20)
        }
    }

    suspend fun searchCategoryNearby(
        centerLat: Double,
        centerLon: Double,
        category: PoiSearchCategory,
        radiusMeters: Int = 5_500,
        userSettings: UserSettings,
        fuelPriceRepository: FuelPriceRepository = FuelPriceRepository()
    ): Result<List<CorridorPoiResult>> = withContext(Dispatchers.IO) {
        runCatching {
            if (UserSettingsRepository.isOfflineModeEnabled) {
                throw IOException("Offline-Modus aktiv")
            }

            if (category == PoiSearchCategory.FUEL && userSettings.isFuelSearchConfigured) {
                val fuelType = userSettings.fuelType!!
                val stations = fuelPriceRepository.fetchNearbyStations(
                    latitude = centerLat,
                    longitude = centerLon,
                    radiusKm = (radiusMeters / 1_000).coerceIn(1, 15),
                    fuelType = fuelType,
                    apiKey = userSettings.tankerkoenigApiKey
                ).getOrThrow()
                return@runCatching stations.map { st ->
                    val pricePart = st.priceEur?.let {
                        String.format(Locale.GERMANY, "%.3f €", it)
                    }.orEmpty()
                    val subtitle = listOfNotNull(
                        pricePart.takeIf { it.isNotBlank() },
                        st.formattedAddress.takeIf { it.isNotBlank() }
                    ).joinToString(" • ")
                    CorridorPoiResult(
                        id = "tk_near_${st.id}",
                        name = st.displayTitle,
                        subtitle = subtitle.ifBlank { fuelType.label },
                        category = PoiSearchCategory.FUEL,
                        latitude = st.latitude,
                        longitude = st.longitude,
                        distanceMeters = st.distanceKm * 1_000.0,
                        priceEur = st.priceEur,
                        isOpen = st.isOpen
                    )
                }.take(20)
            }

            val cacheKey = String.format(Locale.US, "near|%s|%.2f,%.2f|%d", category.name, centerLat, centerLon, radiusMeters)
            val now = System.currentTimeMillis()
            cache[cacheKey]?.let { entry ->
                if ((now - entry.timestampMs) < CACHE_TTL_MS) {
                    return@runCatching entry.results
                }
            }

            // 1. Primary: fast bounded Nominatim search (returns names, addresses & extratags in ~200-600 ms)
            val dLat = radiusMeters / 111_320.0
            val cosLat = kotlin.math.cos(Math.toRadians(centerLat)).coerceAtLeast(0.1)
            val dLon = radiusMeters / (111_320.0 * cosLat)
            val nomBody = executeNominatimSearch(
                query = category.nominatimQuery,
                left = centerLon - dLon,
                top = centerLat + dLat,
                right = centerLon + dLon,
                bottom = centerLat - dLat,
                limit = 20
            )
            if (!nomBody.isNullOrBlank()) {
                val nomParsed = parseNominatimPoisJson(nomBody, category)
                    .map { item ->
                        val dist = CarNavigationHelper.haversineMeters(centerLat, centerLon, item.latitude, item.longitude)
                        item.copy(distanceMeters = dist)
                    }
                    .sortedBy { it.distanceMeters }
                val nomDeduped = deduplicateByProximity(nomParsed, radiusMeters = 60.0).take(20)
                if (nomDeduped.isNotEmpty()) {
                    cache[cacheKey] = CacheEntry(now, nomDeduped)
                    return@runCatching nomDeduped
                }
            }

            // 2. Fallback: Overpass (strictly JSON-validated)
            val query = buildOverpassQueryForAnchors(
                anchors = listOf(LocationPoint(centerLat, centerLon)),
                category = category,
                radiusMeters = radiusMeters,
                limit = 25
            )
            val body = executeOverpassQuery(query) ?: return@runCatching emptyList()
            val parsed = parseOverpassPoisJson(body, category)
                .map { item ->
                    val dist = CarNavigationHelper.haversineMeters(centerLat, centerLon, item.latitude, item.longitude)
                    item.copy(distanceMeters = dist)
                }
                .sortedBy { it.distanceMeters }
            val deduped = deduplicateByProximity(parsed, radiusMeters = 60.0).take(20)
            cache[cacheKey] = CacheEntry(now, deduped)
            deduped
        }
    }

    private fun executeNominatimSearch(
        query: String,
        left: Double,
        top: Double,
        right: Double,
        bottom: Double,
        limit: Int
    ): String? {
        val viewbox = String.format(Locale.US, "%.5f,%.5f,%.5f,%.5f", left, top, right, bottom)
        val url = "https://nominatim.openstreetmap.org/search?format=json" +
            "&q=${URLEncoder.encode(query, "UTF-8")}" +
            "&bounded=1&viewbox=$viewbox&addressdetails=1&extratags=1&limit=$limit"
        return runCatching {
            val req = Request.Builder().url(url).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body()?.string()?.trimStart() ?: return@use null
                body.takeIf { it.startsWith("[") }
            }
        }.getOrNull()
    }

    private fun computeRemainingViewbox(
        route: RouteResult,
        currentLocation: LocationPoint?,
        padMeters: Double,
        maxLookaheadMeters: Double
    ): List<Double>? {
        val pts = route.geometryPoints
        if (pts.isEmpty()) return null
        val startIdx = if (currentLocation != null && pts.size >= 2) {
            CarNavigationHelper.distanceToPolyline(currentLocation, pts).second.coerceIn(0, pts.lastIndex)
        } else 0
        var acc = 0.0
        var minLat = pts[startIdx].latitude
        var maxLat = pts[startIdx].latitude
        var minLon = pts[startIdx].longitude
        var maxLon = pts[startIdx].longitude
        for (i in (startIdx + 1) until pts.size) {
            acc += CarNavigationHelper.haversineMeters(
                pts[i - 1].latitude, pts[i - 1].longitude,
                pts[i].latitude, pts[i].longitude
            )
            minLat = minOf(minLat, pts[i].latitude)
            maxLat = maxOf(maxLat, pts[i].latitude)
            minLon = minOf(minLon, pts[i].longitude)
            maxLon = maxOf(maxLon, pts[i].longitude)
            if (acc >= maxLookaheadMeters) break
        }
        val midLat = (minLat + maxLat) / 2.0
        val padLat = padMeters / 111_320.0
        val cosLat = kotlin.math.cos(Math.toRadians(midLat)).coerceAtLeast(0.1)
        val padLon = padMeters / (111_320.0 * cosLat)
        return listOf(minLon - padLon, maxLat + padLat, maxLon + padLon, minLat - padLat)
    }

    private fun executeOverpassQuery(query: String): String? {
        val formBody = okhttp3.FormBody.Builder().add("data", query).build()
        for (endpoint in OVERPASS_ENDPOINTS) {
            val result = runCatching {
                val req = Request.Builder().url(endpoint).post(formBody).build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body()?.string()?.trimStart() ?: return@use null
                    // Guard against mirrors (e.g. kumi.systems) returning HTTP 200 XHTML error pages
                    body.takeIf { it.startsWith("{") }
                }
            }.getOrNull()
            if (!result.isNullOrBlank()) return result
        }
        return null
    }

    private fun buildOverpassQueryForAnchors(
        anchors: List<LocationPoint>,
        category: PoiSearchCategory,
        radiusMeters: Int,
        limit: Int
    ): String {
        val clauses = buildString {
            for (pt in anchors) {
                val coord = String.format(Locale.US, "%d,%.5f,%.5f", radiusMeters, pt.latitude, pt.longitude)
                if (category == PoiSearchCategory.REST_AREA) {
                    append("nwr[\"highway\"~\"^(services|rest_area)$\"](around:$coord);")
                    append("nwr[\"amenity\"=\"toilets\"](around:$coord);")
                } else {
                    append("nwr${category.overpassFilter}(around:$coord);")
                }
            }
        }
        return "[out:json][timeout:8];($clauses);out center $limit;"
    }

    companion object {
        private const val CACHE_TTL_MS = 3 * 60 * 1_000L
        private val OVERPASS_ENDPOINTS = listOf(
            "https://overpass-api.de/api/interpreter",
            "https://overpass.kumi.systems/api/interpreter"
        )
        private val parserJson = Json { ignoreUnknownKeys = true }
        private val cache = ConcurrentHashMap<String, CacheEntry>()

        /**
         * Samples up to [maxAnchors] evenly spaced points along the remaining portion of [route].
         */
        fun sampleCorridorAnchors(
            route: RouteResult,
            currentLocation: LocationPoint?,
            maxAnchors: Int = 4
        ): List<LocationPoint> {
            val pts = route.geometryPoints
            if (pts.isEmpty() || maxAnchors <= 0) return emptyList()
            if (pts.size == 1) return listOf(pts.first())

            val startIdx = if (currentLocation != null) {
                val segIdx = CarNavigationHelper.distanceToPolyline(currentLocation, pts).second.coerceIn(0, pts.lastIndex)
                if (segIdx < pts.lastIndex &&
                    CarNavigationHelper.haversineMeters(
                        currentLocation.latitude, currentLocation.longitude,
                        pts[segIdx + 1].latitude, pts[segIdx + 1].longitude
                    ) < CarNavigationHelper.haversineMeters(
                        currentLocation.latitude, currentLocation.longitude,
                        pts[segIdx].latitude, pts[segIdx].longitude
                    )
                ) {
                    segIdx + 1
                } else {
                    segIdx
                }
            } else {
                0
            }
            val remaining = pts.subList(startIdx, pts.size)
            if (remaining.size <= maxAnchors) return remaining

            val out = ArrayList<LocationPoint>(maxAnchors)
            val lastIdx = remaining.lastIndex
            for (i in 0 until maxAnchors) {
                val idx = if (maxAnchors == 1) 0 else ((i.toDouble() / (maxAnchors - 1)) * lastIdx).roundToInt().coerceIn(0, lastIdx)
                out.add(remaining[idx])
            }
            return out.distinctBy { String.format(Locale.US, "%.4f,%.4f", it.latitude, it.longitude) }
        }

        /**
         * Estimates extra round-trip detour distance (km) and time (min) from perpendicular route distance.
         */
        fun estimateDetour(distanceFromRouteMeters: Double): Pair<Double, Int> {
            val safeDist = distanceFromRouteMeters.coerceAtLeast(0.0)
            val rawKm = (safeDist * 2.4) / 1_000.0
            val roundedKm = (rawKm * 10.0).roundToInt() / 10.0
            val detourMin = ((roundedKm / 40.0) * 60.0).roundToInt().coerceAtLeast(1)
            return roundedKm to detourMin
        }

        /**
         * Parses a Nominatim JSON array (`addressdetails=1&extratags=1`) into [CorridorPoiResult]s,
         * preserving rich metadata so tapping a result opens `PoiDetailsCard` immediately with 0 extra latency.
         */
        fun parseNominatimPoisJson(rawJson: String, category: PoiSearchCategory): List<CorridorPoiResult> {
            val trimmed = rawJson.trimStart()
            if (!trimmed.startsWith("[")) return emptyList()
            val arr = runCatching { parserJson.parseToJsonElement(trimmed).jsonArray }.getOrNull()
                ?: return emptyList()
            val out = mutableListOf<CorridorPoiResult>()

            for (el in arr) {
                val obj = el as? JsonObject ?: continue
                val placeId = obj["place_id"]?.jsonPrimitive?.content ?: continue
                val lat = obj["lat"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: continue
                val lon = obj["lon"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: continue
                val displayName = obj["display_name"]?.jsonPrimitive?.content?.trim().orEmpty()
                val rawName = obj["name"]?.jsonPrimitive?.content?.trim().orEmpty()
                val addr = obj["address"] as? JsonObject
                val extra = obj["extratags"] as? JsonObject

                fun extraTag(key: String): String? =
                    extra?.get(key)?.jsonPrimitive?.content?.trim()?.takeIf { it.isNotBlank() }

                val road = addr?.get("road")?.jsonPrimitive?.content?.trim().orEmpty()
                val house = addr?.get("house_number")?.jsonPrimitive?.content?.trim().orEmpty()
                val city = addr?.get("town")?.jsonPrimitive?.content?.trim()
                    ?: addr?.get("city")?.jsonPrimitive?.content?.trim()
                    ?: addr?.get("village")?.jsonPrimitive?.content?.trim()
                    ?: addr?.get("municipality")?.jsonPrimitive?.content?.trim()
                    ?: ""
                val streetLine = listOf(road, house).filter { it.isNotBlank() }.joinToString(" ")
                val addrLine = listOf(streetLine, city).filter { it.isNotBlank() }.joinToString(", ")

                val name = rawName.ifBlank {
                    displayName.substringBefore(",").trim().ifBlank { category.shortLabel }
                }
                val openingHours = extraTag("opening_hours")
                val subtitle = listOfNotNull(
                    addrLine.takeIf { it.isNotBlank() },
                    openingHours?.takeIf { it.isNotBlank() }
                ).joinToString(" • ").ifBlank { category.label }

                val rich = extra?.let { PoiDetailsRepository.extractDetailsFromJson(it) }?.takeIf { it.hasAnyInfo() }

                out.add(
                    CorridorPoiResult(
                        id = "nom_$placeId",
                        name = name,
                        subtitle = subtitle,
                        category = category,
                        latitude = lat,
                        longitude = lon,
                        distanceMeters = 0.0,
                        openingHours = openingHours,
                        richDetails = rich
                    )
                )
            }
            return out
        }

        /**
         * Parses an Overpass JSON response (`node`, `way`/`relation` with `center`) into [CorridorPoiResult]s.
         */
        fun parseOverpassPoisJson(rawJson: String, category: PoiSearchCategory): List<CorridorPoiResult> {
            val root = runCatching { parserJson.parseToJsonElement(rawJson).jsonObject }.getOrNull()
                ?: return emptyList()
            val elements = root["elements"]?.jsonArray ?: return emptyList()
            val out = mutableListOf<CorridorPoiResult>()

            for (el in elements) {
                val obj = el as? JsonObject ?: continue
                val id = obj["id"]?.jsonPrimitive?.content ?: continue
                val type = obj["type"]?.jsonPrimitive?.content.orEmpty()
                val lat = obj["lat"]?.jsonPrimitive?.doubleOrNull
                    ?: obj["center"]?.jsonObject?.get("lat")?.jsonPrimitive?.doubleOrNull
                    ?: continue
                val lon = obj["lon"]?.jsonPrimitive?.doubleOrNull
                    ?: obj["center"]?.jsonObject?.get("lon")?.jsonPrimitive?.doubleOrNull
                    ?: continue
                val tags = obj["tags"]?.jsonObject

                fun tag(key: String): String? =
                    tags?.get(key)?.jsonPrimitive?.content?.trim()?.takeIf { it.isNotBlank() }

                val fallbackName = when {
                    category == PoiSearchCategory.REST_AREA && tag("amenity") == "toilets" -> "Öffentliches WC"
                    else -> category.shortLabel
                }
                val name = tag("name") ?: tag("brand") ?: tag("operator") ?: fallbackName

                val streetLine = listOfNotNull(tag("addr:street"), tag("addr:housenumber")).joinToString(" ").trim()
                val city = tag("addr:city").orEmpty()
                val addr = listOf(streetLine, city).filter { it.isNotBlank() }.joinToString(", ")
                val openingHours = tag("opening_hours")
                val subtitle = listOfNotNull(
                    addr.takeIf { it.isNotBlank() },
                    openingHours?.takeIf { it.isNotBlank() }
                ).joinToString(" • ").ifBlank { category.label }

                out.add(
                    CorridorPoiResult(
                        id = "${type}_$id",
                        name = name,
                        subtitle = subtitle,
                        category = category,
                        latitude = lat,
                        longitude = lon,
                        distanceMeters = 0.0,
                        openingHours = openingHours
                    )
                )
            }
            return out
        }

        /**
         * Filters candidates to those within [maxCorridorMeters] of [route]'s remaining geometry,
         * attaches detour estimates, deduplicates within 80 m, and sorts by smallest detour.
         */
        fun rankAlongRoute(
            candidates: List<CorridorPoiResult>,
            route: RouteResult,
            currentLocation: LocationPoint?,
            maxCorridorMeters: Double = 2_500.0
        ): List<CorridorPoiResult> {
            if (route.geometryPoints.size < 2 || candidates.isEmpty()) return emptyList()
            val startIdx = if (currentLocation != null) {
                CarNavigationHelper.distanceToPolyline(currentLocation, route.geometryPoints).second
            } else {
                0
            }
            val remainingGeom = route.geometryPoints.subList(
                startIdx.coerceIn(0, route.geometryPoints.lastIndex - 1),
                route.geometryPoints.size
            )

            val enriched = candidates.mapNotNull { item ->
                val (distFromRoute, _) = CarNavigationHelper.distanceToPolyline(
                    LocationPoint(item.latitude, item.longitude),
                    remainingGeom
                )
                if (distFromRoute > maxCorridorMeters) return@mapNotNull null
                val (detourKm, detourMin) = estimateDetour(distFromRoute.toDouble())
                val directDist = currentLocation?.let {
                    CarNavigationHelper.haversineMeters(it.latitude, it.longitude, item.latitude, item.longitude)
                } ?: distFromRoute.toDouble()
                item.copy(
                    distanceMeters = directDist,
                    estimatedDetourKm = detourKm,
                    estimatedDetourMinutes = detourMin
                )
            }

            val deduped = deduplicateByProximity(enriched, radiusMeters = 80.0)
            return deduped.sortedWith(
                compareBy<CorridorPoiResult>(
                    { it.estimatedDetourKm ?: Double.MAX_VALUE },
                    { it.priceEur ?: Double.MAX_VALUE },
                    { it.distanceMeters }
                )
            )
        }

        private fun deduplicateByProximity(
            items: List<CorridorPoiResult>,
            radiusMeters: Double
        ): List<CorridorPoiResult> {
            val kept = mutableListOf<CorridorPoiResult>()
            for (item in items) {
                val duplicate = kept.any { other ->
                    CarNavigationHelper.haversineMeters(other.latitude, other.longitude, item.latitude, item.longitude) <= radiusMeters &&
                        other.name.equals(item.name, ignoreCase = true)
                }
                if (!duplicate) {
                    kept.add(item)
                }
            }
            return kept
        }
    }
}
