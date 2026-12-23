package com.example.nagivator.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.nagivator.MainActivity
import com.example.nagivator.R
import com.example.nagivator.car.CarNavigationHelper
import com.example.nagivator.data.repository.UserSettingsRepository
import com.example.nagivator.domain.NavigationStateHolder
import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.RouteResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Location foreground service keeping smartphone turn-by-turn navigation, GPS tracking,
 * and spoken prompts alive when the app is backgrounded or the screen is turned off.
 */
class NavigationForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var observeJob: Job? = null
    private var lastUpdateMs = 0L
    private var lastStepIndex = -1
    private var lastMutedState: Boolean? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                NavigationStateHolder.stopNavigation()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_MUTE -> {
                val repo = UserSettingsRepository.getInstance(this)
                val nextMuted = !NavigationStateHolder.isMuted.value
                repo.setVoiceMuted(nextMuted)
                NavigationStateHolder.setMuted(nextMuted)
                updateNotificationNow()
                return START_STICKY
            }
            else -> {
                val initial = buildNotification(
                    route = NavigationStateHolder.activeRoute.value,
                    stepIndex = NavigationStateHolder.currentStepIndex.value,
                    currentLoc = NavigationStateHolder.currentLocation.value,
                    isMuted = NavigationStateHolder.isMuted.value
                )
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        startForeground(
                            NOTIFICATION_ID,
                            initial,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                        )
                    } else {
                        startForeground(NOTIFICATION_ID, initial)
                    }
                }.onFailure {
                    stopSelf()
                    return START_NOT_STICKY
                }
                startObservingNavigation()
                return START_STICKY
            }
        }
    }

    private fun startObservingNavigation() {
        if (observeJob?.isActive == true) return
        observeJob = serviceScope.launch {
            combine(
                NavigationStateHolder.isNavigating,
                NavigationStateHolder.activeRoute,
                NavigationStateHolder.currentStepIndex,
                NavigationStateHolder.currentLocation,
                NavigationStateHolder.isMuted
            ) { isNav, route, stepIdx, loc, muted ->
                NavSnapshot(isNav, route, stepIdx, loc, muted)
            }.collect { snap ->
                if (!snap.isNavigating || NavigationStateHolder.isCarNavigationActive) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return@collect
                }
                val now = System.currentTimeMillis()
                val importantChange = snap.stepIndex != lastStepIndex || snap.isMuted != lastMutedState
                if (importantChange || (now - lastUpdateMs) >= UPDATE_INTERVAL_MS) {
                    lastUpdateMs = now
                    lastStepIndex = snap.stepIndex
                    lastMutedState = snap.isMuted
                    val nm = getSystemService(NotificationManager::class.java)
                    nm?.notify(
                        NOTIFICATION_ID,
                        buildNotification(snap.route, snap.stepIndex, snap.loc, snap.isMuted)
                    )
                }
            }
        }
    }

    private fun updateNotificationNow() {
        lastUpdateMs = System.currentTimeMillis()
        lastMutedState = NavigationStateHolder.isMuted.value
        val nm = getSystemService(NotificationManager::class.java)
        nm?.notify(
            NOTIFICATION_ID,
            buildNotification(
                route = NavigationStateHolder.activeRoute.value,
                stepIndex = NavigationStateHolder.currentStepIndex.value,
                currentLoc = NavigationStateHolder.currentLocation.value,
                isMuted = NavigationStateHolder.isMuted.value
            )
        )
    }

    private fun buildNotification(
        route: RouteResult?,
        stepIndex: Int,
        currentLoc: LocationPoint?,
        isMuted: Boolean
    ): Notification {
        val (title, text) = formatNotificationContent(route, stepIndex, currentLoc)

        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val muteIntent = Intent(this, NavigationForegroundService::class.java).apply {
            action = ACTION_TOGGLE_MUTE
        }
        val mutePendingIntent = PendingIntent.getService(
            this,
            1,
            muteIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, NavigationForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            2,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val muteLabel = if (isMuted) "Ton an" else "Ton aus"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(contentPendingIntent)
            .addAction(0, muteLabel, mutePendingIntent)
            .addAction(0, "Beenden", stopPendingIntent)
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Aktive Navigation",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Zeigt den nächsten Abbiegehinweis und die Ankunftszeit während der Fahrt an."
                    setShowBadge(false)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    override fun onDestroy() {
        observeJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private data class NavSnapshot(
        val isNavigating: Boolean,
        val route: RouteResult?,
        val stepIndex: Int,
        val loc: LocationPoint?,
        val isMuted: Boolean
    )

    companion object {
        const val CHANNEL_ID = "nagivator_active_navigation"
        const val NOTIFICATION_ID = 4102
        const val ACTION_START = "com.example.nagivator.action.NAV_START"
        const val ACTION_STOP = "com.example.nagivator.action.NAV_STOP"
        const val ACTION_TOGGLE_MUTE = "com.example.nagivator.action.NAV_TOGGLE_MUTE"
        private const val UPDATE_INTERVAL_MS = 1_500L

        fun start(context: Context) {
            runCatching {
                val intent = Intent(context, NavigationForegroundService::class.java).apply {
                    action = ACTION_START
                }
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun stop(context: Context) {
            runCatching {
                val intent = Intent(context, NavigationForegroundService::class.java)
                context.stopService(intent)
            }
        }

        /**
         * Pure formatter returning `(title, body)` for the persistent navigation notification.
         */
        fun formatNotificationContent(
            route: RouteResult?,
            stepIndex: Int,
            currentLoc: LocationPoint?,
            nowMs: Long = System.currentTimeMillis()
        ): Pair<String, String> {
            if (route == null || route.steps.isEmpty()) {
                return "Navigation aktiv" to "Warte auf Routendaten…"
            }
            val safeIdx = stepIndex.coerceIn(0, route.steps.lastIndex)
            val isLastStep = safeIdx == route.steps.lastIndex && safeIdx > 0
            val currentStep = route.steps[safeIdx]

            val title = if (isLastStep) {
                "Ziel erreicht"
            } else {
                val distMeters = if (currentLoc != null && currentStep.maneuverLocation != null) {
                    CarNavigationHelper.haversineMeters(
                        currentLoc.latitude, currentLoc.longitude,
                        currentStep.maneuverLocation.latitude, currentStep.maneuverLocation.longitude
                    )
                } else {
                    currentStep.distanceMeters
                }
                val distStr = if (distMeters >= 1_000.0) {
                    String.format(Locale.GERMANY, "In %.1f km", distMeters / 1_000.0)
                } else {
                    val rounded = ((distMeters / 10.0).roundToInt() * 10).coerceAtLeast(0)
                    "In $rounded m"
                }
                val instr = currentStep.instruction.ifBlank { "Dem Weg folgen" }
                "$distStr • $instr"
            }

            val remainingMeters = if (route.geometryPoints.isNotEmpty() && currentLoc != null) {
                CarNavigationHelper.remainingPolylineMeters(currentLoc, route.geometryPoints)
            } else {
                route.totalDistanceMeters
            }
            val baseRemainingSec = CarNavigationHelper.estimateRemainingSeconds(route, remainingMeters)
            val remainingSec = (baseRemainingSec + route.trafficDelaySeconds.coerceAtLeast(0)).coerceAtLeast(0.0)
            val remainingMin = (remainingSec / 60.0).roundToInt().coerceAtLeast(0)
            val durationStr = if (remainingMin >= 60) {
                "${remainingMin / 60} Std. ${remainingMin % 60} Min."
            } else {
                "$remainingMin Min."
            }
            val distTotalStr = if (remainingMeters >= 1_000.0) {
                String.format(Locale.GERMANY, "%.1f km", remainingMeters / 1_000.0)
            } else {
                "${remainingMeters.roundToInt()} m"
            }
            val etaMs = nowMs + (remainingSec * 1_000.0).toLong()
            val etaStr = SimpleDateFormat("HH:mm", Locale.GERMANY).format(Date(etaMs))
            val jamSuffix = if (route.trafficDelayMinutes >= 3) {
                " (+${route.trafficDelayMinutes} Min. Stau)"
            } else {
                ""
            }
            return title to "$durationStr • $distTotalStr • Ankunft $etaStr Uhr$jamSuffix"
        }
    }
}
