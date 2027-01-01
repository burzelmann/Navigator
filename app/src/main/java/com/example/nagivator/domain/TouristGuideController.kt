package com.example.nagivator.domain

import android.content.Context
import android.util.Log
import com.example.nagivator.car.CarNavigationHelper
import com.example.nagivator.car.CarVoiceGuidance
import com.example.nagivator.data.repository.ObserverEnvironment
import com.example.nagivator.data.repository.RelativeSide
import com.example.nagivator.data.repository.TouristAnnouncement
import com.example.nagivator.data.repository.TouristGuideHelper
import com.example.nagivator.data.repository.TouristGuideRepository
import com.example.nagivator.data.repository.UserSettingsRepository
import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.RouteResult
import com.example.nagivator.domain.model.TravelMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates the optional Tourist Guide mode across Smartphone and Android Auto.
 * Guarantees at most one active Wikipedia lookup at a time, enforces cooldowns and
 * per-trip deduplication, and ensures turn-by-turn navigation guidance always preempts it.
 */
class TouristGuideController private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val settingsRepository = UserSettingsRepository.getInstance(appContext)
    private val voiceGuidance = CarVoiceGuidance.getInstance(appContext)
    private val repository = TouristGuideRepository()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _currentAnnouncement = MutableStateFlow<TouristAnnouncement?>(null)
    val currentAnnouncement: StateFlow<TouristAnnouncement?> = _currentAnnouncement.asStateFlow()

    @Volatile
    private var tripStartedMs: Long = 0L

    @Volatile
    private var lastAnnouncementMs: Long = 0L

    @Volatile
    private var lastAnnouncementLocation: LocationPoint? = null

    @Volatile
    private var lastLookupAttemptMs: Long = 0L

    @Volatile
    private var latestDistanceToManeuverMeters: Float = 0f

    private val spokenPageIds: MutableSet<Long> = Collections.synchronizedSet(mutableSetOf())
    private val isFetching = AtomicBoolean(false)

    fun resetForNewTrip(nowMs: Long = System.currentTimeMillis()) {
        spokenPageIds.clear()
        tripStartedMs = nowMs
        lastAnnouncementMs = 0L
        lastAnnouncementLocation = null
        lastLookupAttemptMs = 0L
        latestDistanceToManeuverMeters = 0f
        _currentAnnouncement.value = null
        voiceGuidance.stopTouristInfo()
    }

    fun dismissCurrentAnnouncement() {
        voiceGuidance.stopTouristInfo()
        _currentAnnouncement.value = null
    }

    fun onNavigationTick(
        route: RouteResult,
        currentLocation: LocationPoint,
        distanceToNextManeuverMeters: Float,
        travelMode: TravelMode,
        onSpokenOnCar: ((TouristAnnouncement) -> Unit)? = null,
        nowMs: Long = System.currentTimeMillis()
    ) {
        latestDistanceToManeuverMeters = distanceToNextManeuverMeters
        if (tripStartedMs == 0L) {
            tripStartedMs = nowMs
        }

        // Prevent hammering Wikipedia in sparse/empty areas after an unsuccessful lookup
        if (nowMs - lastLookupAttemptMs < LOOKUP_RETRY_COOLDOWN_MS) return

        val settings = settingsRepository.settings.value
        val distSinceLast = lastAnnouncementLocation?.let { prev ->
            CarNavigationHelper.haversineMeters(
                prev.latitude, prev.longitude,
                currentLocation.latitude, currentLocation.longitude
            )
        } ?: Double.MAX_VALUE

        val shouldTrigger = TouristGuideHelper.shouldTriggerLookup(
            touristModeEnabled = settings.touristModeEnabled,
            offlineModeEnabled = settings.offlineModeEnabled,
            voiceMuted = settings.voiceMuted,
            travelMode = travelMode,
            speedKmh = (currentLocation.speedMps * 3.6).coerceAtLeast(0.0),
            distanceToNextManeuverMeters = distanceToNextManeuverMeters,
            isSpeaking = NavigationStateHolder.isSpeaking.value,
            tripStartedMs = tripStartedMs,
            lastAnnouncementMs = lastAnnouncementMs,
            distanceSinceLastAnnouncementMeters = distSinceLast,
            frequency = settings.touristModeFrequency,
            nowMs = nowMs
        )
        if (!shouldTrigger) return

        if (!isFetching.compareAndSet(false, true)) return
        lastLookupAttemptMs = nowMs

        scope.launch {
            try {
                val observerEnv = repository.fetchObserverEnvironment(currentLocation)
                if (observerEnv == ObserverEnvironment.ENCLOSED_ROAD) {
                    Log.d(TAG, "Skipping tourist lookup: observer is in enclosed road (tunnel/noise barrier/cutting)")
                    return@launch
                }

                val lookaheadMeters = (currentLocation.speedMps * 28.0).coerceIn(500.0, 1_100.0)
                val (lookaheadPoint, headingDeg) = TouristGuideHelper.computeLookaheadPoint(
                    currentLocation = currentLocation,
                    routePoints = route.geometryPoints,
                    lookaheadMeters = lookaheadMeters
                )

                val candidates = repository.fetchNearbySights(
                    latitude = lookaheadPoint.latitude,
                    longitude = lookaheadPoint.longitude
                )
                if (candidates.isEmpty()) return@launch

                val topCandidates = TouristGuideHelper.rankVisibleCandidates(
                    candidates = candidates,
                    currentLocation = currentLocation,
                    headingDeg = headingDeg,
                    alreadySpokenPageIds = spokenPageIds.toSet(),
                    routePoints = route.geometryPoints
                ).take(MAX_LOS_CANDIDATES)
                if (topCandidates.isEmpty()) return@launch

                // Single batched terrain Line-of-Sight check via Open-Meteo Elevation API
                val pointsPerSightline = SIGHTLINE_INTERMEDIATE_STEPS + 2
                val batchedPoints = topCandidates.flatMap { cand ->
                    TouristGuideHelper.sampleSightlinePoints(
                        observer = currentLocation,
                        target = LocationPoint(cand.sight.latitude, cand.sight.longitude),
                        intermediateSteps = SIGHTLINE_INTERMEDIATE_STEPS
                    )
                }
                val batchedElevations = repository.fetchElevationsBatch(batchedPoints)

                val nearFieldObstacle = when (observerEnv) {
                    ObserverEnvironment.FOREST -> 22.0
                    ObserverEnvironment.BUILT_UP -> 12.0
                    else -> 0.0
                }

                val chosenPair = if (batchedElevations != null &&
                    batchedElevations.size == topCandidates.size * pointsPerSightline
                ) {
                    topCandidates.mapIndexedNotNull { idx, cand ->
                        val start = idx * pointsPerSightline
                        val slice = batchedElevations.subList(start, start + pointsPerSightline)
                        val terrainLos = TouristGuideHelper.evaluateLineOfSight(
                            elevationsMeters = slice,
                            totalDistanceMeters = cand.distanceMeters,
                            targetHeightMeters = cand.visibilityClass.estimatedHeightMeters,
                            intermediateCoverObstacleMeters = 2.0,
                            nearFieldObstacleMeters = nearFieldObstacle
                        )
                        if (!terrainLos.isVisible) {
                            Log.d(
                                TAG,
                                "Skipping ${cand.sight.title}: terrain/near-field blocks sightline (env=$observerEnv, clearance=${terrainLos.minClearanceMeters} m)"
                            )
                            return@mapIndexedNotNull null
                        }
                        if (cand.requiresHilltopElevation && terrainLos.targetElevationAdvantageMeters < 35.0) {
                            Log.d(
                                TAG,
                                "Skipping ${cand.sight.title}: hilltop upgrade requires >=35 m elevation advantage (got ${terrainLos.targetElevationAdvantageMeters} m)"
                            )
                            return@mapIndexedNotNull null
                        }
                        if (!TouristGuideHelper.isAllowedInObserverEnvironment(observerEnv, cand, terrainLos)) {
                            Log.d(
                                TAG,
                                "Skipping ${cand.sight.title}: blocked by observer environment $observerEnv (dist=${cand.distanceMeters} m)"
                            )
                            return@mapIndexedNotNull null
                        }

                        val finalLos = if (observerEnv == ObserverEnvironment.OPEN && cand.distanceMeters > 600.0) {
                            val coverObstacle = repository.fetchSightlineCoverObstacleMeters(
                                observer = currentLocation,
                                target = LocationPoint(cand.sight.latitude, cand.sight.longitude)
                            ) ?: 15.0
                            val coverLos = TouristGuideHelper.evaluateLineOfSight(
                                elevationsMeters = slice,
                                totalDistanceMeters = cand.distanceMeters,
                                targetHeightMeters = cand.visibilityClass.estimatedHeightMeters,
                                intermediateCoverObstacleMeters = coverObstacle,
                                nearFieldObstacleMeters = nearFieldObstacle
                            )
                            if (!coverLos.isVisible || !TouristGuideHelper.isAllowedInObserverEnvironment(observerEnv, cand, coverLos)) {
                                Log.d(
                                    TAG,
                                    "Skipping ${cand.sight.title}: sightline cover ($coverObstacle m) blocks view (clearance=${coverLos.minClearanceMeters} m)"
                                )
                                return@mapIndexedNotNull null
                            }
                            coverLos
                        } else {
                            terrainLos
                        }

                        val elevBonus = finalLos.targetElevationAdvantageMeters.coerceIn(-10.0, 60.0) * 0.15
                        Triple(cand, finalLos, cand.baseScore + elevBonus)
                    }.maxByOrNull { it.third }
                } else {
                    // Strict close-range fail-safe when elevation API is unreachable
                    topCandidates.firstOrNull { cand ->
                        observerEnv == ObserverEnvironment.OPEN &&
                            !cand.requiresHilltopElevation &&
                            cand.distanceMeters <= FALLBACK_OPEN_MAX_DISTANCE_METERS
                    }?.let { Triple(it, null, it.baseScore) }
                } ?: return@launch

                val chosen = chosenPair.first
                val chosenLos = chosenPair.second
                val sight = chosen.sight
                Log.d(
                    TAG,
                    "Selected sight '${sight.title}' (env=$observerEnv, class=${chosen.visibilityClass}, dist=${chosen.distanceMeters.toInt()} m, clearance=${chosenLos?.minClearanceMeters?.toInt() ?: -1} m)"
                )

                // Re-verify safety, navigation state & live viewing angle right before speaking
                val liveSettings = settingsRepository.settings.value
                if (!NavigationStateHolder.isNavigating.value ||
                    !liveSettings.touristModeEnabled ||
                    liveSettings.offlineModeEnabled ||
                    liveSettings.voiceMuted ||
                    NavigationStateHolder.isSpeaking.value ||
                    latestDistanceToManeuverMeters < 1_200f
                ) {
                    return@launch
                }

                val liveLoc = NavigationStateHolder.currentLocation.value ?: currentLocation
                val liveBearing = TouristGuideHelper.bearingDegrees(
                    liveLoc.latitude, liveLoc.longitude,
                    sight.latitude, sight.longitude
                )
                val liveSide = TouristGuideHelper.classifyRelativeSide(headingDeg, liveBearing)
                if (liveSide == RelativeSide.BEHIND) {
                    return@launch
                }

                val distToSight = CarNavigationHelper.haversineMeters(
                    liveLoc.latitude, liveLoc.longitude,
                    sight.latitude, sight.longitude
                )
                val spokenText = TouristGuideHelper.buildSpokenAnnouncement(sight, liveSide, distToSight)
                val announcement = TouristAnnouncement(
                    pageId = sight.pageId,
                    title = sight.title,
                    side = liveSide,
                    distanceMeters = distToSight,
                    spokenText = spokenText
                )

                val started = voiceGuidance.speakTouristInfo(spokenText)
                if (started) {
                    spokenPageIds.add(sight.pageId)
                    lastAnnouncementMs = System.currentTimeMillis()
                    lastAnnouncementLocation = liveLoc
                    _currentAnnouncement.value = announcement

                    if (onSpokenOnCar != null) {
                        scope.launch(Dispatchers.Main) {
                            onSpokenOnCar(announcement)
                        }
                    }

                    scope.launch {
                        delay(BANNER_AUTO_HIDE_MS)
                        if (_currentAnnouncement.value?.pageId == announcement.pageId) {
                            _currentAnnouncement.value = null
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Tourist guide tick failed: ${e.localizedMessage}")
            } finally {
                isFetching.set(false)
            }
        }
    }

    companion object {
        private const val TAG = "TouristGuideController"
        private const val LOOKUP_RETRY_COOLDOWN_MS = 90_000L
        private const val BANNER_AUTO_HIDE_MS = 18_000L
        private const val MAX_LOS_CANDIDATES = 4
        private const val SIGHTLINE_INTERMEDIATE_STEPS = 5
        private const val FALLBACK_OPEN_MAX_DISTANCE_METERS = 850.0

        @Volatile
        private var instance: TouristGuideController? = null

        fun getInstance(context: Context): TouristGuideController {
            return instance ?: synchronized(this) {
                instance ?: TouristGuideController(context.applicationContext).also { instance = it }
            }
        }
    }
}
