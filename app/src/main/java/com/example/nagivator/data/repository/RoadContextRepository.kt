package com.example.nagivator.data.repository

import com.example.nagivator.car.CarNavigationHelper
import com.example.nagivator.data.remote.OsmMapApi
import com.example.nagivator.data.remote.OsmMapElement
import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.RoadContextSnapshot
import com.example.nagivator.domain.model.RoadHazard
import com.example.nagivator.domain.model.RoadHazardType
import com.example.nagivator.domain.model.RoadSignal
import com.example.nagivator.domain.model.RoadSignalType
import java.util.Calendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.MediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * Fetches live OSM speed limits (`maxspeed`) and prominent junction/traffic signals
 * (traffic lights, stop signs, give-way, roundabouts) from the official keyless OSM 0.6 Map API.
 * Caches road geometries in memory so speed-limit updates as you turn onto a new street happen in 0 ms.
 */
class RoadContextRepository {

    private data class CachedRoadWay(
        val speedLimitKmh: Int,
        val points: List<LocationPoint>
    )

    private data class CachedArea(
        val centerLat: Double,
        val centerLon: Double,
        val fetchedAtMs: Long,
        val roads: List<CachedRoadWay>,
        val signals: List<RoadSignal>,
        val hazards: List<RoadHazard>
    )

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val req = chain.request().newBuilder()
                .header("User-Agent", "Nagivator/1.0 (Android App; com.verhuelsdonk.navigator)")
                .build()
            chain.proceed(req)
        }
        .build()

    private val osmMapApi: OsmMapApi by lazy {
        Retrofit.Builder()
            .baseUrl("https://api.openstreetmap.org/")
            .client(client)
            .addConverterFactory(json.asConverterFactory(MediaType.get("application/json")))
            .build()
            .create(OsmMapApi::class.java)
    }

    @Volatile
    private var cachedArea: CachedArea? = null

    /**
     * Fetches or returns cached speed limit + nearby road signals around ([lat], [lon]).
     * Network refreshes only when moving > 350 m from the cached center or after 90 s.
     * Within the cached area, resolves the closest road's speed limit instantaneously in memory.
     */
    suspend fun fetchAround(lat: Double, lon: Double, forceRefresh: Boolean = false): RoadContextSnapshot? =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            var area = cachedArea
            val distFromCenter = if (area != null) {
                CarNavigationHelper.haversineMeters(lat, lon, area.centerLat, area.centerLon)
            } else {
                Double.MAX_VALUE
            }

            val needsFetch = !UserSettingsRepository.isOfflineModeEnabled && (
                forceRefresh || area == null ||
                    distFromCenter > 350.0 || (now - area.fetchedAtMs) > 90_000L
                )

            if (needsFetch) {
                val bbox = buildBbox(lat, lon)
                val fetched = runCatching {
                    val resp = osmMapApi.getMap(bbox)
                    parseArea(resp.elements, lat, lon, now)
                }.getOrNull()

                if (fetched != null) {
                    cachedArea = fetched
                    area = fetched
                }
            }

            val activeArea = area ?: return@withContext null
            val limit = resolveClosestSpeedLimit(lat, lon, activeArea.roads)
            RoadContextSnapshot(
                speedLimitKmh = limit,
                signals = activeArea.signals,
                centerLat = activeArea.centerLat,
                centerLon = activeArea.centerLon,
                fetchedAtMs = activeArea.fetchedAtMs,
                hazards = activeArea.hazards
            )
        }

    private fun parseArea(
        elements: List<OsmMapElement>,
        centerLat: Double,
        centerLon: Double,
        nowMs: Long
    ): CachedArea {
        val nodeMap = HashMap<Long, LocationPoint>(elements.size)
        val signals = mutableListOf<RoadSignal>()
        val hazards = mutableListOf<RoadHazard>()
        val nowCal = Calendar.getInstance()

        for (el in elements) {
            if (el.type == "node" && el.lat != null && el.lon != null) {
                nodeMap[el.id] = LocationPoint(el.lat, el.lon)
                val hw = el.tags["highway"]
                val sigType = when (hw) {
                    "traffic_signals" -> RoadSignalType.TRAFFIC_SIGNALS
                    "stop" -> RoadSignalType.STOP
                    "give_way" -> RoadSignalType.GIVE_WAY
                    else -> null
                }
                if (sigType != null) {
                    signals.add(RoadSignal(el.id, sigType, el.lat, el.lon))
                }
                parseHazardFromOsmTags("n_${el.id}", el.lat, el.lon, el.tags, nowCal)?.let {
                    hazards.add(it)
                }
            }
        }

        val roads = mutableListOf<CachedRoadWay>()
        for (el in elements) {
            if (el.type != "way") continue
            val tags = el.tags
            val pts = el.nodes.mapNotNull { nodeMap[it] }
            if (pts.size < 2) continue

            val avgLat = pts.map { it.latitude }.average()
            val avgLon = pts.map { it.longitude }.average()

            val junction = tags["junction"]
            if (junction == "roundabout" || junction == "circular") {
                signals.add(RoadSignal(el.id, RoadSignalType.ROUNDABOUT, avgLat, avgLon))
            }

            parseHazardFromOsmTags("w_${el.id}", avgLat, avgLon, tags, nowCal)?.let {
                hazards.add(it)
            }

            val hw = tags["highway"] ?: continue
            val limit = parseMaxSpeedKmh(tags["maxspeed"]) ?: defaultLimitForHighway(hw) ?: continue
            roads.add(CachedRoadWay(speedLimitKmh = limit, points = pts))
        }

        val dedupedSignals = signals.distinctBy {
            val grid = if (it.type == RoadSignalType.ROUNDABOUT) 1500 else 3000
            "${it.type}_${(it.latitude * grid).toInt()}_${(it.longitude * grid).toInt()}"
        }
        val dedupedHazards = hazards.distinctBy {
            val grid = 1000 // ~100 m deduplication grid
            "${it.type}_${(it.latitude * grid).toInt()}_${(it.longitude * grid).toInt()}"
        }

        return CachedArea(
            centerLat = centerLat,
            centerLon = centerLon,
            fetchedAtMs = nowMs,
            roads = roads,
            signals = dedupedSignals,
            hazards = dedupedHazards
        )
    }

    private fun resolveClosestSpeedLimit(
        lat: Double,
        lon: Double,
        roads: List<CachedRoadWay>
    ): Int? {
        if (roads.isEmpty()) return null
        val loc = LocationPoint(lat, lon)
        var bestDist = Float.MAX_VALUE
        var bestLimit: Int? = null
        for (road in roads) {
            val (dist, _) = CarNavigationHelper.distanceToPolyline(loc, road.points)
            if (dist < bestDist) {
                bestDist = dist
                bestLimit = road.speedLimitKmh
            }
        }
        return if (bestDist <= 45f) bestLimit else null
    }

    private fun defaultLimitForHighway(highway: String): Int? = when (highway) {
        "living_street" -> 7
        "residential" -> 50
        "motorway" -> SPEED_LIMIT_UNLIMITED
        else -> null
    }

    companion object {
        const val SPEED_LIMIT_UNLIMITED = -1

        fun buildBbox(lat: Double, lon: Double, dLat: Double = 0.0045, dLon: Double = 0.0065): String {
            return String.format(
                Locale.US,
                "%.5f,%.5f,%.5f,%.5f",
                lon - dLon,
                lat - dLat,
                lon + dLon,
                lat + dLat
            )
        }

        /**
         * Extracts physical road hazards from OSM tags while strictly excluding all speed-camera,
         * enforcement, and radar tags.
         */
        fun parseHazardFromOsmTags(
            id: String,
            lat: Double,
            lon: Double,
            tags: Map<String, String>,
            nowCalendar: Calendar = Calendar.getInstance()
        ): RoadHazard? {
            if (tags.isEmpty()) return null

            // Hard blocklist: never surface speed cameras, radar, or enforcement nodes
            val hw = tags["highway"]?.lowercase(Locale.US).orEmpty()
            if (hw == "speed_camera") return null
            val hasBlockedKey = tags.keys.any { k ->
                val kl = k.lowercase(Locale.US)
                kl.contains("enforcement") || kl.contains("speed_camera") || kl.contains("radar")
            }
            if (hasBlockedKey) return null
            val hasBlockedValue = tags.values.any { v ->
                val vl = v.lowercase(Locale.US)
                vl.contains("speed_camera") || vl.contains("radar")
            }
            if (hasBlockedValue) return null

            val hazardTag = tags["hazard"]?.lowercase(Locale.US).orEmpty()
            val railway = tags["railway"]?.lowercase(Locale.US).orEmpty()
            val amenity = tags["amenity"]?.lowercase(Locale.US).orEmpty()
            val trafficZone = tags["zone:traffic"]?.lowercase(Locale.US).orEmpty()

            val hazardType = when {
                railway == "level_crossing" -> RoadHazardType.LEVEL_CROSSING
                hazardTag.contains("animal") || hazardTag.contains("deer") || hazardTag.contains("wildlife") ->
                    RoadHazardType.ANIMAL_CROSSING
                hazardTag.contains("curve") || hazardTag.contains("bend") ->
                    RoadHazardType.SHARP_CURVE
                hazardTag.contains("falling_rock") || hazardTag.contains("rockfall") ->
                    RoadHazardType.FALLING_ROCKS
                hazardTag.contains("slippery") || hazardTag.contains("icy") ->
                    RoadHazardType.SLIPPERY_ROAD
                hazardTag.contains("steep") ->
                    RoadHazardType.STEEP_GRADE
                amenity == "school" || trafficZone.contains("school") -> {
                    val day = nowCalendar.get(Calendar.DAY_OF_WEEK)
                    val hour = nowCalendar.get(Calendar.HOUR_OF_DAY)
                    val isSchoolDay = day in Calendar.MONDAY..Calendar.FRIDAY
                    if (isSchoolDay && hour in 7..16) RoadHazardType.SCHOOL_ZONE else null
                }
                else -> null
            } ?: return null

            val label = tags["name"]?.takeIf { it.isNotBlank() }?.let { "${hazardType.label}: $it" }
                ?: hazardType.label
            return RoadHazard(
                id = "haz_$id",
                type = hazardType,
                label = label,
                latitude = lat,
                longitude = lon,
                source = "OSM"
            )
        }

        /**
         * Parses OSM `maxspeed` tag values into km/h, or [SPEED_LIMIT_UNLIMITED] (-1) for `none`.
         */
        fun parseMaxSpeedKmh(raw: String?): Int? {
            if (raw.isNullOrBlank()) return null
            val norm = raw.trim().lowercase(Locale.US)
            return when {
                norm == "none" || norm == "de:motorway" -> SPEED_LIMIT_UNLIMITED
                norm == "walk" || norm == "de:living_street" -> 7
                norm == "de:urban" || norm == "nl:urban" -> 50
                norm == "de:rural" -> 100
                norm == "nl:rural" -> 80
                norm.contains("zone30") || norm.contains("zone:30") -> 30
                norm.contains("zone20") || norm.contains("zone:20") -> 20
                norm.endsWith("mph") -> {
                    val num = norm.removeSuffix("mph").trim().toDoubleOrNull()
                    num?.let { (it * 1.60934).roundToInt() }
                }
                else -> {
                    val digits = Regex("""^\d+""").find(norm)?.value?.toIntOrNull()
                    if (digits != null && digits in 5..250) digits else null
                }
            }
        }
    }
}
