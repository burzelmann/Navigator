package com.example.nagivator.ui.profile

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.LocalGasStation
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Route
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.nagivator.car.CarVoiceGuidance

@Composable
fun ProfileScreen(
    viewModel: ProfileViewModel = viewModel(),
    offlineRegionCount: Int = 0,
    offlineRoutingCount: Int = 0,
    offlineTotalMB: Double = 0.0,
    onOpenOfflineManager: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val settings by viewModel.settings.collectAsState()
    val learnedRoutes by viewModel.learnedRoutes.collectAsState()
    val userClosures by viewModel.userClosures.collectAsState()
    val speedProfile by viewModel.speedProfile.collectAsState()
    val tripLogs by viewModel.tripLogs.collectAsState()
    val tripLogCount by viewModel.tripLogCount.collectAsState()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val voiceGuidance = remember { CarVoiceGuidance.getInstance(context) }
    val availableVoices by voiceGuidance.availableVoices.collectAsState()
    var reloadOnResume by remember { mutableStateOf(false) }
    var activeCategory by rememberSaveable { mutableStateOf<SettingsCategory?>(null) }

    val selectedVoiceLabel = remember(settings.voiceName, availableVoices) {
        settings.voiceName?.let { selected ->
            availableVoices.firstOrNull { it.name == selected }?.shortLabel
        }
    }

    val appVersionText = remember(context) {
        runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            val code = PackageInfoCompat.getLongVersionCode(info)
            val name = info.versionName.orEmpty().ifBlank { "1.0" }
            "Nagivator $name (v$code)"
        }.getOrDefault("Nagivator")
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshTripLogCount()
                if (reloadOnResume) {
                    reloadOnResume = false
                    voiceGuidance.reloadEngine()
                } else {
                    voiceGuidance.refreshAvailableVoices()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    BackHandler(enabled = activeCategory != null) {
        activeCategory = null
    }

    AnimatedContent(
        targetState = activeCategory,
        transitionSpec = {
            if (targetState != null) {
                (slideInHorizontally { it / 3 } + fadeIn()) togetherWith
                    (slideOutHorizontally { -it / 4 } + fadeOut())
            } else {
                (slideInHorizontally { -it / 3 } + fadeIn()) togetherWith
                    (slideOutHorizontally { it / 4 } + fadeOut())
            }
        },
        modifier = modifier.fillMaxSize(),
        label = "settings_navigation"
    ) { category ->
        when (category) {
            null -> SettingsOverviewContent(
                settings = settings,
                selectedVoiceLabel = selectedVoiceLabel,
                offlineRegionCount = offlineRegionCount,
                offlineRoutingCount = offlineRoutingCount,
                offlineTotalMB = offlineTotalMB,
                learnedRouteCount = learnedRoutes.size,
                userClosureCount = userClosures.size,
                speedSamples = speedProfile.totalSamples,
                tripLogCount = tripLogCount,
                appVersionText = appVersionText,
                onToggleOfflineMode = { viewModel.setOfflineModeEnabled(!settings.offlineModeEnabled) },
                onToggleVoiceMuted = { viewModel.setVoiceMuted(!settings.voiceMuted) },
                onToggleAdvancedSettings = { viewModel.setAdvancedSettingsEnabled(it) },
                onSelectCategory = { activeCategory = it }
            )

            SettingsCategory.APPEARANCE_MAP -> AppearanceMapSettingsScreen(
                settings = settings,
                onSetThemeMode = viewModel::setThemeMode,
                onSetMapColorScheme = viewModel::setMapColorScheme,
                onSetCarMapPerspective = viewModel::setCarMapPerspective,
                onSetDynamicZoomEnabled = viewModel::setDynamicZoomEnabled,
                onSetShowRoadSignals = viewModel::setShowRoadSignals,
                onBack = { activeCategory = null }
            )

            SettingsCategory.VOICE -> VoiceSettingsScreen(
                settings = settings,
                availableVoices = availableVoices,
                voiceGuidance = voiceGuidance,
                onSetVoiceMuted = viewModel::setVoiceMuted,
                onSetVoiceName = viewModel::setVoiceName,
                onSetVoiceSpeechRate = viewModel::setVoiceSpeechRate,
                onRequestReloadOnResume = { reloadOnResume = true },
                onBack = { activeCategory = null }
            )

            SettingsCategory.NAVIGATION -> NavigationSettingsScreen(
                settings = settings,
                onSetCarSpeed = viewModel::setCarSpeed,
                onSetFootSpeed = viewModel::setFootSpeed,
                onSetTouristModeEnabled = viewModel::setTouristModeEnabled,
                onSetTouristModeFrequency = viewModel::setTouristModeFrequency,
                onSetAvoidMotorways = viewModel::setAvoidMotorways,
                onSetAvoidTolls = viewModel::setAvoidTolls,
                onSetAvoidFerries = viewModel::setAvoidFerries,
                onBack = { activeCategory = null }
            )

            SettingsCategory.OFFLINE -> OfflineSettingsScreen(
                settings = settings,
                offlineRegionCount = offlineRegionCount,
                offlineRoutingCount = offlineRoutingCount,
                offlineTotalMB = offlineTotalMB,
                onSetOfflineModeEnabled = viewModel::setOfflineModeEnabled,
                onOpenOfflineManager = onOpenOfflineManager,
                onBack = { activeCategory = null }
            )

            SettingsCategory.LEARNING -> LearningSettingsScreen(
                settings = settings,
                learnedRoutes = learnedRoutes,
                speedProfile = speedProfile,
                onSetLearnPreferredRoutes = viewModel::setLearnPreferredRoutes,
                onDeleteLearnedRoute = viewModel::deleteLearnedRoute,
                onDeleteUnconfirmedLearnedRoutes = viewModel::deleteUnconfirmedLearnedRoutes,
                onDeleteAllLearnedRoutes = viewModel::deleteAllLearnedRoutes,
                onSetLearnSpeedProfileEnabled = viewModel::setLearnSpeedProfileEnabled,
                onResetSpeedProfile = viewModel::resetSpeedProfile,
                onBack = { activeCategory = null }
            )

            SettingsCategory.TRAFFIC_CLOSURES -> TrafficClosuresSettingsScreen(
                settings = settings,
                userClosures = userClosures,
                onSetTomTomApiKey = viewModel::setTomTomApiKey,
                onSetShowTrafficFlowLayer = viewModel::setShowTrafficFlowLayer,
                onSetAutoAcceptTrafficDetours = viewModel::setAutoAcceptTrafficDetours,
                onSetWarnRoadHazards = viewModel::setWarnRoadHazards,
                onDeleteUserClosure = viewModel::deleteUserClosure,
                onDeleteAllUserClosures = viewModel::deleteAllUserClosures,
                onBack = { activeCategory = null }
            )

            SettingsCategory.FUEL -> FuelSettingsScreen(
                settings = settings,
                onSetTankerkoenigApiKey = viewModel::setTankerkoenigApiKey,
                onSetFuelType = viewModel::setFuelType,
                onSetFuelSearchRadiusKm = viewModel::setFuelSearchRadiusKm,
                onBack = { activeCategory = null }
            )

            SettingsCategory.DIAGNOSTICS -> DiagnosticsSettingsScreen(
                settings = settings,
                tripLogs = tripLogs,
                tripLogCount = tripLogCount,
                onSetTripDiagnosticLogEnabled = viewModel::setTripDiagnosticLogEnabled,
                onReadAllTripLogs = viewModel::readAllTripLogs,
                onReadTripLog = viewModel::readTripLog,
                onExportAllTripLogsToDownloads = viewModel::exportAllTripLogsToDownloads,
                onDeleteAllTripLogs = viewModel::deleteAllTripLogs,
                onBack = { activeCategory = null }
            )
        }
    }
}

@Composable
private fun SettingsOverviewContent(
    settings: com.example.nagivator.data.repository.UserSettings,
    selectedVoiceLabel: String?,
    offlineRegionCount: Int,
    offlineRoutingCount: Int,
    offlineTotalMB: Double,
    learnedRouteCount: Int,
    userClosureCount: Int,
    speedSamples: Int,
    tripLogCount: Int,
    appVersionText: String,
    onToggleOfflineMode: () -> Unit,
    onToggleVoiceMuted: () -> Unit,
    onToggleAdvancedSettings: (Boolean) -> Unit,
    onSelectCategory: (SettingsCategory) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer
            )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Person,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(end = 12.dp)
                )
                Column {
                    Text(
                        text = "Profil & Einstellungen",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Text(
                        text = "Schnellzugriff & persönliche Präferenzen",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        SettingsQuickAccessCard(
            offlineModeEnabled = settings.offlineModeEnabled,
            voiceMuted = settings.voiceMuted,
            onToggleOfflineMode = onToggleOfflineMode,
            onToggleVoiceMuted = onToggleVoiceMuted
        )

        Spacer(modifier = Modifier.height(18.dp))

        SettingsCategoryGroupCard {
            SettingsCategoryRow(
                icon = iconForCategory(SettingsCategory.APPEARANCE_MAP),
                title = SettingsCategory.APPEARANCE_MAP.title,
                subtitle = SettingsSummaryFormatter.appearanceSummary(settings),
                onClick = { onSelectCategory(SettingsCategory.APPEARANCE_MAP) },
                showDivider = true
            )
            SettingsCategoryRow(
                icon = iconForCategory(SettingsCategory.VOICE),
                title = SettingsCategory.VOICE.title,
                subtitle = SettingsSummaryFormatter.voiceSummary(settings, selectedVoiceLabel),
                onClick = { onSelectCategory(SettingsCategory.VOICE) },
                showDivider = true
            )
            SettingsCategoryRow(
                icon = iconForCategory(SettingsCategory.NAVIGATION),
                title = SettingsCategory.NAVIGATION.title,
                subtitle = SettingsSummaryFormatter.navigationSummary(settings),
                onClick = { onSelectCategory(SettingsCategory.NAVIGATION) },
                showDivider = true
            )
            SettingsCategoryRow(
                icon = iconForCategory(SettingsCategory.OFFLINE),
                title = SettingsCategory.OFFLINE.title,
                subtitle = SettingsSummaryFormatter.offlineSummary(
                    settings = settings,
                    regionCount = offlineRegionCount,
                    routingCount = offlineRoutingCount,
                    totalMB = offlineTotalMB
                ),
                onClick = { onSelectCategory(SettingsCategory.OFFLINE) },
                showDivider = false
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        SettingsSectionCard {
            SettingsSwitchRow(
                title = "Erweiterte Einstellungen",
                subtitle = SettingsSummaryFormatter.advancedToggleSubtitle(
                    settings = settings,
                    learnedRouteCount = learnedRouteCount,
                    tripLogCount = tripLogCount,
                    userClosureCount = userClosureCount
                ),
                checked = settings.advancedSettingsEnabled,
                onCheckedChange = onToggleAdvancedSettings
            )
        }

        AnimatedVisibility(visible = settings.advancedSettingsEnabled) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "Erweitert",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
                )
                SettingsCategoryGroupCard {
                    SettingsCategoryRow(
                        icon = iconForCategory(SettingsCategory.LEARNING),
                        title = SettingsCategory.LEARNING.title,
                        subtitle = SettingsSummaryFormatter.learningSummary(
                            settings = settings,
                            learnedRouteCount = learnedRouteCount,
                            speedSamples = speedSamples
                        ),
                        onClick = { onSelectCategory(SettingsCategory.LEARNING) },
                        showDivider = true
                    )
                    SettingsCategoryRow(
                        icon = iconForCategory(SettingsCategory.TRAFFIC_CLOSURES),
                        title = SettingsCategory.TRAFFIC_CLOSURES.title,
                        subtitle = SettingsSummaryFormatter.trafficClosuresSummary(
                            settings = settings,
                            userClosureCount = userClosureCount
                        ),
                        onClick = { onSelectCategory(SettingsCategory.TRAFFIC_CLOSURES) },
                        showDivider = true
                    )
                    SettingsCategoryRow(
                        icon = iconForCategory(SettingsCategory.FUEL),
                        title = SettingsCategory.FUEL.title,
                        subtitle = SettingsSummaryFormatter.fuelSummary(settings),
                        onClick = { onSelectCategory(SettingsCategory.FUEL) },
                        showDivider = true
                    )
                    SettingsCategoryRow(
                        icon = iconForCategory(SettingsCategory.DIAGNOSTICS),
                        title = SettingsCategory.DIAGNOSTICS.title,
                        subtitle = SettingsSummaryFormatter.diagnosticsSummary(
                            settings = settings,
                            tripLogCount = tripLogCount
                        ),
                        onClick = { onSelectCategory(SettingsCategory.DIAGNOSTICS) },
                        showDivider = false
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))
        Text(
            text = appVersionText,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(8.dp))
    }
}

private fun iconForCategory(category: SettingsCategory): ImageVector = when (category) {
    SettingsCategory.APPEARANCE_MAP -> Icons.Default.DarkMode
    SettingsCategory.VOICE -> Icons.AutoMirrored.Filled.VolumeUp
    SettingsCategory.NAVIGATION -> Icons.Default.DirectionsCar
    SettingsCategory.OFFLINE -> Icons.Default.Download
    SettingsCategory.LEARNING -> Icons.Default.Route
    SettingsCategory.TRAFFIC_CLOSURES -> Icons.Default.Block
    SettingsCategory.FUEL -> Icons.Default.LocalGasStation
    SettingsCategory.DIAGNOSTICS -> Icons.Default.BugReport
}
