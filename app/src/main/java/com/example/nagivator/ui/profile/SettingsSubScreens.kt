package com.example.nagivator.ui.profile

import android.content.Intent
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.LocalGasStation
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.nagivator.car.CarVoiceGuidance
import com.example.nagivator.car.TtsVoiceOption
import com.example.nagivator.car.surface.MapPerspective
import com.example.nagivator.data.local.entity.LearnedRouteEntity
import com.example.nagivator.data.local.entity.UserRoadClosureEntity
import com.example.nagivator.data.repository.AppThemeMode
import com.example.nagivator.data.repository.FuelType
import com.example.nagivator.data.repository.LearnedRouteRepository
import com.example.nagivator.data.repository.LearnedSpeedProfile
import com.example.nagivator.data.repository.MapColorScheme
import com.example.nagivator.data.repository.TouristModeFrequency
import com.example.nagivator.data.repository.UserSettings
import com.example.nagivator.data.repository.VoiceSpeechRate
import com.example.nagivator.domain.model.SpeedPreference

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppearanceMapSettingsScreen(
    settings: UserSettings,
    onSetThemeMode: (AppThemeMode) -> Unit,
    onSetMapColorScheme: (MapColorScheme) -> Unit,
    onSetCarMapPerspective: (MapPerspective) -> Unit,
    onSetDynamicZoomEnabled: (Boolean) -> Unit,
    onSetShowRoadSignals: (Boolean) -> Unit,
    onBack: () -> Unit
) {
    SettingsSubScreenScaffold(
        title = SettingsCategory.APPEARANCE_MAP.title,
        onBack = onBack
    ) {
        SettingsSectionCard(
            title = "Erscheinungsbild & Nacht-Design",
            icon = Icons.Default.DarkMode,
            subtitle = when (settings.themeMode) {
                AppThemeMode.SYSTEM -> "Folgt den Android-Systemeinstellungen"
                AppThemeMode.AMBIENT_LIGHT -> "Schaltet automatisch auf dunkel nach Sonnenuntergang & im Tunnel (Lichtsensor)"
                AppThemeMode.LIGHT -> "Karte & App immer im hellen Design"
                AppThemeMode.DARK -> "Karte & App immer im dunklen Graphit-Design"
            }
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AppThemeMode.entries.forEach { mode ->
                    FilterChip(
                        selected = settings.themeMode == mode,
                        onClick = { onSetThemeMode(mode) },
                        label = { Text(mode.label) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = "Nacht-Farbschema (Karte)",
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = settings.mapColorScheme.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                MapColorScheme.entries.forEach { scheme ->
                    FilterChip(
                        selected = settings.mapColorScheme == scheme,
                        onClick = { onSetMapColorScheme(scheme) },
                        label = { Text(scheme.label) }
                    )
                }
            }
        }

        SettingsSectionCard(
            title = "Kartenansicht & Android Auto",
            icon = Icons.Default.Map
        ) {
            Text(
                text = "Kartenausrichtung (Android Auto)",
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = "Wird für künftige Fahrten gespeichert",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = settings.carMapPerspective == MapPerspective.NORTH_UP,
                    onClick = { onSetCarMapPerspective(MapPerspective.NORTH_UP) },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2)
                ) {
                    Text("Norden oben")
                }
                SegmentedButton(
                    selected = settings.carMapPerspective == MapPerspective.HEADING_UP,
                    onClick = { onSetCarMapPerspective(MapPerspective.HEADING_UP) },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2)
                ) {
                    Text("Fahrtrichtung")
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
            SettingsSwitchRow(
                title = "Dynamischer Auto-Zoom",
                subtitle = "Zoomt bei höherem Tempo automatisch heraus",
                checked = settings.dynamicZoomEnabled,
                onCheckedChange = onSetDynamicZoomEnabled
            )

            Spacer(modifier = Modifier.height(14.dp))
            SettingsSwitchRow(
                title = "Ampeln & Kreuzungen hervorheben",
                subtitle = "Zeigt Ampeln, Stopp-, Vorfahrt- und Kreisverkehr-Symbole",
                checked = settings.showRoadSignals,
                onCheckedChange = onSetShowRoadSignals
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceSettingsScreen(
    settings: UserSettings,
    availableVoices: List<TtsVoiceOption>,
    voiceGuidance: CarVoiceGuidance,
    onSetVoiceMuted: (Boolean) -> Unit,
    onSetVoiceName: (String?) -> Unit,
    onSetVoiceSpeechRate: (VoiceSpeechRate) -> Unit,
    onRequestReloadOnResume: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    SettingsSubScreenScaffold(
        title = SettingsCategory.VOICE.title,
        onBack = onBack
    ) {
        SettingsSectionCard(
            title = "Sprachausgabe",
            icon = Icons.AutoMirrored.Filled.VolumeUp
        ) {
            SettingsSwitchRow(
                title = "Sprachausgabe (Turn-by-Turn)",
                subtitle = if (settings.voiceMuted) {
                    "Stummgeschaltet (Synchron mit Android Auto)"
                } else {
                    "Aktiv (Synchron mit Android Auto)"
                },
                checked = !settings.voiceMuted,
                onCheckedChange = { enabled -> onSetVoiceMuted(!enabled) }
            )

            Spacer(modifier = Modifier.height(12.dp))
            OutlinedButton(
                onClick = { voiceGuidance.speakTestPrompt() },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 8.dp)
                )
                Text("Testansage abspielen (Lautstärke testen)")
            }
        }

        SettingsSectionCard(
            title = "Stimme & Sprechtempo",
            subtitle = if (availableVoices.isEmpty()) {
                "System-Standardstimme aktiv. Über Sprachpakete lassen sich lokale HD-Stimmen nachladen."
            } else {
                "${availableVoices.size} lokale Offline-Stimme(n) erkannt • Tippen zum Probehören"
            }
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                FilterChip(
                    selected = settings.voiceName == null,
                    onClick = {
                        onSetVoiceName(null)
                        voiceGuidance.speakVoicePreview(null, settings.voiceSpeechRate)
                    },
                    label = { Text("Auto (Beste HD)") }
                )
                availableVoices.forEach { voice ->
                    FilterChip(
                        selected = settings.voiceName == voice.name,
                        onClick = {
                            onSetVoiceName(voice.name)
                            voiceGuidance.speakVoicePreview(voice.name, settings.voiceSpeechRate)
                        },
                        label = { Text(voice.shortLabel) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = "Sprechtempo",
                style = MaterialTheme.typography.titleSmall
            )
            Spacer(modifier = Modifier.height(6.dp))
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                VoiceSpeechRate.entries.forEachIndexed { index, rate ->
                    SegmentedButton(
                        selected = settings.voiceSpeechRate == rate,
                        onClick = {
                            onSetVoiceSpeechRate(rate)
                            voiceGuidance.speakVoicePreview(settings.voiceName, rate)
                        },
                        shape = SegmentedButtonDefaults.itemShape(
                            index = index,
                            count = VoiceSpeechRate.entries.size
                        )
                    ) {
                        Text(rate.label)
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            OutlinedButton(
                onClick = {
                    onRequestReloadOnResume()
                    val installIntent = Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)
                    val settingsIntent = Intent("com.android.settings.TTS_SETTINGS")
                    try {
                        context.startActivity(installIntent)
                    } catch (_: Exception) {
                        try {
                            context.startActivity(settingsIntent)
                        } catch (_: Exception) {
                            Toast.makeText(
                                context,
                                "Bitte Android-Einstellungen → Sprachausgabe öffnen",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Default.Download,
                    contentDescription = null,
                    modifier = Modifier.padding(end = 8.dp)
                )
                Text("Offline-Sprachpakete laden / verwalten")
            }
        }
    }
}

@Composable
fun NavigationSettingsScreen(
    settings: UserSettings,
    onSetCarSpeed: (SpeedPreference) -> Unit,
    onSetFootSpeed: (SpeedPreference) -> Unit,
    onSetTouristModeEnabled: (Boolean) -> Unit,
    onSetTouristModeFrequency: (TouristModeFrequency) -> Unit,
    onSetAvoidMotorways: (Boolean) -> Unit,
    onSetAvoidTolls: (Boolean) -> Unit,
    onSetAvoidFerries: (Boolean) -> Unit,
    onBack: () -> Unit
) {
    SettingsSubScreenScaffold(
        title = SettingsCategory.NAVIGATION.title,
        onBack = onBack
    ) {
        SettingsSectionCard(
            title = "Routen-Vermeidungen (Standard)",
            icon = Icons.Default.Route,
            subtitle = "Gilt standardmäßig für neue Autofahrten (kann in der Routenvorschau pro Fahrt geändert werden)."
        ) {
            SettingsSwitchRow(
                title = "Autobahnen vermeiden",
                subtitle = "Bevorzugt Bundes- und Landstraßen",
                checked = settings.avoidMotorways,
                onCheckedChange = onSetAvoidMotorways
            )
            Spacer(modifier = Modifier.height(12.dp))
            SettingsSwitchRow(
                title = "Mautstraßen vermeiden",
                subtitle = "Umgeht gebührenpflichtige Strecken",
                checked = settings.avoidTolls,
                onCheckedChange = onSetAvoidTolls
            )
            Spacer(modifier = Modifier.height(12.dp))
            SettingsSwitchRow(
                title = "Fähren vermeiden",
                subtitle = "Führt Routen über Brücken statt Fähren",
                checked = settings.avoidFerries,
                onCheckedChange = onSetAvoidFerries
            )
        }

        SettingsSectionCard(
            title = "Fahrgeschwindigkeit (Auto)",
            icon = Icons.Default.DirectionsCar,
            subtitle = when (settings.carSpeed) {
                SpeedPreference.SLOW -> "Gemütlich / Vorsichtig (+25% Zeit)"
                SpeedPreference.NORMAL -> "Standard-Tempo (Verkehrsfluss)"
                SpeedPreference.FAST -> "Zügig / Freie Fahrt (-15% Zeit)"
            }
        ) {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SpeedPreference.entries.forEachIndexed { index, pref ->
                    SegmentedButton(
                        selected = settings.carSpeed == pref,
                        onClick = { onSetCarSpeed(pref) },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = SpeedPreference.entries.size)
                    ) {
                        Text(pref.label)
                    }
                }
            }
        }

        SettingsSectionCard(
            title = "Gehgeschwindigkeit (Fußgänger)",
            icon = Icons.AutoMirrored.Filled.DirectionsWalk,
            subtitle = settings.footSpeed.description
        ) {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SpeedPreference.entries.forEachIndexed { index, pref ->
                    SegmentedButton(
                        selected = settings.footSpeed == pref,
                        onClick = { onSetFootSpeed(pref) },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = SpeedPreference.entries.size)
                    ) {
                        Text(pref.label)
                    }
                }
            }
        }

        SettingsSectionCard(
            title = "Touristenmodus (Reiseführer)",
            icon = Icons.Default.Explore
        ) {
            SettingsSwitchRow(
                title = "Sehenswürdigkeiten ansagen",
                subtitle = "Erzählt auf freien Streckenabschnitten (ab 60 km/h) kurz, was links und rechts der Strecke sehenswert ist (Wikipedia).",
                checked = settings.touristModeEnabled,
                onCheckedChange = onSetTouristModeEnabled
            )

            if (settings.touristModeEnabled) {
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "Häufigkeit der Ansagen",
                    style = MaterialTheme.typography.titleSmall
                )
                Spacer(modifier = Modifier.height(6.dp))
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    TouristModeFrequency.entries.forEachIndexed { index, freq ->
                        SegmentedButton(
                            selected = settings.touristModeFrequency == freq,
                            onClick = { onSetTouristModeFrequency(freq) },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = TouristModeFrequency.entries.size
                            )
                        ) {
                            Text(freq.shortLabel)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "${settings.touristModeFrequency.label} • Navigationsansagen haben immer Vorrang. Im Offline-Modus automatisch pausiert.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun OfflineSettingsScreen(
    settings: UserSettings,
    offlineRegionCount: Int,
    offlineRoutingCount: Int,
    offlineTotalMB: Double,
    onSetOfflineModeEnabled: (Boolean) -> Unit,
    onOpenOfflineManager: () -> Unit,
    onBack: () -> Unit
) {
    SettingsSubScreenScaffold(
        title = SettingsCategory.OFFLINE.title,
        onBack = onBack
    ) {
        SettingsSectionCard(
            title = "Verbindungsmodus",
            subtitle = if (settings.offlineModeEnabled) {
                "Vollständig offline: Nur heruntergeladene Karten, lokale Suche & BRouter-Routing-Kacheln werden genutzt."
            } else {
                "Online: Live-Karten, OSRM-Routing, Online-Suche & Live-Verkehrsdaten aktiv."
            }
        ) {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = !settings.offlineModeEnabled,
                    onClick = { onSetOfflineModeEnabled(false) },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2)
                ) {
                    Text("Online")
                }
                SegmentedButton(
                    selected = settings.offlineModeEnabled,
                    onClick = { onSetOfflineModeEnabled(true) },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2)
                ) {
                    Text("Offline")
                }
            }
        }

        SettingsSectionCard(
            title = "Offline-Karten & Routing",
            icon = Icons.Default.Download,
            subtitle = "$offlineRegionCount Regionen • $offlineRoutingCount Routing-Kacheln • %.1f MB".format(offlineTotalMB)
        ) {
            OutlinedButton(
                onClick = onOpenOfflineManager,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            ) {
                Text("Offline-Inhalte verwalten")
            }
        }
    }
}

@Composable
fun LearningSettingsScreen(
    settings: UserSettings,
    learnedRoutes: List<LearnedRouteEntity>,
    speedProfile: LearnedSpeedProfile,
    onSetLearnPreferredRoutes: (Boolean) -> Unit,
    onDeleteLearnedRoute: (Long) -> Unit,
    onDeleteUnconfirmedLearnedRoutes: () -> Unit,
    onDeleteAllLearnedRoutes: () -> Unit,
    onSetLearnSpeedProfileEnabled: (Boolean) -> Unit,
    onResetSpeedProfile: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    SettingsSubScreenScaffold(
        title = SettingsCategory.LEARNING.title,
        onBack = onBack
    ) {
        SettingsSectionCard(
            title = "Bevorzugte Strecken lernen (Auto)",
            icon = Icons.Default.Route
        ) {
            SettingsSwitchRow(
                title = "Streckenpräferenzen merken",
                subtitle = "Merkt sich rein lokal auf dem Gerät, wenn du auf einer Auto-Strecke mindestens 3× bewusst anders fährst.",
                checked = settings.learnPreferredRoutes,
                onCheckedChange = onSetLearnPreferredRoutes
            )

            if (learnedRoutes.isNotEmpty()) {
                Spacer(modifier = Modifier.height(14.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = "Gelernte Auto-Strecken (${learnedRoutes.size})",
                    style = MaterialTheme.typography.titleSmall
                )
                Spacer(modifier = Modifier.height(6.dp))

                learnedRoutes.forEach { item ->
                    val isActive = item.confirmationCount >= LearnedRouteRepository.CONFIRMATION_THRESHOLD
                    val statusLabel = if (isActive) {
                        "⭐ Aktiv (${item.confirmationCount}× bestätigt)"
                    } else {
                        "Lernend (${item.confirmationCount}/${LearnedRouteRepository.CONFIRMATION_THRESHOLD})"
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = "${item.startName} → ${item.destinationName}",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = statusLabel,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { onDeleteLearnedRoute(item.id) }) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = "Gelernte Strecke löschen",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                val hasUnconfirmed = learnedRoutes.any {
                    it.confirmationCount < LearnedRouteRepository.CONFIRMATION_THRESHOLD
                }
                if (hasUnconfirmed) {
                    OutlinedButton(
                        onClick = {
                            onDeleteUnconfirmedLearnedRoutes()
                            Toast.makeText(context, "Unbestätigte Strecken aufgeräumt", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Unbestätigte (1–2/3) aufräumen")
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }
                OutlinedButton(
                    onClick = onDeleteAllLearnedRoutes,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Alle gelernten Strecken löschen")
                }
            }
        }

        SettingsSectionCard(
            title = "Geschwindigkeitsprofil lernen (Auto)",
            icon = Icons.Default.Speed
        ) {
            SettingsSwitchRow(
                title = "Persönliches Tempo lernen",
                subtitle = "Lernt lokal deine typische Geschwindigkeit auf Autobahn, Landstraße und innerorts für genauere Ankunftszeiten (nur bei freier Fahrt, Standard: Aus).",
                checked = settings.learnSpeedProfileEnabled,
                onCheckedChange = onSetLearnSpeedProfileEnabled
            )

            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "Autobahn ~${speedProfile.motorwayKmh.toInt()} km/h • Landstraße ~${speedProfile.ruralKmh.toInt()} km/h • Innerorts ~${speedProfile.urbanKmh.toInt()} km/h",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = if (speedProfile.totalSamples > 0) {
                    "${speedProfile.totalSamples} Messpunkte gespeichert"
                } else {
                    "Richtwerte aktiv (noch keine persönlichen Messpunkte)"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (speedProfile.totalSamples > 0) {
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = {
                        onResetSpeedProfile()
                        Toast.makeText(context, "Geschwindigkeitsprofil zurückgesetzt", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("Geschwindigkeitsprofil zurücksetzen")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FuelSettingsScreen(
    settings: UserSettings,
    onSetTankerkoenigApiKey: (String) -> Unit,
    onSetFuelType: (FuelType?) -> Unit,
    onSetFuelSearchRadiusKm: (Int) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    SettingsSubScreenScaffold(
        title = SettingsCategory.FUEL.title,
        onBack = onBack
    ) {
        SettingsSectionCard(
            title = "Tankpreise (Tankerkönig)",
            icon = Icons.Default.LocalGasStation,
            subtitle = if (settings.isFuelSearchConfigured) {
                "Aktiv für ${settings.fuelType?.label} (${settings.fuelSearchRadiusKm} km Umkreis) – verfügbar auf Karte & Android Auto."
            } else if (settings.tankerkoenigApiKey.isBlank()) {
                "Hinterlege deinen persönlichen Tankerkönig API-Key und wähle deine Kraftstoffsorte."
            } else {
                "API-Key gespeichert – bitte noch deine gewünschte Kraftstoffsorte auswählen."
            }
        ) {
            var apiKeyDraft by remember(settings.tankerkoenigApiKey) {
                mutableStateOf(settings.tankerkoenigApiKey)
            }
            OutlinedTextField(
                value = apiKeyDraft,
                onValueChange = { apiKeyDraft = it },
                label = { Text("Tankerkönig API-Key") },
                placeholder = { Text("xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        onSetTankerkoenigApiKey(apiKeyDraft)
                        Toast.makeText(
                            context,
                            if (apiKeyDraft.isBlank()) "API-Key entfernt" else "Tankerkönig API-Key gespeichert",
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("Speichern")
                }
                if (settings.tankerkoenigApiKey.isNotBlank()) {
                    OutlinedButton(
                        onClick = {
                            apiKeyDraft = ""
                            onSetTankerkoenigApiKey("")
                            Toast.makeText(context, "API-Key gelöscht", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text("Löschen")
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = "Kraftstoffsorte (Pflichtauswahl)",
                style = MaterialTheme.typography.titleSmall
            )
            Spacer(modifier = Modifier.height(6.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FuelType.entries.forEach { fuel ->
                    FilterChip(
                        selected = settings.fuelType == fuel,
                        onClick = { onSetFuelType(fuel) },
                        label = { Text(fuel.label) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "Suchradius",
                style = MaterialTheme.typography.titleSmall
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(5, 10, 15).forEach { km ->
                    FilterChip(
                        selected = settings.fuelSearchRadiusKm == km,
                        onClick = { onSetFuelSearchRadiusKm(km) },
                        label = { Text("$km km") }
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Preisdaten: Tankerkönig / MTS-K (CC BY 4.0) • Key bleibt nur lokal auf diesem Gerät.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun DiagnosticsSettingsScreen(
    settings: UserSettings,
    tripLogs: List<com.example.nagivator.data.repository.TripDiagnosticLogger.TripLogEntry>,
    tripLogCount: Int,
    onSetTripDiagnosticLogEnabled: (Boolean) -> Unit,
    onReadAllTripLogs: () -> String?,
    onReadTripLog: (String) -> String?,
    onExportAllTripLogsToDownloads: () -> Result<String>,
    onDeleteAllTripLogs: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    SettingsSubScreenScaffold(
        title = SettingsCategory.DIAGNOSTICS.title,
        onBack = onBack
    ) {
        SettingsSectionCard(
            title = "Fahrten-Diagnose-Log",
            icon = Icons.Default.BugReport
        ) {
            SettingsSwitchRow(
                title = "Diagnose-Protokollierung aktivieren",
                subtitle = "Speichert lokal bis zu 5 Fahrten (Ankunftszeit-Verlauf, Neuberechnungen, Stau-Umleitungen) zur Fehleranalyse (Standard: Aus).",
                checked = settings.tripDiagnosticLogEnabled,
                onCheckedChange = onSetTripDiagnosticLogEnabled
            )

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = if (tripLogCount == 1) {
                    "1 Diagnose-Protokoll lokal gespeichert"
                } else {
                    "$tripLogCount Diagnose-Protokolle lokal gespeichert"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (tripLogCount > 0) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val text = onReadAllTripLogs()
                            if (text.isNullOrBlank()) {
                                Toast.makeText(context, "Kein Protokoll gefunden", Toast.LENGTH_SHORT).show()
                            } else {
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(
                                        Intent.EXTRA_SUBJECT,
                                        if (tripLogCount > 1) "Nagivator Fahrten-Diagnose-Logs ($tripLogCount Fahrten)" else "Nagivator Fahrten-Diagnose-Log"
                                    )
                                    putExtra(Intent.EXTRA_TEXT, text)
                                }
                                context.startActivity(Intent.createChooser(shareIntent, "Protokolle teilen"))
                            }
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text(if (tripLogCount > 1) "Alle teilen" else "Teilen", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = {
                            onExportAllTripLogsToDownloads()
                                .onSuccess { fileName ->
                                    val countLabel = if (tripLogCount == 1) "1 Fahrt" else "$tripLogCount Fahrten"
                                    Toast.makeText(context, "$countLabel gespeichert: $fileName", Toast.LENGTH_LONG).show()
                                }
                                .onFailure { err ->
                                    Toast.makeText(context, err.localizedMessage ?: "Export fehlgeschlagen", Toast.LENGTH_SHORT).show()
                                }
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text("Downloads", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = {
                            onDeleteAllTripLogs()
                            Toast.makeText(context, "Diagnose-Protokolle gelöscht", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text("Löschen", maxLines = 1)
                    }
                }

                if (tripLogs.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(12.dp))
                    HorizontalDivider()
                    Spacer(modifier = Modifier.height(6.dp))
                    tripLogs.forEach { entry ->
                        val sizeKb = ((entry.sizeBytes + 512L) / 1024L).coerceAtLeast(1L)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Fahrt ${entry.displayLabel}",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    text = "$sizeKb KB • ${entry.fileName}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(
                                onClick = {
                                    val text = onReadTripLog(entry.fileName)
                                    if (text.isNullOrBlank()) {
                                        Toast.makeText(context, "Protokoll nicht lesbar", Toast.LENGTH_SHORT).show()
                                    } else {
                                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_SUBJECT, "Nagivator Fahrt ${entry.displayLabel}")
                                            putExtra(Intent.EXTRA_TEXT, text)
                                        }
                                        context.startActivity(Intent.createChooser(shareIntent, "Fahrt teilen"))
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Share,
                                    contentDescription = "Fahrt teilen",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun TrafficClosuresSettingsScreen(
    settings: UserSettings,
    userClosures: List<UserRoadClosureEntity>,
    onSetTomTomApiKey: (String) -> Unit,
    onSetShowTrafficFlowLayer: (Boolean) -> Unit,
    onSetAutoAcceptTrafficDetours: (Boolean) -> Unit,
    onSetWarnRoadHazards: (Boolean) -> Unit,
    onDeleteUserClosure: (Long) -> Unit,
    onDeleteAllUserClosures: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val dateFormat = remember { java.text.SimpleDateFormat("dd.MM.yyyy", java.util.Locale.GERMANY) }
    SettingsSubScreenScaffold(
        title = SettingsCategory.TRAFFIC_CLOSURES.title,
        onBack = onBack
    ) {
        SettingsSectionCard(
            title = "Live-Verkehr (TomTom API)",
            icon = Icons.Default.DirectionsCar,
            subtitle = if (settings.isTomTomTrafficConfigured) {
                "TomTom Traffic Incidents aktiv (kombiniert mit Autobahn GmbH, Verkehr.NRW & NDW)."
            } else {
                "Optional: Mit kostenlosem TomTom API-Key (developer.tomtom.com, 2.500 Req/Tag gratis) werden auch lokale Orts- & Landstraßen-Baustellen europaweit erkannt."
            }
        ) {
            var tomtomDraft by remember(settings.tomtomApiKey) {
                mutableStateOf(settings.tomtomApiKey)
            }
            OutlinedTextField(
                value = tomtomDraft,
                onValueChange = { tomtomDraft = it },
                label = { Text("TomTom API-Key") },
                placeholder = { Text("Optionaler persönlicher Key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        onSetTomTomApiKey(tomtomDraft)
                        Toast.makeText(
                            context,
                            if (tomtomDraft.isBlank()) "TomTom API-Key entfernt" else "TomTom API-Key gespeichert",
                            Toast.LENGTH_SHORT
                        ).show()
                    },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("Speichern")
                }
                if (settings.tomtomApiKey.isNotBlank()) {
                    OutlinedButton(
                        onClick = {
                            tomtomDraft = ""
                            onSetTomTomApiKey("")
                            Toast.makeText(context, "TomTom API-Key gelöscht", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text("Löschen")
                    }
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Key bleibt ausschließlich lokal auf diesem Gerät.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (settings.isTomTomTrafficConfigured) {
                Spacer(modifier = Modifier.height(14.dp))
                SettingsSwitchRow(
                    title = "Farbigen Verkehrsfluss auf Karte zeigen",
                    subtitle = "Grün/Gelb/Rot-Auslastung über TomTom Traffic Flow (automatisch passend zu Tag & Nacht).",
                    checked = settings.showTrafficFlowLayer,
                    onCheckedChange = onSetShowTrafficFlowLayer
                )
            }
        }

        SettingsSectionCard(
            title = "Stau-Umfahrung & Gefahrenstellen",
            icon = Icons.Default.DirectionsCar
        ) {
            SettingsSwitchRow(
                title = "Schnellere Stau-Umfahrung automatisch übernehmen",
                subtitle = "Standard: Aus – zeigt stattdessen ein Bestätigungs-Banner ab 5 Min. Zeitersparnis.",
                checked = settings.autoAcceptTrafficDetours,
                onCheckedChange = onSetAutoAcceptTrafficDetours
            )
            Spacer(modifier = Modifier.height(12.dp))
            SettingsSwitchRow(
                title = "Vor Gefahrenstellen warnen",
                subtitle = "Bahnübergänge, Wildwechsel, scharfe Kurven, Schulzonen & Unfälle (strikt ohne Blitzer).",
                checked = settings.warnRoadHazards,
                onCheckedChange = onSetWarnRoadHazards
            )
        }

        SettingsSectionCard(
            title = "Eigene Straßensperrungen (${userClosures.size})",
            icon = Icons.Default.Block,
            subtitle = "Langes Tippen auf die Karte oder 1 Tipp auf das Sperr-Symbol während der Navigation merkt Baustellen lokal mit Ablaufdatum."
        ) {
            if (userClosures.isEmpty()) {
                Text(
                    text = "Keine aktiven eigenen Sperrungen gespeichert.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                userClosures.forEach { closure ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = closure.label,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                text = "Aktiv bis ${dateFormat.format(java.util.Date(closure.expiresAtMs))}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { onDeleteUserClosure(closure.id) }) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = "Sperrung löschen",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        onDeleteAllUserClosures()
                        Toast.makeText(context, "Alle eigenen Sperrungen gelöscht", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("Alle eigenen Sperrungen löschen")
                }
            }
        }
    }
}
