package com.example.nagivator.data.repository

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import com.example.nagivator.domain.NavigationStateHolder
import com.example.nagivator.domain.SolarPositionHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Pure JVM hysteresis + debounce state machine for hardware ambient light readings (lux),
 * preventing map flicker from brief shadows, bridges, or a hand passing over the display.
 */
class AmbientLightHysteresis(
    private val darkThresholdLux: Float = 25f,
    private val lightThresholdLux: Float = 120f,
    private val darkConfirmMs: Long = 2_000L,
    private val lightConfirmMs: Long = 2_500L
) {
    var isSensorDark: Boolean = false
        private set

    private var candidateDarkSinceMs: Long? = null
    private var candidateLightSinceMs: Long? = null

    fun onLuxSample(lux: Float, nowMs: Long): Boolean {
        if (!isSensorDark) {
            candidateLightSinceMs = null
            if (lux <= darkThresholdLux) {
                val since = candidateDarkSinceMs ?: nowMs.also { candidateDarkSinceMs = it }
                if (nowMs - since >= darkConfirmMs) {
                    isSensorDark = true
                    candidateDarkSinceMs = null
                }
            } else {
                candidateDarkSinceMs = null
            }
        } else {
            candidateDarkSinceMs = null
            if (lux >= lightThresholdLux) {
                val since = candidateLightSinceMs ?: nowMs.also { candidateLightSinceMs = it }
                if (nowMs - since >= lightConfirmMs) {
                    isSensorDark = false
                    candidateLightSinceMs = null
                }
            } else {
                candidateLightSinceMs = null
            }
        }
        return isSensorDark
    }

    fun reset() {
        isSensorDark = false
        candidateDarkSinceMs = null
        candidateLightSinceMs = null
    }
}

/**
 * Combines hardware [Sensor.TYPE_LIGHT] (tunnels, parking garages) with offline [SolarPositionHelper]
 * (sunset/sunrise) to drive [AppThemeMode.AMBIENT_LIGHT] on the smartphone.
 * Only registers the hardware sensor while [start] is active (0 battery impact in other modes).
 */
class AmbientLightMonitor(context: Context) : SensorEventListener {

    private val sensorManager = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val lightSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_LIGHT)
    private val hysteresis = AmbientLightHysteresis()
    private val mainHandler = Handler(Looper.getMainLooper())

    private var isStarted = false
    private var lastSolarDark = false

    private val _isDarkAmbient = MutableStateFlow(computeAstronomicalDark())
    val isDarkAmbient: StateFlow<Boolean> = _isDarkAmbient.asStateFlow()

    private val solarTickRunnable = object : Runnable {
        override fun run() {
            if (!isStarted) return
            updateCombinedState()
            mainHandler.postDelayed(this, SOLAR_CHECK_INTERVAL_MS)
        }
    }

    fun start() {
        if (isStarted) return
        isStarted = true
        hysteresis.reset()
        updateCombinedState()
        lightSensor?.let { sensor ->
            sensorManager?.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        }
        mainHandler.removeCallbacks(solarTickRunnable)
        mainHandler.postDelayed(solarTickRunnable, SOLAR_CHECK_INTERVAL_MS)
    }

    fun stop() {
        if (!isStarted) return
        isStarted = false
        sensorManager?.unregisterListener(this)
        mainHandler.removeCallbacks(solarTickRunnable)
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (!isStarted || event == null || event.values.isEmpty()) return
        val lux = event.values[0]
        if (!lux.isFinite() || lux < 0f) return
        hysteresis.onLuxSample(lux, System.currentTimeMillis())
        updateCombinedState()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun computeAstronomicalDark(): Boolean {
        val loc = NavigationStateHolder.currentLocation.value
        val lat = loc?.latitude ?: DEFAULT_LAT
        val lon = loc?.longitude ?: DEFAULT_LON
        lastSolarDark = SolarPositionHelper.isAstronomicallyDark(
            latitude = lat,
            longitude = lon,
            epochMillis = System.currentTimeMillis(),
            previouslyDark = lastSolarDark
        )
        return lastSolarDark
    }

    private fun updateCombinedState() {
        val solarDark = computeAstronomicalDark()
        _isDarkAmbient.value = solarDark || hysteresis.isSensorDark
    }

    companion object {
        private const val SOLAR_CHECK_INTERVAL_MS = 60_000L
        private const val DEFAULT_LAT = 51.5
        private const val DEFAULT_LON = 7.0
    }
}
