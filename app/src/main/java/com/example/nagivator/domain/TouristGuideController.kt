package com.example.nagivator.domain

import android.content.Context
import android.util.Log
import com.example.nagivator.car.CarNavigationHelper
import com.example.nagivator.car.CarVoiceGuidance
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
                val (lookaheadPoint, headingDeg) = TouristGuideHelper.computeLookaheadPoint(
                    currentLocation = currentLocation,
                    routePoints = route.geometryPoints
                )

                val candidates = repository.fetchNearbySights(
                    latitude = lookaheadPoint.latitude,
                    longitude = lookaheadPoint.longitude
                )
                if (candidates.isEmpty()) return@launch

                val winnerPair = TouristGuideHelper.selectBestSight(
                    candidates = candidates,
                    currentLocation = currentLocation,
                    headingDeg = headingDeg,
                    alreadySpokenPageIds = spokenPageIds.toSet()
                ) ?: return@launch

                val (sight, side) = winnerPair

                // Re-verify safety & navigation state right before speaking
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

                val distToSight = CarNavigationHelper.haversineMeters(
                    currentLocation.latitude, currentLocation.longitude,
                    sight.latitude, sight.longitude
                )
                val spokenText = TouristGuideHelper.buildSpokenAnnouncement(sight, side, distToSight)
                val announcement = TouristAnnouncement(
                    pageId = sight.pageId,
                    title = sight.title,
                    side = side,
                    distanceMeters = distToSight,
                    spokenText = spokenText
                )

                val started = voiceGuidance.speakTouristInfo(spokenText)
                if (started) {
                    spokenPageIds.add(sight.pageId)
                    lastAnnouncementMs = System.currentTimeMillis()
                    lastAnnouncementLocation = currentLocation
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

        @Volatile
        private var instance: TouristGuideController? = null

        fun getInstance(context: Context): TouristGuideController {
            return instance ?: synchronized(this) {
                instance ?: TouristGuideController(context.applicationContext).also { instance = it }
            }
        }
    }
}
