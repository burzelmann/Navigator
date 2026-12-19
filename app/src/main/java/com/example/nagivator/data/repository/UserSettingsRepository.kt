package com.example.nagivator.data.repository

import android.content.Context
import android.content.SharedPreferences
import com.example.nagivator.car.surface.MapPerspective
import com.example.nagivator.domain.NavigationStateHolder
import com.example.nagivator.domain.model.RouteAvoidanceOptions
import com.example.nagivator.domain.model.SpeedPreference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class AppThemeMode(val label: String) {
    SYSTEM("System"),
    AMBIENT_LIGHT("Außenlicht"),
    LIGHT("Immer hell"),
    DARK("Immer dunkel")
}

enum class MapColorScheme(val label: String, val description: String) {
    GRAPHITE("Graphit", "Neutrales Dunkelgrau"),
    MIDNIGHT_BLUE("Mitternachtsblau", "Tiefes Blau für Nachtfahrten"),
    WARM_AMBER("Warm-Bernstein", "Augenschonend, wenig Blauanteil"),
    HIGH_CONTRAST("Hochkontrast", "Maximale Straßenerkennung")
}

enum class VoiceSpeechRate(val label: String, val rate: Float) {
    RELAXED("Ruhig", 0.92f),
    NORMAL("Normal", 1.0f),
    BRISK("Zügig", 1.12f)
}

enum class FuelType(val apiValue: String, val label: String) {
    E5("e5", "Super E5"),
    E10("e10", "Super E10"),
    DIESEL("diesel", "Diesel")
}

enum class TouristModeFrequency(
    val label: String,
    val shortLabel: String,
    val minIntervalMs: Long,
    val minDistanceMeters: Double
) {
    DISCREET("Dezent (~15 Min.)", "Dezent", 15L * 60_000L, 18_000.0),
    NORMAL("Normal (~10 Min.)", "Normal", 10L * 60_000L, 12_000.0),
    FREQUENT("Häufig (~5 Min.)", "Häufig", 5L * 60_000L, 6_000.0)
}

data class ParkedCarLocation(
    val latitude: Double,
    val longitude: Double,
    val timestampMs: Long,
    val label: String = "Geparktes Auto"
)

data class UserSettings(
    val footSpeed: SpeedPreference = SpeedPreference.NORMAL,
    val carSpeed: SpeedPreference = SpeedPreference.NORMAL,
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val mapColorScheme: MapColorScheme = MapColorScheme.GRAPHITE,
    val carMapPerspective: MapPerspective = MapPerspective.NORTH_UP,
    val dynamicZoomEnabled: Boolean = true,
    val showRoadSignals: Boolean = true,
    val voiceMuted: Boolean = false,
    val voiceName: String? = null,
    val voiceSpeechRate: VoiceSpeechRate = VoiceSpeechRate.NORMAL,
    val learnPreferredRoutes: Boolean = false,
    val learnSpeedProfileEnabled: Boolean = false,
    val tripDiagnosticLogEnabled: Boolean = false,
    val offlineModeEnabled: Boolean = false,
    val parkedCar: ParkedCarLocation? = null,
    val tankerkoenigApiKey: String = "",
    val fuelType: FuelType? = null,
    val fuelSearchRadiusKm: Int = 10,
    val advancedSettingsEnabled: Boolean = false,
    val touristModeEnabled: Boolean = false,
    val touristModeFrequency: TouristModeFrequency = TouristModeFrequency.NORMAL,
    val tomtomApiKey: String = "",
    val avoidMotorways: Boolean = false,
    val avoidTolls: Boolean = false,
    val avoidFerries: Boolean = false,
    val showTrafficFlowLayer: Boolean = true,
    val autoAcceptTrafficDetours: Boolean = false,
    val warnRoadHazards: Boolean = true
) {
    val avoidanceOptions: RouteAvoidanceOptions
        get() = RouteAvoidanceOptions(
            avoidMotorways = avoidMotorways,
            avoidTolls = avoidTolls,
            avoidFerries = avoidFerries
        )

    val isTrafficFlowActive: Boolean
        get() = isTomTomTrafficConfigured && showTrafficFlowLayer && !offlineModeEnabled

    val isFuelSearchConfigured: Boolean
        get() = tankerkoenigApiKey.isNotBlank() && fuelType != null

    val isTomTomTrafficConfigured: Boolean
        get() = tomtomApiKey.isNotBlank()
}

class UserSettingsRepository private constructor(context: Context) : SharedPreferences.OnSharedPreferenceChangeListener {
    private val prefs = context.applicationContext.getSharedPreferences("user_settings_prefs", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<UserSettings> = _settings.asStateFlow()

    init {
        prefs.registerOnSharedPreferenceChangeListener(this)
        NavigationStateHolder.setMuted(_settings.value.voiceMuted)
        isOfflineModeEnabled = _settings.value.offlineModeEnabled
        isLearnSpeedProfileEnabled = _settings.value.learnSpeedProfileEnabled
        isTripDiagnosticLogEnabled = _settings.value.tripDiagnosticLogEnabled
        tomtomApiKeyCache = _settings.value.tomtomApiKey
        defaultAvoidanceCache = _settings.value.avoidanceOptions
        applyMapLibreConnectivity(!_settings.value.offlineModeEnabled)
    }

    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        val loaded = loadSettings()
        _settings.value = loaded
        NavigationStateHolder.setMuted(loaded.voiceMuted)
        isOfflineModeEnabled = loaded.offlineModeEnabled
        isLearnSpeedProfileEnabled = loaded.learnSpeedProfileEnabled
        isTripDiagnosticLogEnabled = loaded.tripDiagnosticLogEnabled
        tomtomApiKeyCache = loaded.tomtomApiKey
        defaultAvoidanceCache = loaded.avoidanceOptions
        applyMapLibreConnectivity(!loaded.offlineModeEnabled)
    }

    private fun loadSettings(): UserSettings {
        val footName = prefs.getString("foot_speed", SpeedPreference.NORMAL.name)
        val carName = prefs.getString("car_speed", SpeedPreference.NORMAL.name)
        val themeName = prefs.getString("theme_mode", AppThemeMode.SYSTEM.name)
        val schemeName = prefs.getString("map_color_scheme", MapColorScheme.GRAPHITE.name)
        val perspectiveName = prefs.getString("car_map_perspective", MapPerspective.NORTH_UP.name)
        val dynamicZoom = prefs.getBoolean("dynamic_zoom_enabled", true)
        val showRoadSignals = prefs.getBoolean("show_road_signals", true)
        val voiceMuted = prefs.getBoolean("voice_muted", false)
        val voiceName = prefs.getString("voice_name", null)?.takeIf { it.isNotBlank() }
        val voiceRateName = prefs.getString("voice_speech_rate", VoiceSpeechRate.NORMAL.name)
        val learnPreferredRoutes = prefs.getBoolean("learn_preferred_routes", false)
        val learnSpeedProfileEnabled = prefs.getBoolean("learn_speed_profile_enabled", false)
        val tripDiagnosticLogEnabled = prefs.getBoolean("trip_diagnostic_log_enabled", false)
        val offlineModeEnabled = prefs.getBoolean("offline_mode_enabled", false)
        val tankerkoenigApiKey = prefs.getString("tankerkoenig_api_key", "").orEmpty().trim()
        val fuelTypeName = prefs.getString("fuel_type", null)
        val fuelSearchRadiusKm = prefs.getInt("fuel_search_radius_km", 10).coerceIn(5, 25)
        val advancedSettingsEnabled = prefs.getBoolean("advanced_settings_enabled", false)
        val touristModeEnabled = prefs.getBoolean("tourist_mode_enabled", false)
        val touristFreqName = prefs.getString("tourist_mode_frequency", TouristModeFrequency.NORMAL.name)
        val tomtomApiKey = prefs.getString("tomtom_api_key", "").orEmpty().trim()
        val avoidMotorways = prefs.getBoolean("avoid_motorways", false)
        val avoidTolls = prefs.getBoolean("avoid_tolls", false)
        val avoidFerries = prefs.getBoolean("avoid_ferries", false)
        val showTrafficFlowLayer = prefs.getBoolean("show_traffic_flow_layer", true)
        val autoAcceptTrafficDetours = prefs.getBoolean("auto_accept_traffic_detours", false)
        val warnRoadHazards = prefs.getBoolean("warn_road_hazards", true)
        val parkedCar = if (prefs.contains("parked_car_lat") && prefs.contains("parked_car_lon")) {
            ParkedCarLocation(
                latitude = prefs.getFloat("parked_car_lat", 0f).toDouble(),
                longitude = prefs.getFloat("parked_car_lon", 0f).toDouble(),
                timestampMs = prefs.getLong("parked_car_ts", 0L),
                label = prefs.getString("parked_car_label", "Geparktes Auto") ?: "Geparktes Auto"
            )
        } else null

        val foot = try {
            SpeedPreference.valueOf(footName ?: SpeedPreference.NORMAL.name)
        } catch (_: Exception) {
            SpeedPreference.NORMAL
        }

        val car = try {
            SpeedPreference.valueOf(carName ?: SpeedPreference.NORMAL.name)
        } catch (_: Exception) {
            SpeedPreference.NORMAL
        }

        val theme = try {
            AppThemeMode.valueOf(themeName ?: AppThemeMode.SYSTEM.name)
        } catch (_: Exception) {
            AppThemeMode.SYSTEM
        }

        val scheme = try {
            MapColorScheme.valueOf(schemeName ?: MapColorScheme.GRAPHITE.name)
        } catch (_: Exception) {
            MapColorScheme.GRAPHITE
        }

        val perspective = try {
            MapPerspective.valueOf(perspectiveName ?: MapPerspective.NORTH_UP.name)
        } catch (_: Exception) {
            MapPerspective.NORTH_UP
        }

        val voiceRate = try {
            VoiceSpeechRate.valueOf(voiceRateName ?: VoiceSpeechRate.NORMAL.name)
        } catch (_: Exception) {
            VoiceSpeechRate.NORMAL
        }

        val fuelType = fuelTypeName?.let {
            try {
                FuelType.valueOf(it)
            } catch (_: Exception) {
                null
            }
        }

        val touristFrequency = try {
            TouristModeFrequency.valueOf(touristFreqName ?: TouristModeFrequency.NORMAL.name)
        } catch (_: Exception) {
            TouristModeFrequency.NORMAL
        }

        return UserSettings(
            footSpeed = foot,
            carSpeed = car,
            themeMode = theme,
            mapColorScheme = scheme,
            carMapPerspective = perspective,
            dynamicZoomEnabled = dynamicZoom,
            showRoadSignals = showRoadSignals,
            voiceMuted = voiceMuted,
            voiceName = voiceName,
            voiceSpeechRate = voiceRate,
            learnPreferredRoutes = learnPreferredRoutes,
            learnSpeedProfileEnabled = learnSpeedProfileEnabled,
            tripDiagnosticLogEnabled = tripDiagnosticLogEnabled,
            offlineModeEnabled = offlineModeEnabled,
            parkedCar = parkedCar,
            tankerkoenigApiKey = tankerkoenigApiKey,
            fuelType = fuelType,
            fuelSearchRadiusKm = fuelSearchRadiusKm,
            advancedSettingsEnabled = advancedSettingsEnabled,
            touristModeEnabled = touristModeEnabled,
            touristModeFrequency = touristFrequency,
            tomtomApiKey = tomtomApiKey,
            avoidMotorways = avoidMotorways,
            avoidTolls = avoidTolls,
            avoidFerries = avoidFerries,
            showTrafficFlowLayer = showTrafficFlowLayer,
            autoAcceptTrafficDetours = autoAcceptTrafficDetours,
            warnRoadHazards = warnRoadHazards
        )
    }

    fun setTankerkoenigApiKey(apiKey: String) {
        val cleaned = apiKey.trim()
        prefs.edit().putString("tankerkoenig_api_key", cleaned).apply()
        _settings.update { it.copy(tankerkoenigApiKey = cleaned) }
    }

    fun setFuelType(type: FuelType?) {
        if (type == null) {
            prefs.edit().remove("fuel_type").apply()
        } else {
            prefs.edit().putString("fuel_type", type.name).apply()
        }
        _settings.update { it.copy(fuelType = type) }
    }

    fun setFuelSearchRadiusKm(radiusKm: Int) {
        val clamped = radiusKm.coerceIn(5, 25)
        prefs.edit().putInt("fuel_search_radius_km", clamped).apply()
        _settings.update { it.copy(fuelSearchRadiusKm = clamped) }
    }

    fun setAdvancedSettingsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("advanced_settings_enabled", enabled).apply()
        _settings.update { it.copy(advancedSettingsEnabled = enabled) }
    }

    fun setTouristModeEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("tourist_mode_enabled", enabled).apply()
        _settings.update { it.copy(touristModeEnabled = enabled) }
    }

    fun setTouristModeFrequency(frequency: TouristModeFrequency) {
        prefs.edit().putString("tourist_mode_frequency", frequency.name).apply()
        _settings.update { it.copy(touristModeFrequency = frequency) }
    }

    fun setTomTomApiKey(apiKey: String) {
        val cleaned = apiKey.trim()
        tomtomApiKeyCache = cleaned
        prefs.edit().putString("tomtom_api_key", cleaned).apply()
        _settings.update { it.copy(tomtomApiKey = cleaned) }
    }

    fun setFootSpeed(pref: SpeedPreference) {
        prefs.edit().putString("foot_speed", pref.name).apply()
        _settings.update { it.copy(footSpeed = pref) }
    }

    fun setCarSpeed(pref: SpeedPreference) {
        prefs.edit().putString("car_speed", pref.name).apply()
        _settings.update { it.copy(carSpeed = pref) }
    }

    fun setThemeMode(mode: AppThemeMode) {
        prefs.edit().putString("theme_mode", mode.name).apply()
        _settings.update { it.copy(themeMode = mode) }
    }

    fun setMapColorScheme(scheme: MapColorScheme) {
        prefs.edit().putString("map_color_scheme", scheme.name).apply()
        _settings.update { it.copy(mapColorScheme = scheme) }
    }

    fun setCarMapPerspective(perspective: MapPerspective) {
        prefs.edit().putString("car_map_perspective", perspective.name).apply()
        _settings.update { it.copy(carMapPerspective = perspective) }
    }

    fun setDynamicZoomEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("dynamic_zoom_enabled", enabled).apply()
        _settings.update { it.copy(dynamicZoomEnabled = enabled) }
    }

    fun setShowRoadSignals(enabled: Boolean) {
        prefs.edit().putBoolean("show_road_signals", enabled).apply()
        _settings.update { it.copy(showRoadSignals = enabled) }
    }

    fun setVoiceMuted(muted: Boolean) {
        prefs.edit().putBoolean("voice_muted", muted).apply()
        NavigationStateHolder.setMuted(muted)
        _settings.update { it.copy(voiceMuted = muted) }
    }

    fun setVoiceName(name: String?) {
        val clean = name?.takeIf { it.isNotBlank() }
        prefs.edit().apply {
            if (clean == null) remove("voice_name") else putString("voice_name", clean)
        }.apply()
        _settings.update { it.copy(voiceName = clean) }
    }

    fun setVoiceSpeechRate(rate: VoiceSpeechRate) {
        prefs.edit().putString("voice_speech_rate", rate.name).apply()
        _settings.update { it.copy(voiceSpeechRate = rate) }
    }

    fun setLearnPreferredRoutes(enabled: Boolean) {
        prefs.edit().putBoolean("learn_preferred_routes", enabled).apply()
        _settings.update { it.copy(learnPreferredRoutes = enabled) }
    }

    fun setLearnSpeedProfileEnabled(enabled: Boolean) {
        isLearnSpeedProfileEnabled = enabled
        prefs.edit().putBoolean("learn_speed_profile_enabled", enabled).apply()
        _settings.update { it.copy(learnSpeedProfileEnabled = enabled) }
    }

    fun setTripDiagnosticLogEnabled(enabled: Boolean) {
        isTripDiagnosticLogEnabled = enabled
        prefs.edit().putBoolean("trip_diagnostic_log_enabled", enabled).apply()
        _settings.update { it.copy(tripDiagnosticLogEnabled = enabled) }
    }

    fun setOfflineModeEnabled(enabled: Boolean) {
        isOfflineModeEnabled = enabled
        prefs.edit().putBoolean("offline_mode_enabled", enabled).apply()
        applyMapLibreConnectivity(!enabled)
        _settings.update { it.copy(offlineModeEnabled = enabled) }
    }

    fun setAvoidMotorways(enabled: Boolean) {
        prefs.edit().putBoolean("avoid_motorways", enabled).apply()
        _settings.update {
            val updated = it.copy(avoidMotorways = enabled)
            defaultAvoidanceCache = updated.avoidanceOptions
            updated
        }
    }

    fun setAvoidTolls(enabled: Boolean) {
        prefs.edit().putBoolean("avoid_tolls", enabled).apply()
        _settings.update {
            val updated = it.copy(avoidTolls = enabled)
            defaultAvoidanceCache = updated.avoidanceOptions
            updated
        }
    }

    fun setAvoidFerries(enabled: Boolean) {
        prefs.edit().putBoolean("avoid_ferries", enabled).apply()
        _settings.update {
            val updated = it.copy(avoidFerries = enabled)
            defaultAvoidanceCache = updated.avoidanceOptions
            updated
        }
    }

    fun setShowTrafficFlowLayer(enabled: Boolean) {
        prefs.edit().putBoolean("show_traffic_flow_layer", enabled).apply()
        _settings.update { it.copy(showTrafficFlowLayer = enabled) }
    }

    fun setAutoAcceptTrafficDetours(enabled: Boolean) {
        prefs.edit().putBoolean("auto_accept_traffic_detours", enabled).apply()
        _settings.update { it.copy(autoAcceptTrafficDetours = enabled) }
    }

    fun setWarnRoadHazards(enabled: Boolean) {
        prefs.edit().putBoolean("warn_road_hazards", enabled).apply()
        _settings.update { it.copy(warnRoadHazards = enabled) }
    }

    fun saveParkedCar(
        latitude: Double,
        longitude: Double,
        label: String = "Geparktes Auto",
        timestampMs: Long = System.currentTimeMillis()
    ) {
        prefs.edit()
            .putFloat("parked_car_lat", latitude.toFloat())
            .putFloat("parked_car_lon", longitude.toFloat())
            .putLong("parked_car_ts", timestampMs)
            .putString("parked_car_label", label)
            .apply()
        _settings.update {
            it.copy(parkedCar = ParkedCarLocation(latitude, longitude, timestampMs, label))
        }
    }

    fun clearParkedCar() {
        prefs.edit()
            .remove("parked_car_lat")
            .remove("parked_car_lon")
            .remove("parked_car_ts")
            .remove("parked_car_label")
            .apply()
        _settings.update { it.copy(parkedCar = null) }
    }

    companion object {
        @Volatile
        private var INSTANCE: UserSettingsRepository? = null

        @Volatile
        var isOfflineModeEnabled: Boolean = false

        @Volatile
        var isLearnSpeedProfileEnabled: Boolean = false

        @Volatile
        var isTripDiagnosticLogEnabled: Boolean = false

        @Volatile
        var tomtomApiKeyCache: String = ""

        @Volatile
        var defaultAvoidanceCache: RouteAvoidanceOptions = RouteAvoidanceOptions()

        fun applyMapLibreConnectivity(connected: Boolean) {
            runCatching {
                org.maplibre.android.MapLibre.setConnected(connected)
            }
        }

        fun getInstance(context: Context): UserSettingsRepository {
            return INSTANCE ?: synchronized(this) {
                val instance = UserSettingsRepository(context.applicationContext)
                INSTANCE = instance
                instance
            }
        }
    }
}
