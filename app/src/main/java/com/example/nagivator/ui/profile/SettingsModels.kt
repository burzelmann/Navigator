package com.example.nagivator.ui.profile

import com.example.nagivator.data.repository.UserSettings
import java.util.Locale

enum class SettingsCategory(
    val title: String,
    val isAdvanced: Boolean
) {
    APPEARANCE_MAP("Darstellung & Karte", false),
    VOICE("Sprachausgabe & Stimme", false),
    NAVIGATION("Navigation", false),
    OFFLINE("Offline-Karten & Modus", false),
    LEARNING("Lernfunktionen (Auto)", true),
    TRAFFIC_CLOSURES("Verkehr & Sperrungen", true),
    FUEL("Tankpreise (Tankerkönig)", true),
    DIAGNOSTICS("Diagnose & Protokolle", true)
}

object SettingsSummaryFormatter {

    fun appearanceSummary(settings: UserSettings): String {
        val zoomLabel = if (settings.dynamicZoomEnabled) "Auto-Zoom an" else "Auto-Zoom aus"
        return "${settings.themeMode.label} • ${settings.mapColorScheme.label} • $zoomLabel"
    }

    fun voiceSummary(settings: UserSettings, availableVoiceLabel: String?): String {
        if (settings.voiceMuted) return "Stummgeschaltet"
        val voice = availableVoiceLabel?.takeIf { it.isNotBlank() } ?: "Auto (Beste HD)"
        return "Aktiv • $voice • ${settings.voiceSpeechRate.label}"
    }

    fun navigationSummary(settings: UserSettings): String {
        val parts = mutableListOf("Auto: ${settings.carSpeed.label}", "Zu Fuß: ${settings.footSpeed.label}")
        if (settings.touristModeEnabled) parts.add("Reiseführer an")
        if (settings.avoidanceOptions.hasAnyAvoidance) {
            val avoided = buildList {
                if (settings.avoidMotorways) add("Autobahn")
                if (settings.avoidTolls) add("Maut")
                if (settings.avoidFerries) add("Fähre")
            }.joinToString(", ")
            parts.add("Ohne $avoided")
        }
        return parts.joinToString(" • ")
    }

    fun offlineSummary(
        settings: UserSettings,
        regionCount: Int,
        routingCount: Int,
        totalMB: Double
    ): String {
        val mode = if (settings.offlineModeEnabled) "Offline" else "Online"
        val storage = String.format(Locale.GERMANY, "%.1f MB", totalMB)
        return "$mode • $regionCount Regionen • $routingCount Kacheln • $storage"
    }

    fun learningSummary(
        settings: UserSettings,
        learnedRouteCount: Int,
        speedSamples: Int
    ): String {
        if (!settings.learnPreferredRoutes &&
            !settings.learnSpeedProfileEnabled &&
            learnedRouteCount == 0 &&
            speedSamples == 0
        ) {
            return "Aus"
        }
        val parts = buildList {
            if (settings.learnPreferredRoutes || learnedRouteCount > 0) {
                val state = if (settings.learnPreferredRoutes) "an" else "aus"
                add("Strecken $state ($learnedRouteCount)")
            }
            if (settings.learnSpeedProfileEnabled || speedSamples > 0) {
                val state = if (settings.learnSpeedProfileEnabled) "an" else "aus"
                add("Tempo $state ($speedSamples)")
            }
        }
        return parts.joinToString(" • ")
    }

    fun fuelSummary(settings: UserSettings): String {
        return when {
            settings.isFuelSearchConfigured ->
                "Aktiv • ${settings.fuelType?.label} (${settings.fuelSearchRadiusKm} km)"
            settings.tankerkoenigApiKey.isNotBlank() ->
                "API-Key gespeichert • Sorte wählen"
            else -> "Nicht eingerichtet"
        }
    }

    fun diagnosticsSummary(settings: UserSettings, tripLogCount: Int): String {
        val status = if (settings.tripDiagnosticLogEnabled) "Aktiv" else "Aus"
        val logs = if (tripLogCount == 1) "1 Protokoll" else "$tripLogCount Protokolle"
        return "Diagnose-Log $status • $logs"
    }

    fun trafficClosuresSummary(settings: UserSettings, userClosureCount: Int): String {
        val trafficSource = if (settings.isTomTomTrafficConfigured) "TomTom aktiv" else "Open-Data"
        val closures = when (userClosureCount) {
            0 -> "Keine Sperrungen"
            1 -> "1 eigene Sperrung"
            else -> "$userClosureCount eigene Sperrungen"
        }
        return "$trafficSource • $closures"
    }

    fun advancedToggleSubtitle(
        settings: UserSettings,
        learnedRouteCount: Int,
        tripLogCount: Int,
        userClosureCount: Int = 0
    ): String {
        val learningActive = settings.learnPreferredRoutes || settings.learnSpeedProfileEnabled || learnedRouteCount > 0
        val learningTag = if (learningActive) " (aktiv)" else ""
        val trafficTag = if (settings.isTomTomTrafficConfigured || userClosureCount > 0) " (aktiv)" else ""
        val fuelTag = if (settings.isFuelSearchConfigured) " (aktiv)" else ""
        val diagTag = if (settings.tripDiagnosticLogEnabled || tripLogCount > 0) " (aktiv)" else ""
        return "Lernfunktionen$learningTag, Verkehr$trafficTag, Tankpreise$fuelTag, Diagnose$diagTag"
    }
}
