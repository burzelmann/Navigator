package com.example.nagivator.ui.map

import android.app.Application
import android.content.Context
import android.content.Intent
import android.location.Location
import java.io.File
import kotlinx.coroutines.Dispatchers
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.nagivator.car.CarNavigationHelper
import com.example.nagivator.car.CarVoiceGuidance
import com.example.nagivator.data.local.NagivatorDatabase
import com.example.nagivator.data.local.entity.OfflineRegionEntity
import com.example.nagivator.data.local.entity.PoiEntity
import com.example.nagivator.data.local.entity.SavedRouteEntity
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import com.example.nagivator.data.repository.LearnedRouteRepository
import com.example.nagivator.data.repository.LocationRepository
import com.example.nagivator.data.repository.OfflineSearchIndexRepository
import com.example.nagivator.data.repository.OrientationRepository
import com.example.nagivator.data.repository.PoiRepository
import com.example.nagivator.data.repository.RoutingRepository
import com.example.nagivator.data.repository.TrafficRepository
import com.example.nagivator.data.repository.TripHistoryRepository
import com.example.nagivator.data.repository.UserRoadClosureRepository
import com.example.nagivator.data.repository.UserSettingsRepository
import com.example.nagivator.data.repository.toTrafficIncident
import com.example.nagivator.domain.ExternalLinkParser
import com.example.nagivator.domain.ParsedNavigationLink
import com.example.nagivator.domain.model.CorridorPoiResult
import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.PoiRichDetails
import com.example.nagivator.domain.model.PoiSearchCategory
import com.example.nagivator.domain.model.RouteAvoidanceOptions
import com.example.nagivator.domain.model.RouteResult
import com.example.nagivator.domain.model.RouteTimePlan
import com.example.nagivator.domain.model.TrafficIncidentType
import com.example.nagivator.domain.model.TravelMode
import com.example.nagivator.domain.NavigationStateHolder
import com.example.nagivator.service.NavigationForegroundService
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.ArrayDeque

data class DownloadEstimate(
    val suggestedName: String,
    val totalTiles: Int,
    val estimatedSizeMB: Double,
    val minZoom: Int,
    val maxZoom: Int,
    val minLat: Double,
    val maxLat: Double,
    val minLon: Double,
    val maxLon: Double
)

data class MapUiState(
    val currentLocation: LocationPoint? = null,
    val selectedPoi: PoiEntity? = null,
    val selectedPoiDetails: PoiRichDetails? = null,
    val isLoadingPoiDetails: Boolean = false,
    val activeNearbyCategory: PoiSearchCategory? = null,
    val nearbyCategoryResults: List<CorridorPoiResult> = emptyList(),
    val isLoadingNearbyCategory: Boolean = false,
    val nearbyCategoryError: String? = null,
    val selectedCorridorCategory: PoiSearchCategory? = null,
    val corridorResults: List<CorridorPoiResult> = emptyList(),
    val isLoadingCorridor: Boolean = false,
    val corridorError: String? = null,
    val activeRoute: RouteResult? = null,
    val alternativeRoutes: List<RouteResult> = emptyList(),
    val routeWeather: com.example.nagivator.domain.model.RouteWeatherForecast? = null,
    val isLoadingRouteWeather: Boolean = false,
    val fuelStations: List<com.example.nagivator.data.repository.FuelStation> = emptyList(),
    val isLoadingFuelStations: Boolean = false,
    val fuelStationsError: String? = null,
    val travelMode: TravelMode = TravelMode.FOOT,
    val searchResults: List<LocationPoint> = emptyList(),
    val isSearching: Boolean = false,
    val hasSearched: Boolean = false,
    val isCalculatingRoute: Boolean = false,
    val routeError: String? = null,
    val routeAvoidance: RouteAvoidanceOptions = RouteAvoidanceOptions(),
    val routeTimePlan: RouteTimePlan = RouteTimePlan(),
    val isNavigating: Boolean = false,
    val newPoiCandidate: LocationPoint? = null,
    val centerOnLocationTrigger: Long = 0L,
    
    // Route Planning Mode (Multi-Waypoint)
    val isRoutePlanningMode: Boolean = false,
    val isRoutePlannerMinimized: Boolean = false,
    val plannedWaypoints: List<LocationPoint> = emptyList(),
    val loadedSavedRoute: SavedRouteEntity? = null,
    
    // Dynamic Navigation
    val currentRouteStepIndex: Int = 0,
    val isMuted: Boolean = false,
    val isOverviewMode: Boolean = false,
    
    // Offline Map Caching State
    val isDownloadingOfflineMap: Boolean = false,
    val downloadProgress: Int = 0,
    val downloadTotalTiles: Int = 0,
    val downloadStatusMessage: String? = null,
    val downloadEstimatedTimeRemaining: String? = null,
    val offlineCacheSizeMB: String = "0 MB",
    val pendingDownloadEstimate: DownloadEstimate? = null,

    // Offline Routing (BRouter .rd5 segments)
    val installedRoutingSegments: List<com.example.nagivator.data.repository.OfflineRoutingSegmentInfo> = emptyList(),
    val isDownloadingRoutingSegment: Boolean = false,
    val downloadingRoutingSegmentName: String? = null,
    val routingDownloadProgress: Float = 0f,
    val routingDownloadStatus: String? = null,
    val rebuildingSearchIndexRegion: String? = null
)

class MapViewModel(application: Application) : AndroidViewModel(application) {
    private val db = NagivatorDatabase.getDatabase(application)
    private val poiRepository = PoiRepository(db.poiDao(), db.savedRouteDao(), db.offlineRegionDao())
    private val tripHistoryRepository = TripHistoryRepository(db.tripHistoryDao())
    private val routingRepository = RoutingRepository()
    private val locationRepository = LocationRepository(application)
    private val orientationRepository = OrientationRepository(application)
    val userSettingsRepository = UserSettingsRepository.getInstance(application)

    val azimuthDegrees: StateFlow<Float> = orientationRepository.getOrientationUpdates().stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = 0f
    )

    val allOfflineRegions: StateFlow<List<OfflineRegionEntity>> = poiRepository.allOfflineRegions.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    val offlineSearchCountsByRegion: StateFlow<Map<String, Int>> =
        db.offlineSearchPlaceDao().observeRegionCounts()
            .map { rows -> rows.associate { it.regionName to it.placeCount } }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000),
                initialValue = emptyMap()
            )

    private val _uiState = MutableStateFlow(
        MapUiState(
            currentLocation = locationRepository.getLastSavedLocation(),
            routeAvoidance = userSettingsRepository.settings.value.avoidanceOptions
        )
    )
    val uiState: StateFlow<MapUiState> = _uiState.asStateFlow()

    private val userClosureRepository = UserRoadClosureRepository.getInstance(application)

    val pois: StateFlow<List<PoiEntity>> = poiRepository.allPois.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    init {
        viewModelScope.launch {
            combine(
                userClosureRepository.observeActiveClosures(),
                NavigationStateHolder.isNavigating
            ) { closures, isNav ->
                closures to isNav
            }.collect { (closures, isNav) ->
                if (!isNav && _uiState.value.activeRoute == null) {
                    NavigationStateHolder.updateTrafficIncidents(closures.map { it.toTrafficIncident() })
                }
            }
        }
        viewModelScope.launch {
            poiRepository.allPois.collect { allDbPois ->
                val currentSelected = _uiState.value.selectedPoi
                if (currentSelected != null && currentSelected.id > 0L) {
                    if (allDbPois.none { it.id == currentSelected.id }) {
                        _uiState.update { it.copy(selectedPoi = null, activeRoute = null, isNavigating = false) }
                    }
                }
            }
        }
        viewModelScope.launch {
            var lastFootSpeed = userSettingsRepository.settings.value.footSpeed
            var lastCarSpeed = userSettingsRepository.settings.value.carSpeed
            var lastAvoidance = userSettingsRepository.settings.value.avoidanceOptions
            userSettingsRepository.settings.collect { settings ->
                if (_uiState.value.isMuted != settings.voiceMuted) {
                    _uiState.update { it.copy(isMuted = settings.voiceMuted) }
                }
                val speedChanged = settings.footSpeed != lastFootSpeed || settings.carSpeed != lastCarSpeed
                val avoidanceChanged = settings.avoidanceOptions != lastAvoidance
                if (speedChanged || avoidanceChanged) {
                    lastFootSpeed = settings.footSpeed
                    lastCarSpeed = settings.carSpeed
                    if (avoidanceChanged) {
                        lastAvoidance = settings.avoidanceOptions
                        _uiState.update { it.copy(routeAvoidance = settings.avoidanceOptions) }
                    }
                    if (_uiState.value.isRoutePlanningMode && _uiState.value.plannedWaypoints.size >= 2) {
                        calculatePlannedRoute()
                    } else if (_uiState.value.selectedPoi != null && _uiState.value.activeRoute != null) {
                        _uiState.value.selectedPoi?.let { calculateRouteTo(it) }
                    }
                }
            }
        }
        viewModelScope.launch {
            NavigationStateHolder.isNavigating.collect { isNavigating ->
                if (_uiState.value.isNavigating != isNavigating) {
                    if (!isNavigating) {
                        phoneTrafficJob?.cancel()
                        phoneTrafficJob = null
                        NavigationForegroundService.stop(getApplication())
                    }
                    val autoRoute = NavigationStateHolder.activeRoute.value
                    _uiState.update {
                        it.copy(
                            isNavigating = isNavigating,
                            activeRoute = if (isNavigating) (autoRoute ?: it.activeRoute) else null
                        )
                    }
                }
            }
        }
        viewModelScope.launch {
            NavigationStateHolder.activeRoute.collect { autoRoute ->
                if (NavigationStateHolder.isNavigating.value &&
                    autoRoute != null &&
                    autoRoute != _uiState.value.activeRoute
                ) {
                    _uiState.update { it.copy(activeRoute = autoRoute) }
                }
            }
        }
        viewModelScope.launch {
            NavigationStateHolder.currentLocation.collect { simLoc ->
                if (NavigationStateHolder.isSimulatedLocationActive && simLoc != null) {
                    _uiState.update { it.copy(currentLocation = simLoc) }
                }
            }
        }
    }

    private var locationJob: Job? = null

    fun startLocationUpdates() {
        if (locationJob != null) return
        locationJob = viewModelScope.launch {
            locationRepository.getLocationUpdates()
                .catch { /* ignore location errors */ }
                .collect { location ->
                    if (NavigationStateHolder.isSimulatedLocationActive) {
                        return@collect
                    }
                    val isFirstFix = _uiState.value.currentLocation == null
                    val stabilizedLocation = if (_uiState.value.travelMode == TravelMode.CAR) {
                        CarNavigationHelper.preserveBearingIfStationary(
                            _uiState.value.currentLocation,
                            location
                        )
                    } else {
                        location
                    }
                    _uiState.update { it.copy(currentLocation = stabilizedLocation) }
                    NavigationStateHolder.updateLocation(location)
                    
                    if (isFirstFix) {
                        centerOnCurrentLocation()
                    }
                    
                    checkNavigationProgress(location)
                }
        }
    }
    
    private var isRecalculatingOffRoute = false
    private val phoneOffRouteDetector = com.example.nagivator.domain.OffRouteDetector()
    private val phoneGuidanceEngine = com.example.nagivator.domain.TurnGuidanceEngine()
    private val phoneDeviationTracker = com.example.nagivator.domain.RouteDeviationTracker()
    private val learnedRouteRepository = LearnedRouteRepository.getInstance(application)
    private val speedProfileRepository = com.example.nagivator.data.repository.SpeedProfileRepository.getInstance(application)
    private val tripLogger = com.example.nagivator.data.repository.TripDiagnosticLogger.getInstance(application)
    private val offlineSearchIndexRepository = OfflineSearchIndexRepository.getInstance(application)
    private val offlineRoutingRepository = com.example.nagivator.data.repository.OfflineRoutingRepository.getInstance(application)
    private val trafficRepository = com.example.nagivator.data.repository.TrafficRepository()
    private val routeWeatherRepository = com.example.nagivator.data.repository.RouteWeatherRepository()
    private val fuelPriceRepository = com.example.nagivator.data.repository.FuelPriceRepository()
    private val poiDetailsRepository = com.example.nagivator.data.repository.PoiDetailsRepository()
    private val corridorPoiRepository = com.example.nagivator.data.repository.RouteCorridorPoiRepository()
    private var poiDetailsJob: Job? = null
    private var nearbyCategoryJob: Job? = null
    private var corridorSearchJob: Job? = null
    private var routeWeatherJob: Job? = null
    private val voiceGuidance = CarVoiceGuidance.getInstance(application)
    private val touristGuideController = com.example.nagivator.domain.TouristGuideController.getInstance(application)
    private var phoneTrafficJob: Job? = null
    private val announcedPhoneTrafficIds = mutableSetOf<String>()
    private val reroutedPhoneClosureLocations = mutableListOf<LocationPoint>()
    private val announcedPhoneHazardIds = mutableSetOf<String>()
    private var lastPhoneHazardAnnouncementMs: Long = 0L
    private var dismissedPhoneJamKey: String? = null

    private fun checkNavigationProgress(currentLoc: LocationPoint) {
        val state = _uiState.value
        if (!state.isNavigating || state.activeRoute == null) return

        val route = state.activeRoute
        val steps = route.steps
        val currentIndex = state.currentRouteStepIndex

        // Opt-in on-device speed learning during smartphone CAR navigation (when AA isn't active)
        if (state.travelMode == TravelMode.CAR && !NavigationStateHolder.isCarNavigationActive) {
            val activeStep = steps.getOrNull(currentIndex)
            if (activeStep != null && currentLoc.speedMps > 0f) {
                speedProfileRepository.recordLiveSpeedSample(activeStep, currentLoc.speedMps)
            }
            if (userSettingsRepository.settings.value.warnRoadHazards) {
                checkPhoneUpcomingHazards(currentLoc, route)
            }
        }

        if (state.travelMode == TravelMode.CAR &&
            userSettingsRepository.settings.value.learnPreferredRoutes &&
            !NavigationStateHolder.isCarNavigationActive
        ) {
            phoneDeviationTracker.recordLocation(currentLoc)
            val destLoc = steps.lastOrNull()?.maneuverLocation ?: route.geometryPoints.lastOrNull()
            if (destLoc != null) {
                val destDist = CarNavigationHelper.haversineMeters(
                    currentLoc.latitude, currentLoc.longitude,
                    destLoc.latitude, destLoc.longitude
                )
                if (destDist < 40.0) {
                    phoneDeviationTracker.evaluateAtArrival()?.let { outcome ->
                        phoneDeviationTracker.reset()
                        viewModelScope.launch {
                            runCatching { learnedRouteRepository.recordTripOutcome(outcome) }
                        }
                    }
                }
            }
        }

        // 1. Fast Off-Route Detection (shared OffRouteDetector) & Trailing Polyline Trimming
        if (route.geometryPoints.isNotEmpty()) {
            val eval = phoneOffRouteDetector.evaluate(currentLoc, route.geometryPoints, state.travelMode)
            if (eval.shouldReroute && !isRecalculatingOffRoute) {
                recalculateRouteOffRoute(currentLoc, route)
                return
            } else if (!eval.isOffRoute) {
                val closestIdx = eval.closestSegmentIndex
                if (closestIdx > 0 && closestIdx < route.geometryPoints.size - 1) {
                    val trimmedPoints = route.geometryPoints.subList(closestIdx, route.geometryPoints.size)
                    if (trimmedPoints.size >= 2 && trimmedPoints.size != route.geometryPoints.size) {
                        _uiState.update {
                            it.copy(
                                activeRoute = route.copy(geometryPoints = trimmedPoints)
                            )
                        }
                    }
                }
            }
        }

        // 2. Scan ahead for maneuver step progression (handles step completion and rejoining route ahead)
        if (steps.isNotEmpty() && currentIndex < steps.size) {
            val results = FloatArray(1)
            for (i in currentIndex until steps.size) {
                val maneuverLoc = steps[i].maneuverLocation ?: continue
                Location.distanceBetween(
                    currentLoc.latitude, currentLoc.longitude,
                    maneuverLoc.latitude, maneuverLoc.longitude,
                    results
                )
                if (results[0] < 35f) {
                    val nextIdx = (i + 1).coerceAtMost(steps.size - 1)
                    if (nextIdx != currentIndex) {
                        _uiState.update { it.copy(currentRouteStepIndex = nextIdx) }
                    }
                    break
                }
            }

            // 3. Smartphone Turn-by-Turn Voice Guidance (skipped if Android Auto is already speaking)
            val activeStepIdx = _uiState.value.currentRouteStepIndex.coerceIn(0, steps.size - 1)
            val activeStep = steps[activeStepIdx]
            val maneuverLoc = activeStep.maneuverLocation
            if (maneuverLoc != null && !NavigationStateHolder.isCarNavigationActive) {
                val distRes = FloatArray(1)
                Location.distanceBetween(
                    currentLoc.latitude, currentLoc.longitude,
                    maneuverLoc.latitude, maneuverLoc.longitude,
                    distRes
                )
                val prompt = phoneGuidanceEngine.evaluate(
                    stepIndex = activeStepIdx,
                    currentStep = activeStep,
                    nextStep = steps.getOrNull(activeStepIdx + 1),
                    distanceToManeuverMeters = distRes[0],
                    speedMps = currentLoc.speedMps,
                    travelMode = state.travelMode,
                    roadSignals = NavigationStateHolder.roadSignals.value
                )
                if (!prompt.isNullOrBlank()) {
                    voiceGuidance.setMuted(_uiState.value.isMuted)
                    voiceGuidance.speak(prompt)
                }
                if (state.travelMode == TravelMode.CAR) {
                    touristGuideController.onNavigationTick(
                        route = route,
                        currentLocation = currentLoc,
                        distanceToNextManeuverMeters = distRes[0],
                        travelMode = state.travelMode
                    )
                }
            }
        }
    }

    private fun minDistanceAndIndex(loc: LocationPoint, points: List<LocationPoint>): Pair<Float, Int> {
        var min = Float.MAX_VALUE
        var minIdx = 0
        val res = FloatArray(1)
        for (i in points.indices) {
            val p = points[i]
            Location.distanceBetween(loc.latitude, loc.longitude, p.latitude, p.longitude, res)
            if (res[0] < min) {
                min = res[0]
                minIdx = i
            }
        }
        return Pair(min, minIdx)
    }

    private fun recalculateRouteOffRoute(currentLoc: LocationPoint, currentRoute: RouteResult) {
        if (currentRoute.waypoints.isEmpty()) return
        isRecalculatingOffRoute = true
        phoneOffRouteDetector.markRecalculateStarted()
        _uiState.update { it.copy(isCalculatingRoute = true) }

        viewModelScope.launch {
            try {
                // Keep the final destination and still-ahead real intermediates; drop synthetic bypasses
                val updatedWaypoints = CarNavigationHelper.pruneRemainingWaypoints(currentLoc, currentRoute)

                val mode = _uiState.value.travelMode
                val footPref = userSettingsRepository.settings.value.footSpeed
                val carPref = userSettingsRepository.settings.value.carSpeed

                val result = routingRepository.getRoute(updatedWaypoints, mode, footPref, carPref)
                result.onSuccess { newRoute ->
                    _uiState.update {
                        it.copy(
                            activeRoute = newRoute,
                            currentRouteStepIndex = 0
                        )
                    }
                }
            } catch (_: Exception) {
            } finally {
                isRecalculatingOffRoute = false
                _uiState.update { it.copy(isCalculatingRoute = false) }
            }
        }
    }

    fun centerOnCurrentLocation() {
        startLocationUpdates()
        _uiState.update { it.copy(centerOnLocationTrigger = System.currentTimeMillis()) }
    }

    fun selectPoi(poi: PoiEntity?, preloadedDetails: PoiRichDetails? = null) {
        poiDetailsJob?.cancel()
        val hasPreloaded = preloadedDetails != null && preloadedDetails.hasAnyInfo()
        _uiState.update {
            it.copy(
                selectedPoi = poi,
                selectedPoiDetails = if (hasPreloaded) preloadedDetails else null,
                isLoadingPoiDetails = poi != null && !hasPreloaded && !userSettingsRepository.settings.value.offlineModeEnabled,
                activeRoute = null,
                isNavigating = false,
                newPoiCandidate = null
            )
        }
        if (poi != null && !hasPreloaded && !userSettingsRepository.settings.value.offlineModeEnabled) {
            poiDetailsJob = viewModelScope.launch {
                val details = poiDetailsRepository.fetchDetails(
                    latitude = poi.latitude,
                    longitude = poi.longitude,
                    targetName = poi.displayTitle
                )
                if (_uiState.value.selectedPoi?.latitude == poi.latitude &&
                    _uiState.value.selectedPoi?.longitude == poi.longitude
                ) {
                    _uiState.update {
                        it.copy(
                            selectedPoiDetails = details,
                            isLoadingPoiDetails = false
                        )
                    }
                }
            }
        }
    }

    fun searchNearbyCategory(category: PoiSearchCategory, centerLat: Double?, centerLon: Double?) {
        if (_uiState.value.activeNearbyCategory == category) {
            clearNearbyCategorySearch()
            return
        }
        val loc = _uiState.value.currentLocation ?: NavigationStateHolder.currentLocation.value
        val lat = centerLat ?: loc?.latitude
        val lon = centerLon ?: loc?.longitude
        if (lat == null || lon == null) {
            _uiState.update {
                it.copy(
                    activeNearbyCategory = category,
                    nearbyCategoryResults = emptyList(),
                    isLoadingNearbyCategory = false,
                    nearbyCategoryError = "Warte auf Standort oder Kartenposition…"
                )
            }
            return
        }
        nearbyCategoryJob?.cancel()
        nearbyCategoryJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    activeNearbyCategory = category,
                    nearbyCategoryResults = emptyList(),
                    isLoadingNearbyCategory = true,
                    nearbyCategoryError = null
                )
            }
            val res = corridorPoiRepository.searchCategoryNearby(
                centerLat = lat,
                centerLon = lon,
                category = category,
                userSettings = userSettingsRepository.settings.value,
                fuelPriceRepository = fuelPriceRepository
            )
            res.onSuccess { list ->
                _uiState.update {
                    it.copy(
                        nearbyCategoryResults = list,
                        isLoadingNearbyCategory = false,
                        nearbyCategoryError = if (list.isEmpty()) "Keine Orte in der Nähe gefunden." else null
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoadingNearbyCategory = false,
                        nearbyCategoryError = err.localizedMessage ?: "Suche fehlgeschlagen."
                    )
                }
            }
        }
    }

    fun clearNearbyCategorySearch() {
        nearbyCategoryJob?.cancel()
        _uiState.update {
            it.copy(
                activeNearbyCategory = null,
                nearbyCategoryResults = emptyList(),
                isLoadingNearbyCategory = false,
                nearbyCategoryError = null
            )
        }
    }

    fun searchCorridorCategory(category: PoiSearchCategory) {
        val route = _uiState.value.activeRoute ?: return
        corridorSearchJob?.cancel()
        corridorSearchJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    selectedCorridorCategory = category,
                    corridorResults = emptyList(),
                    isLoadingCorridor = true,
                    corridorError = null
                )
            }
            val res = corridorPoiRepository.searchCategoryAlongRoute(
                route = route,
                currentLocation = _uiState.value.currentLocation ?: NavigationStateHolder.currentLocation.value,
                category = category,
                userSettings = userSettingsRepository.settings.value,
                fuelPriceRepository = fuelPriceRepository
            )
            res.onSuccess { list ->
                _uiState.update {
                    it.copy(
                        corridorResults = list,
                        isLoadingCorridor = false,
                        corridorError = null
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoadingCorridor = false,
                        corridorError = err.localizedMessage ?: "Suche fehlgeschlagen."
                    )
                }
            }
        }
    }

    fun searchCorridorFreeText(query: String) {
        val route = _uiState.value.activeRoute ?: return
        val cleaned = query.trim()
        if (cleaned.isEmpty()) return
        corridorSearchJob?.cancel()
        corridorSearchJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    selectedCorridorCategory = null,
                    corridorResults = emptyList(),
                    isLoadingCorridor = true,
                    corridorError = null
                )
            }
            val res = corridorPoiRepository.searchFreeTextAlongRoute(
                route = route,
                currentLocation = _uiState.value.currentLocation ?: NavigationStateHolder.currentLocation.value,
                query = cleaned,
                routingRepository = routingRepository
            )
            res.onSuccess { list ->
                _uiState.update {
                    it.copy(
                        corridorResults = list,
                        isLoadingCorridor = false,
                        corridorError = null
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isLoadingCorridor = false,
                        corridorError = err.localizedMessage ?: "Suche fehlgeschlagen."
                    )
                }
            }
        }
    }

    fun insertWaypointAlongRoute(poi: CorridorPoiResult) {
        val activeRoute = _uiState.value.activeRoute ?: return
        val currentLoc = _uiState.value.currentLocation
            ?: NavigationStateHolder.currentLocation.value
            ?: activeRoute.geometryPoints.firstOrNull()
            ?: return
        val remaining = CarNavigationHelper.pruneRemainingWaypoints(currentLoc, activeRoute)
        val stopPoint = LocationPoint(
            latitude = poi.latitude,
            longitude = poi.longitude,
            name = poi.name,
            address = poi.subtitle
        )
        val updatedWaypoints = if (remaining.size >= 2) {
            listOf(remaining.first(), stopPoint) + remaining.drop(1)
        } else {
            listOf(currentLoc, stopPoint)
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isCalculatingRoute = true) }
            val carPref = userSettingsRepository.settings.value.carSpeed
            val footPref = userSettingsRepository.settings.value.footSpeed
            val result = routingRepository.getRoute(
                waypoints = updatedWaypoints,
                mode = activeRoute.mode,
                footSpeedPref = footPref,
                carSpeedPref = carPref
            )
            result.onSuccess { newRoute ->
                NavigationStateHolder.updateRoute(newRoute)
                phoneGuidanceEngine.reset()
                _uiState.update {
                    it.copy(
                        activeRoute = newRoute,
                        currentRouteStepIndex = 0,
                        isCalculatingRoute = false
                    )
                }
                if (!NavigationStateHolder.isCarNavigationActive) {
                    voiceGuidance.setMuted(_uiState.value.isMuted)
                    voiceGuidance.speak("Zwischenstopp ${poi.name} hinzugefügt.")
                }
            }.onFailure {
                _uiState.update { it.copy(isCalculatingRoute = false) }
            }
        }
    }

    fun enterRoutePlanningMode() {
        val currentLoc = _uiState.value.currentLocation
            ?: LocationPoint(latitude = 52.5200, longitude = 13.4050, name = "Start")
        
        val initialWaypoints = mutableListOf(currentLoc)
        
        _uiState.value.selectedPoi?.let { poi ->
            initialWaypoints.add(LocationPoint(poi.latitude, poi.longitude, poi.displayTitle))
        }

        _uiState.update { 
            it.copy(
                isRoutePlanningMode = true,
                isRoutePlannerMinimized = false,
                plannedWaypoints = initialWaypoints,
                loadedSavedRoute = null,
                selectedPoi = null
            )
        }
        
        if (initialWaypoints.size >= 2) {
            calculatePlannedRoute()
        }
    }

    fun toggleRoutePlannerMinimized() {
        _uiState.update { it.copy(isRoutePlannerMinimized = !it.isRoutePlannerMinimized) }
    }

    fun exitRoutePlanningMode() {
        routeWeatherJob?.cancel()
        _uiState.update {
            it.copy(
                isRoutePlanningMode = false,
                isRoutePlannerMinimized = false,
                plannedWaypoints = emptyList(),
                loadedSavedRoute = null,
                activeRoute = null,
                routeWeather = null,
                isLoadingRouteWeather = false,
                isNavigating = false
            )
        }
    }

    fun addWaypoint(point: LocationPoint) {
        val currentWaypoints = _uiState.value.plannedWaypoints.toMutableList()
        if (currentWaypoints.size >= 2) {
            // Insert intermediate waypoint before the final destination
            currentWaypoints.add(currentWaypoints.size - 1, point)
        } else {
            currentWaypoints.add(point)
        }
        _uiState.update { it.copy(plannedWaypoints = currentWaypoints) }
        calculatePlannedRoute()
    }

    fun moveWaypoint(fromIndex: Int, toIndex: Int) {
        val currentWaypoints = _uiState.value.plannedWaypoints.toMutableList()
        if (fromIndex in currentWaypoints.indices && toIndex in currentWaypoints.indices && fromIndex != toIndex) {
            val item = currentWaypoints.removeAt(fromIndex)
            currentWaypoints.add(toIndex, item)
            _uiState.update { it.copy(plannedWaypoints = currentWaypoints) }
            calculatePlannedRoute()
        }
    }

    fun removeWaypoint(index: Int) {
        val currentWaypoints = _uiState.value.plannedWaypoints.toMutableList()
        if (index in currentWaypoints.indices) {
            currentWaypoints.removeAt(index)
            _uiState.update { it.copy(plannedWaypoints = currentWaypoints) }
            if (currentWaypoints.size >= 2) {
                calculatePlannedRoute()
            } else {
                _uiState.update { it.copy(activeRoute = null) }
            }
        }
    }

    private fun calculatePlannedRoute() {
        val waypoints = _uiState.value.plannedWaypoints
        if (waypoints.size < 2) return

        viewModelScope.launch {
            _uiState.update { it.copy(isCalculatingRoute = true, routeError = null) }
            val mode = _uiState.value.travelMode
            val footPref = userSettingsRepository.settings.value.footSpeed
            val carPref = userSettingsRepository.settings.value.carSpeed
            val avoidance = _uiState.value.routeAvoidance
            val timePlan = _uiState.value.routeTimePlan
            val result = routingRepository.getRoute(
                waypoints = waypoints,
                mode = mode,
                footSpeedPref = footPref,
                carSpeedPref = carPref,
                avoidance = avoidance,
                timePlan = timePlan
            )
            result.onSuccess { route ->
                val checkedRoute = if (mode == TravelMode.CAR) {
                    resolvePreRouteClosures(listOf(route), waypoints, carPref).firstOrNull() ?: route
                } else {
                    NavigationStateHolder.updateTrafficIncidents(emptyList())
                    route
                }
                val loadedRoute = _uiState.value.loadedSavedRoute
                var updatedLoadedRoute: SavedRouteEntity? = loadedRoute
                if (loadedRoute != null) {
                    val waypointsJson = Json.encodeToString(checkedRoute.waypoints)
                    val updated = loadedRoute.copy(
                        travelMode = checkedRoute.mode.name,
                        distanceMeters = checkedRoute.totalDistanceMeters,
                        durationSeconds = checkedRoute.totalDurationSeconds,
                        waypointsJson = waypointsJson
                    )
                    poiRepository.saveRoute(updated)
                    updatedLoadedRoute = updated
                }

                _uiState.update {
                    it.copy(
                        activeRoute = checkedRoute,
                        loadedSavedRoute = updatedLoadedRoute,
                        isCalculatingRoute = false
                    )
                }
                refreshRouteWeatherForRoute(checkedRoute)
            }.onFailure { error ->
                _uiState.update {
                    it.copy(
                        isCalculatingRoute = false,
                        routeError = error.localizedMessage ?: "Routenberechnung fehlgeschlagen"
                    )
                }
            }
        }
    }

    fun setTravelMode(mode: TravelMode) {
        _uiState.update { it.copy(travelMode = mode) }
        val state = _uiState.value
        if (state.isRoutePlanningMode && state.plannedWaypoints.size >= 2) {
            calculatePlannedRoute()
        } else if (state.selectedPoi != null) {
            calculateRouteTo(state.selectedPoi, mode)
        } else if (state.activeRoute != null && state.activeRoute.waypoints.size >= 2) {
            val start = state.currentLocation ?: state.activeRoute.waypoints.first()
            val dest = state.activeRoute.waypoints.last()
            calculateRoute(start, dest, mode)
        }
    }

    fun startRouteToPoi(poi: PoiEntity, mode: TravelMode) {
        _uiState.update { it.copy(travelMode = mode) }
        calculateRouteTo(poi, mode)
    }

    fun calculateRouteTo(poi: PoiEntity, mode: TravelMode = _uiState.value.travelMode) {
        val currentLoc = _uiState.value.currentLocation
            ?: LocationPoint(latitude = 52.5200, longitude = 13.4050, name = "Start")
        val dest = LocationPoint(
            latitude = poi.latitude,
            longitude = poi.longitude,
            name = poi.displayTitle
        )
        calculateRoute(currentLoc, dest, mode)
    }

    fun calculateRoute(start: LocationPoint, destination: LocationPoint, mode: TravelMode = _uiState.value.travelMode) {
        viewModelScope.launch {
            _uiState.update { it.copy(isCalculatingRoute = true, routeError = null, travelMode = mode) }
            val footPref = userSettingsRepository.settings.value.footSpeed
            val carPref = userSettingsRepository.settings.value.carSpeed
            val learnedPref = if (mode == TravelMode.CAR && userSettingsRepository.settings.value.learnPreferredRoutes) {
                learnedRouteRepository.findActivePreference(start, destination, TravelMode.CAR)
            } else null
            val avoidance = _uiState.value.routeAvoidance
            val timePlan = _uiState.value.routeTimePlan
            val result = routingRepository.getRouteAlternatives(
                waypoints = listOf(start, destination),
                mode = mode,
                footSpeedPref = footPref,
                carSpeedPref = carPref,
                learnedPreference = learnedPref,
                avoidance = avoidance,
                timePlan = timePlan
            )
            result.onSuccess { routes ->
                val rawPrimary = routes.firstOrNull()
                val checkedRoutes = if (rawPrimary != null && mode == TravelMode.CAR) {
                    resolvePreRouteClosures(
                        routes = routes,
                        waypoints = listOf(start, destination),
                        carSpeedPref = carPref
                    )
                } else {
                    NavigationStateHolder.updateTrafficIncidents(emptyList())
                    routes
                }
                val primary = checkedRoutes.firstOrNull()
                _uiState.update {
                    it.copy(
                        activeRoute = primary,
                        alternativeRoutes = checkedRoutes,
                        isCalculatingRoute = false
                    )
                }
                refreshRouteWeatherForRoute(primary)
            }.onFailure { error ->
                routeWeatherJob?.cancel()
                _uiState.update {
                    it.copy(
                        isCalculatingRoute = false,
                        alternativeRoutes = emptyList(),
                        routeWeather = null,
                        isLoadingRouteWeather = false,
                        routeError = error.localizedMessage ?: "Routenberechnung fehlgeschlagen"
                    )
                }
            }
        }
    }

    fun selectAlternativeRoute(route: RouteResult) {
        _uiState.update { it.copy(activeRoute = route) }
        refreshRouteWeatherForRoute(route)
    }

    fun setRouteAvoidance(options: RouteAvoidanceOptions) {
        _uiState.update { it.copy(routeAvoidance = options) }
        recalculateCurrentPreviewRoute()
    }

    fun toggleAvoidMotorways() {
        val current = _uiState.value.routeAvoidance
        setRouteAvoidance(current.copy(avoidMotorways = !current.avoidMotorways))
    }

    fun toggleAvoidTolls() {
        val current = _uiState.value.routeAvoidance
        setRouteAvoidance(current.copy(avoidTolls = !current.avoidTolls))
    }

    fun toggleAvoidFerries() {
        val current = _uiState.value.routeAvoidance
        setRouteAvoidance(current.copy(avoidFerries = !current.avoidFerries))
    }

    fun setRouteTimePlan(plan: RouteTimePlan) {
        _uiState.update { it.copy(routeTimePlan = plan) }
        recalculateCurrentPreviewRoute()
    }

    private fun recalculateCurrentPreviewRoute() {
        val state = _uiState.value
        if (state.isNavigating) return
        if (state.isRoutePlanningMode && state.plannedWaypoints.size >= 2) {
            calculatePlannedRoute()
        } else if (state.activeRoute != null && state.activeRoute.waypoints.size >= 2) {
            calculateRoute(
                start = state.activeRoute.waypoints.first(),
                destination = state.activeRoute.waypoints.last(),
                mode = state.travelMode
            )
        } else if (state.selectedPoi != null) {
            calculateRouteTo(state.selectedPoi, state.travelMode)
        }
    }

    fun handleExternalNavigationIntent(intent: Intent) {
        val raw = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            else -> intent.dataString
        }?.trim().orEmpty()
        if (raw.isEmpty()) return

        viewModelScope.launch {
            val parsed = ExternalLinkParser.resolveAndParse(raw) ?: run {
                _uiState.update {
                    it.copy(
                        routeError = if (UserSettingsRepository.isOfflineModeEnabled) {
                            "Kurzlink kann im Offline-Modus nicht aufgelöst werden"
                        } else {
                            "Link konnte nicht als Ziel erkannt werden"
                        }
                    )
                }
                return@launch
            }
            when (parsed) {
                is ParsedNavigationLink.Coordinates -> {
                    val label = parsed.label?.takeIf { it.isNotBlank() } ?: "Geteilter Standort"
                    val dest = LocationPoint(
                        latitude = parsed.latitude,
                        longitude = parsed.longitude,
                        name = label
                    )
                    val poi = PoiEntity(
                        title = label,
                        description = "Über Link geöffnet",
                        latitude = dest.latitude,
                        longitude = dest.longitude
                    )
                    _uiState.update {
                        it.copy(
                            selectedPoi = poi,
                            isRoutePlanningMode = false,
                            travelMode = TravelMode.CAR,
                            routeError = null
                        )
                    }
                    navigateToPoint(dest, TravelMode.CAR)
                }
                is ParsedNavigationLink.SearchQuery -> {
                    if (UserSettingsRepository.isOfflineModeEnabled) {
                        search(parsed.query, immediate = true)
                        return@launch
                    }
                    val loc = _uiState.value.currentLocation ?: NavigationStateHolder.currentLocation.value
                    val firstHit = routingRepository.searchPlaces(
                        query = parsed.query,
                        biasLat = loc?.latitude,
                        biasLon = loc?.longitude,
                        limit = 5
                    ).getOrNull()?.firstOrNull()
                    if (firstHit != null) {
                        val poi = PoiEntity(
                            title = firstHit.name.ifBlank { parsed.query },
                            description = firstHit.address,
                            latitude = firstHit.latitude,
                            longitude = firstHit.longitude
                        )
                        _uiState.update {
                            it.copy(
                                selectedPoi = poi,
                                isRoutePlanningMode = false,
                                travelMode = TravelMode.CAR,
                                routeError = null
                            )
                        }
                        navigateToPoint(firstHit, TravelMode.CAR)
                    } else {
                        _uiState.update {
                            it.copy(routeError = "Kein Ziel für \"${parsed.query}\" gefunden")
                        }
                    }
                }
            }
        }
    }

    private fun refreshRouteWeatherForRoute(route: RouteResult?) {
        routeWeatherJob?.cancel()
        if (route == null ||
            UserSettingsRepository.isOfflineModeEnabled ||
            !com.example.nagivator.domain.RouteWeatherSampler.shouldFetchWeather(route)
        ) {
            _uiState.update { it.copy(routeWeather = null, isLoadingRouteWeather = false) }
            return
        }

        val departureMs = _uiState.value.routeTimePlan.resolveDepartureMillis(route.totalDurationSeconds)
        routeWeatherJob = viewModelScope.launch {
            _uiState.update { it.copy(routeWeather = null, isLoadingRouteWeather = true) }
            val forecast = routeWeatherRepository.fetchRouteWeather(route, departureMs).getOrNull()
            _uiState.update { it.copy(routeWeather = forecast, isLoadingRouteWeather = false) }
        }
    }

    fun loadNearbyFuelStations(forceRefresh: Boolean = false) {
        val settings = userSettingsRepository.settings.value
        val fuelType = settings.fuelType
        val apiKey = settings.tankerkoenigApiKey
        val loc = _uiState.value.currentLocation ?: NavigationStateHolder.currentLocation.value

        if (settings.offlineModeEnabled) {
            _uiState.update { it.copy(fuelStations = emptyList(), isLoadingFuelStations = false, fuelStationsError = "Im Offline-Modus nicht verfügbar.") }
            return
        }
        if (apiKey.isBlank() || fuelType == null) {
            _uiState.update { it.copy(fuelStations = emptyList(), isLoadingFuelStations = false, fuelStationsError = "Bitte im Profil API-Key & Kraftstoffsorte festlegen.") }
            return
        }
        if (loc == null) {
            _uiState.update { it.copy(fuelStations = emptyList(), isLoadingFuelStations = false, fuelStationsError = "Warte auf GPS-Position…") }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingFuelStations = true, fuelStationsError = null) }
            val activeRoute = _uiState.value.activeRoute
            val useRouteCorridor = activeRoute != null && activeRoute.geometryPoints.size >= 2
            val result = if (useRouteCorridor && activeRoute != null) {
                fuelPriceRepository.fetchStationsAlongRoute(
                    route = activeRoute,
                    fuelType = fuelType,
                    apiKey = apiKey,
                    forceRefresh = forceRefresh
                )
            } else {
                fuelPriceRepository.fetchNearbyStations(
                    latitude = loc.latitude,
                    longitude = loc.longitude,
                    radiusKm = settings.fuelSearchRadiusKm,
                    fuelType = fuelType,
                    apiKey = apiKey,
                    forceRefresh = forceRefresh
                )
            }
            result.onSuccess { list ->
                _uiState.update {
                    it.copy(
                        fuelStations = list.take(12),
                        isLoadingFuelStations = false,
                        fuelStationsError = if (list.isEmpty()) {
                            if (useRouteCorridor) {
                                "Keine geöffneten ${fuelType.label}-Tankstellen entlang der Route."
                            } else {
                                "Keine geöffneten ${fuelType.label}-Tankstellen im Umkreis von ${settings.fuelSearchRadiusKm} km."
                            }
                        } else null
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        fuelStations = emptyList(),
                        isLoadingFuelStations = false,
                        fuelStationsError = err.localizedMessage ?: "Tankpreise konnten nicht geladen werden."
                    )
                }
            }
        }
    }

    fun navigateToFuelStation(station: com.example.nagivator.data.repository.FuelStation, asWaypoint: Boolean) {
        val startLoc = _uiState.value.currentLocation ?: NavigationStateHolder.currentLocation.value ?: return
        val stationPoint = LocationPoint(
            latitude = station.latitude,
            longitude = station.longitude,
            name = "${station.displayTitle} (${com.example.nagivator.data.repository.FuelPriceRepository.formatGermanFuelPrice(station.priceEur)})",
            address = station.formattedAddress
        )
        val activeRoute = _uiState.value.activeRoute
        if (asWaypoint && activeRoute != null && activeRoute.waypoints.size >= 2) {
            val updatedWaypoints = listOf(startLoc, stationPoint, activeRoute.waypoints.last())
            viewModelScope.launch {
                val carPref = userSettingsRepository.settings.value.carSpeed
                val res = routingRepository.getRoute(updatedWaypoints, TravelMode.CAR, carSpeedPref = carPref)
                res.onSuccess { newRoute ->
                    if (_uiState.value.isNavigating) {
                        NavigationStateHolder.startNavigation(newRoute)
                    }
                    _uiState.update { it.copy(activeRoute = newRoute, travelMode = TravelMode.CAR) }
                    refreshRouteWeatherForRoute(newRoute)
                }
            }
        } else {
            calculateRoute(startLoc, stationPoint, TravelMode.CAR)
        }
    }

    private var searchJob: Job? = null

    fun search(query: String, immediate: Boolean = false) {
        searchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.isEmpty() || trimmed.length < 3) {
            _uiState.update { it.copy(searchResults = emptyList(), isSearching = false, hasSearched = false) }
            return
        }

        searchJob = viewModelScope.launch {
            _uiState.update { it.copy(isSearching = true, hasSearched = false) }
            if (!immediate) {
                delay(350)
            }
            val loc = _uiState.value.currentLocation ?: NavigationStateHolder.currentLocation.value
            val result = routingRepository.searchPlaces(
                query = trimmed,
                biasLat = loc?.latitude,
                biasLon = loc?.longitude
            )
            val onlinePlaces = result.getOrNull().orEmpty()
            if (onlinePlaces.isNotEmpty()) {
                _uiState.update { it.copy(searchResults = onlinePlaces, isSearching = false, hasSearched = true) }
                return@launch
            }

            // Local fallback: match local POIs/favorites, recent trip destinations & offline search index
            val localPoiMatches = pois.value
                .filter {
                    it.displayTitle.contains(trimmed, ignoreCase = true) ||
                        it.description.contains(trimmed, ignoreCase = true)
                }
                .map {
                    LocationPoint(
                        latitude = it.latitude,
                        longitude = it.longitude,
                        name = it.displayTitle,
                        address = "Offline-Favorit • ${it.description}".trimEnd(' ', '•')
                    )
                }
            val localTripMatches = tripHistoryRepository.recentTripsOnce(50)
                .filter { it.destinationName.contains(trimmed, ignoreCase = true) }
                .distinctBy { it.destinationName.lowercase() }
                .map {
                    LocationPoint(
                        latitude = it.destinationLatitude,
                        longitude = it.destinationLongitude,
                        name = it.destinationName,
                        address = "Offline-Verlauf"
                    )
                }
            val offlineIndexMatches = runCatching {
                offlineSearchIndexRepository.searchOffline(
                    query = trimmed,
                    biasLat = loc?.latitude,
                    biasLon = loc?.longitude,
                    limit = 8
                )
            }.getOrDefault(emptyList())
            val combined = (localPoiMatches + localTripMatches + offlineIndexMatches)
                .distinctBy { "${it.name.lowercase()}|${it.address.lowercase()}" }
                .take(8)
            _uiState.update {
                it.copy(
                    searchResults = combined,
                    isSearching = false,
                    hasSearched = true,
                    routeError = if (combined.isEmpty() && result.isFailure) {
                        if (UserSettingsRepository.isOfflineModeEnabled) {
                            "Offline-Modus – keine lokalen Treffer für \"$trimmed\""
                        } else {
                            "Kein Internet – keine lokalen Treffer für \"$trimmed\""
                        }
                    } else null
                )
            }
        }
    }

    fun onMapSingleTap(lat: Double, lon: Double) {
        viewModelScope.launch {
            val result = routingRepository.reverseGeocode(lat, lon)
            result.onSuccess { location ->
                val tempPoi = PoiEntity(
                    title = location.name,
                    description = location.address,
                    latitude = location.latitude,
                    longitude = location.longitude
                )
                _uiState.update {
                    it.copy(
                        selectedPoi = tempPoi,
                        activeRoute = null,
                        isNavigating = false
                    )
                }
            }
        }
    }

    fun onMapLongClick(lat: Double, lon: Double) {
        val point = LocationPoint(
            latitude = lat,
            longitude = lon,
            name = "Neuer Ort"
        )
        _uiState.update { it.copy(newPoiCandidate = point) }
    }

    fun dismissNewPoiCandidate() {
        _uiState.update { it.copy(newPoiCandidate = null) }
    }

    fun markCandidateAsRoadClosure(durationDays: Int = 14) {
        val candidate = _uiState.value.newPoiCandidate ?: return
        _uiState.update { it.copy(newPoiCandidate = null) }
        viewModelScope.launch {
            val geocodedName = if (!UserSettingsRepository.isOfflineModeEnabled) {
                withTimeoutOrNull(2_000L) {
                    routingRepository.reverseGeocode(candidate.latitude, candidate.longitude)
                        .getOrNull()?.name?.takeIf { it.isNotBlank() }
                }
            } else null
            val label = geocodedName ?: "Sperrung (%.4f, %.4f)".format(candidate.latitude, candidate.longitude)
            val closure = userClosureRepository.addClosure(
                label = label,
                latitude = candidate.latitude,
                longitude = candidate.longitude,
                durationDays = durationDays
            )
            val activeIncidents = userClosureRepository.getActiveClosuresOnce().map { it.toTrafficIncident() }
            NavigationStateHolder.updateTrafficIncidents(activeIncidents)

            // If a car route is currently active/previewed and hits this closure, re-route around it
            val state = _uiState.value
            val route = state.activeRoute
            if (route != null && route.mode == TravelMode.CAR &&
                CarNavigationHelper.distanceToPolyline(
                    LocationPoint(closure.latitude, closure.longitude),
                    route.geometryPoints
                ).first <= 220f
            ) {
                handlePhoneClosureReroute(closure.toTrafficIncident(), route)
            }
        }
    }

    fun reportRoadBlockedAhead(durationDays: Int = 14) {
        val state = _uiState.value
        val route = state.activeRoute ?: return
        val currentLoc = state.currentLocation ?: NavigationStateHolder.currentLocation.value ?: return
        viewModelScope.launch {
            val blockedPoint = CarNavigationHelper.pointAheadOnPolyline(
                currentLocation = currentLoc,
                polyline = route.geometryPoints,
                aheadMeters = 280.0
            )
            val currentStep = route.steps.getOrNull(state.currentRouteStepIndex)
            val roadLabel = currentStep?.roadRef?.ifBlank { currentStep.roadName }.orEmpty()
                .ifBlank { "Sperrung voraus" }
            val saved = userClosureRepository.addClosure(
                label = roadLabel,
                latitude = blockedPoint.latitude,
                longitude = blockedPoint.longitude,
                durationDays = durationDays
            )
            val closureIncident = saved.toTrafficIncident()
            announcedPhoneTrafficIds.add(closureIncident.id)
            NavigationStateHolder.updateTrafficIncidents(
                (NavigationStateHolder.activeTrafficIncidents.value + closureIncident).distinctBy { it.id }
            )
            handlePhoneClosureReroute(closureIncident, route)
        }
    }

    private suspend fun resolvePreRouteClosures(
        routes: List<RouteResult>,
        waypoints: List<LocationPoint>,
        carSpeedPref: com.example.nagivator.domain.model.SpeedPreference
    ): List<RouteResult> {
        val primary = routes.firstOrNull() ?: return routes
        val userClosures = userClosureRepository.getActiveClosuresOnce().map { it.toTrafficIncident() }
        val incidents = withTimeoutOrNull(3_500L) {
            runCatching { trafficRepository.fetchIncidentsOnRoute(primary, userClosures) }.getOrNull()
        } ?: emptyList()

        NavigationStateHolder.updateTrafficIncidents(incidents)
        val totalDelaySec = TrafficRepository.computeTotalRouteDelaySeconds(
            incidents = incidents,
            routeBaseDurationSeconds = primary.totalDurationSeconds
        )
        val primaryWithDelay = primary.copy(trafficDelaySeconds = totalDelaySec)
        val routesWithDelay = listOf(primaryWithDelay) + routes.drop(1)

        val blockingIncidents = incidents
            .filter { it.type == TrafficIncidentType.CLOSURE || it.isBlocked }
        val blockingPoints = blockingIncidents
            .flatMap { it.effectiveAvoidancePoints() }
            .distinctBy { "${it.latitude},${it.longitude}" }
        if (blockingPoints.isEmpty()) {
            // Check dynamic jam detour on route preview when jam delay >= 8 min
            if (totalDelaySec >= 480) {
                val jamPoints = incidents
                    .filter { (it.delaySeconds ?: 0) >= 180 }
                    .flatMap { it.effectiveAvoidancePoints() }
                    .distinctBy { "${it.latitude},${it.longitude}" }
                if (jamPoints.isNotEmpty()) {
                    val jamDetour = withTimeoutOrNull(7_000L) {
                        routingRepository.getAlternativeRouteAvoidingAll(
                            waypoints = waypoints,
                            blockedPoints = jamPoints,
                            mode = TravelMode.CAR,
                            carSpeedPref = carSpeedPref,
                            skipDirectAlternatives = true
                        ).getOrNull()
                    }
                    if (jamDetour != null &&
                        TrafficRepository.isPlausibleClosureDetour(jamDetour.totalDistanceMeters, primary.totalDistanceMeters, isUserReportedClosure = false)
                    ) {
                        val detourIncidents = withTimeoutOrNull(3_000L) {
                            runCatching { trafficRepository.fetchIncidentsOnRoute(jamDetour, userClosures) }.getOrNull()
                        } ?: emptyList()
                        val detourDelaySec = TrafficRepository.computeTotalRouteDelaySeconds(
                            incidents = detourIncidents,
                            routeBaseDurationSeconds = jamDetour.totalDurationSeconds
                        )
                        val detourWithDelay = jamDetour.copy(trafficDelaySeconds = detourDelaySec)
                        val savedSec = TrafficRepository.evaluateJamDetourSavingSeconds(
                            primaryWithDelay.effectiveDurationSeconds,
                            detourWithDelay.effectiveDurationSeconds
                        )
                        if (savedSec != null) {
                            return listOf(detourWithDelay) + routesWithDelay
                        }
                    }
                }
            }
            return routesWithDelay
        }

        val cleanAlternative = RoutingRepository.selectRouteAvoidingAllPoints(
            candidates = routesWithDelay,
            blockedPoints = blockingPoints,
            avoidanceRadiusMeters = 220f
        )
        if (cleanAlternative != null) {
            return listOf(cleanAlternative) + routesWithDelay.filter { it !== cleanAlternative }
        }

        val allowLocalBypass = blockingIncidents.any {
            it.source == "Eigene Sperrung" || it.source == "TomTom"
        }
        val detour = withTimeoutOrNull(8_000L) {
            routingRepository.getAlternativeRouteAvoidingAll(
                waypoints = waypoints,
                blockedPoints = blockingPoints,
                mode = TravelMode.CAR,
                carSpeedPref = carSpeedPref,
                skipDirectAlternatives = true
            ).getOrNull()
        }
        if (detour != null && TrafficRepository.isPlausibleClosureDetour(
                detour.totalDistanceMeters,
                primary.totalDistanceMeters,
                isUserReportedClosure = allowLocalBypass
            )
        ) {
            return listOf(detour) + routesWithDelay
        }
        return routesWithDelay
    }

    fun saveCandidateAsPoi(title: String, description: String = "", iconName: String = "place", isFavorite: Boolean = true) {
        val candidate = _uiState.value.newPoiCandidate ?: return
        val fallbackTitle = title.ifBlank {
            if (description.isNotBlank()) description
            else "Markierter Ort (%.3f, %.3f)".format(candidate.latitude, candidate.longitude)
        }
        viewModelScope.launch {
            val savedId = poiRepository.savePoi(
                PoiEntity(
                    title = fallbackTitle,
                    description = description,
                    latitude = candidate.latitude,
                    longitude = candidate.longitude,
                    iconName = iconName,
                    isFavorite = isFavorite
                )
            )
            _uiState.update { it.copy(newPoiCandidate = null) }
        }
    }

    fun savePoiAsFavorite(poi: PoiEntity, customTitle: String, description: String = "", iconName: String = "place") {
        val fallbackTitle = customTitle.ifBlank { poi.displayTitle }
        viewModelScope.launch {
            val updated = poi.copy(
                title = fallbackTitle,
                description = description,
                iconName = iconName,
                isFavorite = true
            )
            val savedId = poiRepository.savePoi(updated)
            val finalPoi = updated.copy(id = if (poi.id == 0L) savedId else poi.id)
            _uiState.update { state ->
                state.copy(selectedPoi = finalPoi)
            }
        }
    }

    fun updatePoi(poi: PoiEntity) {
        viewModelScope.launch {
            val savedId = poiRepository.savePoi(poi)
            val finalPoi = poi.copy(id = if (poi.id == 0L) savedId else poi.id)
            _uiState.update { state ->
                if (state.selectedPoi?.id == poi.id ||
                    (poi.id == 0L && state.selectedPoi?.latitude == poi.latitude && state.selectedPoi?.longitude == poi.longitude)) {
                    state.copy(selectedPoi = finalPoi)
                } else {
                    state
                }
            }
        }
    }

    fun toggleFavorite(poi: PoiEntity) {
        viewModelScope.launch {
            val isNowFavorite = !poi.isFavorite
            
            val savedPoiId = if (poi.id == 0L) {
                poiRepository.savePoi(poi.copy(isFavorite = isNowFavorite))
            } else {
                poiRepository.toggleFavorite(poi)
                poi.id
            }
            
            _uiState.update { state -> 
                if (state.selectedPoi?.id == poi.id || (poi.id == 0L && state.selectedPoi?.latitude == poi.latitude)) {
                    state.copy(selectedPoi = poi.copy(id = savedPoiId, isFavorite = isNowFavorite))
                } else {
                    state
                }
            }
        }
    }

    fun deletePoi(poi: PoiEntity) {
        viewModelScope.launch {
            if (poi.id > 0L) {
                poiRepository.deletePoi(poi)
            }
            _uiState.update {
                it.copy(
                    selectedPoi = null,
                    activeRoute = null,
                    isNavigating = false
                )
            }
        }
    }

    fun saveActiveRoute(title: String) {
        val activeRoute = _uiState.value.activeRoute ?: return
        viewModelScope.launch {
            val waypointsJson = Json.encodeToString(activeRoute.waypoints)
            val newId = poiRepository.saveRoute(
                SavedRouteEntity(
                    title = title.ifBlank { "Meine Route" },
                    travelMode = activeRoute.mode.name,
                    distanceMeters = activeRoute.totalDistanceMeters,
                    durationSeconds = activeRoute.totalDurationSeconds,
                    waypointsJson = waypointsJson
                )
            )
            _uiState.update { 
                it.copy(
                    loadedSavedRoute = SavedRouteEntity(
                        id = newId,
                        title = title.ifBlank { "Meine Route" },
                        travelMode = activeRoute.mode.name,
                        distanceMeters = activeRoute.totalDistanceMeters,
                        durationSeconds = activeRoute.totalDurationSeconds,
                        waypointsJson = waypointsJson
                    )
                ) 
            }
        }
    }

    fun loadSavedRouteEntity(routeEntity: SavedRouteEntity) {
        viewModelScope.launch {
            try {
                val waypoints = Json.decodeFromString<List<LocationPoint>>(routeEntity.waypointsJson)
                if (waypoints.size >= 2) {
                    val mode = TravelMode.valueOf(routeEntity.travelMode)
                    _uiState.update { 
                        it.copy(
                            isRoutePlanningMode = true,
                            isRoutePlannerMinimized = false,
                            plannedWaypoints = waypoints,
                            loadedSavedRoute = routeEntity,
                            travelMode = mode,
                            isCalculatingRoute = true,
                            routeError = null
                        ) 
                    }
                    val footPref = userSettingsRepository.settings.value.footSpeed
                    val carPref = userSettingsRepository.settings.value.carSpeed
                    val result = routingRepository.getRoute(waypoints, mode, footPref, carPref)
                    result.onSuccess { route ->
                        _uiState.update {
                            it.copy(
                                activeRoute = route,
                                isCalculatingRoute = false
                            )
                        }
                        refreshRouteWeatherForRoute(route)
                    }.onFailure { error ->
                        _uiState.update {
                            it.copy(
                                isCalculatingRoute = false,
                                routeError = error.localizedMessage ?: "Routenberechnung fehlgeschlagen"
                            )
                        }
                    }
                }
            } catch (_: Exception) { }
        }
    }

    fun deleteLoadedSavedRoute() {
        val loaded = _uiState.value.loadedSavedRoute ?: return
        viewModelScope.launch {
            poiRepository.deleteRoute(loaded)
            _uiState.update {
                it.copy(
                    loadedSavedRoute = null,
                    isRoutePlanningMode = false,
                    activeRoute = null,
                    plannedWaypoints = emptyList()
                )
            }
        }
    }

    fun startNavigation() {
        val state = _uiState.value
        val currentLoc = state.currentLocation
        val activeRoute = state.activeRoute

        if (currentLoc != null && activeRoute != null && activeRoute.waypoints.isNotEmpty()) {
            val startWaypoint = activeRoute.waypoints.first()
            val results = FloatArray(1)
            Location.distanceBetween(
                currentLoc.latitude, currentLoc.longitude,
                startWaypoint.latitude, startWaypoint.longitude,
                results
            )

            // If user moved more than 30 meters from original start point, update start point to live GPS
            if (results[0] > 30f && activeRoute.waypoints.size >= 2) {
                val updatedWaypoints = activeRoute.waypoints.toMutableList()
                updatedWaypoints[0] = currentLoc.copy(name = "Mein Standort")

                viewModelScope.launch {
                    val footPref = userSettingsRepository.settings.value.footSpeed
                    val carPref = userSettingsRepository.settings.value.carSpeed
                    val result = routingRepository.getRoute(updatedWaypoints, state.travelMode, footPref, carPref)
                    result.onSuccess { newRoute ->
                        val finalRoute = if (newRoute.isOfflineFallback && !activeRoute.isOfflineFallback) {
                            activeRoute
                        } else {
                            newRoute
                        }
                        NavigationStateHolder.startNavigation(finalRoute)
                        touristGuideController.resetForNewTrip()
                        if (!NavigationStateHolder.isCarNavigationActive) {
                            tripLogger.startTrip("PHONE", finalRoute.totalDistanceMeters, finalRoute.totalDurationSeconds, finalRoute.steps.size)
                            NavigationForegroundService.start(getApplication())
                        }
                        if (finalRoute.mode == TravelMode.CAR && userSettingsRepository.settings.value.learnPreferredRoutes) {
                            phoneDeviationTracker.startTrip(finalRoute)
                        } else {
                            phoneDeviationTracker.reset()
                        }
                        recordRouteToHistory(finalRoute)
                        _uiState.update {
                            it.copy(
                                activeRoute = finalRoute,
                                isNavigating = true,
                                isRoutePlanningMode = false,
                                currentRouteStepIndex = 0
                            )
                        }
                        startPhoneTrafficPolling()
                    }.onFailure {
                        NavigationStateHolder.startNavigation(activeRoute)
                        recordRouteToHistory(activeRoute)
                        _uiState.update {
                            it.copy(
                                isNavigating = true,
                                isRoutePlanningMode = false,
                                currentRouteStepIndex = 0
                            )
                        }
                        startPhoneTrafficPolling()
                    }
                }
                return
            }
        }

        activeRoute?.let {
            NavigationStateHolder.startNavigation(it)
            touristGuideController.resetForNewTrip()
            if (!NavigationStateHolder.isCarNavigationActive) {
                tripLogger.startTrip("PHONE", it.totalDistanceMeters, it.totalDurationSeconds, it.steps.size)
                NavigationForegroundService.start(getApplication())
            }
            recordRouteToHistory(it)
        }
        _uiState.update { 
            it.copy(
                isNavigating = true,
                isRoutePlanningMode = false,
                currentRouteStepIndex = 0
            ) 
        }
        startPhoneTrafficPolling()
    }

    private fun checkPhoneUpcomingHazards(currentLoc: LocationPoint, route: RouteResult) {
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastPhoneHazardAnnouncementMs < 25_000L) return
        val hazards = NavigationStateHolder.roadHazards.value
        if (hazards.isEmpty() || route.geometryPoints.size < 2) return
        for (haz in hazards) {
            if (haz.id in announcedPhoneHazardIds) continue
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
                    announcedPhoneHazardIds.add(haz.id)
                    lastPhoneHazardAnnouncementMs = nowMs
                    voiceGuidance.setMuted(_uiState.value.isMuted)
                    voiceGuidance.speak(haz.type.spokenWarning)
                    break
                }
            }
        }
    }

    fun acceptJamDetourProposal() {
        val proposal = NavigationStateHolder.pendingJamDetour.value ?: return
        NavigationStateHolder.clearJamDetourProposal()
        NavigationStateHolder.updateRoute(proposal.route)
        phoneGuidanceEngine.reset()
        _uiState.update {
            it.copy(
                activeRoute = proposal.route,
                currentRouteStepIndex = 0
            )
        }
    }

    fun dismissJamDetourProposal() {
        NavigationStateHolder.clearJamDetourProposal()
    }

    private fun startPhoneTrafficPolling() {
        phoneTrafficJob?.cancel()
        announcedPhoneTrafficIds.clear()
        reroutedPhoneClosureLocations.clear()
        announcedPhoneHazardIds.clear()
        dismissedPhoneJamKey = null
        phoneTrafficJob = viewModelScope.launch {
            while (true) {
                val state = _uiState.value
                val route = state.activeRoute
                if (!state.isNavigating || route == null) break
                // Only poll on phone when CAR mode and Android Auto isn't already polling
                if (route.mode == TravelMode.CAR && !NavigationStateHolder.isCarNavigationActive) {
                    val userClosures = userClosureRepository.getActiveClosuresOnce().map { it.toTrafficIncident() }
                    val incidents = runCatching {
                        trafficRepository.fetchIncidentsOnRoute(route, userClosures)
                    }.getOrNull()
                    if (incidents != null) {
                        NavigationStateHolder.updateTrafficIncidents(incidents)
                        val liveDelaySec = TrafficRepository.computeTotalRouteDelaySeconds(
                            incidents = incidents,
                            routeBaseDurationSeconds = route.totalDurationSeconds
                        )
                        val updatedRoute = route.copy(trafficDelaySeconds = liveDelaySec)
                        if (updatedRoute.trafficDelaySeconds != route.trafficDelaySeconds) {
                            NavigationStateHolder.updateRoute(updatedRoute)
                            _uiState.update { it.copy(activeRoute = updatedRoute) }
                        }
                        val firstClosure = incidents.firstOrNull { inc ->
                            val isBlocking = inc.type == com.example.nagivator.domain.model.TrafficIncidentType.CLOSURE || inc.isBlocked
                            if (!isBlocking || !announcedPhoneTrafficIds.add(inc.id)) return@firstOrNull false
                            val alreadyReroutedNearby = reroutedPhoneClosureLocations.any { prev ->
                                CarNavigationHelper.haversineMeters(prev.latitude, prev.longitude, inc.latitude, inc.longitude) <= 400.0
                            }
                            !alreadyReroutedNearby
                        }
                        if (firstClosure != null) {
                            handlePhoneClosureReroute(firstClosure, updatedRoute)
                        } else if (liveDelaySec >= 480) {
                            val jamIncidents = incidents.filter { (it.delaySeconds ?: 0) >= 180 }
                            val jamKey = jamIncidents.joinToString("|") { it.id }
                            if (jamIncidents.isNotEmpty() && jamKey != dismissedPhoneJamKey) {
                                val startLoc = _uiState.value.currentLocation ?: updatedRoute.geometryPoints.firstOrNull()
                                val destLoc = updatedRoute.waypoints.lastOrNull() ?: updatedRoute.geometryPoints.lastOrNull()
                                if (startLoc != null && destLoc != null) {
                                    val jamPts = jamIncidents.flatMap { it.effectiveAvoidancePoints() }
                                        .distinctBy { "${it.latitude},${it.longitude}" }
                                    val carPref = userSettingsRepository.settings.value.carSpeed
                                    val detour = routingRepository.getAlternativeRouteAvoidingAll(
                                        waypoints = listOf(startLoc, destLoc),
                                        blockedPoints = jamPts,
                                        mode = TravelMode.CAR,
                                        carSpeedPref = carPref,
                                        skipDirectAlternatives = true
                                    ).getOrNull()
                                    if (detour != null && TrafficRepository.isPlausibleClosureDetour(detour.totalDistanceMeters, updatedRoute.totalDistanceMeters)) {
                                        val detourInc = runCatching {
                                            trafficRepository.fetchIncidentsOnRoute(detour, userClosures)
                                        }.getOrDefault(emptyList())
                                        val detourWithDelay = detour.copy(
                                            trafficDelaySeconds = TrafficRepository.computeTotalRouteDelaySeconds(
                                                incidents = detourInc,
                                                routeBaseDurationSeconds = detour.totalDurationSeconds
                                            )
                                        )
                                        val savedSec = TrafficRepository.evaluateJamDetourSavingSeconds(
                                            updatedRoute.effectiveDurationSeconds,
                                            detourWithDelay.effectiveDurationSeconds
                                        )
                                        if (savedSec != null) {
                                            val savedMin = (savedSec / 60).coerceAtLeast(1)
                                            val roadName = jamIncidents.first().roadId.ifBlank { "Route" }
                                            dismissedPhoneJamKey = jamKey
                                            voiceGuidance.setMuted(_uiState.value.isMuted)
                                            if (userSettingsRepository.settings.value.autoAcceptTrafficDetours) {
                                                NavigationStateHolder.updateRoute(detourWithDelay)
                                                phoneGuidanceEngine.reset()
                                                _uiState.update { it.copy(activeRoute = detourWithDelay, currentRouteStepIndex = 0) }
                                                voiceGuidance.speak("Stau auf $roadName. Schnellere Route spart $savedMin Minuten und wurde übernommen.")
                                            } else {
                                                NavigationStateHolder.proposeJamDetour(
                                                    com.example.nagivator.domain.model.JamDetourProposal(
                                                        route = detourWithDelay,
                                                        timeSavedMinutes = savedMin,
                                                        reason = "Umfährt Stau auf $roadName (+${liveDelaySec / 60} Min.)"
                                                    )
                                                )
                                                voiceGuidance.speak("Stau auf $roadName. Schnellere Route spart $savedMin Minuten.")
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            val newWarnings = incidents.filter { announcedPhoneTrafficIds.add(it.id) }
                            if (newWarnings.isNotEmpty()) {
                                val first = newWarnings.first()
                                val roadPrefix = if (first.roadId.isNotBlank() && first.roadId != "Strecke") {
                                    "auf ${first.roadId}"
                                } else "voraus"
                                val delayMin = (first.delaySeconds ?: 0) / 60
                                val msg = when {
                                    delayMin >= 2 -> "Achtung $roadPrefix: Stau mit $delayMin Minuten Verzögerung"
                                    first.type == com.example.nagivator.domain.model.TrafficIncidentType.ROADWORK ->
                                        "Achtung $roadPrefix: Baustelle voraus"
                                    else -> "Achtung $roadPrefix: ${first.title.ifBlank { "Verkehrsmeldung voraus" }}"
                                }
                                voiceGuidance.setMuted(_uiState.value.isMuted)
                                voiceGuidance.speak(msg)
                            }
                        }
                    }
                }
                delay(180_000L) // poll every 3 minutes
            }
        }
    }

    private suspend fun handlePhoneClosureReroute(
        closure: com.example.nagivator.domain.model.TrafficIncident,
        currentRoute: RouteResult
    ) {
        val start = _uiState.value.currentLocation ?: currentRoute.geometryPoints.firstOrNull() ?: return
        val dest = currentRoute.waypoints.lastOrNull() ?: currentRoute.geometryPoints.lastOrNull() ?: return
        val roadLabel = if (closure.roadId.isNotBlank() && closure.roadId != "Strecke") "auf ${closure.roadId}" else ""
        reroutedPhoneClosureLocations.add(LocationPoint(closure.latitude, closure.longitude))
        phoneDeviationTracker.markForcedClosureReroute()
        voiceGuidance.setMuted(_uiState.value.isMuted)
        voiceGuidance.speak("Sperrung $roadLabel voraus. Berechne Ausweichroute.".replace("  ", " "))

        val remainingWaypoints = CarNavigationHelper.pruneRemainingWaypoints(start, currentRoute)
        val carPref = userSettingsRepository.settings.value.carSpeed
        val activeUserClosurePoints = userClosureRepository.getActiveClosuresOnce()
            .map { LocationPoint(it.latitude, it.longitude) }
        val allBlockedPoints = (closure.effectiveAvoidancePoints() + activeUserClosurePoints)
            .distinctBy { "${it.latitude},${it.longitude}" }
        val detour = routingRepository.getAlternativeRouteAvoidingAll(
            waypoints = remainingWaypoints,
            blockedPoints = allBlockedPoints,
            mode = TravelMode.CAR,
            carSpeedPref = carPref
        ).getOrNull()

        if (detour != null &&
            com.example.nagivator.data.repository.TrafficRepository.isPlausibleClosureDetour(
                detour.totalDistanceMeters,
                currentRoute.totalDistanceMeters,
                isUserReportedClosure = closure.source == "Eigene Sperrung" || closure.source == "TomTom"
            )
        ) {
            NavigationStateHolder.updateRoute(detour)
            phoneGuidanceEngine.reset()
            _uiState.update {
                it.copy(
                    activeRoute = detour,
                    alternativeRoutes = if (!it.isNavigating) listOf(detour) else it.alternativeRoutes,
                    currentRouteStepIndex = 0
                )
            }
        }
    }

    private fun recordRouteToHistory(route: RouteResult) {
        if (route.waypoints.size < 2) return
        val start = route.waypoints.first()
        val dest = route.waypoints.last()
        viewModelScope.launch {
            tripHistoryRepository.recordTrip(start, dest, route.mode)
        }
    }

    fun navigateToPoint(destination: LocationPoint, mode: TravelMode = _uiState.value.travelMode) {
        val currentLoc = _uiState.value.currentLocation
            ?: NavigationStateHolder.currentLocation.value
            ?: LocationPoint(latitude = 52.5200, longitude = 13.4050, name = "Start")
        _uiState.update {
            it.copy(
                selectedPoi = null,
                isRoutePlanningMode = false,
                travelMode = mode
            )
        }
        calculateRoute(currentLoc, destination, mode)
    }

    fun toggleMute() {
        val nextMuted = !userSettingsRepository.settings.value.voiceMuted
        userSettingsRepository.setVoiceMuted(nextMuted)
        _uiState.update { it.copy(isMuted = nextMuted) }
    }

    fun toggleOverviewMode() {
        _uiState.update { it.copy(isOverviewMode = !it.isOverviewMode) }
    }

    fun stopNavigation() {
        phoneTrafficJob?.cancel()
        phoneTrafficJob = null
        announcedPhoneTrafficIds.clear()
        reroutedPhoneClosureLocations.clear()
        announcedPhoneHazardIds.clear()
        dismissedPhoneJamKey = null
        phoneOffRouteDetector.reset()
        NavigationStateHolder.updateTrafficIncidents(emptyList())
        val currentState = _uiState.value
        val activeRoute = currentState.activeRoute
        val currentLoc = currentState.currentLocation ?: NavigationStateHolder.currentLocation.value
        if (activeRoute?.mode == TravelMode.CAR && currentLoc != null) {
            val destLabel = activeRoute.waypoints.lastOrNull()?.name?.ifBlank { null } ?: "Geparktes Auto"
            userSettingsRepository.saveParkedCar(
                latitude = currentLoc.latitude,
                longitude = currentLoc.longitude,
                label = destLabel
            )
        }
        NavigationStateHolder.stopNavigation()
        NavigationForegroundService.stop(getApplication())
        touristGuideController.resetForNewTrip()
        routeWeatherJob?.cancel()
        if (!NavigationStateHolder.isCarNavigationActive) {
            tripLogger.endTrip("PHONE_STOPPED")
        }
        _uiState.update { 
            it.copy(
                isNavigating = false, 
                activeRoute = null, 
                alternativeRoutes = emptyList(),
                routeWeather = null,
                isLoadingRouteWeather = false,
                selectedPoi = null,
                plannedWaypoints = emptyList(),
                isRoutePlanningMode = false,
                routeTimePlan = RouteTimePlan()
            ) 
        }
    }

    private val downloadTimeHistory = ArrayDeque<Pair<Long, Int>>()

    private fun estimateVectorTileCount(
        minLat: Double,
        maxLat: Double,
        minLon: Double,
        maxLon: Double,
        minZoom: Int,
        maxZoom: Int
    ): Int {
        var total = 0
        val clampedMax = maxZoom.coerceAtMost(14) // OpenFreeMap vector tiles cap at z14 (overzoomed smoothly to z22)
        for (z in minZoom.coerceAtMost(clampedMax)..clampedMax) {
            val n = 1 shl z
            val x1 = floor((minLon + 180.0) / 360.0 * n).toInt().coerceIn(0, n - 1)
            val x2 = floor((maxLon + 180.0) / 360.0 * n).toInt().coerceIn(0, n - 1)
            fun latToY(lat: Double): Int {
                val rad = Math.toRadians(lat.coerceIn(-85.0511, 85.0511))
                return floor((1.0 - ln(tan(rad) + 1.0 / cos(rad)) / Math.PI) / 2.0 * n).toInt().coerceIn(0, n - 1)
            }
            val y1 = latToY(maxLat)
            val y2 = latToY(minLat)
            total += (kotlin.math.abs(x2 - x1) + 1) * (kotlin.math.abs(y2 - y1) + 1)
        }
        return total.coerceAtLeast(1)
    }

    fun prepareOfflineMapDownload(controller: MapLibreController) {
        val bounds = controller.visibleBounds()
        val currentZoom = controller.currentZoom().toInt().coerceIn(8, 14)
        val minZoom = currentZoom
        val maxZoom = 14

        val totalTiles = estimateVectorTileCount(
            minLat = bounds.latitudeSouth,
            maxLat = bounds.latitudeNorth,
            minLon = bounds.longitudeWest,
            maxLon = bounds.longitudeEast,
            minZoom = minZoom,
            maxZoom = maxZoom
        )
        // Vector tiles average ~25 KB each (far smaller than multi-zoom PNG pyramids)
        val estMb = (totalTiles * 25.0) / 1024.0

        val centerLat = (bounds.latitudeNorth + bounds.latitudeSouth) / 2.0
        val centerLon = (bounds.longitudeEast + bounds.longitudeWest) / 2.0

        viewModelScope.launch {
            val geocodeResult = routingRepository.reverseGeocode(centerLat, centerLon)
            val suggestedName = geocodeResult.getOrNull()?.name?.ifBlank { null }
                ?: "Kartenbereich (%.2f, %.2f)".format(centerLat, centerLon)

            _uiState.update {
                it.copy(
                    pendingDownloadEstimate = DownloadEstimate(
                        suggestedName = suggestedName,
                        totalTiles = totalTiles,
                        estimatedSizeMB = estMb,
                        minZoom = minZoom,
                        maxZoom = maxZoom,
                        minLat = bounds.latitudeSouth,
                        maxLat = bounds.latitudeNorth,
                        minLon = bounds.longitudeWest,
                        maxLon = bounds.longitudeEast
                    )
                )
            }
        }
    }

    fun dismissDownloadEstimate() {
        _uiState.update { it.copy(pendingDownloadEstimate = null) }
    }

    fun confirmOfflineMapDownload(
        context: Context,
        controller: MapLibreController?,
        customRegionName: String = "",
        alsoDownloadRoutingTile: Boolean = false
    ) {
        val estimate = _uiState.value.pendingDownloadEstimate ?: return
        val regionName = customRegionName.ifBlank { estimate.suggestedName }

        _uiState.update {
            it.copy(
                pendingDownloadEstimate = null,
                isDownloadingOfflineMap = true,
                downloadProgress = 0,
                downloadTotalTiles = estimate.totalTiles,
                downloadStatusMessage = "Vektor-Download gestartet...",
                downloadEstimatedTimeRemaining = "Berechne Restzeit..."
            )
        }

        downloadTimeHistory.clear()

        val bounds = LatLngBounds.Builder()
            .include(LatLng(estimate.maxLat, estimate.maxLon))
            .include(LatLng(estimate.minLat, estimate.minLon))
            .build()

        val definition = OfflineTilePyramidRegionDefinition(
            MapLibreStyleHelper.DAY_STYLE_URL,
            bounds,
            estimate.minZoom.toDouble(),
            estimate.maxZoom.toDouble(),
            context.resources.displayMetrics.density
        )
        val metadata = regionName.toByteArray(Charsets.UTF_8)

        val offlineManager = OfflineManager.getInstance(context.applicationContext)
        offlineManager.createOfflineRegion(
            definition,
            metadata,
            object : OfflineManager.CreateOfflineRegionCallback {
                override fun onCreate(offlineRegion: OfflineRegion) {
                    offlineRegion.setObserver(object : OfflineRegion.OfflineRegionObserver {
                        override fun onStatusChanged(status: OfflineRegionStatus) {
                            val completed = status.completedResourceCount.toInt()
                            val required = status.requiredResourceCount.toInt().coerceAtLeast(1)
                            val now = System.currentTimeMillis()
                            downloadTimeHistory.addLast(Pair(now, completed))
                            while (downloadTimeHistory.isNotEmpty() && (now - downloadTimeHistory.first.first) > 10000L) {
                                downloadTimeHistory.removeFirst()
                            }
                            var etaStr: String? = null
                            if (downloadTimeHistory.size >= 2) {
                                val oldest = downloadTimeHistory.first
                                val timeDeltaSec = (now - oldest.first) / 1000.0
                                val progressDelta = completed - oldest.second
                                if (timeDeltaSec > 1.0 && progressDelta > 0) {
                                    val rate = progressDelta / timeDeltaSec
                                    val rem = required - completed
                                    etaStr = if (rem > 0 && rate > 0) formatEta((rem / rate).toInt()) else "fast fertig..."
                                }
                            }

                            if (status.isComplete) {
                                offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                                val actualMb = status.completedResourceSize / (1024.0 * 1024.0)
                                refreshOfflineCacheSize(context)
                                viewModelScope.launch {
                                    poiRepository.saveOfflineRegion(
                                        OfflineRegionEntity(
                                            name = regionName,
                                            minLat = estimate.minLat,
                                            maxLat = estimate.maxLat,
                                            minLon = estimate.minLon,
                                            maxLon = estimate.maxLon,
                                            minZoom = estimate.minZoom,
                                            maxZoom = estimate.maxZoom,
                                            tileCount = required,
                                            sizeMB = actualMb
                                        )
                                    )
                                    val indexedCount = runCatching {
                                        offlineSearchIndexRepository.buildIndexForRegion(
                                            regionName = regionName,
                                            minLat = estimate.minLat,
                                            maxLat = estimate.maxLat,
                                            minLon = estimate.minLon,
                                            maxLon = estimate.maxLon
                                        )
                                    }.getOrDefault(0)
                                    if (indexedCount > 0) {
                                        _uiState.update {
                                            it.copy(
                                                downloadStatusMessage = "Vektor-Region '$regionName' gespeichert (%.1f MB) • $indexedCount Offline-Ziele indiziert!".format(actualMb)
                                            )
                                        }
                                    }
                                    if (alsoDownloadRoutingTile) {
                                        val centerLat = (estimate.minLat + estimate.maxLat) / 2.0
                                        val centerLon = (estimate.minLon + estimate.maxLon) / 2.0
                                        val seg = com.example.nagivator.data.repository.OfflineRoutingRepository
                                            .segmentNameFor(centerLat, centerLon)
                                        if (!offlineRoutingRepository.hasSegment(seg)) {
                                            downloadOfflineRoutingSegment(seg)
                                        }
                                    }
                                }
                                _uiState.update {
                                    it.copy(
                                        isDownloadingOfflineMap = false,
                                        downloadProgress = required,
                                        downloadTotalTiles = required,
                                        downloadStatusMessage = "Vektor-Region '$regionName' offline gespeichert (%.1f MB)!".format(actualMb),
                                        downloadEstimatedTimeRemaining = null
                                    )
                                }
                            } else {
                                _uiState.update {
                                    it.copy(
                                        downloadProgress = completed,
                                        downloadTotalTiles = required,
                                        downloadStatusMessage = "Lade Vektor-Daten ($completed / $required)...",
                                        downloadEstimatedTimeRemaining = etaStr
                                    )
                                }
                            }
                        }

                        override fun onError(error: OfflineRegionError) {
                            offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                            refreshOfflineCacheSize(context)
                            _uiState.update {
                                it.copy(
                                    isDownloadingOfflineMap = false,
                                    downloadStatusMessage = "Download-Fehler: ${error.message}",
                                    downloadEstimatedTimeRemaining = null
                                )
                            }
                        }

                        override fun mapboxTileCountLimitExceeded(limit: Long) {
                            offlineRegion.setDownloadState(OfflineRegion.STATE_INACTIVE)
                            _uiState.update {
                                it.copy(
                                    isDownloadingOfflineMap = false,
                                    downloadStatusMessage = "Kachellimit ($limit) überschritten – bitte weiter hineinzoomen.",
                                    downloadEstimatedTimeRemaining = null
                                )
                            }
                        }
                    })
                    offlineRegion.setDownloadState(OfflineRegion.STATE_ACTIVE)
                }

                override fun onError(error: String) {
                    _uiState.update {
                        it.copy(
                            isDownloadingOfflineMap = false,
                            downloadStatusMessage = "Offline-Region konnte nicht erstellt werden: $error",
                            downloadEstimatedTimeRemaining = null
                        )
                    }
                }
            }
        )
    }

    fun deleteOfflineRegion(context: Context, controller: MapLibreController?, region: OfflineRegionEntity) {
        viewModelScope.launch {
            poiRepository.deleteOfflineRegion(region)
            runCatching { offlineSearchIndexRepository.deleteIndexForRegion(region.name) }
            try {
                OfflineManager.getInstance(context.applicationContext)
                    .listOfflineRegions(object : OfflineManager.ListOfflineRegionsCallback {
                        override fun onList(offlineRegions: Array<OfflineRegion>?) {
                            offlineRegions?.forEach { mlRegion ->
                                val name = runCatching { mlRegion.metadata.toString(Charsets.UTF_8) }.getOrNull()
                                if (name == region.name) {
                                    mlRegion.delete(object : OfflineRegion.OfflineRegionDeleteCallback {
                                        override fun onDelete() {
                                            refreshOfflineCacheSize(context)
                                        }
                                        override fun onError(error: String) {}
                                    })
                                }
                            }
                        }
                        override fun onError(error: String) {}
                    })
            } catch (_: Exception) {}
            refreshOfflineCacheSize(context)
            _uiState.update { it.copy(downloadStatusMessage = "Region '${region.name}' gelöscht.") }
        }
    }

    fun updateOfflineRegion(context: Context, controller: MapLibreController, region: OfflineRegionEntity) {
        _uiState.update {
            it.copy(
                pendingDownloadEstimate = DownloadEstimate(
                    suggestedName = region.name,
                    totalTiles = region.tileCount,
                    estimatedSizeMB = region.sizeMB,
                    minZoom = region.minZoom,
                    maxZoom = region.maxZoom,
                    minLat = region.minLat,
                    maxLat = region.maxLat,
                    minLon = region.minLon,
                    maxLon = region.maxLon
                )
            )
        }
        confirmOfflineMapDownload(context, controller, region.name)
    }

    private fun formatEta(totalSec: Int): String {
        if (totalSec <= 1) return "fast fertig..."
        val mins = totalSec / 60
        val secs = totalSec % 60
        return if (mins > 0) {
            "ca. $mins Min. $secs Sek. verbleibend"
        } else {
            "ca. $secs Sek. verbleibend"
        }
    }

    fun startOfflineMapDownload(context: Context, controller: MapLibreController) {
        prepareOfflineMapDownload(controller)
    }

    fun dismissOfflineDownloadStatus() {
        _uiState.update { it.copy(downloadStatusMessage = null) }
    }

    fun refreshOfflineCacheSize(context: Context) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val mbglDb = File(context.filesDir, "mbgl-offline.db")
                val sizeBytes = if (mbglDb.exists()) mbglDb.length() else 0L
                val sizeFormatted = if (sizeBytes < 1024 * 1024) {
                    "%.1f KB".format(sizeBytes / 1024.0)
                } else {
                    "%.1f MB".format(sizeBytes / (1024.0 * 1024.0))
                }
                val segments = offlineRoutingRepository.listInstalledSegments()
                _uiState.update {
                    it.copy(
                        offlineCacheSizeMB = sizeFormatted,
                        installedRoutingSegments = segments
                    )
                }
            } catch (_: Exception) {}
        }
    }

    fun getCurrentAreaRoutingSegmentName(controller: MapLibreController?): String {
        val bounds = runCatching { controller?.visibleBounds() }.getOrNull()
        val lat = if (bounds != null) {
            (bounds.latitudeNorth + bounds.latitudeSouth) / 2.0
        } else {
            _uiState.value.currentLocation?.latitude ?: 51.7375
        }
        val lon = if (bounds != null) {
            (bounds.longitudeEast + bounds.longitudeWest) / 2.0
        } else {
            _uiState.value.currentLocation?.longitude ?: 6.2920
        }
        return com.example.nagivator.data.repository.OfflineRoutingRepository.segmentNameFor(lat, lon)
    }

    private var routingDownloadJob: Job? = null

    fun downloadOfflineRoutingForCurrentArea(controller: MapLibreController?) {
        val segmentName = getCurrentAreaRoutingSegmentName(controller)
        downloadOfflineRoutingSegment(segmentName)
    }

    fun downloadOfflineRoutingSegment(segmentName: String) {
        if (_uiState.value.isDownloadingRoutingSegment) return
        val label = com.example.nagivator.data.repository.OfflineRoutingCatalog.describeSegment(segmentName).title
        routingDownloadJob?.cancel()
        routingDownloadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isDownloadingRoutingSegment = true,
                    downloadingRoutingSegmentName = segmentName,
                    routingDownloadProgress = 0f,
                    routingDownloadStatus = "Lade $label ($segmentName)..."
                )
            }
            try {
                val result = offlineRoutingRepository.downloadSegment(segmentName) { downloaded, total ->
                    val dlMb = downloaded / (1024.0 * 1024.0)
                    val totMb = if (total > 0) total / (1024.0 * 1024.0) else 0.0
                    val frac = if (total > 0) (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                    val status = if (totMb > 0) {
                        "%.1f / %.1f MB".format(dlMb, totMb)
                    } else {
                        "%.1f MB".format(dlMb)
                    }
                    _uiState.update {
                        it.copy(
                            routingDownloadProgress = frac,
                            routingDownloadStatus = status
                        )
                    }
                }
                val segments = offlineRoutingRepository.listInstalledSegments()
                result.onSuccess { info ->
                    _uiState.update {
                        it.copy(
                            isDownloadingRoutingSegment = false,
                            downloadingRoutingSegmentName = null,
                            routingDownloadProgress = 1f,
                            installedRoutingSegments = segments,
                            routingDownloadStatus = "$label bereit (%.1f MB)!".format(info.sizeMB)
                        )
                    }
                }.onFailure { err ->
                    if (err is kotlinx.coroutines.CancellationException) throw err
                    _uiState.update {
                        it.copy(
                            isDownloadingRoutingSegment = false,
                            downloadingRoutingSegmentName = null,
                            routingDownloadProgress = 0f,
                            installedRoutingSegments = segments,
                            routingDownloadStatus = "Fehler: ${err.message ?: "Download fehlgeschlagen"}"
                        )
                    }
                }
            } catch (_: kotlinx.coroutines.CancellationException) {
                val segments = offlineRoutingRepository.listInstalledSegments()
                _uiState.update {
                    it.copy(
                        isDownloadingRoutingSegment = false,
                        downloadingRoutingSegmentName = null,
                        routingDownloadProgress = 0f,
                        installedRoutingSegments = segments,
                        routingDownloadStatus = "Download abgebrochen."
                    )
                }
            }
        }
    }

    fun cancelOfflineRoutingDownload() {
        routingDownloadJob?.cancel()
        routingDownloadJob = null
    }

    fun rebuildSearchIndexForRegion(region: OfflineRegionEntity) {
        if (_uiState.value.rebuildingSearchIndexRegion != null) return
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    rebuildingSearchIndexRegion = region.name,
                    downloadStatusMessage = "Indiziere Offline-Ziele für '${region.name}'..."
                )
            }
            val count = runCatching {
                offlineSearchIndexRepository.buildIndexForRegion(
                    regionName = region.name,
                    minLat = region.minLat,
                    maxLat = region.maxLat,
                    minLon = region.minLon,
                    maxLon = region.maxLon
                )
            }.getOrDefault(0)
            _uiState.update {
                it.copy(
                    rebuildingSearchIndexRegion = null,
                    downloadStatusMessage = if (count > 0) {
                        "$count Offline-Ziele für '${region.name}' gespeichert!"
                    } else {
                        "Suchindex für '${region.name}' konnte nicht geladen werden (kein Netz?)."
                    }
                )
            }
        }
    }

    fun focusMapOnRegion(controller: MapLibreController?, region: OfflineRegionEntity) {
        val centerLat = (region.minLat + region.maxLat) / 2.0
        val centerLon = (region.minLon + region.maxLon) / 2.0
        controller?.animateTo(centerLat, centerLon, zoom = region.minZoom.toDouble().coerceIn(9.0, 14.0))
    }

    fun deleteOfflineRoutingSegment(fileName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            offlineRoutingRepository.deleteSegment(fileName)
            val segments = offlineRoutingRepository.listInstalledSegments()
            _uiState.update {
                it.copy(
                    installedRoutingSegments = segments,
                    routingDownloadStatus = "Routing-Kachel $fileName gelöscht."
                )
            }
        }
    }

    fun clearOfflineTileCache(context: Context, controller: MapLibreController?) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                OfflineManager.getInstance(context.applicationContext)
                    .clearAmbientCache(object : OfflineManager.FileSourceCallback {
                        override fun onSuccess() {
                            refreshOfflineCacheSize(context)
                        }
                        override fun onError(message: String) {}
                    })
            } catch (_: Exception) {}
            refreshOfflineCacheSize(context)
            _uiState.update { it.copy(downloadStatusMessage = "Karten-Cache gelöscht.") }
        }
    }
}
