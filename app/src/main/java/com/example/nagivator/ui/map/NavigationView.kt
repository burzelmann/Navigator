package com.example.nagivator.ui.map

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.material.icons.automirrored.filled.MergeType
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.FormatListBulleted
import androidx.compose.material.icons.filled.LocalGasStation
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.RoundaboutRight
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.TurnLeft
import androidx.compose.material.icons.filled.TurnRight
import androidx.compose.material.icons.filled.TurnSharpLeft
import androidx.compose.material.icons.filled.TurnSharpRight
import androidx.compose.material.icons.filled.TurnSlightLeft
import androidx.compose.material.icons.filled.TurnSlightRight
import androidx.compose.material.icons.filled.UTurnLeft
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.nagivator.car.CarNavigationHelper
import com.example.nagivator.data.repository.RoadContextRepository
import com.example.nagivator.domain.EtaShareFormatter
import com.example.nagivator.domain.NavigationStateHolder
import com.example.nagivator.domain.TouristGuideController
import com.example.nagivator.domain.model.RouteResult
import kotlin.math.roundToInt
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun NavigationView(
    route: RouteResult,
    currentStepIndex: Int,
    isMuted: Boolean,
    isOverviewMode: Boolean,
    mapOrientation: Float,
    bottomPadding: Dp = 0.dp,
    showFuelButton: Boolean = false,
    showCorridorSearchButton: Boolean = true,
    onToggleMute: () -> Unit,
    onToggleOverviewMode: () -> Unit,
    onOpenFuelStations: () -> Unit = {},
    onOpenCorridorSearch: () -> Unit = {},
    onReportClosureAhead: () -> Unit = {},
    onOpenTurnList: () -> Unit = {},
    onAcceptJamDetour: () -> Unit = {},
    onDismissJamDetour: () -> Unit = {},
    onResetNorth: () -> Unit,
    onStopNavigation: () -> Unit,
    modifier: Modifier = Modifier
) {
    val safeIndex = currentStepIndex.coerceIn(0, route.steps.size - 1)
    val isLastStep = safeIndex == route.steps.size - 1 && safeIndex > 0
    val currentStep = route.steps[safeIndex]
    val nextStep = if (safeIndex < route.steps.size - 1) route.steps[safeIndex + 1] else null
    val liveLoc by NavigationStateHolder.currentLocation.collectAsState()
    val liveStepDistMeters = run {
        val loc = liveLoc
        val mLoc = currentStep.maneuverLocation
        if (loc != null && mLoc != null) {
            CarNavigationHelper.haversineMeters(
                loc.latitude, loc.longitude,
                mLoc.latitude, mLoc.longitude
            )
        } else {
            currentStep.distanceMeters
        }
    }

    // Compute live remaining distance, duration & ETA (including live traffic jam delay)
    val liveRemainingMeters = if (route.geometryPoints.isNotEmpty() && liveLoc != null) {
        CarNavigationHelper.remainingPolylineMeters(liveLoc, route.geometryPoints)
    } else {
        route.totalDistanceMeters.coerceAtLeast(0.0)
    }
    val liveBaseRemainingSec = CarNavigationHelper.estimateRemainingSecondsBySteps(
        route = route,
        currentStepIndex = safeIndex,
        currentLoc = liveLoc,
        fallbackRemainingMeters = liveRemainingMeters
    )
    val liveRemainingSeconds = (liveBaseRemainingSec + route.trafficDelaySeconds.coerceAtLeast(0)).coerceAtLeast(0.0)
    val etaMillis = System.currentTimeMillis() + (liveRemainingSeconds * 1000.0).toLong()
    val etaFormatted = SimpleDateFormat("HH:mm", Locale.GERMANY).format(Date(etaMillis)) + " Uhr"
    val liveDurationText = CarNavigationHelper.formatRemainingDuration(liveRemainingSeconds)
    val liveDistanceText = CarNavigationHelper.formatRemainingDistance(liveRemainingMeters)

    Box(modifier = modifier.fillMaxSize()) {
        // 1. Top Guidance Banner (Prominentes Abbiegeschild)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .align(Alignment.TopCenter)
        ) {
            Card(
                onClick = onOpenTurnList,
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (isLastStep) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.primaryContainer
                ),
                elevation = CardDefaults.cardElevation(defaultElevation = 8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(18.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = if (isLastStep) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(end = 16.dp)
                        ) {
                            Icon(
                                imageVector = if (isLastStep) Icons.Default.Place else getManeuverIcon(currentStep.maneuverModifier),
                                contentDescription = null,
                                tint = if (isLastStep) MaterialTheme.colorScheme.onTertiary else MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.padding(14.dp)
                            )
                        }

                        Column(modifier = Modifier.weight(1f)) {
                            val distText = if (liveStepDistMeters >= 1000) {
                                "IN %.1f KM".format(liveStepDistMeters / 1000.0)
                            } else {
                                "IN ${liveStepDistMeters.toInt()} METERN"
                            }
                            Text(
                                text = if (isLastStep) "AM ZIEL" else distText,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (isLastStep) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = if (isLastStep) "Ziel erreicht" else currentStep.instruction.ifBlank { "Dem Weg folgen" },
                                style = MaterialTheme.typography.titleLarge,
                                color = if (isLastStep) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }

                        Icon(
                            imageVector = Icons.Default.FormatListBulleted,
                            contentDescription = "Abbiegeliste öffnen",
                            tint = (if (isLastStep) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onPrimaryContainer).copy(alpha = 0.7f),
                            modifier = Modifier
                                .padding(start = 8.dp)
                                .size(20.dp)
                        )
                    }

                    if (!isLastStep && currentStep.lanes.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.65f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                currentStep.lanes.take(6).forEach { lane ->
                                    val primaryIndication = lane.indications.firstOrNull().orEmpty()
                                    val laneIcon = when (primaryIndication.lowercase().trim()) {
                                        "left" -> Icons.Default.TurnLeft
                                        "slight left", "slight_left" -> Icons.Default.TurnSlightLeft
                                        "sharp left", "sharp_left" -> Icons.Default.TurnSharpLeft
                                        "right" -> Icons.Default.TurnRight
                                        "slight right", "slight_right" -> Icons.Default.TurnSlightRight
                                        "sharp right", "sharp_right" -> Icons.Default.TurnSharpRight
                                        "uturn" -> Icons.Default.UTurnLeft
                                        else -> Icons.Default.ArrowUpward
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (lane.isValid) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            Color.Transparent
                                        }
                                    ) {
                                        Icon(
                                            imageVector = laneIcon,
                                            contentDescription = null,
                                            tint = if (lane.isValid) {
                                                MaterialTheme.colorScheme.onPrimary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                            },
                                            modifier = Modifier
                                                .padding(horizontal = 6.dp, vertical = 4.dp)
                                                .size(20.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (nextStep != null && !isLastStep) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.5f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = getManeuverIcon(nextStep.maneuverModifier),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(end = 8.dp)
                                )
                                Text(
                                    text = "Danach: ${nextStep.instruction.ifBlank { "Geradeaus" }}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }

        // 2. Side Floating Action Buttons (Rechte Seite)
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 16.dp, bottom = 136.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            FloatingActionButton(
                onClick = onResetNorth,
                containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.primary,
                elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Explore,
                    contentDescription = "Einnorden",
                    modifier = Modifier.rotate(-mapOrientation)
                )
            }

            val isSpeaking by NavigationStateHolder.isSpeaking.collectAsState()
            FloatingActionButton(
                onClick = onToggleMute,
                containerColor = when {
                    isSpeaking -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.surface
                },
                contentColor = when {
                    isSpeaking -> MaterialTheme.colorScheme.onPrimary
                    isMuted -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.primary
                },
                elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 6.dp)
            ) {
                Icon(
                    imageVector = if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = if (isSpeaking) "Sprachausgabe aktiv" else "Ton Umschalten"
                )
            }

            FloatingActionButton(
                onClick = onToggleOverviewMode,
                containerColor = if (isOverviewMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                contentColor = if (isOverviewMode) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary,
                elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Map,
                    contentDescription = "Routen-Übersicht"
                )
            }

            if (showCorridorSearchButton) {
                FloatingActionButton(
                    onClick = onOpenCorridorSearch,
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.primary,
                    elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = "Entlang der Route suchen"
                    )
                }
            }

            if (showFuelButton) {
                FloatingActionButton(
                    onClick = onOpenFuelStations,
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.primary,
                    elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.LocalGasStation,
                        contentDescription = "Günstig tanken entlang der Route"
                    )
                }
            }

            val navToastCtx = LocalContext.current
            FloatingActionButton(
                onClick = {
                    onReportClosureAhead()
                    android.widget.Toast.makeText(
                        navToastCtx,
                        "Sperrung voraus gemerkt – Umleitung wird berechnet",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                },
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Block,
                    contentDescription = "Straße voraus gesperrt"
                )
            }
        }

        // 2b. Speed & Speed-Limit Badge (Bottom-Left above Cockpit)
        val cockpitExtraDp = if (route.trafficDelayMinutes >= 3) 24.dp else 0.dp
        val speedLimitKmh by NavigationStateHolder.currentSpeedLimitKmh.collectAsState()
        val currentKmh = ((liveLoc?.speedMps ?: 0f) * 3.6f).roundToInt().coerceAtLeast(0)
        val isOverLimit = speedLimitKmh != null && speedLimitKmh!! > 0 && currentKmh > speedLimitKmh!! + 5

        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 16.dp, bottom = bottomPadding + 126.dp + cockpitExtraDp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            speedLimitKmh?.let { limit ->
                Surface(
                    shape = CircleShape,
                    color = Color.White,
                    border = BorderStroke(
                        4.dp,
                        if (limit == RoadContextRepository.SPEED_LIMIT_UNLIMITED) Color(0xFF78909C) else Color(0xFFD32F2F)
                    ),
                    shadowElevation = 6.dp,
                    modifier = Modifier.size(52.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = if (limit == RoadContextRepository.SPEED_LIMIT_UNLIMITED) "∞" else limit.toString(),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF111111)
                        )
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if (isOverLimit) Color(0xFFC62828) else MaterialTheme.colorScheme.surface,
                shadowElevation = 6.dp
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = currentKmh.toString(),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = if (isOverLimit) Color.White else MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "km/h",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isOverLimit) Color(0xFFFFCDD2) else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // 2c. Compact Tourist Guide Banner above Bottom Cockpit while an announcement plays
        val navContext = LocalContext.current
        val touristController = androidx.compose.runtime.remember {
            TouristGuideController.getInstance(navContext)
        }
        val touristAnnouncement by touristController.currentAnnouncement.collectAsState()
        touristAnnouncement?.let { ann ->
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = bottomPadding + 126.dp + cockpitExtraDp, start = 76.dp, end = 76.dp),
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.96f),
                shadowElevation = 6.dp
            ) {
                Row(
                    modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.Explore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "${ann.side.shortLabel} • ${ann.title}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    IconButton(
                        onClick = { touristController.dismissCurrentAnnouncement() },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Reiseführer ausblenden",
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }

        // 2d. Dynamic Jam Detour Confirmation Banner (when faster detour saves >= 5 min)
        val pendingJamDetour by NavigationStateHolder.pendingJamDetour.collectAsState()
        pendingJamDetour?.let { proposal ->
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(bottom = bottomPadding + 214.dp, start = 16.dp, end = 16.dp),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.tertiaryContainer,
                shadowElevation = 8.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "Schnellere Route: spart ${proposal.timeSavedMinutes} Min.",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                        Text(
                            text = proposal.reason,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer.copy(alpha = 0.85f)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        androidx.compose.material3.TextButton(onClick = onDismissJamDetour) {
                            Text("Ignorieren")
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Button(
                            onClick = onAcceptJamDetour,
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                        ) {
                            Text("Übernehmen")
                        }
                    }
                }
            }
        }

        // 3. Bottom Cockpit (Untere Ankunfts-Anzeige)
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(bottom = bottomPadding + 16.dp, start = 16.dp, end = 16.dp),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 8.dp,
            shadowElevation = 12.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = etaFormatted,
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        softWrap = false
                    )
                    Text(
                        text = "$liveDurationText • $liveDistanceText",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                    if (route.trafficDelayMinutes >= 3) {
                        val badgeColor = if (route.trafficDelayMinutes >= 15) {
                            Color(0xFFC62828)
                        } else {
                            Color(0xFFE65100)
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = badgeColor.copy(alpha = 0.16f)
                        ) {
                            Text(
                                text = "+${route.trafficDelayMinutes} Min. Stau",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = badgeColor,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                val context = LocalContext.current
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    IconButton(
                        onClick = {
                            val destName = route.waypoints.lastOrNull()?.name ?: "meinem Ziel"
                            val shareText = EtaShareFormatter.formatShareMessage(
                                destinationName = destName,
                                remainingDistanceMeters = liveRemainingMeters,
                                remainingSeconds = liveRemainingSeconds
                            )
                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, shareText)
                            }
                            context.startActivity(Intent.createChooser(shareIntent, "Ankunftszeit teilen"))
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = "Ankunftszeit teilen",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }

                    Button(
                        onClick = onStopNavigation,
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        ),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            "BEENDEN",
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

internal fun getManeuverIcon(modifier: String): ImageVector {
    return when {
        modifier.contains("left", ignoreCase = true) -> Icons.Default.TurnLeft
        modifier.contains("right", ignoreCase = true) -> Icons.Default.TurnRight
        modifier.contains("roundabout", ignoreCase = true) -> Icons.Default.RoundaboutRight
        modifier.contains("merge", ignoreCase = true) -> Icons.AutoMirrored.Filled.MergeType
        else -> Icons.Default.ArrowUpward
    }
}
