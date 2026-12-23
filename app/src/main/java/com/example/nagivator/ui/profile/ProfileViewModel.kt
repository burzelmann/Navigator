package com.example.nagivator.ui.profile

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.nagivator.car.surface.MapPerspective
import com.example.nagivator.data.local.entity.LearnedRouteEntity
import com.example.nagivator.data.local.entity.UserRoadClosureEntity
import com.example.nagivator.data.repository.AppThemeMode
import com.example.nagivator.data.repository.LearnedRouteRepository
import com.example.nagivator.data.repository.LearnedSpeedProfile
import com.example.nagivator.data.repository.MapColorScheme
import com.example.nagivator.data.repository.SpeedProfileRepository
import com.example.nagivator.data.repository.TouristModeFrequency
import com.example.nagivator.data.repository.TripDiagnosticLogger
import com.example.nagivator.data.repository.UserRoadClosureRepository
import com.example.nagivator.data.repository.UserSettings
import com.example.nagivator.data.repository.UserSettingsRepository
import com.example.nagivator.data.repository.VoiceSpeechRate
import com.example.nagivator.domain.model.SpeedPreference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ProfileViewModel(application: Application) : AndroidViewModel(application) {
    val userSettingsRepository = UserSettingsRepository.getInstance(application)
    private val learnedRouteRepository = LearnedRouteRepository.getInstance(application)
    private val speedProfileRepository = SpeedProfileRepository.getInstance(application)
    private val tripLogger = TripDiagnosticLogger.getInstance(application)
    private val userClosureRepository = UserRoadClosureRepository.getInstance(application)
    val settings: StateFlow<UserSettings> = userSettingsRepository.settings
    val learnedRoutes: StateFlow<List<LearnedRouteEntity>> = learnedRouteRepository.allLearnedRoutes
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val userClosures: StateFlow<List<UserRoadClosureEntity>> = userClosureRepository.observeActiveClosures()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val speedProfile: StateFlow<LearnedSpeedProfile> = speedProfileRepository.profile
    private val _tripLogs = MutableStateFlow(tripLogger.listLogEntries())
    val tripLogs: StateFlow<List<TripDiagnosticLogger.TripLogEntry>> = _tripLogs.asStateFlow()
    private val _tripLogCount = MutableStateFlow(_tripLogs.value.size)
    val tripLogCount: StateFlow<Int> = _tripLogCount.asStateFlow()

    init {
        viewModelScope.launch {
            runCatching { learnedRouteRepository.cleanupAndBackfillExisting() }
        }
    }

    fun setFootSpeed(pref: SpeedPreference) {
        userSettingsRepository.setFootSpeed(pref)
    }

    fun setCarSpeed(pref: SpeedPreference) {
        userSettingsRepository.setCarSpeed(pref)
    }

    fun setThemeMode(mode: AppThemeMode) {
        userSettingsRepository.setThemeMode(mode)
    }

    fun setMapColorScheme(scheme: MapColorScheme) {
        userSettingsRepository.setMapColorScheme(scheme)
    }

    fun setDynamicZoomEnabled(enabled: Boolean) {
        userSettingsRepository.setDynamicZoomEnabled(enabled)
    }

    fun setShowRoadSignals(enabled: Boolean) {
        userSettingsRepository.setShowRoadSignals(enabled)
    }

    fun setCarMapPerspective(perspective: MapPerspective) {
        userSettingsRepository.setCarMapPerspective(perspective)
    }

    fun setVoiceMuted(muted: Boolean) {
        userSettingsRepository.setVoiceMuted(muted)
    }

    fun setVoiceName(name: String?) {
        userSettingsRepository.setVoiceName(name)
    }

    fun setVoiceSpeechRate(rate: VoiceSpeechRate) {
        userSettingsRepository.setVoiceSpeechRate(rate)
    }

    fun setLearnPreferredRoutes(enabled: Boolean) {
        userSettingsRepository.setLearnPreferredRoutes(enabled)
    }

    fun setOfflineModeEnabled(enabled: Boolean) {
        userSettingsRepository.setOfflineModeEnabled(enabled)
    }

    fun setTankerkoenigApiKey(apiKey: String) {
        userSettingsRepository.setTankerkoenigApiKey(apiKey)
    }

    fun setFuelType(type: com.example.nagivator.data.repository.FuelType?) {
        userSettingsRepository.setFuelType(type)
    }

    fun setFuelSearchRadiusKm(radiusKm: Int) {
        userSettingsRepository.setFuelSearchRadiusKm(radiusKm)
    }

    fun setLearnSpeedProfileEnabled(enabled: Boolean) {
        userSettingsRepository.setLearnSpeedProfileEnabled(enabled)
    }

    fun resetSpeedProfile() {
        speedProfileRepository.reset()
    }

    fun setTripDiagnosticLogEnabled(enabled: Boolean) {
        userSettingsRepository.setTripDiagnosticLogEnabled(enabled)
    }

    fun setAdvancedSettingsEnabled(enabled: Boolean) {
        userSettingsRepository.setAdvancedSettingsEnabled(enabled)
    }

    fun setTouristModeEnabled(enabled: Boolean) {
        userSettingsRepository.setTouristModeEnabled(enabled)
    }

    fun setTouristModeFrequency(frequency: TouristModeFrequency) {
        userSettingsRepository.setTouristModeFrequency(frequency)
    }

    fun setTomTomApiKey(apiKey: String) {
        userSettingsRepository.setTomTomApiKey(apiKey)
    }

    fun setAvoidMotorways(enabled: Boolean) {
        userSettingsRepository.setAvoidMotorways(enabled)
    }

    fun setAvoidTolls(enabled: Boolean) {
        userSettingsRepository.setAvoidTolls(enabled)
    }

    fun setAvoidFerries(enabled: Boolean) {
        userSettingsRepository.setAvoidFerries(enabled)
    }

    fun setShowTrafficFlowLayer(enabled: Boolean) {
        userSettingsRepository.setShowTrafficFlowLayer(enabled)
    }

    fun setAutoAcceptTrafficDetours(enabled: Boolean) {
        userSettingsRepository.setAutoAcceptTrafficDetours(enabled)
    }

    fun setWarnRoadHazards(enabled: Boolean) {
        userSettingsRepository.setWarnRoadHazards(enabled)
    }

    fun deleteUserClosure(id: Long) {
        viewModelScope.launch {
            userClosureRepository.deleteClosure(id)
        }
    }

    fun deleteAllUserClosures() {
        viewModelScope.launch {
            userClosureRepository.deleteAll()
        }
    }

    fun refreshTripLogCount() {
        val entries = tripLogger.listLogEntries()
        _tripLogs.value = entries
        _tripLogCount.value = entries.size
    }

    fun readLatestTripLog(): String? = tripLogger.readLatestLogText()

    fun readAllTripLogs(): String? = tripLogger.readAllLogsText()

    fun readTripLog(fileName: String): String? = tripLogger.readLogText(fileName)

    fun exportLatestTripLogToDownloads(): Result<String> = tripLogger.exportLatestLogToDownloads()

    fun exportAllTripLogsToDownloads(): Result<String> = tripLogger.exportAllLogsToDownloads()

    fun deleteAllTripLogs() {
        tripLogger.deleteAllLogs()
        _tripLogs.value = emptyList()
        _tripLogCount.value = 0
    }

    fun deleteLearnedRoute(id: Long) {
        viewModelScope.launch {
            learnedRouteRepository.deleteById(id)
        }
    }

    fun deleteUnconfirmedLearnedRoutes() {
        viewModelScope.launch {
            learnedRouteRepository.deleteUnconfirmed()
        }
    }

    fun deleteAllLearnedRoutes() {
        viewModelScope.launch {
            learnedRouteRepository.deleteAll()
        }
    }
}
