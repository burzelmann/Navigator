package com.example.nagivator.data.repository

import android.util.Log
import com.example.nagivator.car.CarNavigationHelper
import com.example.nagivator.data.remote.AutobahnEventDto
import com.example.nagivator.data.remote.AutobahnTrafficApi
import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.RouteResult
import com.example.nagivator.domain.model.TrafficIncident
import com.example.nagivator.domain.model.TrafficIncidentType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import kotlin.math.max
import kotlin.math.min

/**
 * Fetches keyless German Autobahn live traffic data (closures, warnings, roadworks)
 * from the official Autobahn GmbH Open Data API (`verkehr.autobahn.de`).
 */
class TrafficRepository {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    private val client = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val req = chain.request().newBuilder()
                .header("User-Agent", "Nagivator/1.0 (Android App; com.verhuelsdonk.navigator)")
                .build()
            chain.proceed(req)
        }
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    private val api: AutobahnTrafficApi by lazy {
        Retrofit.Builder()
            .baseUrl("https://verkehr.autobahn.de/o/autobahn/")
            .client(client)
            .addConverterFactory(json.asConverterFactory(MediaType.get("application/json")))
            .build()
            .create(AutobahnTrafficApi::class.java)
    }

    /**
     * Queries keyless German/Dutch open-data traffic sources along [route], optional TomTom live
     * incidents (if a personal API key is configured), and always merges local [userClosures]
     * (even in offline mode).
     */
    suspend fun fetchIncidentsOnRoute(
        route: RouteResult,
        userClosures: List<TrafficIncident> = emptyList()
    ): List<TrafficIncident> =
        withContext(Dispatchers.IO) {
            val allIncidents = mutableListOf<TrafficIncident>()
            allIncidents.addAll(userClosures)

            if (UserSettingsRepository.isOfflineModeEnabled) {
                return@withContext filterIncidentsOnRoute(allIncidents, route)
            }

            // 1. Autobahn GmbH (Bundesautobahnen)
            val roadIds = extractAutobahnIds(route)
            for (roadId in roadIds) {
                runCatching {
                    api.getClosures(roadId).closure.mapNotNull {
                        it.toIncident(roadId, TrafficIncidentType.CLOSURE, defaultBlocked = true)
                    }
                }.onSuccess { allIncidents.addAll(it) }

                runCatching {
                    api.getWarnings(roadId).warning.mapNotNull {
                        it.toIncident(roadId, TrafficIncidentType.WARNING, defaultBlocked = false)
                    }
                }.onSuccess { allIncidents.addAll(it) }

                runCatching {
                    api.getRoadworks(roadId).roadworks.mapNotNull {
                        it.toIncident(roadId, TrafficIncidentType.ROADWORK, defaultBlocked = false)
                    }
                }.onSuccess { allIncidents.addAll(it) }
            }

            // 2. Verkehr.NRW / Mobilithek Open Data WFS (urban/state/federal roads + live delays)
            val bbox = computeRouteBbox(route)
            if (bbox != null && intersectsGermany(bbox)) {
                val nrwIncidents = fetchVerkehrNrwIncidents(bbox, route)
                allIncidents.addAll(nrwIncidents)
            }

            // 3. NDW Netherlands Open Data DATEX II v3 (opendata.ndw.nu/actueel_beeld.xml.gz)
            if (bbox != null && intersectsNetherlands(bbox)) {
                val ndwIncidents = fetchNdwIncidents(bbox, route)
                allIncidents.addAll(ndwIncidents)
            }

            // 4. Optional TomTom Traffic Incidents API v5 (local roadworks, closures & delays across Europe)
            val tomtomKey = UserSettingsRepository.tomtomApiKeyCache
            if (tomtomKey.isNotBlank()) {
                val ttIncidents = fetchTomTomIncidents(route, tomtomKey)
                allIncidents.addAll(ttIncidents)
            }

            val filtered = filterIncidentsOnRoute(allIncidents, route)
            deduplicateSpatially(filtered)
        }

    private fun fetchTomTomIncidents(route: RouteResult, apiKey: String): List<TrafficIncident> {
        val bboxes = computeTomTomBboxes(route)
        if (bboxes.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        val out = mutableListOf<TrafficIncident>()
        val fieldsSpec = "{incidents{type,geometry{type,coordinates},properties{id,iconCategory,magnitudeOfDelay,events{description,code},from,to,length,delay,roadNumbers}}}"

        for (box in bboxes) {
            val bboxParam = String.format(
                Locale.US,
                "%.5f,%.5f,%.5f,%.5f",
                box.minLon,
                box.minLat,
                box.maxLon,
                box.maxLat
            )
            val cached = tomtomCache[bboxParam]
            if (cached != null && (now - cached.fetchedAtMs) < TOMTOM_CACHE_TTL_MS) {
                out.addAll(cached.incidents)
                continue
            }

            val baseUrl = HttpUrl.parse("https://api.tomtom.com/traffic/services/5/incidentDetails")
                ?: continue
            val url = baseUrl.newBuilder()
                .addQueryParameter("key", apiKey)
                .addQueryParameter("bbox", bboxParam)
                .addQueryParameter("fields", fieldsSpec)
                .addQueryParameter("language", "de-DE")
                .addQueryParameter("timeValidityFilter", "present")
                .build()

            val fetched = runCatching {
                val req = Request.Builder().url(url).build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        Log.w(TAG, "TomTom incidents HTTP ${resp.code()}")
                        emptyList()
                    } else {
                        val body = resp.body()?.string().orEmpty()
                        if (body.isBlank()) emptyList() else parseTomTomIncidentsJson(body, route)
                    }
                }
            }.onFailure { e ->
                Log.w(TAG, "TomTom incidents failed: ${e.message}")
            }.getOrDefault(emptyList())

            tomtomCache[bboxParam] = TomTomCacheEntry(now, fetched)
            out.addAll(fetched)
        }
        Log.i(TAG, "TomTom fetched ${out.size} incidents across ${bboxes.size} bbox(es)")
        return out
    }

    private fun fetchNdwIncidents(bbox: RouteBbox, route: RouteResult): List<TrafficIncident> {
        val now = System.currentTimeMillis()
        val cached = ndwCache
        val allNdw = if (cached != null && (now - cached.fetchedAtMs) < NDW_CACHE_TTL_MS) {
            cached.incidents
        } else {
            val fetched = runCatching {
                val req = Request.Builder().url(NDW_ACTUEEL_BEELD_URL).build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        Log.w(TAG, "NDW feed HTTP ${resp.code()}")
                        emptyList()
                    } else {
                        val stream = resp.body()?.byteStream() ?: return@use emptyList()
                        GZIPInputStream(stream).use { gz ->
                            parseNdwDatexXml(gz)
                        }
                    }
                }
            }.onFailure { e ->
                Log.w(TAG, "NDW feed failed: ${e.message}")
            }.getOrDefault(emptyList())
            if (fetched.isNotEmpty()) {
                ndwCache = NdwCacheEntry(now, fetched)
            }
            fetched
        }

        val inBbox = allNdw.filter { inc ->
            inc.latitude in bbox.minLat..bbox.maxLat && inc.longitude in bbox.minLon..bbox.maxLon
        }.map { inc ->
            val road = findNearestRoadLabel(route, inc.latitude, inc.longitude)
            if (road.isNotBlank() && inc.roadId == "Strecke") inc.copy(roadId = road) else inc
        }
        Log.i(TAG, "NDW fetched ${allNdw.size} total NL situations, ${inBbox.size} in route bbox")
        return inBbox
    }

    private fun fetchVerkehrNrwIncidents(bbox: RouteBbox, route: RouteResult): List<TrafficIncident> {
        val bboxParam = String.format(
            Locale.US,
            "%.5f,%.5f,%.5f,%.5f,EPSG:4326",
            bbox.minLon,
            bbox.minLat,
            bbox.maxLon,
            bbox.maxLat
        )
        val out = mutableListOf<TrafficIncident>()
        for (layer in VERKEHR_NRW_LAYERS) {
            val url = "$VERKEHR_NRW_WFS_BASE&typeName=$layer&bbox=$bboxParam"
            runCatching {
                val req = Request.Builder().url(url).build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val body = resp.body()?.string().orEmpty()
                        if (body.isNotBlank()) {
                            val parsed = parseVerkehrNrwGeoJson(body, layer, route)
                            out.addAll(parsed)
                        }
                    } else {
                        Log.w(TAG, "Verkehr.NRW layer $layer HTTP ${resp.code()}")
                    }
                }
            }.onFailure { e ->
                Log.w(TAG, "Verkehr.NRW layer $layer failed: ${e.message}")
            }
        }
        Log.i(TAG, "Verkehr.NRW fetched ${out.size} raw incidents in route bbox")
        return out
    }

    private fun AutobahnEventDto.toIncident(
        roadId: String,
        type: TrafficIncidentType,
        defaultBlocked: Boolean
    ): TrafficIncident? {
        if (isFutureBool()) return null
        val lat = coordinate?.latDouble() ?: return null
        val lon = coordinate?.lonDouble() ?: return null
        val id = identifier.ifBlank { "${roadId}_${type.name}_${lat}_$lon" }
        return TrafficIncident(
            id = id,
            roadId = roadId,
            type = type,
            title = title.ifBlank { "$roadId Meldung" },
            subtitle = subtitle,
            description = description.joinToString(" ").trim(),
            latitude = lat,
            longitude = lon,
            isBlocked = defaultBlocked || isBlockedBool()
        )
    }

    data class RouteBbox(
        val minLat: Double,
        val maxLat: Double,
        val minLon: Double,
        val maxLon: Double
    )

    private data class NdwCacheEntry(
        val fetchedAtMs: Long,
        val incidents: List<TrafficIncident>
    )

    private data class TomTomCacheEntry(
        val fetchedAtMs: Long,
        val incidents: List<TrafficIncident>
    )

    companion object {
        private const val TAG = "NagivatorTraffic"
        private const val NDW_ACTUEEL_BEELD_URL = "https://opendata.ndw.nu/actueel_beeld.xml.gz"
        private const val NDW_CACHE_TTL_MS = 90_000L
        private const val TOMTOM_CACHE_TTL_MS = 120_000L
        @Volatile
        private var ndwCache: NdwCacheEntry? = null
        private val tomtomCache = ConcurrentHashMap<String, TomTomCacheEntry>()
        private val parserJson = Json { ignoreUnknownKeys = true }
        private val AUTOBAHN_REGEX = Regex("""\bA\s?(\d{1,3})\b""")
        private val TOMTOM_FULL_CLOSURE_CODES = setOf(
            401, 402, 469, 470, 471, 472, 473, 474, 475, 476, 477, 478, 479
        )
        private const val VERKEHR_NRW_WFS_BASE =
            "https://www.verkehr.nrw/geoserver/vipnrw/wfs?service=WFS&version=1.1.0&request=GetFeature&outputFormat=application/json&srsName=EPSG:4326&maxFeatures=100"
        private val VERKEHR_NRW_LAYERS = listOf(
            "vipnrw:traffic_abnormal_travel_time_loss_feature",
            "vipnrw:traffic_obstructions_urban_feature",
            "vipnrw:traffic_roadworks_urban_feature",
            "vipnrw:traffic_roadworks_lines",
            "vipnrw:traffic_obstructions_lines"
        )

        fun computeRouteBbox(route: RouteResult, padDegrees: Double = 0.02): RouteBbox? {
            if (route.geometryPoints.size < 2) return null
            var minLat = Double.POSITIVE_INFINITY
            var maxLat = Double.NEGATIVE_INFINITY
            var minLon = Double.POSITIVE_INFINITY
            var maxLon = Double.NEGATIVE_INFINITY
            for (pt in route.geometryPoints) {
                minLat = min(minLat, pt.latitude)
                maxLat = max(maxLat, pt.latitude)
                minLon = min(minLon, pt.longitude)
                maxLon = max(maxLon, pt.longitude)
            }
            return RouteBbox(
                minLat = minLat - padDegrees,
                maxLat = maxLat + padDegrees,
                minLon = minLon - padDegrees,
                maxLon = maxLon + padDegrees
            )
        }

        fun intersectsGermany(bbox: RouteBbox): Boolean {
            return bbox.maxLat >= 47.2 && bbox.minLat <= 55.2 &&
                bbox.maxLon >= 5.7 && bbox.minLon <= 15.2
        }

        fun intersectsNetherlands(bbox: RouteBbox): Boolean {
            return bbox.maxLat >= 50.7 && bbox.minLat <= 53.6 &&
                bbox.maxLon >= 3.3 && bbox.minLon <= 7.3
        }

        /**
         * Streaming SAX parser for NDW Netherlands DATEX II v3 (`actueel_beeld.xml.gz`).
         * Extracts active closures, accidents, congestion, roadworks, and obstructions with WGS84 coordinates.
         */
        fun parseNdwDatexXml(xmlStream: InputStream): List<TrafficIncident> {
            val out = mutableListOf<TrafficIncident>()
            val factory = SAXParserFactory.newInstance().apply {
                isNamespaceAware = true
            }
            val parser = factory.newSAXParser()

            parser.parse(xmlStream, object : DefaultHandler() {
                private var inRecord = false
                private var recordId = ""
                private var xsiType = ""
                private var causeType = ""
                private var mgmtType = ""
                private var roadName = ""
                private var lat: Double? = null
                private var lon: Double? = null
                private val textBuf = StringBuilder()

                override fun startElement(uri: String?, localName: String, qName: String, attributes: Attributes) {
                    textBuf.setLength(0)
                    if (localName == "situationRecord") {
                        inRecord = true
                        recordId = attributes.getValue("id").orEmpty()
                        xsiType = attributes.getValue("http://www.w3.org/2001/XMLSchema-instance", "type")
                            ?: attributes.getValue("xsi:type")
                            ?: ""
                        causeType = ""
                        mgmtType = ""
                        roadName = ""
                        lat = null
                        lon = null
                    }
                }

                override fun characters(ch: CharArray, start: Int, length: Int) {
                    if (inRecord) {
                        textBuf.append(ch, start, length)
                    }
                }

                override fun endElement(uri: String?, localName: String, qName: String) {
                    if (!inRecord) return
                    val txt = textBuf.toString().trim()
                    when (localName) {
                        "causeType" -> if (causeType.isEmpty()) causeType = txt
                        "roadOrCarriagewayOrLaneManagementType" -> if (mgmtType.isEmpty()) mgmtType = txt
                        "roadNumber" -> if (roadName.isEmpty() && txt.isNotBlank()) roadName = txt
                        "latitude" -> if (lat == null) lat = txt.toDoubleOrNull()
                        "longitude" -> if (lon == null) lon = txt.toDoubleOrNull()
                        "posList" -> if (lat == null && lon == null && txt.isNotBlank()) {
                            val tokens = txt.split(Regex("\\s+"))
                            if (tokens.size >= 2) {
                                lat = tokens[0].toDoubleOrNull()
                                lon = tokens[1].toDoubleOrNull()
                            }
                        }
                        "situationRecord" -> {
                            inRecord = false
                            val rLat = lat
                            val rLon = lon
                            if (rLat != null && rLon != null) {
                                buildNdwIncident(recordId, xsiType, causeType, mgmtType, roadName, rLat, rLon)?.let {
                                    out.add(it)
                                }
                            }
                        }
                    }
                }
            })
            return out
        }

        private fun buildNdwIncident(
            recordId: String,
            xsiType: String,
            causeType: String,
            mgmtType: String,
            roadName: String,
            lat: Double,
            lon: Double
        ): TrafficIncident? {
            val typeLower = xsiType.lowercase()
            val mgmtLower = mgmtType.lowercase()
            val causeLower = causeType.lowercase()

            // Skip pure advisory speed/rerouting signs to avoid false alerts
            if (typeLower.contains("speedmanagement") || typeLower.contains("reroutingmanagement")) {
                return null
            }

            val (type, isBlocked, title) = when {
                mgmtLower.contains("roadclosed") || mgmtLower.contains("carriagewayclosures") -> {
                    Triple(TrafficIncidentType.CLOSURE, true, "Sperrung (NL)")
                }
                typeLower.contains("accident") || causeLower.contains("accident") -> {
                    Triple(TrafficIncidentType.WARNING, false, "Unfall (NL)")
                }
                typeLower.contains("abnormaltraffic") || causeLower.contains("congestion") -> {
                    Triple(TrafficIncidentType.WARNING, false, "Stau (NL)")
                }
                causeLower.contains("maintenance") || mgmtLower.contains("laneclosures") -> {
                    Triple(TrafficIncidentType.ROADWORK, false, "Baustelle (NL)")
                }
                typeLower.contains("obstruction") -> {
                    Triple(TrafficIncidentType.WARNING, false, "Hindernis (NL)")
                }
                else -> return null
            }

            return TrafficIncident(
                id = "ndw_${recordId.ifBlank { "${lat}_$lon" }}",
                roadId = roadName.ifBlank { "Strecke" },
                type = type,
                title = title,
                latitude = lat,
                longitude = lon,
                isBlocked = isBlocked,
                source = "NDW (NL)"
            )
        }

        /**
         * Splits [route] into up to 4 compact bounding boxes (max ~0.65° × 0.65° each)
         * so TomTom Traffic Incidents API v5 queries stay well below its 10,000 km² bbox limit.
         */
        fun computeTomTomBboxes(
            route: RouteResult,
            padDegrees: Double = 0.015,
            maxSpanDeg: Double = 0.65,
            maxBoxes: Int = 4
        ): List<RouteBbox> {
            val pts = route.geometryPoints
            if (pts.size < 2) return emptyList()

            val boxes = mutableListOf<RouteBbox>()
            var minLat = pts.first().latitude
            var maxLat = pts.first().latitude
            var minLon = pts.first().longitude
            var maxLon = pts.first().longitude

            for (i in 1 until pts.size) {
                val p = pts[i]
                val nextMinLat = min(minLat, p.latitude)
                val nextMaxLat = max(maxLat, p.latitude)
                val nextMinLon = min(minLon, p.longitude)
                val nextMaxLon = max(maxLon, p.longitude)

                if ((nextMaxLat - nextMinLat) > maxSpanDeg || (nextMaxLon - nextMinLon) > maxSpanDeg) {
                    boxes.add(
                        RouteBbox(
                            minLat = minLat - padDegrees,
                            maxLat = maxLat + padDegrees,
                            minLon = minLon - padDegrees,
                            maxLon = maxLon + padDegrees
                        )
                    )
                    if (boxes.size >= maxBoxes) {
                        return boxes
                    }
                    minLat = p.latitude
                    maxLat = p.latitude
                    minLon = p.longitude
                    maxLon = p.longitude
                } else {
                    minLat = nextMinLat
                    maxLat = nextMaxLat
                    minLon = nextMinLon
                    maxLon = nextMaxLon
                }
            }

            if (boxes.size < maxBoxes) {
                boxes.add(
                    RouteBbox(
                        minLat = minLat - padDegrees,
                        maxLat = maxLat + padDegrees,
                        minLon = minLon - padDegrees,
                        maxLon = maxLon + padDegrees
                    )
                )
            }
            return boxes
        }

        /**
         * Extracts a representative `(latitude, longitude)` point from a GeoJSON `Point`,
         * `LineString`, or `MultiLineString` geometry object.
         */
        fun extractRepresentativePoint(geom: JsonObject): Pair<Double, Double>? {
            val type = geom["type"]?.jsonPrimitive?.content.orEmpty()
            val coords = geom["coordinates"]?.jsonArray ?: return null
            return when (type) {
                "Point" -> parseLonLatPair(coords)
                "LineString" -> {
                    if (coords.isEmpty()) return null
                    val mid = coords[coords.size / 2] as? JsonArray ?: return null
                    parseLonLatPair(mid)
                }
                "MultiLineString" -> {
                    val firstLine = coords.firstOrNull() as? JsonArray ?: return null
                    if (firstLine.isEmpty()) return null
                    val mid = firstLine[firstLine.size / 2] as? JsonArray ?: return null
                    parseLonLatPair(mid)
                }
                else -> {
                    // Fallback for GeoJSON omitting explicit Point type check
                    parseLonLatPair(coords)
                }
            }
        }

        private fun parseLonLatPair(arr: JsonArray): Pair<Double, Double>? {
            if (arr.size < 2) return null
            val lon = arr[0].jsonPrimitive.doubleOrNull ?: return null
            val lat = arr[1].jsonPrimitive.doubleOrNull ?: return null
            return lat to lon
        }

        /**
         * Extracts up to [maxPoints] evenly spaced WGS84 points along a GeoJSON `Point`,
         * `LineString`, or `MultiLineString` (preserving start and end) so closure filtering
         * and detour avoidance cover the full closed road segment, not only its midpoint.
         */
        fun extractLineSamplePoints(geom: JsonObject, maxPoints: Int = 5): List<LocationPoint> {
            val type = geom["type"]?.jsonPrimitive?.content.orEmpty()
            val coords = geom["coordinates"]?.jsonArray ?: return emptyList()
            val rawPoints = when (type) {
                "Point" -> listOfNotNull(parseLonLatPair(coords))
                "LineString" -> coords.mapNotNull { el -> (el as? JsonArray)?.let(::parseLonLatPair) }
                "MultiLineString" -> coords.flatMap { lineEl ->
                    (lineEl as? JsonArray)?.mapNotNull { ptEl ->
                        (ptEl as? JsonArray)?.let(::parseLonLatPair)
                    }.orEmpty()
                }
                else -> emptyList()
            }.map { (lat, lon) -> LocationPoint(lat, lon) }

            if (rawPoints.isNotEmpty()) {
                return samplePointsEvenly(rawPoints, maxPoints)
            }
            return extractRepresentativePoint(geom)
                ?.let { (lat, lon) -> listOf(LocationPoint(lat, lon)) }
                .orEmpty()
        }

        private fun samplePointsEvenly(points: List<LocationPoint>, maxPoints: Int): List<LocationPoint> {
            if (maxPoints <= 0 || points.isEmpty()) return emptyList()
            if (points.size <= maxPoints) return points
            if (maxPoints == 1) return listOf(points[points.size / 2])
            val sampled = LinkedHashSet<LocationPoint>(maxPoints)
            val lastIdx = points.lastIndex
            for (i in 0 until maxPoints) {
                val idx = ((i.toDouble() / (maxPoints - 1)) * lastIdx).toInt().coerceIn(0, lastIdx)
                sampled.add(points[idx])
            }
            return sampled.toList()
        }

        /**
         * Parses a TomTom Traffic Incidents API v5 response into [TrafficIncident] items.
         */
        fun parseTomTomIncidentsJson(
            rawJson: String,
            route: RouteResult? = null
        ): List<TrafficIncident> {
            val root = runCatching { parserJson.parseToJsonElement(rawJson).jsonObject }.getOrNull()
                ?: return emptyList()
            val incidents = root["incidents"]?.jsonArray ?: return emptyList()
            val out = mutableListOf<TrafficIncident>()

            for (el in incidents) {
                val obj = el as? JsonObject ?: continue
                val geom = obj["geometry"]?.jsonObject ?: continue
                val (lat, lon) = extractRepresentativePoint(geom) ?: continue
                val props = obj["properties"]?.jsonObject ?: continue

                val id = props["id"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                    ?: "tt_${lat}_$lon"
                val iconCategory = props["iconCategory"]?.jsonPrimitive?.intOrNull ?: 0
                val delaySec = props["delay"]?.jsonPrimitive?.intOrNull
                val fromStr = props["from"]?.jsonPrimitive?.content?.trim().orEmpty()
                val toStr = props["to"]?.jsonPrimitive?.content?.trim().orEmpty()
                val roadNum = props["roadNumbers"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.content?.trim().orEmpty()

                val eventDescriptions = props["events"]?.jsonArray?.mapNotNull { ev ->
                    (ev as? JsonObject)?.get("description")?.jsonPrimitive?.content?.trim()?.takeIf { it.isNotBlank() }
                }.orEmpty()
                val eventCodes = props["events"]?.jsonArray?.mapNotNull { ev ->
                    (ev as? JsonObject)?.get("code")?.jsonPrimitive?.intOrNull
                }.orEmpty()
                val primaryDesc = eventDescriptions.firstOrNull().orEmpty()
                val descLower = eventDescriptions.joinToString(" ").lowercase(Locale.GERMANY)
                val mentionsPartialOnly = descLower.contains("halbseitig") ||
                    descLower.contains("fahrstreifen") ||
                    descLower.contains("spur ") ||
                    descLower.contains("spuren") ||
                    descLower.contains("eingeengt") ||
                    descLower.contains("teilsperrung") ||
                    descLower.contains("teilweise") ||
                    descLower.contains("lane closed")

                val mentionsClosure = iconCategory == 8 ||
                    eventCodes.any { it in TOMTOM_FULL_CLOSURE_CODES } ||
                    descLower.contains("vollsperrung") ||
                    descLower.contains("road closed") ||
                    (!mentionsPartialOnly && (
                        descLower.contains("gesperrt") ||
                            descLower.contains("sperrung") ||
                            descLower.contains("straße geschlossen") ||
                            descLower.contains("strecke geschlossen")
                        ))

                val (type, isBlocked, title) = when {
                    mentionsClosure -> Triple(
                        TrafficIncidentType.CLOSURE,
                        true,
                        primaryDesc.ifBlank { "Sperrung" }
                    )
                    iconCategory == 9 || iconCategory == 7 -> Triple(
                        TrafficIncidentType.ROADWORK,
                        false,
                        primaryDesc.ifBlank { "Baustelle" }
                    )
                    iconCategory == 1 -> Triple(
                        TrafficIncidentType.WARNING,
                        false,
                        primaryDesc.ifBlank { "Unfall" }
                    )
                    iconCategory == 6 -> {
                        val mins = ((delaySec ?: 0) / 60).coerceAtLeast(1)
                        val label = if (delaySec != null && delaySec >= 60) "Stau (+$mins Min.)" else "Stau"
                        Triple(TrafficIncidentType.WARNING, false, label)
                    }
                    else -> Triple(
                        TrafficIncidentType.WARNING,
                        false,
                        primaryDesc.ifBlank { "Verkehrsstörung" }
                    )
                }

                val subtitle = listOf(fromStr, toStr)
                    .filter { it.isNotBlank() }
                    .joinToString(" → ")
                    .ifBlank { primaryDesc }
                val roadLabel = roadNum
                    .ifBlank { route?.let { findNearestRoadLabel(it, lat, lon) }.orEmpty() }
                    .ifBlank { fromStr.take(32) }
                    .ifBlank { "Strecke" }

                out.add(
                    TrafficIncident(
                        id = "tt_$id",
                        roadId = roadLabel,
                        type = type,
                        title = title,
                        subtitle = subtitle,
                        description = eventDescriptions.joinToString(" • "),
                        latitude = lat,
                        longitude = lon,
                        isBlocked = isBlocked,
                        delaySeconds = delaySec?.takeIf { it > 0 },
                        source = "TomTom",
                        avoidancePoints = extractLineSamplePoints(geom)
                    )
                )
            }
            return out
        }

        /**
         * Parses a Verkehr.NRW WFS GeoJSON response into [TrafficIncident] items,
         * ignoring future/planned events (`future == true`). Supports `Point`, `LineString`,
         * and `MultiLineString` geometries.
         */
        fun parseVerkehrNrwGeoJson(
            rawJson: String,
            layerName: String,
            route: RouteResult? = null
        ): List<TrafficIncident> {
            val root = runCatching { parserJson.parseToJsonElement(rawJson).jsonObject }.getOrNull()
                ?: return emptyList()
            val features = root["features"]?.jsonArray ?: return emptyList()
            val out = mutableListOf<TrafficIncident>()

            for (featEl in features) {
                val feat = featEl.jsonObject
                val props = feat["properties"]?.jsonObject ?: continue
                if (props["future"]?.jsonPrimitive?.booleanOrNull == true) continue

                val geom = feat["geometry"]?.jsonObject ?: continue
                val (lat, lon) = extractRepresentativePoint(geom) ?: continue

                val displayType = props["display_type"]?.jsonPrimitive?.content?.uppercase()?.trim().orEmpty()
                val rawInfo = props["info"]?.jsonPrimitive?.content?.replace("|", " ")?.trim().orEmpty()
                val infoLower = rawInfo.lowercase(Locale.GERMANY)
                val lossSec = props["travel_time_loss"]?.jsonPrimitive?.intOrNull
                val identifier = props["identifier"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
                    ?: feat["id"]?.jsonPrimitive?.content
                    ?: "nrw_${layerName}_${lat}_$lon"

                val nearestRoad = route?.let { findNearestRoadLabel(it, lat, lon) }.orEmpty()
                val roadLabel = nearestRoad.ifBlank { "Strecke" }

                val (type, isBlocked, title) = when {
                    layerName.contains("abnormal_travel_time_loss") || displayType == "CONGESTION" -> {
                        val mins = ((lossSec ?: 0) / 60).coerceAtLeast(1)
                        val label = if (lossSec != null && lossSec >= 60) {
                            "Stau (+$mins Min.)"
                        } else if (rawInfo.isNotBlank()) {
                            "Stau ($rawInfo)"
                        } else {
                            "Stau voraus"
                        }
                        Triple(TrafficIncidentType.WARNING, false, label)
                    }
                    displayType == "CLOSURE" || infoLower.contains("vollsperrung") || infoLower.contains("gesperrt") -> {
                        Triple(TrafficIncidentType.CLOSURE, true, "Sperrung")
                    }
                    displayType == "ROADWORKS" || layerName.contains("roadworks") -> {
                        Triple(TrafficIncidentType.ROADWORK, false, "Baustelle")
                    }
                    else -> {
                        Triple(TrafficIncidentType.WARNING, false, "Verkehrsstörung")
                    }
                }

                out.add(
                    TrafficIncident(
                        id = "vnrw_$identifier",
                        roadId = roadLabel,
                        type = type,
                        title = title,
                        subtitle = rawInfo,
                        description = rawInfo,
                        latitude = lat,
                        longitude = lon,
                        isBlocked = isBlocked,
                        delaySeconds = lossSec?.takeIf { it > 0 },
                        source = "Verkehr.NRW",
                        avoidancePoints = extractLineSamplePoints(geom)
                    )
                )
            }
            return out
        }

        private fun findNearestRoadLabel(route: RouteResult, lat: Double, lon: Double): String {
            var bestDist = Double.POSITIVE_INFINITY
            var bestLabel = ""
            for (step in route.steps) {
                val loc = step.maneuverLocation ?: continue
                val label = step.roadRef.ifBlank { step.roadName }.trim()
                if (label.isBlank()) continue
                val d = CarNavigationHelper.haversineMeters(lat, lon, loc.latitude, loc.longitude)
                if (d < bestDist && d <= 2000.0) {
                    bestDist = d
                    bestLabel = label
                }
            }
            return bestLabel
        }

        /**
         * Deduplicates incidents from multiple providers (e.g. Autobahn GmbH + Verkehr.NRW)
         * that refer to the same physical location within [radiusMeters], keeping the richer entry.
         */
        fun deduplicateSpatially(
            incidents: List<TrafficIncident>,
            radiusMeters: Double = 250.0
        ): List<TrafficIncident> {
            val result = mutableListOf<TrafficIncident>()
            for (inc in incidents) {
                val existingIdx = result.indexOfFirst { other ->
                    other.type == inc.type &&
                        CarNavigationHelper.haversineMeters(other.latitude, other.longitude, inc.latitude, inc.longitude) <= radiusMeters
                }
                if (existingIdx < 0) {
                    result.add(inc)
                } else {
                    val existing = result[existingIdx]
                    // Prefer incident with explicit delaySeconds or non-generic roadId
                    val incScore = (if (inc.delaySeconds != null) 2 else 0) + (if (inc.roadId != "Strecke") 1 else 0)
                    val exScore = (if (existing.delaySeconds != null) 2 else 0) + (if (existing.roadId != "Strecke") 1 else 0)
                    if (incScore > exScore) {
                        result[existingIdx] = inc
                    }
                }
            }
            return result
        }

        /**
         * Extracts normalized German Autobahn IDs (e.g. "A57", "A3") from a route's step instructions.
         */
        fun extractAutobahnIds(route: RouteResult): List<String> {
            val found = LinkedHashSet<String>()
            for (step in route.steps) {
                AUTOBAHN_REGEX.findAll(step.instruction).forEach { match ->
                    val num = match.groupValues[1]
                    if (num.isNotEmpty()) {
                        found.add("A$num")
                    }
                }
            }
            return found.toList()
        }

        /**
         * Filters incidents to those lying close to the active route polyline, ordered by
         * appearance along the route.
         *
         * Uses tighter distance thresholds for urban/regional open-data feeds (`Verkehr.NRW`,
         * `NDW (NL)`) — and requires multi-point `LineString` closures to have at least 2 sample
         * points AND their midpoint on the route — so side-street closures touching a junction
         * never trigger false reroutes on an open main road.
         */
        fun filterIncidentsOnRoute(
            incidents: List<TrafficIncident>,
            route: RouteResult,
            maxDistanceMeters: Float? = null
        ): List<TrafficIncident> {
            if (route.geometryPoints.size < 2 || incidents.isEmpty()) return emptyList()
            return incidents.mapNotNull { incident ->
                val pts = incident.effectiveAvoidancePoints()
                if (pts.isEmpty()) return@mapNotNull null
                val isClosure = incident.type == TrafficIncidentType.CLOSURE || incident.isBlocked
                val isMultiPointLocalClosure = isClosure &&
                    pts.size >= 2 &&
                    incident.source != "Eigene Sperrung" &&
                    incident.source != "Autobahn"
                val limit = maxDistanceMeters ?: when {
                    incident.source == "Eigene Sperrung" -> 120f
                    incident.source == "Autobahn" -> 180f
                    isMultiPointLocalClosure && incident.source == "TomTom" -> 40f
                    isMultiPointLocalClosure -> 35f
                    incident.source == "TomTom" -> if (isClosure) 55f else 90f
                    isClosure -> 40f
                    else -> 80f
                }
                val matches = pts.map { pt -> CarNavigationHelper.distanceToPolyline(pt, route.geometryPoints) }
                if (isMultiPointLocalClosure) {
                    val onRouteCount = matches.count { it.first <= limit }
                    val midMatch = matches[pts.size / 2]
                    if (onRouteCount >= 2 && midMatch.first <= limit) {
                        midMatch.second to incident
                    } else {
                        null
                    }
                } else {
                    val closestMatch = matches.minByOrNull { it.first } ?: return@mapNotNull null
                    val (dist, segIdx) = closestMatch
                    if (dist <= limit) segIdx to incident else null
                }
            }
                .sortedBy { it.first }
                .map { it.second }
                .distinctBy { it.id }
        }

        /**
         * Plausibility guard for closure detours: rejects implausible detours while allowing
         * slightly wider bypasses on short local roads when the user explicitly reported the closure.
         */
        fun isPlausibleClosureDetour(
            detourDistanceMeters: Double,
            originalDistanceMeters: Double,
            isUserReportedClosure: Boolean = false
        ): Boolean {
            if (originalDistanceMeters <= 0.0) return true
            if (isUserReportedClosure) {
                return detourDistanceMeters <= maxOf(originalDistanceMeters * 2.20, originalDistanceMeters + 8_000.0)
            }
            return detourDistanceMeters <= originalDistanceMeters * 1.60
        }

        /**
         * Builds a TomTom Traffic Flow v4 raster tile URL for MapLibre (`relative0` day / `relative0-dark` night).
         * Returns `null` when no API key is configured.
         */
        fun buildTomTomFlowTileUrl(apiKey: String, isDark: Boolean): String? {
            val cleanKey = apiKey.trim()
            if (cleanKey.isEmpty()) return null
            val style = if (isDark) "relative0-dark" else "relative0"
            return "https://api.tomtom.com/traffic/map/4/tile/flow/$style/{z}/{x}/{y}.png?key=$cleanKey"
        }

        /**
         * Sums live traffic delays along a route while:
         * - spatially clustering nearby reports (within 800 m) to prevent double-counting,
         * - capping individual incidents (`maxPerIncidentSeconds`, default 45 min; `ROADWORK` outliers at 30 min),
         * - capping total delay relative to [routeBaseDurationSeconds] (when supplied) so faulty or
         *   opposite-direction feeds can never inflate a short commute to absurd ETAs.
         */
        fun computeTotalRouteDelaySeconds(
            incidents: List<TrafficIncident>,
            maxCapSeconds: Int = 7_200,
            maxPerIncidentSeconds: Int = 2_700,
            routeBaseDurationSeconds: Double? = null
        ): Int {
            val delayIncidents = incidents.filter {
                it.type != TrafficIncidentType.CLOSURE && (it.delaySeconds ?: 0) > 0
            }
            if (delayIncidents.isEmpty()) return 0

            fun cappedDelay(inc: TrafficIncident): Int {
                val raw = (inc.delaySeconds ?: 0).coerceAtLeast(0)
                val isExplicitJam = inc.title.contains("stau", ignoreCase = true)
                val perLimit = if (inc.type == TrafficIncidentType.ROADWORK && !isExplicitJam) {
                    minOf(maxPerIncidentSeconds, 1_800)
                } else {
                    maxPerIncidentSeconds
                }
                return raw.coerceAtMost(perLimit)
            }

            val clusters = mutableListOf<Pair<TrafficIncident, Int>>()
            for (inc in delayIncidents) {
                val incDelay = cappedDelay(inc)
                val existingIdx = clusters.indexOfFirst { (other, _) ->
                    CarNavigationHelper.haversineMeters(
                        other.latitude, other.longitude,
                        inc.latitude, inc.longitude
                    ) <= 800.0
                }
                if (existingIdx < 0) {
                    clusters.add(inc to incDelay)
                } else if (incDelay > clusters[existingIdx].second) {
                    clusters[existingIdx] = inc to incDelay
                }
            }
            val effectiveCap = if (routeBaseDurationSeconds != null && routeBaseDurationSeconds > 0.0) {
                minOf(maxCapSeconds, maxOf(1_800, (routeBaseDurationSeconds * 1.5).toInt()))
            } else {
                maxCapSeconds
            }
            return clusters.sumOf { it.second }.coerceAtMost(effectiveCap)
        }

        /**
         * Returns the time savings in seconds when [detourWithTrafficSec] beats [originalWithTrafficSec]
         * by at least [minSavingsSeconds] (default 5 minutes), otherwise `null`.
         */
        fun evaluateJamDetourSavingSeconds(
            originalWithTrafficSec: Double,
            detourWithTrafficSec: Double,
            minSavingsSeconds: Int = 300
        ): Int? {
            val saved = (originalWithTrafficSec - detourWithTrafficSec).toInt()
            return if (saved >= minSavingsSeconds) saved else null
        }
    }
}
