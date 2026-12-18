package com.example.nagivator.ui.profile

import com.example.nagivator.data.repository.AppThemeMode
import com.example.nagivator.data.repository.FuelType
import com.example.nagivator.data.repository.MapColorScheme
import com.example.nagivator.data.repository.UserSettings
import com.example.nagivator.data.repository.VoiceSpeechRate
import com.example.nagivator.domain.model.SpeedPreference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSummaryFormatterTest {

    @Test
    fun `appearanceSummary reflects theme, color scheme and auto zoom`() {
        val settings = UserSettings(
            themeMode = AppThemeMode.AMBIENT_LIGHT,
            mapColorScheme = MapColorScheme.GRAPHITE,
            dynamicZoomEnabled = true
        )
        assertEquals(
            "Außenlicht • Graphit • Auto-Zoom an",
            SettingsSummaryFormatter.appearanceSummary(settings)
        )

        val noZoom = settings.copy(dynamicZoomEnabled = false, themeMode = AppThemeMode.DARK)
        assertEquals(
            "Immer dunkel • Graphit • Auto-Zoom aus",
            SettingsSummaryFormatter.appearanceSummary(noZoom)
        )
    }

    @Test
    fun `voiceSummary handles muted, default HD voice and custom voice`() {
        val muted = UserSettings(voiceMuted = true)
        assertEquals("Stummgeschaltet", SettingsSummaryFormatter.voiceSummary(muted, "Anna"))

        val defaultVoice = UserSettings(voiceMuted = false, voiceSpeechRate = VoiceSpeechRate.NORMAL)
        assertEquals(
            "Aktiv • Auto (Beste HD) • Normal",
            SettingsSummaryFormatter.voiceSummary(defaultVoice, null)
        )

        val customVoice = UserSettings(voiceMuted = false, voiceSpeechRate = VoiceSpeechRate.BRISK)
        assertEquals(
            "Aktiv • DE HD • Zügig",
            SettingsSummaryFormatter.voiceSummary(customVoice, "DE HD")
        )
    }

    @Test
    fun `navigationSummary combines car and foot speeds`() {
        val settings = UserSettings(
            carSpeed = SpeedPreference.FAST,
            footSpeed = SpeedPreference.SLOW
        )
        assertEquals(
            "Auto: Schnell • Zu Fuß: Langsam",
            SettingsSummaryFormatter.navigationSummary(settings)
        )

        val withTouristMode = settings.copy(touristModeEnabled = true)
        assertEquals(
            "Auto: Schnell • Zu Fuß: Langsam • Reiseführer an",
            SettingsSummaryFormatter.navigationSummary(withTouristMode)
        )
    }

    @Test
    fun `offlineSummary formats mode, counts and German MB`() {
        val online = UserSettings(offlineModeEnabled = false)
        assertEquals(
            "Online • 2 Regionen • 4 Kacheln • 184,5 MB",
            SettingsSummaryFormatter.offlineSummary(online, 2, 4, 184.5)
        )

        val offline = UserSettings(offlineModeEnabled = true)
        assertEquals(
            "Offline • 1 Regionen • 2 Kacheln • 0,0 MB",
            SettingsSummaryFormatter.offlineSummary(offline, 1, 2, 0.0)
        )
    }

    @Test
    fun `learningSummary handles disabled vs active learning states`() {
        val off = UserSettings()
        assertEquals("Aus", SettingsSummaryFormatter.learningSummary(off, 0, 0))

        val routesOnly = UserSettings(learnPreferredRoutes = true)
        assertEquals(
            "Strecken an (3)",
            SettingsSummaryFormatter.learningSummary(routesOnly, 3, 0)
        )

        val both = UserSettings(learnPreferredRoutes = true, learnSpeedProfileEnabled = true)
        assertEquals(
            "Strecken an (2) • Tempo an (45)",
            SettingsSummaryFormatter.learningSummary(both, 2, 45)
        )
    }

    @Test
    fun `fuelSummary handles unconfigured, key-only and configured states`() {
        assertEquals(
            "Nicht eingerichtet",
            SettingsSummaryFormatter.fuelSummary(UserSettings())
        )

        val keyOnly = UserSettings(tankerkoenigApiKey = "abc-123", fuelType = null)
        assertEquals(
            "API-Key gespeichert • Sorte wählen",
            SettingsSummaryFormatter.fuelSummary(keyOnly)
        )

        val configured = UserSettings(
            tankerkoenigApiKey = "abc-123",
            fuelType = FuelType.E10,
            fuelSearchRadiusKm = 15
        )
        assertEquals(
            "Aktiv • Super E10 (15 km)",
            SettingsSummaryFormatter.fuelSummary(configured)
        )
    }

    @Test
    fun `diagnosticsSummary handles singular, plural and toggle state`() {
        assertEquals(
            "Diagnose-Log Aus • 0 Protokolle",
            SettingsSummaryFormatter.diagnosticsSummary(UserSettings(tripDiagnosticLogEnabled = false), 0)
        )
        assertEquals(
            "Diagnose-Log Aktiv • 1 Protokoll",
            SettingsSummaryFormatter.diagnosticsSummary(UserSettings(tripDiagnosticLogEnabled = true), 1)
        )
        assertEquals(
            "Diagnose-Log Aktiv • 4 Protokolle",
            SettingsSummaryFormatter.diagnosticsSummary(UserSettings(tripDiagnosticLogEnabled = true), 4)
        )
    }

    @Test
    fun `trafficClosuresSummary reflects open-data, TomTom and local closure count`() {
        assertEquals(
            "Open-Data • Keine Sperrungen",
            SettingsSummaryFormatter.trafficClosuresSummary(UserSettings(), 0)
        )
        assertEquals(
            "Open-Data • 1 eigene Sperrung",
            SettingsSummaryFormatter.trafficClosuresSummary(UserSettings(), 1)
        )
        assertEquals(
            "TomTom aktiv • 2 eigene Sperrungen",
            SettingsSummaryFormatter.trafficClosuresSummary(UserSettings(tomtomApiKey = "tt-key"), 2)
        )
    }

    @Test
    fun `advancedToggleSubtitle highlights active advanced features`() {
        val allOff = SettingsSummaryFormatter.advancedToggleSubtitle(UserSettings(), 0, 0, 0)
        assertEquals("Lernfunktionen, Verkehr, Tankpreise, Diagnose", allOff)

        val activeFeatures = SettingsSummaryFormatter.advancedToggleSubtitle(
            settings = UserSettings(
                tomtomApiKey = "tt-key",
                tankerkoenigApiKey = "key",
                fuelType = FuelType.DIESEL,
                tripDiagnosticLogEnabled = true
            ),
            learnedRouteCount = 2,
            tripLogCount = 1,
            userClosureCount = 1
        )
        assertTrue(activeFeatures.contains("Lernfunktionen (aktiv)"))
        assertTrue(activeFeatures.contains("Verkehr (aktiv)"))
        assertTrue(activeFeatures.contains("Tankpreise (aktiv)"))
        assertTrue(activeFeatures.contains("Diagnose (aktiv)"))
    }
}
