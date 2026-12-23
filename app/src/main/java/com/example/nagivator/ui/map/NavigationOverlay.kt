package com.example.nagivator.ui.map

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.DirectionsWalk
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.FormatListBulleted
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.TurnLeft
import androidx.compose.material.icons.filled.TurnRight
import androidx.compose.material.icons.filled.RoundaboutRight
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.automirrored.filled.MergeType
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.nagivator.data.local.entity.PoiEntity
import com.example.nagivator.domain.model.RouteResult
import com.example.nagivator.domain.model.TravelMode

import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import com.example.nagivator.car.CarNavigationHelper
import com.example.nagivator.domain.model.PoiIconRegistry
import com.example.nagivator.domain.model.PoiRichDetails
import com.example.nagivator.domain.model.RouteAvoidanceOptions
import com.example.nagivator.domain.model.RouteTimeMode
import com.example.nagivator.domain.model.RouteTimePlan
import com.example.nagivator.domain.model.RouteWeatherForecast
import com.example.nagivator.domain.model.TrafficIncident
import com.example.nagivator.domain.model.TrafficIncidentType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.example.nagivator.ui.components.ElevationProfileView
import com.example.nagivator.ui.components.RouteWeatherStrip

@OptIn(ExperimentalLayoutApi::class)
internal fun stripDuplicateOpeningHours(description: String, openingHours: String?): String {
    if (openingHours.isNullOrBlank() || !description.contains(openingHours)) return description
    return description
        .replace(" • $openingHours", "")
        .replace("$openingHours • ", "")
        .replace(openingHours, "")
        .trim()
        .trim('•', ' ')
}

@Composable
fun PoiDetailsCard(
    poi: PoiEntity,
    isCalculatingRoute: Boolean,
    poiDetails: PoiRichDetails? = null,
    isLoadingDetails: Boolean = false,
    onStartRoute: (TravelMode) -> Unit,
    onStartRoutePlanner: () -> Unit,
    onClose: () -> Unit,
    onToggleFavorite: (PoiEntity) -> Unit,
    onEditPoi: ((PoiEntity) -> Unit)? = null,
    onDeletePoi: ((PoiEntity) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(16.dp),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 8.dp,
        shadowElevation = 12.dp
    ) {
        Column(
            modifier = Modifier.padding(20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.padding(end = 12.dp)
                    ) {
                        Icon(
                            imageVector = PoiIconRegistry.getIcon(poi.iconName),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                    Column {
                        Text(
                            text = poi.displayTitle,
                            style = MaterialTheme.typography.titleLarge
                        )
                        val displayDescription = stripDuplicateOpeningHours(poi.description, poiDetails?.openingHours)
                        if (displayDescription.isNotBlank()) {
                            Text(
                                text = displayDescription,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Row {
                    if (onEditPoi != null) {
                        IconButton(onClick = { onEditPoi(poi) }) {
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = "Ort bearbeiten",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    IconButton(onClick = { onToggleFavorite(poi) }) {
                        Icon(
                            imageVector = if (poi.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                            contentDescription = "Favorit",
                            tint = if (poi.isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (onDeletePoi != null && (poi.id > 0L || poi.isFavorite)) {
                        IconButton(onClick = { onDeletePoi(poi) }) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = "Ort löschen",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                    IconButton(onClick = onClose) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Schließen",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (isLoadingDetails) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    Text(
                        text = "Lade Ortsdetails…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else if (poiDetails != null && poiDetails.hasAnyInfo()) {
                Spacer(modifier = Modifier.height(10.dp))
                poiDetails.openingHours?.takeIf { it.isNotBlank() }?.let { hours ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Schedule,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = hours,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }
                val badges = poiDetails.badges()
                if (badges.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        badges.forEach { badge ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer
                            ) {
                                Text(
                                    text = badge,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }
                if (!poiDetails.phone.isNullOrBlank() || !poiDetails.website.isNullOrBlank()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        poiDetails.phone?.takeIf { it.isNotBlank() }?.let { phone ->
                            AssistChip(
                                onClick = {
                                    runCatching {
                                        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone"))
                                        context.startActivity(intent)
                                    }
                                },
                                label = { Text("Anrufen") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Phone,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            )
                        }
                        poiDetails.website?.takeIf { it.isNotBlank() }?.let { url ->
                            AssistChip(
                                onClick = {
                                    runCatching {
                                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                                        context.startActivity(intent)
                                    }
                                },
                                label = { Text("Website") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Language,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            if (isCalculatingRoute) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .height(24.dp)
                            .width(24.dp),
                        strokeWidth = 2.5.dp,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        "Berechne Route...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                Text(
                    text = "Schnell-Aktionen:",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Button(
                        onClick = { onStartRoute(TravelMode.FOOT) },
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.DirectionsWalk, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Zu Fuß")
                    }

                    Button(
                        onClick = { onStartRoute(TravelMode.CAR) },
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.DirectionsCar, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Mit Auto")
                    }
                }
                
                Spacer(modifier = Modifier.height(8.dp))
                
                OutlinedButton(
                    onClick = onStartRoutePlanner,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Text("Routenplaner mit Wegpunkten starten")
                }
            }
        }
    }
}

@Composable
fun RouteCard(
    route: RouteResult,
    alternativeRoutes: List<RouteResult> = emptyList(),
    trafficIncidents: List<TrafficIncident> = emptyList(),
    routeWeather: RouteWeatherForecast? = null,
    isLoadingRouteWeather: Boolean = false,
    selectedPoi: PoiEntity?,
    currentTravelMode: TravelMode,
    isNavigating: Boolean,
    currentStepIndex: Int = 0,
    touristModeEnabled: Boolean = false,
    isOfflineMode: Boolean = false,
    routeAvoidance: RouteAvoidanceOptions = RouteAvoidanceOptions(),
    routeTimePlan: RouteTimePlan = RouteTimePlan(),
    onToggleAvoidMotorways: () -> Unit = {},
    onToggleAvoidTolls: () -> Unit = {},
    onToggleAvoidFerries: () -> Unit = {},
    onOpenTimePlanner: () -> Unit = {},
    onOpenTurnList: () -> Unit = {},
    onToggleTouristMode: (() -> Unit)? = null,
    onSelectAlternativeRoute: (RouteResult) -> Unit = {},
    onModeChange: (TravelMode) -> Unit,
    onStartNavigation: () -> Unit,
    onStopNavigation: () -> Unit,
    onToggleFavorite: (PoiEntity) -> Unit,
    onEditPoi: ((PoiEntity) -> Unit)? = null,
    onDeletePoi: ((PoiEntity) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(16.dp),
        shape = RoundedCornerShape(28.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 8.dp,
        shadowElevation = 12.dp
    ) {
        Column(
            modifier = Modifier.padding(20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    val destName = selectedPoi?.displayTitle 
                        ?: route.waypoints.lastOrNull()?.name?.ifBlank { null } 
                        ?: "Zielort"
                        
                    Text(
                        text = destName,
                        style = MaterialTheme.typography.titleLarge
                    )
                    
                    if (selectedPoi?.description?.isNotBlank() == true) {
                        Text(
                            text = selectedPoi.description,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else if (route.waypoints.size > 2) {
                        Text(
                            text = "${route.waypoints.size - 2} Zwischenstopp(s)",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Row {
                    if (selectedPoi != null) {
                        if (onEditPoi != null) {
                            IconButton(onClick = { onEditPoi(selectedPoi) }) {
                                Icon(
                                    imageVector = Icons.Default.Edit,
                                    contentDescription = "Ort bearbeiten",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        IconButton(onClick = { onToggleFavorite(selectedPoi) }) {
                            Icon(
                                imageVector = if (selectedPoi.isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                contentDescription = "Favorit",
                                tint = if (selectedPoi.isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (onDeletePoi != null && (selectedPoi.id > 0L || selectedPoi.isFavorite)) {
                            IconButton(onClick = { onDeletePoi(selectedPoi) }) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = "Ort löschen",
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                    IconButton(onClick = onStopNavigation) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Schließen",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Travel Mode Segmented Row
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = currentTravelMode == TravelMode.FOOT,
                    onClick = { onModeChange(TravelMode.FOOT) },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    icon = { Icon(Icons.Default.DirectionsWalk, contentDescription = null) }
                ) {
                    Text("Zu Fuß")
                }
                SegmentedButton(
                    selected = currentTravelMode == TravelMode.CAR,
                    onClick = { onModeChange(TravelMode.CAR) },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    icon = { Icon(Icons.Default.DirectionsCar, contentDescription = null) }
                ) {
                    Text("Auto")
                }
            }

            if (!isNavigating && currentTravelMode == TravelMode.CAR) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = routeTimePlan.isPlanned,
                        onClick = onOpenTimePlanner,
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Schedule,
                                contentDescription = null
                            )
                        },
                        label = { Text(routeTimePlan.shortChipLabel()) }
                    )
                    FilterChip(
                        selected = routeAvoidance.avoidMotorways,
                        onClick = onToggleAvoidMotorways,
                        label = { Text("Ohne Autobahn") }
                    )
                    FilterChip(
                        selected = routeAvoidance.avoidTolls,
                        onClick = onToggleAvoidTolls,
                        label = { Text("Ohne Maut") }
                    )
                    FilterChip(
                        selected = routeAvoidance.avoidFerries,
                        onClick = onToggleAvoidFerries,
                        label = { Text("Ohne Fähre") }
                    )
                }
            }

            if (route.isOfflineFallback) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Kein Internet – Luftlinie wird angezeigt",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }

            if (!isNavigating && currentTravelMode == TravelMode.CAR && trafficIncidents.isNotEmpty()) {
                val blocking = trafficIncidents.filter {
                    it.type == TrafficIncidentType.CLOSURE || it.isBlocked
                }
                val (bannerText, bgColor, fgColor) = if (blocking.isNotEmpty()) {
                    val first = blocking.first()
                    val stillCrossing = route.geometryPoints.size >= 2 && blocking.any { inc ->
                        val startPt = route.geometryPoints.first()
                        val endPt = route.geometryPoints.last()
                        inc.effectiveAvoidancePoints().any { pt ->
                            val farFromEndpoints =
                                CarNavigationHelper.haversineMeters(
                                    startPt.latitude, startPt.longitude, pt.latitude, pt.longitude
                                ) > 250.0 &&
                                    CarNavigationHelper.haversineMeters(
                                        endPt.latitude, endPt.longitude, pt.latitude, pt.longitude
                                    ) > 250.0
                            farFromEndpoints &&
                                CarNavigationHelper.distanceToPolyline(pt, route.geometryPoints).first <= 220f
                        }
                    }
                    if (stillCrossing) {
                        Triple(
                            "Sperrung auf ${first.roadId} (${first.source}) – keine Umfahrung gefunden",
                            MaterialTheme.colorScheme.errorContainer,
                            MaterialTheme.colorScheme.onErrorContainer
                        )
                    } else {
                        Triple(
                            "Umleitung um Sperrung (${first.roadId} • ${first.source})",
                            MaterialTheme.colorScheme.primaryContainer,
                            MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                } else {
                    val first = trafficIncidents.first()
                    Triple(
                        "${first.title} (${first.roadId} • ${first.source})",
                        MaterialTheme.colorScheme.surfaceVariant,
                        MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = bgColor,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = bannerText,
                        style = MaterialTheme.typography.bodySmall,
                        color = fgColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }

            if (!isNavigating && alternativeRoutes.size > 1) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    alternativeRoutes.forEachIndexed { idx, alt ->
                        val isSelected = alt == route
                        val label = when {
                            alt.isLearnedPreference -> "⭐ Bevorzugt • ${alt.formattedDuration}"
                            idx == 0 -> "Schnellste • ${alt.formattedDuration}"
                            else -> "Route ${idx + 1} • ${alt.formattedDuration}"
                        }
                        FilterChip(
                            selected = isSelected,
                            onClick = { onSelectAlternativeRoute(alt) },
                            label = { Text(label) }
                        )
                    }
                }
            }

            // Elevation Profile (if available)
            if (route.elevationPoints.size >= 2) {
                Spacer(modifier = Modifier.height(12.dp))
                ElevationProfileView(
                    elevationPoints = route.elevationPoints,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // Long-distance Route Weather (>= 100 km, preview only)
            if (!isNavigating && (isLoadingRouteWeather || routeWeather != null)) {
                Spacer(modifier = Modifier.height(12.dp))
                RouteWeatherStrip(
                    forecast = routeWeather,
                    isLoading = isLoadingRouteWeather,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // 1-Tap Tourist Mode Chip for longer car trips (>= 50 km)
            if (!isNavigating &&
                currentTravelMode == TravelMode.CAR &&
                route.totalDistanceMeters >= 50_000.0 &&
                !isOfflineMode &&
                onToggleTouristMode != null
            ) {
                Spacer(modifier = Modifier.height(10.dp))
                FilterChip(
                    selected = touristModeEnabled,
                    onClick = onToggleTouristMode,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Explore,
                            contentDescription = null
                        )
                    },
                    label = {
                        Text(
                            if (touristModeEnabled) "Reiseführer aktiv"
                            else "Reiseführer für diese Fahrt"
                        )
                    }
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Route Duration & Start Action Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = route.formattedDuration,
                            style = MaterialTheme.typography.headlineLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (route.trafficDelayMinutes >= 3) {
                            val isSevere = route.trafficDelayMinutes >= 15
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (isSevere) {
                                    androidx.compose.ui.graphics.Color(0xFFC62828)
                                } else {
                                    androidx.compose.ui.graphics.Color(0xFFEF6C00)
                                }
                            ) {
                                Text(
                                    text = "+${route.trafficDelayMinutes} Min. Stau",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = androidx.compose.ui.graphics.Color.White,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                    val metaTags = buildList {
                        add("Entfernung: ${route.formattedDistance}")
                        if (route.formattedElevation.isNotBlank()) add(route.formattedElevation)
                        if (route.hasToll) add("Mautpflichtig")
                        if (route.hasFerry) add("Fähre")
                    }.joinToString(" • ")
                    Text(
                        text = metaTags,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (!isNavigating && routeTimePlan.isPlanned) {
                        val fmt = SimpleDateFormat("HH:mm", Locale.GERMANY)
                        val planHint = when (routeTimePlan.mode) {
                            RouteTimeMode.DEPART_AT -> {
                                val arr = routeTimePlan.resolveArrivalMillis(route.totalDurationSeconds)
                                "Ankunft ca. ${fmt.format(Date(arr))} Uhr"
                            }
                            RouteTimeMode.ARRIVE_BY -> {
                                val dep = routeTimePlan.resolveDepartureMillis(route.totalDurationSeconds)
                                "Spätestens losfahren: ${fmt.format(Date(dep))} Uhr"
                            }
                            RouteTimeMode.NOW -> ""
                        }
                        if (planHint.isNotBlank()) {
                            Text(
                                text = planHint,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }

                if (!isNavigating) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (route.steps.isNotEmpty()) {
                            OutlinedButton(
                                onClick = onOpenTurnList,
                                shape = CircleShape,
                                contentPadding = PaddingValues(12.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.FormatListBulleted,
                                    contentDescription = "Abbiegeliste"
                                )
                            }
                        }
                        Button(
                            onClick = onStartNavigation,
                            shape = CircleShape,
                            contentPadding = PaddingValues(12.dp)
                        ) {
                            Icon(Icons.Default.Navigation, contentDescription = "Starten")
                        }
                    }
                } else {
                    OutlinedButton(
                        onClick = onStopNavigation,
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        )
                    ) {
                        Text("Beenden", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }

            // Next Step Anweisung in Navigation Mode
            if (isNavigating && route.steps.isNotEmpty()) {
                val safeIndex = currentStepIndex.coerceIn(0, route.steps.size - 1)
                val isLastStep = safeIndex == route.steps.size - 1 && safeIndex > 0
                val currentStep = route.steps[safeIndex]
                
                Spacer(modifier = Modifier.height(16.dp))
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isLastStep) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.primaryContainer
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val iconVector = if (isLastStep) Icons.Default.Place else getManeuverIcon(currentStep.maneuverModifier)
                        val textColor = if (isLastStep) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onPrimaryContainer
                        
                        Icon(
                            imageVector = iconVector,
                            contentDescription = null,
                            tint = textColor
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = if (isLastStep) "Ziel erreicht" else currentStep.instruction.ifBlank { "Dem Weg folgen" },
                            style = MaterialTheme.typography.titleMedium,
                            color = textColor
                        )
                    }
                }
            }
        }
    }
}
