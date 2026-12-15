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
        val base = "Auto: ${settings.carSpeed.label} • Zu Fuß: ${settings.footSpeed.label}"
        return if (settings.touristModeEnabled) "$base • Reiseführer an" else base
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

    fun advancedToggleSubtitle(
        settings: UserSettings,
        learnedRouteCount: Int,
        tripLogCount: Int
    ): String {
        val learningActive = settings.learnPreferredRoutes || settings.learnSpeedProfileEnabled || learnedRouteCount > 0
        val learningTag = if (learningActive) " (aktiv)" else ""
        val fuelTag = if (settings.isFuelSearchConfigured) " (aktiv)" else ""
        val diagTag = if (settings.tripDiagnosticLogEnabled || tripLogCount > 0) " (aktiv)" else ""
        return "Lernfunktionen$learningTag, Tankpreise$fuelTag, Diagnose-Log$diagTag"
    }
}
