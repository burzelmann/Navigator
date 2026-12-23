package com.example.nagivator.data.repository

import android.location.Location
import android.util.Log
import com.example.nagivator.car.CarNavigationHelper
import com.example.nagivator.data.local.entity.LearnedRouteEntity
import com.example.nagivator.data.remote.BRouterApi
import com.example.nagivator.data.remote.GeocodingApi
import com.example.nagivator.data.remote.NominatimApi
import com.example.nagivator.data.remote.OsrmRoute
import com.example.nagivator.data.remote.RoutingApi
import com.example.nagivator.data.remote.ValhallaApi
import com.example.nagivator.data.remote.ValhallaParser
import com.example.nagivator.domain.model.GermanManeuverTranslator
import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.RouteAvoidanceOptions
import com.example.nagivator.domain.model.RouteResult
import com.example.nagivator.domain.model.RouteStep
import com.example.nagivator.domain.model.RouteTimePlan
import com.example.nagivator.domain.model.TravelMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.MediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

import com.example.nagivator.domain.model.SpeedPreference

class RoutingRepository {
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    private val mediaType = MediaType.get("application/json")
    private val okHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val req = chain.request().newBuilder()
                .header("User-Agent", APP_USER_AGENT)
                .header("Accept-Language", "de-DE,de;q=0.9")
                .build()
            chain.proceed(req)
        }
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    private val brouterApi: BRouterApi by lazy {
        Retrofit.Builder()
            .baseUrl("https://brouter.de/")
            .client(okHttpClient)
            .addConverterFactory(json.asConverterFactory(mediaType))
            .build()
            .create(BRouterApi::class.java)
    }

    private val routingApi: RoutingApi by lazy {
        Retrofit.Builder()
            .baseUrl("https://router.project-osrm.org/")
            .client(okHttpClient)
            .addConverterFactory(json.asConverterFactory(mediaType))
            .build()
            .create(RoutingApi::class.java)
    }

    private val valhallaJson = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = true
    }

    private val valhallaApi: ValhallaApi by lazy {
        Retrofit.Builder()
            .baseUrl("https://valhalla1.openstreetmap.de/")
            .client(okHttpClient)
            .addConverterFactory(valhallaJson.asConverterFactory(mediaType))
            .build()
            .create(ValhallaApi::class.java)
    }

    private val geocodingApi: GeocodingApi by lazy {
        Retrofit.Builder()
            .baseUrl("https://photon.komoot.io/")
            .client(okHttpClient)
            .addConverterFactory(json.asConverterFactory(mediaType))
            .build()
            .create(GeocodingApi::class.java)
    }

    private val nominatimApi: NominatimApi by lazy {
        Retrofit.Builder()
            .baseUrl("https://nominatim.openstreetmap.org/")
            .client(okHttpClient)
            .addConverterFactory(json.asConverterFactory(mediaType))
            .build()
            .create(NominatimApi::class.java)
    }

    suspend fun getRoute(
        waypoints: List<LocationPoint>,
        mode: TravelMode,
        footSpeedPref: SpeedPreference = SpeedPreference.NORMAL,
        carSpeedPref: SpeedPreference = SpeedPreference.NORMAL,
        avoidance: RouteAvoidanceOptions = UserSettingsRepository.defaultAvoidanceCache,
        timePlan: RouteTimePlan = RouteTimePlan()
    ): Result<RouteResult> = withContext(Dispatchers.IO) {
        runCatching {
            if (waypoints.size < 2) {
                throw IllegalArgumentException("Mindestens 2 Wegpunkte erforderlich")
            }

            val offlineRouting = debugSimulateOfflineRouting || UserSettingsRepository.isOfflineModeEnabled
            if (!offlineRouting) {
                // 0. For CAR mode with avoidances or planned depart/arrive time, use FOSSGIS Valhalla
                if (mode == TravelMode.CAR && (avoidance.hasAnyAvoidance || timePlan.isPlanned)) {
                    val valhallaRoute = runCatching {
                        val req = ValhallaParser.buildRequest(waypoints, avoidance, timePlan, alternates = 0)
                        val resp = valhallaApi.getRoute(req)
                        resp.trip?.let { ValhallaParser.parseTrip(it, waypoints, carSpeedPref) }
                    }.onFailure { e ->
                        Log.w("NagivatorRouting", "Valhalla getRoute failed: ${e.message}")
                    }.getOrNull()
                    if (valhallaRoute != null && valhallaRoute.geometryPoints.size >= 2) {
                        return@runCatching valhallaRoute
                    }
                }

                // 1. For FOOT mode, try BRouter Hiking engine first
                if (mode == TravelMode.FOOT) {
                    val brouterResult = getBRouterRoute(waypoints, footSpeedPref)
                    if (brouterResult != null && brouterResult.geometryPoints.size >= 2) {
                        return@runCatching brouterResult
                    }
                }

                // 2. Try OSRM engine
                try {
                    val osrmProfile = if (mode == TravelMode.FOOT) "foot" else "driving"
                    val coordsStr = waypoints.joinToString(";") { "${it.longitude},${it.latitude}" }
                    val bearingsParam = buildOsrmBearingsParam(waypoints, mode)

                    val response = fetchOsrmWithBearingFallback(
                        profile = osrmProfile,
                        coordinates = coordsStr,
                        bearings = bearingsParam
                    )
                    val firstRoute = response.routes.firstOrNull()
                    if (firstRoute != null) {
                        return@runCatching parseOsrmRoute(firstRoute, waypoints, mode, footSpeedPref, carSpeedPref)
                    }
                } catch (_: Exception) {
                    // proceed to offline routing engine
                }
            }

            // 3. True on-device offline routing (BRouter .rd5 tiles)
            val offlineRoute = OfflineRoutingRepository.instanceOrNull()
                ?.computeOfflineRoute(waypoints, mode, footSpeedPref, carSpeedPref)
            if (offlineRoute != null && offlineRoute.geometryPoints.size >= 2) {
                return@runCatching offlineRoute
            }

            // 4. Last-resort Geodesic straight-line fallback
            getGeodesicFallbackRoute(waypoints, mode, footSpeedPref, carSpeedPref)
        }
    }

    /**
     * Computes up to [maxRoutes] route alternatives (e.g. via OSRM `alternatives=true`),
     * sorted fastest-first so users can pick their preferred route before departure.
     */
    suspend fun getRouteAlternatives(
        waypoints: List<LocationPoint>,
        mode: TravelMode,
        footSpeedPref: SpeedPreference = SpeedPreference.NORMAL,
        carSpeedPref: SpeedPreference = SpeedPreference.NORMAL,
        maxRoutes: Int = 3,
        learnedPreference: LearnedRouteEntity? = null,
        avoidance: RouteAvoidanceOptions = UserSettingsRepository.defaultAvoidanceCache,
        timePlan: RouteTimePlan = RouteTimePlan()
    ): Result<List<RouteResult>> = withContext(Dispatchers.IO) {
        runCatching {
            if (waypoints.size < 2) {
                throw IllegalArgumentException("Mindestens 2 Wegpunkte erforderlich")
            }

            val results = mutableListOf<RouteResult>()

            val offlineRouting = debugSimulateOfflineRouting || UserSettingsRepository.isOfflineModeEnabled
            if (!offlineRouting) {
                // 0. For CAR mode with avoidances or planned depart/arrive time, use FOSSGIS Valhalla
                if (mode == TravelMode.CAR && (avoidance.hasAnyAvoidance || timePlan.isPlanned)) {
                    val valhallaRoutes = runCatching {
                        val req = ValhallaParser.buildRequest(
                            waypoints = waypoints,
                            avoidance = avoidance,
                            timePlan = timePlan,
                            alternates = (maxRoutes - 1).coerceIn(0, 2)
                        )
                        val resp = valhallaApi.getRoute(req)
                        buildList {
                            resp.trip?.let { add(ValhallaParser.parseTrip(it, waypoints, carSpeedPref)) }
                            resp.alternates.forEach { alt ->
                                alt.trip?.let { add(ValhallaParser.parseTrip(it, waypoints, carSpeedPref)) }
                            }
                        }.filter { it.geometryPoints.size >= 2 }
                    }.onFailure { e ->
                        Log.w("NagivatorRouting", "Valhalla alternatives failed: ${e.message}")
                    }.getOrDefault(emptyList())
                    if (valhallaRoutes.isNotEmpty()) {
                        return@runCatching valhallaRoutes.sortedBy { it.totalDurationSeconds }.take(maxRoutes.coerceAtLeast(1))
                    }
                }

                // 1. For FOOT mode, prefer BRouter outdoor trail route as primary
                if (mode == TravelMode.FOOT) {
                    val brouterResult = getBRouterRoute(waypoints, footSpeedPref)
                    if (brouterResult != null && brouterResult.geometryPoints.size >= 2) {
                        results.add(brouterResult)
                    }
                }

                // 2. Query OSRM with alternatives=true
                try {
                    val osrmProfile = if (mode == TravelMode.FOOT) "foot" else "driving"
                    val coordsStr = waypoints.joinToString(";") { "${it.longitude},${it.latitude}" }
                    val bearingsParam = buildOsrmBearingsParam(waypoints, mode)
                    val response = fetchOsrmWithBearingFallback(
                        profile = osrmProfile,
                        coordinates = coordsStr,
                        alternatives = true,
                        bearings = bearingsParam
                    )
                    val parsed = response.routes.map {
                        parseOsrmRoute(it, waypoints, mode, footSpeedPref, carSpeedPref)
                    }
                    for (candidate in parsed) {
                        val isDuplicate = results.any { existing ->
                            kotlin.math.abs(existing.totalDistanceMeters - candidate.totalDistanceMeters) < 120.0 &&
                                kotlin.math.abs(existing.totalDurationSeconds - candidate.totalDurationSeconds) < 30.0
                        }
                        if (!isDuplicate) {
                            results.add(candidate)
                        }
                    }
                } catch (_: Exception) {
                    // proceed to offline fallback if empty
                }
            }

            // 3. Optional learned CAR preference (only when online, opt-in & confirmed >= 3x)
            var preferredRoute: RouteResult? = null
            if (!offlineRouting && mode == TravelMode.CAR && learnedPreference != null && waypoints.size == 2) {
                try {
                    val viaWaypoints = buildList {
                        add(waypoints.first())
                        add(LocationPoint(learnedPreference.anchorLatitude, learnedPreference.anchorLongitude, "Bevorzugter Korridor"))
                        if (learnedPreference.anchor2Latitude != null && learnedPreference.anchor2Longitude != null) {
                            add(LocationPoint(learnedPreference.anchor2Latitude, learnedPreference.anchor2Longitude, "Bevorzugter Korridor 2"))
                        }
                        add(waypoints.last())
                    }
                    val viaCoords = viaWaypoints.joinToString(";") { "${it.longitude},${it.latitude}" }
                    val viaResp = routingApi.getRoute(
                        profile = "driving",
                        coordinates = viaCoords,
                        alternatives = false,
                        continueStraight = true
                    )
                    val viaOsrm = viaResp.routes.firstOrNull()
                    if (viaOsrm != null) {
                        val parsedPref = parseOsrmRoute(
                            viaOsrm,
                            waypoints,
                            TravelMode.CAR,
                            footSpeedPref,
                            carSpeedPref
                        ).copy(
                            isLearnedPreference = true,
                            learnedRouteId = learnedPreference.id
                        )
                        val fastestStdDist = results.minOfOrNull { it.totalDistanceMeters } ?: parsedPref.totalDistanceMeters
                        // Plausibility guard: reject learned route if > 45% longer than fastest standard route
                        if (isPlausibleLearnedRoute(parsedPref.totalDistanceMeters, fastestStdDist)) {
                            preferredRoute = parsedPref
                        }
                    }
                } catch (_: Exception) {
                    // Fall back silently to standard routes
                }
            }

            if (results.isEmpty() && preferredRoute == null) {
                val offlineRoute = OfflineRoutingRepository.instanceOrNull()
                    ?.computeOfflineRoute(waypoints, mode, footSpeedPref, carSpeedPref)
                if (offlineRoute != null && offlineRoute.geometryPoints.size >= 2) {
                    results.add(offlineRoute)
                } else {
                    results.add(getGeodesicFallbackRoute(waypoints, mode, footSpeedPref, carSpeedPref))
                }
            }

            val sortedStandard = results.sortedBy { it.totalDurationSeconds }
            if (preferredRoute != null) {
                val filteredStandard = sortedStandard.filterNot { std ->
                    kotlin.math.abs(std.totalDistanceMeters - preferredRoute.totalDistanceMeters) < 120.0 &&
                        kotlin.math.abs(std.totalDurationSeconds - preferredRoute.totalDurationSeconds) < 30.0
                }
                (listOf(preferredRoute) + filteredStandard).take(maxRoutes.coerceAtLeast(1))
            } else {
                sortedStandard.take(maxRoutes.coerceAtLeast(1))
            }
        }
    }

    /**
     * Attempts to compute an alternative driving route that avoids [blockedPoint] (e.g. an Autobahn closure).
     * Delegates to [getAlternativeRouteAvoidingAll].
     */
    suspend fun getAlternativeRouteAvoiding(
        waypoints: List<LocationPoint>,
        blockedPoint: LocationPoint,
        mode: TravelMode = TravelMode.CAR,
        carSpeedPref: SpeedPreference = SpeedPreference.NORMAL,
        avoidanceRadiusMeters: Float = 220f
    ): Result<RouteResult> = getAlternativeRouteAvoidingAll(
        waypoints = waypoints,
        blockedPoints = listOf(blockedPoint),
        mode = mode,
        carSpeedPref = carSpeedPref,
        avoidanceRadiusMeters = avoidanceRadiusMeters
    )

    /**
     * Computes a driving route avoiding all [blockedPoints]:
     * 1. Evaluates OSRM `alternatives=true` first (unless [skipDirectAlternatives] is set).
     * 2. Runs two parallel stages of metric `cos(lat)`-corrected single-via and 2-point
     *    bypass corridors on both sides of the blocked segment.
     */
    suspend fun getAlternativeRouteAvoidingAll(
        waypoints: List<LocationPoint>,
        blockedPoints: List<LocationPoint>,
        mode: TravelMode = TravelMode.CAR,
        carSpeedPref: SpeedPreference = SpeedPreference.NORMAL,
        avoidanceRadiusMeters: Float = 220f,
        skipDirectAlternatives: Boolean = false
    ): Result<RouteResult> = withContext(Dispatchers.IO) {
        runCatching {
            if (waypoints.size < 2) throw IllegalArgumentException("Mindestens 2 Wegpunkte erforderlich")
            if (debugSimulateOfflineRouting || UserSettingsRepository.isOfflineModeEnabled) {
                throw IOException("Offline-Modus aktiv")
            }
            val osrmProfile = if (mode == TravelMode.FOOT) "foot" else "driving"
            val start = waypoints.first()
            val dest = waypoints.last()
            val effectiveBlocked = blockedPoints.filter { pt ->
                CarNavigationHelper.haversineMeters(start.latitude, start.longitude, pt.latitude, pt.longitude) > 250.0 &&
                    CarNavigationHelper.haversineMeters(dest.latitude, dest.longitude, pt.latitude, pt.longitude) > 250.0
            }.ifEmpty { blockedPoints }

            // 1. Try OSRM alternatives=true unless caller already evaluated them
            if (!skipDirectAlternatives) {
                val coordsStr = waypoints.joinToString(";") { "${it.longitude},${it.latitude}" }
                val bearingsParam = buildOsrmBearingsParam(waypoints, mode)
                val response = fetchOsrmWithBearingFallback(
                    profile = osrmProfile,
                    coordinates = coordsStr,
                    alternatives = true,
                    bearings = bearingsParam
                )
                val parsedAlternatives = response.routes.map {
                    parseOsrmRoute(it, waypoints, mode, SpeedPreference.NORMAL, carSpeedPref)
                }
                val cleanAlternative = selectRouteAvoidingAllPoints(
                    candidates = parsedAlternatives,
                    blockedPoints = effectiveBlocked,
                    avoidanceRadiusMeters = avoidanceRadiusMeters
                )
                if (cleanAlternative != null) {
                    return@runCatching cleanAlternative
                }
            }

            // 2. Parallel metric cos(lat)-corrected bypass search (2 stages)
            val primaryBlocked = effectiveBlocked.getOrNull(effectiveBlocked.size / 2)
                ?: throw IllegalStateException("Keine Sperrpunkte angegeben")
            val directDistMeters = CarNavigationHelper.haversineMeters(
                start.latitude, start.longitude,
                dest.latitude, dest.longitude
            )

            val sides = listOf(1.0, -1.0)
            val stages: List<List<List<LocationPoint>>> = if (directDistMeters < 25_000.0) {
                listOf(
                    buildList {
                        for (side in sides) {
                            add(listOf(start, computeMetricBypassPoint(start, dest, primaryBlocked, side, 2_000.0), dest))
                            add(listOf(start, computeMetricBypassPoint(start, dest, primaryBlocked, side, 3_200.0), dest))
                            val (v1, v2) = computeMetricBypassCorridor(start, dest, primaryBlocked, side, 2_200.0, 800.0)
                            add(listOf(start, v1, v2, dest))
                        }
                    },
                    buildList {
                        for (side in sides) {
                            add(listOf(start, computeMetricBypassPoint(start, dest, primaryBlocked, side, 4_800.0), dest))
                            val (v1, v2) = computeMetricBypassCorridor(start, dest, primaryBlocked, side, 4_200.0, 1_400.0)
                            add(listOf(start, v1, v2, dest))
                        }
                    }
                )
            } else {
                listOf(
                    buildList {
                        for (side in sides) {
                            add(listOf(start, computeMetricBypassPoint(start, dest, primaryBlocked, side, 3_500.0), dest))
                            add(listOf(start, computeMetricBypassPoint(start, dest, primaryBlocked, side, 6_000.0), dest))
                            val (v1, v2) = computeMetricBypassCorridor(start, dest, primaryBlocked, side, 4_000.0, 1_500.0)
                            add(listOf(start, v1, v2, dest))
                        }
                    },
                    buildList {
                        for (side in sides) {
                            add(listOf(start, computeMetricBypassPoint(start, dest, primaryBlocked, side, 10_000.0), dest))
                            val (v1, v2) = computeMetricBypassCorridor(start, dest, primaryBlocked, side, 8_000.0, 3_000.0)
                            add(listOf(start, v1, v2, dest))
                        }
                    }
                )
            }

            for (stageWaypoints in stages) {
                val candidates = coroutineScope {
                    stageWaypoints.map { detourWaypoints ->
                        async {
                            val detourCoords = detourWaypoints.joinToString(";") { "${it.longitude},${it.latitude}" }
                            val detourResp = runCatching {
                                fetchOsrmWithBearingFallback(
                                    profile = osrmProfile,
                                    coordinates = detourCoords,
                                    bearings = buildOsrmBearingsParam(detourWaypoints, mode)
                                )
                            }.getOrNull() ?: return@async null
                            detourResp.routes.firstOrNull()?.let { r ->
                                // Always keep the caller's original waypoints — never leak synthetic bypass points
                                // ("Ausweichpunkt", "Umleitung 1/2") into RouteResult.waypoints.
                                parseOsrmRoute(r, waypoints, mode, SpeedPreference.NORMAL, carSpeedPref)
                            }
                        }
                    }.awaitAll().filterNotNull()
                }
                val clean = selectRouteAvoidingAllPoints(candidates, effectiveBlocked, avoidanceRadiusMeters)
                if (clean != null) {
                    return@runCatching clean
                }
            }

            throw IllegalStateException("Keine Ausweichroute ohne Sperrung verfügbar")
        }
    }

    private suspend fun fetchOsrmWithBearingFallback(
        profile: String,
        coordinates: String,
        alternatives: Boolean = false,
        continueStraight: Boolean = false,
        bearings: String? = null
    ): com.example.nagivator.data.remote.OsrmResponse {
        if (bearings != null) {
            val withBearing = runCatching {
                routingApi.getRoute(
                    profile = profile,
                    coordinates = coordinates,
                    alternatives = alternatives,
                    continueStraight = continueStraight,
                    bearings = bearings
                )
            }.getOrNull()
            if (withBearing != null && withBearing.routes.isNotEmpty()) {
                return withBearing
            }
        }
        return routingApi.getRoute(
            profile = profile,
            coordinates = coordinates,
            alternatives = alternatives,
            continueStraight = continueStraight
        )
    }

    private fun parseOsrmRoute(
        osrmRoute: OsrmRoute,
        waypoints: List<LocationPoint>,
        mode: TravelMode,
        footSpeedPref: SpeedPreference,
        carSpeedPref: SpeedPreference
    ): RouteResult {
        val geomPoints = osrmRoute.geometry?.coordinates?.map { coord ->
            LocationPoint(latitude = coord[1], longitude = coord[0])
        } ?: emptyList()

        val steps = osrmRoute.legs.flatMap { leg ->
            leg.steps.mapIndexed { idx, step ->
                // OSRM puts German Autobahn numbers ("A 57", "A 3") in `ref` while leaving `name` empty.
                val effectiveRoadName = when {
                    step.name.isBlank() -> step.ref
                    step.ref.isNotBlank() && !step.name.contains(step.ref, ignoreCase = true) -> "${step.name} (${step.ref})"
                    else -> step.name
                }
                val maneuverName = GermanManeuverTranslator.translate(
                    type = step.maneuver?.type ?: "",
                    modifier = step.maneuver?.modifier ?: "",
                    rawName = effectiveRoadName,
                    roundaboutExit = step.maneuver?.exit,
                    destinations = step.destinations,
                    exitRef = step.exits,
                    rotaryName = step.rotaryName
                )
                val maneuverLocCoords = step.maneuver?.location
                val maneuverPoint = if (maneuverLocCoords != null && maneuverLocCoords.size >= 2) {
                    LocationPoint(latitude = maneuverLocCoords[1], longitude = maneuverLocCoords[0])
                } else null

                // In OSRM, lane guidance for an upcoming turn is attached either to the maneuver's
                // own first intersection OR (for approach lanes) to the previous step's last
                // intersection — but ONLY inherit previous-step lanes when this step is a real
                // turn/fork/ramp and the valid lane indications actually match this maneuver's direction.
                val mType = (step.maneuver?.type ?: "").lowercase().trim()
                val mMod = (step.maneuver?.modifier ?: "").lowercase().trim()
                val isLaneRelevantStep = mType != "new name" &&
                    mType != "depart" &&
                    mType != "arrive" &&
                    mType != "exit roundabout" &&
                    mType != "exit rotary"

                val ownStepLanes = if (isLaneRelevantStep) {
                    step.intersections.firstOrNull { it.lanes.isNotEmpty() }?.lanes
                } else null

                val matchingPrevLanes = if (isLaneRelevantStep && ownStepLanes == null) {
                    val candidate = leg.steps.getOrNull(idx - 1)
                        ?.intersections
                        ?.lastOrNull { it.lanes.isNotEmpty() }
                        ?.lanes
                    candidate?.takeIf { lanes ->
                        val validInds = lanes.filter { it.valid }.flatMap { it.indications }.map { it.lowercase() }
                        when {
                            mMod.contains("left") -> validInds.any { it.contains("left") }
                            mMod.contains("right") -> validInds.any { it.contains("right") }
                            else -> false
                        }
                    }
                } else null

                val chosenLanes = (ownStepLanes ?: matchingPrevLanes)
                    .orEmpty()
                    .map { lane ->
                        com.example.nagivator.domain.model.LaneInfo(
                            indications = lane.indications,
                            isValid = lane.valid
                        )
                    }

                val baseStep = RouteStep(
                    instruction = maneuverName,
                    distanceMeters = step.distance,
                    durationSeconds = step.duration,
                    maneuverType = step.maneuver?.type ?: "",
                    maneuverModifier = step.maneuver?.modifier ?: "",
                    maneuverLocation = maneuverPoint,
                    roadName = step.name,
                    roadRef = step.ref,
                    destinations = step.destinations,
                    exitRef = step.exits,
                    rotaryName = step.rotaryName,
                    roundaboutExit = step.maneuver?.exit,
                    lanes = chosenLanes
                )
                val calibratedDuration = if (mode == TravelMode.CAR) {
                    SpeedProfileRepository.calibrateStepDurationSeconds(
                        step = baseStep,
                        carTimeFactor = carSpeedPref.carTimeFactor
                    )
                } else {
                    step.distance / footSpeedPref.footSpeedMps
                }
                baseStep.copy(durationSeconds = calibratedDuration)
            }
        }

        val calcDur = if (mode == TravelMode.FOOT) {
            osrmRoute.distance / footSpeedPref.footSpeedMps
        } else {
            val stepSum = steps.sumOf { it.durationSeconds.coerceAtLeast(0.0) }
            if (stepSum > 1.0) stepSum else osrmRoute.duration * carSpeedPref.carTimeFactor
        }

        return RouteResult(
            waypoints = waypoints,
            geometryPoints = geomPoints,
            totalDistanceMeters = osrmRoute.distance,
            totalDurationSeconds = calcDur,
            mode = mode,
            steps = steps
        )
    }

    companion object {
        private const val APP_USER_AGENT = "Nagivator/1.0 (Android App; com.verhuelsdonk.navigator)"
        private const val METERS_PER_DEG_LAT = 111_320.0

        @Volatile
        var debugSimulateOfflineSearch: Boolean = false

        @Volatile
        var debugSimulateOfflineRouting: Boolean = false

        fun isPlausibleLearnedRoute(
            learnedDistanceMeters: Double,
            fastestStandardDistanceMeters: Double
        ): Boolean {
            if (fastestStandardDistanceMeters <= 0.0) return true
            return learnedDistanceMeters <= fastestStandardDistanceMeters * 1.45
        }

        /**
         * Builds an OSRM `bearings` query parameter (e.g. `"142,45;"`) when starting or rerouting
         * a CAR trip while already moving (>= 10 km/h) with a reliable GPS heading, preventing OSRM
         * from snapping to the opposite carriageway or triggering U-turn loops.
         */
        fun buildOsrmBearingsParam(
            waypoints: List<LocationPoint>,
            mode: TravelMode,
            minSpeedMps: Float = 2.8f,
            maxBearingAccuracyDeg: Float = 45f,
            toleranceDeg: Int = 45
        ): String? {
            if (mode != TravelMode.CAR || waypoints.size < 2) return null
            val start = waypoints.first()
            if (start.speedMps < minSpeedMps) return null
            val acc = start.bearingAccuracyDegrees
            if (acc != null && acc > maxBearingAccuracyDeg) return null
            if (!start.bearing.isFinite()) return null

            val normalized = ((kotlin.math.round(start.bearing).toInt() % 360) + 360) % 360
            val suffix = ";".repeat(waypoints.size - 1)
            return "$normalized,$toleranceDeg$suffix"
        }

        fun selectRouteAvoidingPoint(
            candidates: List<RouteResult>,
            blockedPoint: LocationPoint,
            avoidanceRadiusMeters: Float = 220f
        ): RouteResult? = selectRouteAvoidingAllPoints(
            candidates = candidates,
            blockedPoints = listOf(blockedPoint),
            avoidanceRadiusMeters = avoidanceRadiusMeters
        )

        fun selectRouteAvoidingAllPoints(
            candidates: List<RouteResult>,
            blockedPoints: List<LocationPoint>,
            avoidanceRadiusMeters: Float = 220f
        ): RouteResult? {
            return candidates
                .filter { route ->
                    route.geometryPoints.size >= 2 && blockedPoints.all { pt ->
                        CarNavigationHelper.distanceToPolyline(pt, route.geometryPoints).first > avoidanceRadiusMeters
                    }
                }
                .minByOrNull { it.totalDurationSeconds }
        }

        fun computeDetourViaPoint(
            start: LocationPoint,
            dest: LocationPoint,
            blocked: LocationPoint,
            offsetDeg: Double = 0.032
        ): LocationPoint {
            val dLat = dest.latitude - start.latitude
            val dLon = dest.longitude - start.longitude
            val len = kotlin.math.hypot(dLat, dLon).coerceAtLeast(1e-5)
            // Perpendicular unit vector
            val perpLat = -dLon / len
            val perpLon = dLat / len
            return LocationPoint(
                latitude = blocked.latitude + perpLat * offsetDeg,
                longitude = blocked.longitude + perpLon * offsetDeg,
                name = "Ausweichpunkt"
            )
        }

        /**
         * Builds two parallel bypass via-points flanking [blocked] along the [start]->[dest]
         * direction so OSRM routes cleanly around [blocked] instead of turning back onto it.
         */
        fun computeBypassCorridorPoints(
            start: LocationPoint,
            dest: LocationPoint,
            blocked: LocationPoint,
            sideSign: Double,
            offsetDeg: Double,
            spanDeg: Double
        ): Pair<LocationPoint, LocationPoint> {
            val dLat = dest.latitude - start.latitude
            val dLon = dest.longitude - start.longitude
            val len = kotlin.math.hypot(dLat, dLon).coerceAtLeast(1e-5)
            val uLat = dLat / len
            val uLon = dLon / len
            val perpLat = -uLon
            val perpLon = uLat
            val v1 = LocationPoint(
                latitude = blocked.latitude - uLat * spanDeg + perpLat * offsetDeg * sideSign,
                longitude = blocked.longitude - uLon * spanDeg + perpLon * offsetDeg * sideSign,
                name = "Umleitung 1"
            )
            val v2 = LocationPoint(
                latitude = blocked.latitude + uLat * spanDeg + perpLat * offsetDeg * sideSign,
                longitude = blocked.longitude + uLon * spanDeg + perpLon * offsetDeg * sideSign,
                name = "Umleitung 2"
            )
            return v1 to v2
        }

        private data class MetricBasis(
            val metersPerDegLon: Double,
            val uN: Double,
            val uE: Double,
            val pN: Double,
            val pE: Double
        )

        private fun metricBasis(
            start: LocationPoint,
            dest: LocationPoint,
            blocked: LocationPoint,
            sideSign: Double
        ): MetricBasis {
            val cosLat = kotlin.math.cos(Math.toRadians(blocked.latitude)).coerceAtLeast(0.1)
            val metersPerDegLon = METERS_PER_DEG_LAT * cosLat
            val dN = (dest.latitude - start.latitude) * METERS_PER_DEG_LAT
            val dE = (dest.longitude - start.longitude) * metersPerDegLon
            val len = kotlin.math.hypot(dN, dE).coerceAtLeast(1.0)
            val uN = dN / len
            val uE = dE / len
            return MetricBasis(
                metersPerDegLon = metersPerDegLon,
                uN = uN,
                uE = uE,
                pN = -uE * sideSign,
                pE = uN * sideSign
            )
        }

        /**
         * Computes a single detour via-point [offsetMeters] perpendicular to the [start]->[dest]
         * travel axis in true `cos(lat)`-corrected meters around [blocked].
         */
        fun computeMetricBypassPoint(
            start: LocationPoint,
            dest: LocationPoint,
            blocked: LocationPoint,
            sideSign: Double,
            offsetMeters: Double
        ): LocationPoint {
            val b = metricBasis(start, dest, blocked, sideSign)
            return LocationPoint(
                latitude = blocked.latitude + (b.pN * offsetMeters) / METERS_PER_DEG_LAT,
                longitude = blocked.longitude + (b.pE * offsetMeters) / b.metersPerDegLon,
                name = "Ausweichpunkt"
            )
        }

        /**
         * Computes a 2-point parallel bypass corridor in true `cos(lat)`-corrected meters
         * flanking [blocked] at perpendicular [offsetMeters] and forward/backward [spanMeters].
         */
        fun computeMetricBypassCorridor(
            start: LocationPoint,
            dest: LocationPoint,
            blocked: LocationPoint,
            sideSign: Double,
            offsetMeters: Double,
            spanMeters: Double
        ): Pair<LocationPoint, LocationPoint> {
            val b = metricBasis(start, dest, blocked, sideSign)
            val v1 = LocationPoint(
                latitude = blocked.latitude + (b.pN * offsetMeters - b.uN * spanMeters) / METERS_PER_DEG_LAT,
                longitude = blocked.longitude + (b.pE * offsetMeters - b.uE * spanMeters) / b.metersPerDegLon,
                name = "Umleitung 1"
            )
            val v2 = LocationPoint(
                latitude = blocked.latitude + (b.pN * offsetMeters + b.uN * spanMeters) / METERS_PER_DEG_LAT,
                longitude = blocked.longitude + (b.pE * offsetMeters + b.uE * spanMeters) / b.metersPerDegLon,
                name = "Umleitung 2"
            )
            return v1 to v2
        }
    }

    private suspend fun getBRouterRoute(
        waypoints: List<LocationPoint>,
        footSpeedPref: SpeedPreference = SpeedPreference.NORMAL
    ): RouteResult? {
        val lonlatsStr = waypoints.joinToString("|") { "${it.longitude},${it.latitude}" }
        Log.d("NagivatorRouting", "Calling BRouter with lonlats: $lonlatsStr")
        
        for (profileName in listOf("trekking", "foot")) {
            try {
                val response = brouterApi.getRoute(lonlats = lonlatsStr, profile = profileName)
                val feature = response.features.firstOrNull() ?: continue
                
                val rawCoords = feature.geometry.coordinates
                val geomPoints = rawCoords.map { coord ->
                    LocationPoint(latitude = coord[1], longitude = coord[0])
                }
                if (geomPoints.size < 2) continue

                var ascent = 0.0
                var descent = 0.0
                var accumulatedDist = 0.0
                val elePoints = mutableListOf<Pair<Double, Double>>()
                val distResults = FloatArray(1)

                for (i in rawCoords.indices) {
                    val coord = rawCoords[i]
                    val ele = if (coord.size >= 3) coord[2] else 0.0

                    if (i > 0) {
                        val prev = rawCoords[i - 1]
                        Location.distanceBetween(
                            prev[1], prev[0],
                            coord[1], coord[0],
                            distResults
                        )
                        accumulatedDist += distResults[0]

                        if (coord.size >= 3 && prev.size >= 3) {
                            val diff = coord[2] - prev[2]
                            if (diff > 0) ascent += diff else descent += -diff
                        }
                    }

                    elePoints.add(Pair(accumulatedDist, ele))
                }

                val dist = feature.properties.trackLength?.toDoubleOrNull() ?: accumulatedDist
                val dur = dist / footSpeedPref.footSpeedMps

                Log.d("NagivatorRouting", "BRouter SUCCESS ($profileName): ${geomPoints.size} geometry points, dist=${dist}m, dur=${dur}s, ascent=${ascent}m")

                val midPt = geomPoints[geomPoints.size / 2]
                val endPt = geomPoints.last()

                val steps = listOf(
                    RouteStep(
                        instruction = "Dem Weg folgen",
                        distanceMeters = dist / 2.0,
                        durationSeconds = dur / 2.0,
                        maneuverType = "depart",
                        maneuverModifier = "straight",
                        maneuverLocation = midPt
                    ),
                    RouteStep(
                        instruction = "Weiter auf dem Weg bis zum Ziel",
                        distanceMeters = dist / 2.0,
                        durationSeconds = dur / 2.0,
                        maneuverType = "arrive",
                        maneuverModifier = "straight",
                        maneuverLocation = endPt
                    )
                )

                return RouteResult(
                    waypoints = waypoints,
                    geometryPoints = geomPoints,
                    totalDistanceMeters = dist,
                    totalDurationSeconds = dur,
                    mode = TravelMode.FOOT,
                    steps = steps,
                    totalAscentMeters = ascent,
                    totalDescentMeters = descent,
                    elevationPoints = elePoints
                )
            } catch (e: Exception) {
                Log.e("NagivatorRouting", "BRouter profile '$profileName' failed: ${e.message}")
                // Short-circuit on network/DNS outage so we don't stall twice in a dead zone
                if (e is UnknownHostException || e is ConnectException || e is SocketTimeoutException || e is IOException) {
                    return null
                }
            }
        }
        return null
    }

    private fun getGeodesicFallbackRoute(
        waypoints: List<LocationPoint>,
        mode: TravelMode,
        footSpeedPref: SpeedPreference = SpeedPreference.NORMAL,
        carSpeedPref: SpeedPreference = SpeedPreference.NORMAL
    ): RouteResult {
        val geomPoints = waypoints.toMutableList()
        var totalDist = 0.0
        val results = FloatArray(1)
        for (i in 0 until waypoints.size - 1) {
            val p1 = waypoints[i]
            val p2 = waypoints[i + 1]
            Location.distanceBetween(
                p1.latitude, p1.longitude,
                p2.latitude, p2.longitude,
                results
            )
            totalDist += results[0]
        }
        val speedMps = if (mode == TravelMode.FOOT) footSpeedPref.footSpeedMps else (12.0 / carSpeedPref.carTimeFactor)
        val totalDur = totalDist / speedMps

        return RouteResult(
            waypoints = waypoints,
            geometryPoints = geomPoints,
            totalDistanceMeters = totalDist,
            totalDurationSeconds = totalDur,
            mode = mode,
            steps = listOf(
                RouteStep(
                    instruction = "Offline: Luftlinie zum Ziel (kein Netz)",
                    distanceMeters = totalDist,
                    durationSeconds = totalDur,
                    maneuverType = "straight",
                    maneuverModifier = "straight",
                    maneuverLocation = waypoints.lastOrNull()
                )
            ),
            isOfflineFallback = true
        )
    }

    suspend fun searchPlaces(
        query: String,
        biasLat: Double? = null,
        biasLon: Double? = null,
        limit: Int = 10
    ): Result<List<LocationPoint>> = withContext(Dispatchers.IO) {
        runCatching {
            if (query.isBlank()) return@runCatching emptyList()
            if (debugSimulateOfflineSearch || UserSettingsRepository.isOfflineModeEnabled) {
                throw IOException("Offline-Modus aktiv")
            }

            // 1. Primary: Photon (fast, location-biased)
            val photonPlaces = try {
                val response = geocodingApi.searchPlaces(
                    query = query,
                    limit = limit,
                    lat = biasLat,
                    lon = biasLon
                )
                response.features.mapNotNull { feature ->
                    val coords = feature.geometry.coordinates
                    if (coords.size >= 2) {
                        val nameStr = feature.properties.name ?: feature.properties.city ?: query
                        val addrParts = listOfNotNull(
                            feature.properties.street,
                            feature.properties.housenumber,
                            feature.properties.city,
                            feature.properties.country
                        )
                        LocationPoint(
                            latitude = coords[1],
                            longitude = coords[0],
                            name = nameStr,
                            address = addrParts.joinToString(", ")
                        )
                    } else null
                }
            } catch (e: Exception) {
                Log.w("NagivatorSearch", "Photon search failed for '$query': ${e.javaClass.simpleName}: ${e.message}")
                null
            }

            if (!photonPlaces.isNullOrEmpty()) {
                return@runCatching photonPlaces
            }

            // 2. Fallback: OpenStreetMap Nominatim (if Photon blocked/failed or returned empty)
            val nomResponse = nominatimApi.searchPlaces(
                query = query,
                limit = limit
            )
            nomResponse.mapNotNull { item ->
                val lat = item.lat.toDoubleOrNull() ?: return@mapNotNull null
                val lon = item.lon.toDoubleOrNull() ?: return@mapNotNull null
                val addr = item.address
                val city = addr?.city ?: addr?.town ?: addr?.village ?: addr?.municipality
                val nameStr = item.name?.takeIf { it.isNotBlank() }
                    ?: addr?.road?.let { r -> "${r} ${addr.house_number.orEmpty()}".trim() }
                    ?: city
                    ?: item.display_name.substringBefore(",").trim().ifBlank { query }
                val addrParts = listOfNotNull(
                    addr?.road,
                    addr?.house_number,
                    city,
                    addr?.country
                )
                LocationPoint(
                    latitude = lat,
                    longitude = lon,
                    name = nameStr,
                    address = addrParts.joinToString(", ").ifBlank { item.display_name }
                )
            }
        }
    }

    suspend fun reverseGeocode(lat: Double, lon: Double): Result<LocationPoint> = withContext(Dispatchers.IO) {
        runCatching {
            if (debugSimulateOfflineSearch || UserSettingsRepository.isOfflineModeEnabled) {
                return@runCatching LocationPoint(
                    latitude = lat,
                    longitude = lon,
                    name = "Markierter Ort (%.3f, %.3f)".format(lat, lon),
                    address = "Offline-Modus"
                )
            }
            try {
                val response = geocodingApi.reverseGeocode(lat = lat, lon = lon)
                val feature = response.features.firstOrNull()
                val props = feature?.properties

                val nameStr = props?.name
                    ?: props?.street?.let { street ->
                        val num = props.housenumber ?: ""
                        "$street $num".trim()
                    }
                    ?: props?.city
                    ?: "Markierter Punkt"

                val addrParts = listOfNotNull(
                    props?.street,
                    props?.housenumber,
                    props?.city,
                    props?.country
                )

                LocationPoint(
                    latitude = lat,
                    longitude = lon,
                    name = nameStr,
                    address = addrParts.joinToString(", ")
                )
            } catch (_: Exception) {
                LocationPoint(
                    latitude = lat,
                    longitude = lon,
                    name = "Markierter Ort (%.3f, %.3f)".format(lat, lon),
                    address = "Offline (Kein Netzwerk)"
                )
            }
        }
    }
}
