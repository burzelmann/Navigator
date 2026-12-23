package com.example.nagivator.car.screens

import android.location.Location
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.DateTimeWithZone
import androidx.core.graphics.drawable.IconCompat
import com.example.nagivator.R
import androidx.car.app.model.Distance
import androidx.car.app.model.Template
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.Trip
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.example.nagivator.car.CarManeuverConverter
import com.example.nagivator.car.CarNavigationHelper
import com.example.nagivator.car.CarVoiceGuidance
import com.example.nagivator.car.surface.CarMapSurfaceRenderer
import com.example.nagivator.car.surface.MapPerspective
import com.example.nagivator.data.repository.LearnedRouteRepository
import com.example.nagivator.data.repository.RoutingRepository
import com.example.nagivator.data.repository.TrafficRepository
import com.example.nagivator.data.repository.UserRoadClosureRepository
import com.example.nagivator.data.repository.UserSettingsRepository
import com.example.nagivator.data.repository.toTrafficIncident
import com.example.nagivator.domain.NavigationStateHolder
import com.example.nagivator.domain.RouteDeviationTracker
import com.example.nagivator.domain.TurnGuidanceEngine
import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.RouteResult
import com.example.nagivator.domain.model.TrafficIncident
import com.example.nagivator.domain.model.TrafficIncidentType
import com.example.nagivator.domain.model.TravelMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.TimeZone

class CarNavigationScreen(
    carContext: CarContext,
    private val surfaceRenderer: CarMapSurfaceRenderer
) : Screen(carContext), DefaultLifecycleObserver {

    private val navManager = carContext.getCarService(NavigationManager::class.java)
    private val voiceGuidance = CarVoiceGuidance.getInstance(carContext)
    private val routingRepository = RoutingRepository()
    private val trafficRepository = TrafficRepository()
    private val learnedRouteRepository = LearnedRouteRepository.getInstance(carContext)
    private val speedProfileRepository = com.example.nagivator.data.repository.SpeedProfileRepository.getInstance(carContext)
    private val tripLogger = com.example.nagivator.data.repository.TripDiagnosticLogger.getInstance(carContext)
    private val touristGuideController = com.example.nagivator.domain.TouristGuideController.getInstance(carContext)
    private val userClosureRepository = UserRoadClosureRepository.getInstance(carContext)
    private val deviationTracker = RouteDeviationTracker()

    private var locationJob: Job? = null
    private var trafficJob: Job? = null
    private var isRecalculating = false
    private val guidanceEngine = TurnGuidanceEngine()
    private val offRouteDetector = com.example.nagivator.domain.OffRouteDetector()
    private var hasArrived = false
    private val announcedIncidentIds = mutableSetOf<String>()
    private val reroutedClosureLocations = mutableListOf<LocationPoint>()
    private val announcedHazardIds = mutableSetOf<String>()
    private var lastHazardAnnouncementMs: Long = 0L
    private var dismissedJamKey: String? = null

    init {
        marker = SCREEN_MARKER
        lifecycle.addObserver(this)
    }

    override fun onCreate(owner: LifecycleOwner) {
        NavigationStateHolder.setCarNavigationActive(true)
        touristGuideController.resetForNewTrip()
        navManager.setNavigationManagerCallback(object : NavigationManagerCallback {
            override fun onStopNavigation() {
                endNavigation()
            }
        })
        navManager.navigationStarted()

        // Sync initial route with surface renderer and skip initial "depart" step if a turn follows
        val initialRoute = NavigationStateHolder.activeRoute.value
        surfaceRenderer.updateRoute(initialRoute)
        if (initialRoute != null) {
            tripLogger.startTrip(
                sourceLabel = "AA",
                totalDistMeters = initialRoute.totalDistanceMeters,
                totalDurSeconds = initialRoute.totalDurationSeconds,
                stepCount = initialRoute.steps.size
            )
            if (UserSettingsRepository.getInstance(carContext).settings.value.learnPreferredRoutes) {
                deviationTracker.startTrip(initialRoute)
            }
            if (NavigationStateHolder.currentStepIndex.value == 0) {
                val startIdx = CarNavigationHelper.initialStepIndex(initialRoute.steps)
                if (startIdx != 0) {
                    NavigationStateHolder.updateStepIndex(startIdx)
                }
            }
        }

        // Observe live GPS updates during navigation
        locationJob = lifecycleScope.launch {
            NavigationStateHolder.currentLocation.collectLatest { loc ->
                if (loc != null) {
                    onLocationUpdated(loc)
                }
            }
        }

        // Observe external stop of navigation (e.g. from phone)
        lifecycleScope.launch {
            NavigationStateHolder.isNavigating.collectLatest { navigating ->
                if (!navigating) {
                    endNavigation()
                }
            }
        }

        // Sync mute state changes from Quick Settings or phone
        lifecycleScope.launch {
            NavigationStateHolder.isMuted.collectLatest { muted ->
                voiceGuidance.setMuted(muted)
                invalidate()
            }
        }

        // Periodic traffic check (warnings + automatic re-routing on closures)
        trafficJob = lifecycleScope.launch {
            while (isActive && !hasArrived) {
                checkAutobahnTraffic()
                delay(TRAFFIC_POLL_INTERVAL_MS)
            }
        }

        // Observe 1-tap "Straße voraus gesperrt" requests from Quick Settings
        var lastHandledReportTs = NavigationStateHolder.reportClosureAheadTrigger.value
        lifecycleScope.launch {
            NavigationStateHolder.reportClosureAheadTrigger.collectLatest { ts ->
                if (ts > lastHandledReportTs && !hasArrived) {
                    lastHandledReportTs = ts
                    reportRoadBlockedAhead()
                }
            }
        }

        // Refresh immediately when jam detour proposals arrive/clear or active route updates
        lifecycleScope.launch {
            NavigationStateHolder.pendingJamDetour.collectLatest {
                invalidate()
            }
        }
        lifecycleScope.launch {
            NavigationStateHolder.activeRoute.collectLatest { route ->
                if (route != null) {
                    surfaceRenderer.updateRoute(route)
                    invalidate()
                }
            }
        }
    }

    override fun onDestroy(owner: LifecycleOwner) {
        NavigationStateHolder.setCarNavigationActive(false)
        locationJob?.cancel()
        trafficJob?.cancel()
        navManager.navigationEnded()
    }

    private suspend fun checkAutobahnTraffic() {
        val route = NavigationStateHolder.activeRoute.value ?: return
        val userClosures = userClosureRepository.getActiveClosuresOnce().map { it.toTrafficIncident() }
        val incidents = runCatching {
            trafficRepository.fetchIncidentsOnRoute(route, userClosures)
        }.getOrNull() ?: return
        NavigationStateHolder.updateTrafficIncidents(incidents)
        val liveDelaySec = TrafficRepository.computeTotalRouteDelaySeconds(
            incidents = incidents,
            routeBaseDurationSeconds = route.totalDurationSeconds
        )
        if (kotlin.math.abs(liveDelaySec - route.trafficDelaySeconds) >= 120) {
            val topInc = incidents.firstOrNull()?.let {
                "${it.source}:${it.roadId}:${it.title}(${(it.delaySeconds ?: 0) / 60}m)"
            } ?: "none"
            tripLogger.logEvent(
                "TRAFFIC_DELAY",
                "delayMin=${liveDelaySec / 60} count=${incidents.size} top=$topInc"
            )
        }
        val routeWithDelay = if (route.trafficDelaySeconds != liveDelaySec) {
            route.copy(trafficDelaySeconds = liveDelaySec).also {
                NavigationStateHolder.updateRoute(it)
            }
        } else {
            route
        }
        surfaceRenderer.requestRender()

        val firstClosure = incidents.firstOrNull { inc ->
            val isBlocking = inc.type == TrafficIncidentType.CLOSURE || inc.isBlocked
            if (!isBlocking || !announcedIncidentIds.add(inc.id)) return@firstOrNull false
            val alreadyReroutedNearby = reroutedClosureLocations.any { prev ->
                CarNavigationHelper.haversineMeters(prev.latitude, prev.longitude, inc.latitude, inc.longitude) <= 400.0
            }
            !alreadyReroutedNearby
        }
        if (firstClosure != null) {
            handleClosureReroute(firstClosure, routeWithDelay)
            return
        }

        if (liveDelaySec >= 480) {
            evaluateCarJamDetour(routeWithDelay, incidents, userClosures, liveDelaySec)
        }

        val newWarnings = incidents.filter { announcedIncidentIds.add(it.id) }
        if (newWarnings.isNotEmpty()) {
            val first = newWarnings.first()
            val roadPrefix = if (first.roadId.isNotBlank() && first.roadId != "Strecke") {
                "auf ${first.roadId}"
            } else {
                "voraus"
            }
            val roadworksCount = newWarnings.count { it.type == TrafficIncidentType.ROADWORK }
            val delayMin = (first.delaySeconds ?: 0) / 60
            val msg = when {
                delayMin >= 2 -> "Achtung $roadPrefix: Stau mit $delayMin Minuten Verzögerung"
                roadworksCount > 1 -> "Achtung $roadPrefix: $roadworksCount Baustellen voraus"
                newWarnings.size > 1 -> "Achtung $roadPrefix: ${newWarnings.size} Verkehrsmeldungen voraus"
                first.type == TrafficIncidentType.ROADWORK -> "Achtung $roadPrefix: Baustelle voraus"
                else -> "Achtung $roadPrefix: ${first.title.ifBlank { "Verkehrsmeldung voraus" }}"
            }
            voiceGuidance.speak(msg)
            CarToast.makeText(carContext, msg, CarToast.LENGTH_LONG).show()
        }
    }

    private suspend fun reportRoadBlockedAhead() {
        val route = NavigationStateHolder.activeRoute.value ?: return
        val loc = NavigationStateHolder.currentLocation.value
            ?: route.geometryPoints.firstOrNull()
            ?: return
        val blockedPoint = CarNavigationHelper.pointAheadOnPolyline(
            currentLocation = loc,
            polyline = route.geometryPoints,
            aheadMeters = 280.0
        )
        val stepIndex = NavigationStateHolder.currentStepIndex.value.coerceIn(0, (route.steps.size - 1).coerceAtLeast(0))
        val currentStep = route.steps.getOrNull(stepIndex)
        val roadLabel = currentStep?.roadRef?.ifBlank { currentStep.roadName }.orEmpty()
            .ifBlank { "Sperrung voraus" }

        val saved = userClosureRepository.addClosure(
            label = roadLabel,
            latitude = blockedPoint.latitude,
            longitude = blockedPoint.longitude,
            durationDays = 14
        )
        val incident = saved.toTrafficIncident()
        announcedIncidentIds.add(incident.id)
        NavigationStateHolder.updateTrafficIncidents(
            (NavigationStateHolder.activeTrafficIncidents.value + incident).distinctBy { it.id }
        )
        surfaceRenderer.requestRender()
        handleClosureReroute(incident, route)
    }

    private suspend fun handleClosureReroute(closure: TrafficIncident, currentRoute: RouteResult) {
        val start = NavigationStateHolder.currentLocation.value
            ?: currentRoute.geometryPoints.firstOrNull()
            ?: return
        val dest = currentRoute.waypoints.lastOrNull()
            ?: currentRoute.geometryPoints.lastOrNull()
            ?: return

        val alertMsg = "Sperrung auf ${closure.roadId} voraus. Berechne Ausweichroute."
        reroutedClosureLocations.add(LocationPoint(closure.latitude, closure.longitude))
        deviationTracker.markForcedClosureReroute()
        voiceGuidance.speak(alertMsg)
        CarToast.makeText(carContext, alertMsg, CarToast.LENGTH_LONG).show()

        if (isRecalculating) return
        isRecalculating = true
        val remainingWaypoints = CarNavigationHelper.pruneRemainingWaypoints(start, currentRoute)
        try {
            val carPref = UserSettingsRepository.getInstance(carContext).settings.value.carSpeed
            val activeUserClosurePoints = userClosureRepository.getActiveClosuresOnce()
                .map { LocationPoint(it.latitude, it.longitude) }
            val allBlockedPoints = (closure.effectiveAvoidancePoints() + activeUserClosurePoints)
                .distinctBy { "${it.latitude},${it.longitude}" }
            val result = routingRepository.getAlternativeRouteAvoidingAll(
                waypoints = remainingWaypoints,
                blockedPoints = allBlockedPoints,
                mode = TravelMode.CAR,
                carSpeedPref = carPref
            )
            result.onSuccess { newRoute ->
                if (!TrafficRepository.isPlausibleClosureDetour(
                        newRoute.totalDistanceMeters,
                        currentRoute.totalDistanceMeters,
                        isUserReportedClosure = closure.source == "Eigene Sperrung" || closure.source == "TomTom"
                    )
                ) {
                    tripLogger.logEvent("CLOSURE_DETOUR_REJECTED", "road=${closure.roadId} origKm=${"%.1f".format(currentRoute.totalDistanceMeters / 1000.0)} detourKm=${"%.1f".format(newRoute.totalDistanceMeters / 1000.0)}")
                    CarToast.makeText(carContext, "Sperrung voraus – keine sinnvolle Umfahrung gefunden", CarToast.LENGTH_LONG).show()
                    return@onSuccess
                }
                tripLogger.logEvent("CLOSURE_REROUTE", "road=${closure.roadId} src=${closure.source} newKm=${"%.1f".format(newRoute.totalDistanceMeters / 1000.0)} newMin=${(newRoute.totalDurationSeconds / 60.0).toInt()}")
                NavigationStateHolder.updateRoute(newRoute)
                NavigationStateHolder.updateStepIndex(CarNavigationHelper.initialStepIndex(newRoute.steps))
                surfaceRenderer.updateRoute(newRoute)
                guidanceEngine.reset()
                CarToast.makeText(carContext, "Ausweichroute aktiv", CarToast.LENGTH_SHORT).show()
                invalidate()
            }
        } finally {
            isRecalculating = false
        }
    }

    private suspend fun evaluateCarJamDetour(
        currentRoute: RouteResult,
        incidents: List<TrafficIncident>,
        userClosures: List<TrafficIncident>,
        liveDelaySec: Int
    ) {
        val jamIncidents = incidents.filter { (it.delaySeconds ?: 0) >= 180 }
        val jamKey = jamIncidents.joinToString("|") { it.id }
        if (jamIncidents.isEmpty() || jamKey == dismissedJamKey || isRecalculating) return
        val start = NavigationStateHolder.currentLocation.value ?: currentRoute.geometryPoints.firstOrNull() ?: return
        val dest = currentRoute.waypoints.lastOrNull() ?: currentRoute.geometryPoints.lastOrNull() ?: return
        val jamPts = jamIncidents.flatMap { it.effectiveAvoidancePoints() }
            .distinctBy { "${it.latitude},${it.longitude}" }
        val carPref = UserSettingsRepository.getInstance(carContext).settings.value.carSpeed
        val detour = routingRepository.getAlternativeRouteAvoidingAll(
            waypoints = listOf(start, dest),
            blockedPoints = jamPts,
            mode = TravelMode.CAR,
            carSpeedPref = carPref,
            skipDirectAlternatives = true
        ).getOrNull() ?: return
        if (!TrafficRepository.isPlausibleClosureDetour(detour.totalDistanceMeters, currentRoute.totalDistanceMeters)) return
        val detourInc = runCatching { trafficRepository.fetchIncidentsOnRoute(detour, userClosures) }.getOrDefault(emptyList())
        val detourWithDelay = detour.copy(
            trafficDelaySeconds = TrafficRepository.computeTotalRouteDelaySeconds(detourInc)
        )
        val savedSec = TrafficRepository.evaluateJamDetourSavingSeconds(
            currentRoute.effectiveDurationSeconds,
            detourWithDelay.effectiveDurationSeconds
        ) ?: return
        val savedMin = (savedSec / 60).coerceAtLeast(1)
        val roadName = jamIncidents.first().roadId.ifBlank { "Route" }
        dismissedJamKey = jamKey
        if (UserSettingsRepository.getInstance(carContext).settings.value.autoAcceptTrafficDetours) {
            NavigationStateHolder.updateRoute(detourWithDelay)
            NavigationStateHolder.updateStepIndex(CarNavigationHelper.initialStepIndex(detourWithDelay.steps))
            surfaceRenderer.updateRoute(detourWithDelay)
            guidanceEngine.reset()
            val msg = "Stau auf $roadName. Schnellere Route spart $savedMin Minuten und wurde übernommen."
            voiceGuidance.speak(msg)
            CarToast.makeText(carContext, msg, CarToast.LENGTH_LONG).show()
            invalidate()
        } else {
            NavigationStateHolder.proposeJamDetour(
                com.example.nagivator.domain.model.JamDetourProposal(
                    route = detourWithDelay,
                    timeSavedMinutes = savedMin,
                    reason = "Umfährt Stau auf $roadName (+${liveDelaySec / 60} Min.)"
                )
            )
            voiceGuidance.speak("Stau auf $roadName. Schnellere Route spart $savedMin Minuten.")
            invalidate()
        }
    }

    private fun checkCarUpcomingHazards(currentLoc: LocationPoint, route: RouteResult) {
        if (!UserSettingsRepository.getInstance(carContext).settings.value.warnRoadHazards) return
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastHazardAnnouncementMs < 25_000L) return
        val hazards = NavigationStateHolder.roadHazards.value
        if (hazards.isEmpty() || route.geometryPoints.size < 2) return
        for (haz in hazards) {
            if (haz.id in announcedHazardIds) continue
            val dist = CarNavigationHelper.haversineMeters(
                currentLoc.latitude, currentLoc.longitude,
                haz.latitude, haz.longitude
            )
            if (dist in 30.0..320.0) {
                val polyDist = CarNavigationHelper.distanceToPolyline(
                    LocationPoint(haz.latitude, haz.longitude),
                    route.geometryPoints
                ).first
                if (polyDist <= 60f) {
                    announcedHazardIds.add(haz.id)
                    lastHazardAnnouncementMs = nowMs
                    voiceGuidance.speak(haz.type.spokenWarning)
                    CarToast.makeText(carContext, haz.label, CarToast.LENGTH_SHORT).show()
                    break
                }
            }
        }
    }

    private fun onLocationUpdated(loc: LocationPoint) {
        val route = NavigationStateHolder.activeRoute.value ?: return
        val steps = route.steps
        val currentIndex = NavigationStateHolder.currentStepIndex.value

        surfaceRenderer.updateLocation(loc)
        checkCarUpcomingHazards(loc, route)
        if (UserSettingsRepository.getInstance(carContext).settings.value.learnPreferredRoutes) {
            deviationTracker.recordLocation(loc)
        }

        // 1. Fast Off-Route Detection (heading + lateral + severe tiers) & Trailing Polyline Trimming
        if (route.geometryPoints.isNotEmpty() && !hasArrived) {
            val eval = offRouteDetector.evaluate(loc, route.geometryPoints, TravelMode.CAR)
            if (eval.shouldReroute && !isRecalculating) {
                recalculateRouteOffRoute(loc, route)
                return
            } else if (!eval.isOffRoute) {
                val closestIdx = eval.closestSegmentIndex
                if (closestIdx > 0 && closestIdx < route.geometryPoints.size - 1) {
                    val trimmedPoints = route.geometryPoints.subList(closestIdx, route.geometryPoints.size)
                    if (trimmedPoints.size >= 2 && trimmedPoints.size != route.geometryPoints.size) {
                        val updatedRoute = route.copy(geometryPoints = trimmedPoints)
                        NavigationStateHolder.updateRoute(updatedRoute)
                        surfaceRenderer.updateRoute(updatedRoute)
                    }
                }
            }
        }

        // 2. Destination Arrival Detection (independent of intermediate step index)
        val destinationLoc = steps.lastOrNull()?.maneuverLocation ?: route.geometryPoints.lastOrNull()
        if (destinationLoc != null && !hasArrived) {
            val destResults = FloatArray(1)
            Location.distanceBetween(
                loc.latitude, loc.longitude,
                destinationLoc.latitude, destinationLoc.longitude,
                destResults
            )
            if (destResults[0] < ARRIVAL_THRESHOLD_METERS) {
                hasArrived = true
                if (UserSettingsRepository.getInstance(carContext).settings.value.learnPreferredRoutes) {
                    deviationTracker.evaluateAtArrival()?.let { outcome ->
                        lifecycleScope.launch {
                            runCatching { learnedRouteRepository.recordTripOutcome(outcome) }
                        }
                    }
                }
                voiceGuidance.speak("Sie haben Ihr Ziel erreicht")
                CarToast.makeText(carContext, "Ziel erreicht!", CarToast.LENGTH_LONG).show()
                lifecycleScope.launch {
                    kotlinx.coroutines.delay(2500L)
                    endNavigation()
                }
                return
            }
        }

        // 3. Maneuver Step Progression, Speed-Profile Learning & Voice Announcements
        if (steps.isNotEmpty() && currentIndex < steps.size && !hasArrived) {
            val currentStep = steps[currentIndex]
            speedProfileRepository.recordLiveSpeedSample(currentStep, loc.speedMps)
            val maneuverLoc = currentStep.maneuverLocation

            if (maneuverLoc != null) {
                val distResults = FloatArray(1)
                Location.distanceBetween(
                    loc.latitude, loc.longitude,
                    maneuverLoc.latitude, maneuverLoc.longitude,
                    distResults
                )
                val distToManeuver = distResults[0]

                // Step completion (speed-adaptive threshold + recovery if maneuvers were skipped at speed / GPS gap)
                val stepCompletionRadius = if (loc.speedMps > 20f) 65f else 45f
                var targetIdx: Int? = null
                if (currentIndex < steps.size - 1) {
                    if (distToManeuver < stepCompletionRadius) {
                        targetIdx = currentIndex + 1
                    } else if (distToManeuver > 150f) {
                        for (k in (currentIndex + 1) until steps.size) {
                            val kLoc = steps[k].maneuverLocation ?: continue
                            Location.distanceBetween(loc.latitude, loc.longitude, kLoc.latitude, kLoc.longitude, distResults)
                            if (distResults[0] < 60f) {
                                targetIdx = (k + 1).coerceAtMost(steps.size - 1)
                                break
                            }
                        }
                    }
                }

                if (targetIdx != null && targetIdx != currentIndex) {
                    NavigationStateHolder.updateStepIndex(targetIdx)
                    invalidate()
                    return
                }

                // Speed-adaptive 3-stage voice guidance (Time-to-Maneuver, landmarks, compound turns)
                val nextStep = steps.getOrNull(currentIndex + 1)
                val prompt = guidanceEngine.evaluate(
                    stepIndex = currentIndex,
                    currentStep = currentStep,
                    nextStep = nextStep,
                    distanceToManeuverMeters = distToManeuver,
                    speedMps = loc.speedMps,
                    travelMode = TravelMode.CAR,
                    roadSignals = NavigationStateHolder.roadSignals.value
                )
                if (!prompt.isNullOrBlank()) {
                    voiceGuidance.speak(prompt)
                }

                touristGuideController.onNavigationTick(
                    route = route,
                    currentLocation = loc,
                    distanceToNextManeuverMeters = distToManeuver,
                    travelMode = TravelMode.CAR,
                    onSpokenOnCar = { ann ->
                        CarToast.makeText(
                            carContext,
                            "Reiseführer (${ann.side.shortLabel}): ${ann.title}",
                            CarToast.LENGTH_LONG
                        ).show()
                    }
                )
            }
        }

        invalidate()
    }

    private fun recalculateRouteOffRoute(currentLoc: LocationPoint, currentRoute: RouteResult) {
        if (currentRoute.waypoints.isEmpty()) return
        isRecalculating = true
        offRouteDetector.markRecalculateStarted()
        // Immediate silent visual loading indicator in the Android Auto navigation banner
        invalidate()

        lifecycleScope.launch {
            try {
                val updatedWaypoints = CarNavigationHelper.pruneRemainingWaypoints(currentLoc, currentRoute)
                val carPref = UserSettingsRepository.getInstance(carContext).settings.value.carSpeed

                val result = routingRepository.getRoute(
                    waypoints = updatedWaypoints,
                    mode = TravelMode.CAR,
                    carSpeedPref = carPref
                )
                result.onSuccess { newRoute ->
                    if (newRoute.isOfflineFallback && !currentRoute.isOfflineFallback) {
                        CarToast.makeText(
                            carContext,
                            "Kein Netz – bestehende Route bleibt aktiv",
                            CarToast.LENGTH_SHORT
                        ).show()
                        return@onSuccess
                    }
                    tripLogger.logEvent(
                        "OFF_ROUTE_REROUTE",
                        "newKm=${"%.1f".format(newRoute.totalDistanceMeters / 1000.0)} newMin=${(newRoute.totalDurationSeconds / 60.0).toInt()} steps=${newRoute.steps.size} wp=${updatedWaypoints.size}"
                    )
                    NavigationStateHolder.updateRoute(newRoute)
                    NavigationStateHolder.updateStepIndex(CarNavigationHelper.initialStepIndex(newRoute.steps))
                    surfaceRenderer.updateRoute(newRoute)
                    guidanceEngine.reset()
                }
            } finally {
                isRecalculating = false
                invalidate()
            }
        }
    }

    override fun onGetTemplate(): Template {
        val route = NavigationStateHolder.activeRoute.value
        if (route == null || route.steps.isEmpty()) {
            endNavigation()
            val fallbackActionStrip = ActionStrip.Builder()
                .addAction(
                    Action.Builder()
                        .setTitle("Zurück")
                        .setOnClickListener { endNavigation() }
                        .build()
                )
                .build()
            return NavigationTemplate.Builder()
                .setActionStrip(fallbackActionStrip)
                .setBackgroundColor(CarColor.SECONDARY)
                .build()
        }

        val stepIndex = NavigationStateHolder.currentStepIndex.value.coerceIn(0, route.steps.size - 1)
        val currentStep = route.steps[stepIndex]
        // Skip redundant "exit roundabout" / "exit rotary" step in the sub-banner so the next real turn is shown
        val nextStep = ((stepIndex + 1) until route.steps.size)
            .map { route.steps[it] }
            .firstOrNull { s ->
                val t = s.maneuverType.lowercase().trim()
                t != "exit roundabout" && t != "exit rotary"
            }

        // Maneuver (with roundabout exit number + native lane guidance)
        val maneuver = CarManeuverConverter.toCarManeuver(
            type = currentStep.maneuverType,
            modifier = currentStep.maneuverModifier,
            exitNumber = currentStep.roundaboutExit,
            carContext = carContext
        )
        val instruction = currentStep.instruction.ifBlank { "Route folgen" }
        val stepBuilder = Step.Builder(instruction)
            .setManeuver(maneuver)

        if (currentStep.lanes.isNotEmpty()) {
            val carLanes = CarManeuverConverter.toCarLanes(currentStep.lanes)
            val lanesIcon = CarManeuverConverter.renderLanesIcon(currentStep.lanes)
            if (carLanes.isNotEmpty() && lanesIcon != null) {
                carLanes.forEach { stepBuilder.addLane(it) }
                stepBuilder.setLanesImage(lanesIcon)
            }
        }

        // Travel Estimates (dynamic remaining distance + ETA)
        val currentLoc = NavigationStateHolder.currentLocation.value
        val remainingDistMeters = if (route.geometryPoints.isNotEmpty()) {
            CarNavigationHelper.remainingPolylineMeters(currentLoc, route.geometryPoints)
        } else {
            route.totalDistanceMeters.coerceAtLeast(0.0)
        }
        val baseRemainingSeconds = CarNavigationHelper.estimateRemainingSecondsBySteps(
            route = route,
            currentStepIndex = stepIndex,
            currentLoc = currentLoc,
            fallbackRemainingMeters = remainingDistMeters
        )
        val remainingSeconds = baseRemainingSeconds + route.trafficDelaySeconds.coerceAtLeast(0)
        tripLogger.logEtaTick(
            remainingDistMeters = remainingDistMeters,
            remainingSeconds = remainingSeconds,
            speedKmh = ((currentLoc?.speedMps ?: 0f) * 3.6f).toInt(),
            stepIndex = stepIndex,
            totalSteps = route.steps.size
        )
        val etaMillis = System.currentTimeMillis() + (remainingSeconds * 1000).toLong()

        val distObj = CarNavigationHelper.createCarDistance(remainingDistMeters)
        val arrivalTime = DateTimeWithZone.create(etaMillis, TimeZone.getDefault())
        val delayMin = route.trafficDelayMinutes
        val etaColor = when {
            delayMin >= 15 -> CarColor.RED
            delayMin >= 5 -> CarColor.YELLOW
            else -> CarColor.DEFAULT
        }
        val travelEstimate = TravelEstimate.Builder(distObj, arrivalTime)
            .setRemainingTimeSeconds(remainingSeconds.toLong())
            .setRemainingTimeColor(etaColor)
            .build()

        // Live distance to upcoming maneuver
        val maneuverLoc = currentStep.maneuverLocation
        val stepDistMeters = if (currentLoc != null && maneuverLoc != null) {
            CarNavigationHelper.haversineMeters(
                currentLoc.latitude, currentLoc.longitude,
                maneuverLoc.latitude, maneuverLoc.longitude
            )
        } else {
            currentStep.distanceMeters.coerceAtLeast(0.0)
        }
        val stepDistObj = CarNavigationHelper.createCarDistance(stepDistMeters)

        val routingInfoBuilder = RoutingInfo.Builder()
            .setCurrentStep(stepBuilder.build(), stepDistObj)

        if (nextStep != null) {
            val nextManeuver = CarManeuverConverter.toCarManeuver(
                type = nextStep.maneuverType,
                modifier = nextStep.maneuverModifier,
                exitNumber = nextStep.roundaboutExit,
                carContext = carContext
            )
            val nextInstruction = nextStep.instruction.ifBlank { "Route folgen" }
            val nextStepObj = Step.Builder(nextInstruction)
                .setManeuver(nextManeuver)
                .build()
            routingInfoBuilder.setNextStep(nextStepObj)
        }

        // Inform Car NavigationManager about the trip
        try {
            val trip = Trip.Builder()
                .addStep(stepBuilder.build(), travelEstimate)
                .setCurrentRoad(currentStep.instruction)
                .build()
            navManager.updateTrip(trip)
        } catch (_: Exception) {}

        // Top Action Strip (3 crisp titled actions: Ton, unified 3-state Karte toggle, Optionen)
        val isSoundEnabled = !NavigationStateHolder.isMuted.value
        val cameraViewMode = surfaceRenderer.getCameraViewMode()
        val pendingDetour = NavigationStateHolder.pendingJamDetour.value
        val actionStripBuilder = ActionStrip.Builder()
            .addAction(
                com.example.nagivator.car.CarToggleActionHelper.buildSoundToggleAction(
                    carContext = carContext,
                    isSoundEnabled = isSoundEnabled,
                    includeTitle = (pendingDetour == null)
                ) {
                    val nextMuted = !NavigationStateHolder.isMuted.value
                    UserSettingsRepository.getInstance(carContext).setVoiceMuted(nextMuted)
                    voiceGuidance.setMuted(nextMuted)
                    invalidate()
                }
            )
        if (pendingDetour != null) {
            actionStripBuilder.addAction(
                Action.Builder()
                    .setTitle("Spart ${pendingDetour.timeSavedMinutes} Min.")
                    .setFlags(Action.FLAG_PRIMARY)
                    .setBackgroundColor(CarColor.GREEN)
                    .setOnClickListener {
                        NavigationStateHolder.clearJamDetourProposal()
                        NavigationStateHolder.updateRoute(pendingDetour.route)
                        NavigationStateHolder.updateStepIndex(CarNavigationHelper.initialStepIndex(pendingDetour.route.steps))
                        surfaceRenderer.updateRoute(pendingDetour.route)
                        guidanceEngine.reset()
                        CarToast.makeText(carContext, "Schnellere Route aktiv", CarToast.LENGTH_SHORT).show()
                        invalidate()
                    }
                    .build()
            )
        } else {
            actionStripBuilder.addAction(
                com.example.nagivator.car.CarToggleActionHelper.buildMapModeToggleAction(
                    carContext = carContext,
                    viewMode = cameraViewMode,
                    includeTitle = true
                ) {
                    surfaceRenderer.cycleCameraViewMode(allowOverview = true)
                    invalidate()
                }
            )
        }
        val actionStrip = actionStripBuilder
            .addAction(
                Action.Builder()
                    .setIcon(
                        CarIcon.Builder(
                            IconCompat.createWithResource(carContext, R.drawable.ic_tune)
                        ).build()
                    )
                    .setTitle("Optionen")
                    .setOnClickListener {
                        screenManager.push(CarQuickSettingsScreen(carContext, surfaceRenderer))
                    }
                    .build()
            )
            .build()

        val navigationInfo = if (isRecalculating) {
            RoutingInfo.Builder()
                .setLoading(true)
                .build()
        } else {
            routingInfoBuilder.build()
        }

        return NavigationTemplate.Builder()
            .setNavigationInfo(navigationInfo)
            .setDestinationTravelEstimate(travelEstimate)
            .setActionStrip(actionStrip)
            .setBackgroundColor(CarColor.SECONDARY)
            .build()
    }

    private fun endNavigation() {
        surfaceRenderer.setOverviewMode(false)
        touristGuideController.resetForNewTrip()
        tripLogger.endTrip(if (hasArrived) "ARRIVED" else "USER_STOPPED")
        val currentLoc = NavigationStateHolder.currentLocation.value
        val activeRoute = NavigationStateHolder.activeRoute.value
        if (currentLoc != null) {
            val destLabel = activeRoute?.waypoints?.lastOrNull()?.name?.ifBlank { null } ?: "Geparktes Auto"
            UserSettingsRepository.getInstance(carContext).saveParkedCar(
                latitude = currentLoc.latitude,
                longitude = currentLoc.longitude,
                label = destLabel
            )
        }
        NavigationStateHolder.stopNavigation()
        surfaceRenderer.updateRoute(null)
        screenManager.pop()
    }

    companion object {
        const val SCREEN_MARKER = "car_navigation_screen"
        private const val ARRIVAL_THRESHOLD_METERS = 35f
        private const val TRAFFIC_POLL_INTERVAL_MS = 180_000L
    }
}
