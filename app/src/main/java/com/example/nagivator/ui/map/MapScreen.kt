package com.example.nagivator.ui.map

import android.Manifest
import android.app.Activity
import android.view.WindowManager
import com.example.nagivator.domain.model.TravelMode
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddLocation
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.LocalGasStation
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.ui.draw.rotate
import androidx.compose.material.icons.filled.Refresh
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.nagivator.data.local.entity.PoiEntity
import com.example.nagivator.domain.NavigationStateHolder
import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.PoiSearchCategory
import com.example.nagivator.ui.components.IconPicker

@Composable
fun MapScreen(
    viewModel: MapViewModel = viewModel(),
    isDarkTheme: Boolean = isSystemInDarkTheme(),
    bottomPadding: Dp = 0.dp,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val uiState by viewModel.uiState.collectAsState()
    val userSettings by viewModel.userSettingsRepository.settings.collectAsState()
    val pois by viewModel.pois.collectAsState()
    val allOfflineRegions by viewModel.allOfflineRegions.collectAsState()
    val azimuthDegrees by viewModel.azimuthDegrees.collectAsState()
    val trafficIncidents by NavigationStateHolder.activeTrafficIncidents.collectAsState()
    var mapController by remember { mutableStateOf<MapLibreController?>(null) }
    var mapBearing by remember { mutableStateOf(0f) }
    var bottomOverlayHeightPx by remember { mutableIntStateOf(0) }

    LaunchedEffect(uiState.isNavigating, uiState.isRoutePlanningMode, uiState.activeRoute) {
        if (uiState.isNavigating || (!uiState.isRoutePlanningMode && uiState.activeRoute == null)) {
            bottomOverlayHeightPx = 0
        }
    }

    var searchQuery by remember { mutableStateOf("") }
    var isSearchActive by remember { mutableStateOf(false) }

    // Dialog state for route saving & offline manager
    var showSaveRouteDialog by remember { mutableStateOf(false) }
    var saveRouteTitleInput by remember { mutableStateOf("") }
    var showOfflineManagerDialog by remember { mutableStateOf(false) }
    var showFuelStationsDialog by remember { mutableStateOf(false) }
    var showCorridorSearchSheet by remember { mutableStateOf(false) }
    var showTurnListSheet by remember { mutableStateOf(false) }
    var showTimePlannerSheet by remember { mutableStateOf(false) }
    var regionNameInput by remember { mutableStateOf("") }

    // Dialog state for adding a new POI candidate
    var poiTitleInput by remember { mutableStateOf("") }
    var poiDescInput by remember { mutableStateOf("") }
    var poiIconInput by remember { mutableStateOf("place") }

    // Dialog state for naming/editing a POI / favorite
    var editingPoiTarget by remember { mutableStateOf<PoiEntity?>(null) }
    var editPoiTitleInput by remember { mutableStateOf("") }
    var editPoiDescInput by remember { mutableStateOf("") }
    var editPoiIconInput by remember { mutableStateOf("place") }

    val openPoiNamingDialog: (PoiEntity) -> Unit = { poi ->
        editingPoiTarget = poi
        editPoiTitleInput = poi.title.ifBlank { poi.displayTitle }
        editPoiDescInput = poi.description
        editPoiIconInput = poi.iconName
    }

    // Permission launcher
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        if (permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        ) {
            viewModel.startLocationUpdates()
        }
    }

    LaunchedEffect(Unit) {
        val perms = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()
        permissionLauncher.launch(perms)
    }

    // Keep screen awake during active turn-by-turn navigation
    DisposableEffect(uiState.isNavigating) {
        val activity = context as? Activity
        if (uiState.isNavigating) {
            activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        // 1. Native GPU Vector Map View (MapLibre + OpenFreeMap)
        MapLibreMapView(
            modifier = Modifier.fillMaxSize(),
            currentLocation = uiState.currentLocation,
            azimuthDegrees = if (uiState.travelMode == TravelMode.CAR) null else azimuthDegrees,
            isDarkTheme = isDarkTheme,
            isNavigating = uiState.isNavigating,
            isOverviewMode = uiState.isOverviewMode,
            previewBottomPaddingPx = bottomOverlayHeightPx,
            centerOnLocationTrigger = uiState.centerOnLocationTrigger,
            pois = pois,
            activeRoute = uiState.activeRoute,
            alternativeRoutes = uiState.alternativeRoutes,
            selectedPoi = uiState.selectedPoi,
            onSelectAlternativeRoute = { viewModel.selectAlternativeRoute(it) },
            onPoiClick = { poi ->
                if (uiState.isRoutePlanningMode) {
                    viewModel.addWaypoint(LocationPoint(poi.latitude, poi.longitude, poi.displayTitle))
                } else {
                    viewModel.selectPoi(poi)
                }
            },
            onMapClick = { lat, lon ->
                if (uiState.isRoutePlanningMode) {
                    viewModel.addWaypoint(LocationPoint(lat, lon, "Wegpunkt"))
                } else {
                    viewModel.onMapSingleTap(lat, lon)
                }
            },
            onMapLongClick = { lat, lon ->
                viewModel.onMapLongClick(lat, lon)
            },
            onBearingChanged = { bearing ->
                mapBearing = bearing
            },
            onMapReady = { controller ->
                mapController = controller
            }
        )

        if (uiState.isNavigating && uiState.activeRoute != null) {
            // Fullscreen Dedicated Navigation View
            NavigationView(
                route = uiState.activeRoute!!,
                currentStepIndex = uiState.currentRouteStepIndex,
                isMuted = uiState.isMuted,
                isOverviewMode = uiState.isOverviewMode,
                mapOrientation = mapBearing,
                bottomPadding = bottomPadding,
                showFuelButton = userSettings.isFuelSearchConfigured && !userSettings.offlineModeEnabled,
                showCorridorSearchButton = !userSettings.offlineModeEnabled,
                onToggleMute = { viewModel.toggleMute() },
                onToggleOverviewMode = { viewModel.toggleOverviewMode() },
                onOpenFuelStations = {
                    viewModel.loadNearbyFuelStations()
                    showFuelStationsDialog = true
                },
                onOpenCorridorSearch = {
                    showCorridorSearchSheet = true
                },
                onReportClosureAhead = { viewModel.reportRoadBlockedAhead() },
                onOpenTurnList = { showTurnListSheet = true },
                onAcceptJamDetour = { viewModel.acceptJamDetourProposal() },
                onDismissJamDetour = { viewModel.dismissJamDetourProposal() },
                onResetNorth = {
                    mapController?.resetNorth()
                },
                onStopNavigation = { viewModel.stopNavigation() }
            )
        } else {
            // Standard Map Search Bar
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .align(Alignment.TopCenter)
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 6.dp,
                    shadowElevation = 8.dp
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        TextField(
                            value = searchQuery,
                            onValueChange = {
                                searchQuery = it
                                val trimmed = it.trim()
                                if (trimmed.length >= 3) {
                                    viewModel.search(trimmed)
                                    isSearchActive = true
                                } else {
                                    isSearchActive = false
                                    viewModel.search("")
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = {
                                Text(
                                    "Ort oder Adresse suchen...",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = "Suchen",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            },
                            trailingIcon = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (uiState.isSearching) {
                                        CircularProgressIndicator(
                                            modifier = Modifier
                                                .padding(end = if (searchQuery.isNotEmpty()) 4.dp else 12.dp)
                                                .size(20.dp),
                                            strokeWidth = 2.5.dp,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    if (searchQuery.isNotEmpty()) {
                                        IconButton(onClick = {
                                            searchQuery = ""
                                            isSearchActive = false
                                            viewModel.search("")
                                        }) {
                                            Icon(
                                                imageVector = Icons.Default.Clear,
                                                contentDescription = "Löschen",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = {
                                    val trimmed = searchQuery.trim()
                                    if (trimmed.length >= 3) {
                                        isSearchActive = true
                                        viewModel.search(trimmed, immediate = true)
                                    }
                                }
                            ),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                disabledContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent
                            )
                        )
                        AnimatedVisibility(
                            visible = uiState.isSearching,
                            enter = fadeIn() + expandVertically(),
                            exit = fadeOut() + shrinkVertically()
                        ) {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(3.dp),
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                            )
                        }
                    }
                }

                // "In der Nähe" category chips below search bar
                if (!isSearchActive && !userSettings.offlineModeEnabled && !uiState.isRoutePlanningMode && uiState.activeRoute == null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PoiSearchCategory.entries.filter { it.nearbyVisible }.forEach { cat ->
                            val isSelected = uiState.activeNearbyCategory == cat
                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    val center = mapController?.visibleBounds()?.let { b ->
                                        ((b.latitudeNorth + b.latitudeSouth) / 2.0) to
                                            ((b.longitudeEast + b.longitudeWest) / 2.0)
                                    }
                                    viewModel.searchNearbyCategory(cat, center?.first, center?.second)
                                },
                                label = { Text(cat.shortLabel) },
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                                    labelColor = MaterialTheme.colorScheme.onSurface,
                                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = isSelected,
                                    borderColor = MaterialTheme.colorScheme.outlineVariant
                                )
                            )
                        }
                    }

                    AnimatedVisibility(
                        visible = uiState.activeNearbyCategory != null,
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically()
                    ) {
                        Column {
                            Spacer(modifier = Modifier.height(6.dp))
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(20.dp),
                                color = MaterialTheme.colorScheme.surface,
                                tonalElevation = 8.dp,
                                shadowElevation = 10.dp
                            ) {
                                when {
                                    uiState.isLoadingNearbyCategory -> {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 16.dp, vertical = 14.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                            Text(
                                                text = "Suche ${uiState.activeNearbyCategory?.label.orEmpty()} in der Nähe…",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                    uiState.nearbyCategoryResults.isNotEmpty() -> {
                                        LazyColumn(modifier = Modifier.heightIn(max = 240.dp)) {
                                            items(uiState.nearbyCategoryResults, key = { it.id }) { item ->
                                                val distLabel = if (item.distanceMeters >= 1_000.0) {
                                                    String.format(Locale.GERMANY, "%.1f km", item.distanceMeters / 1_000.0)
                                                } else {
                                                    "${item.distanceMeters.toInt()} m"
                                                }
                                                ListItem(
                                                    headlineContent = {
                                                        Text(item.name, style = MaterialTheme.typography.titleMedium)
                                                    },
                                                    supportingContent = {
                                                        Text(
                                                            text = listOfNotNull(
                                                                distLabel,
                                                                item.subtitle.takeIf { it.isNotBlank() }
                                                            ).joinToString(" • "),
                                                            style = MaterialTheme.typography.bodySmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                    },
                                                    leadingContent = {
                                                        Icon(
                                                            imageVector = Icons.Default.Place,
                                                            contentDescription = null,
                                                            tint = MaterialTheme.colorScheme.primary
                                                        )
                                                    },
                                                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                                    modifier = Modifier.clickable {
                                                        viewModel.selectPoi(
                                                            PoiEntity(
                                                                title = item.name,
                                                                description = item.subtitle,
                                                                latitude = item.latitude,
                                                                longitude = item.longitude
                                                            ),
                                                            preloadedDetails = item.richDetails
                                                        )
                                                        viewModel.clearNearbyCategorySearch()
                                                    }
                                                )
                                            }
                                        }
                                    }
                                    else -> {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 16.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = uiState.nearbyCategoryError ?: "Keine Orte gefunden.",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            IconButton(onClick = { viewModel.clearNearbyCategorySearch() }) {
                                                Icon(Icons.Default.Clear, contentDescription = "Schließen")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Offline Mode Indicator Badge
                if (userSettings.offlineModeEnabled && !isSearchActive) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        shadowElevation = 4.dp,
                        modifier = Modifier.clickable {
                            showOfflineManagerDialog = true
                            viewModel.refreshOfflineCacheSize(context)
                        }
                    ) {
                        Text(
                            text = "Offline-Modus aktiv • Nur lokale Karten & Routing",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }

                // Search Results / Loading / Empty-State Dropdown
                AnimatedVisibility(
                    visible = isSearchActive && (uiState.isSearching || uiState.searchResults.isNotEmpty() || uiState.hasSearched),
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Column {
                        Spacer(modifier = Modifier.height(8.dp))
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.surface,
                            tonalElevation = 8.dp,
                            shadowElevation = 10.dp
                        ) {
                            when {
                                uiState.isSearching && uiState.searchResults.isEmpty() -> {
                                    SearchLoadingPlaceholder(
                                        query = searchQuery.trim(),
                                        isOffline = userSettings.offlineModeEnabled
                                    )
                                }
                                uiState.searchResults.isNotEmpty() -> {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        if (uiState.isSearching) {
                                            LinearProgressIndicator(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(2.dp),
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                        LazyColumn(modifier = Modifier.heightIn(max = 260.dp)) {
                                            items(uiState.searchResults) { point ->
                                                ListItem(
                                                    headlineContent = {
                                                        Text(
                                                            point.name,
                                                            style = MaterialTheme.typography.titleMedium
                                                        )
                                                    },
                                                    supportingContent = {
                                                        if (point.address.isNotBlank()) {
                                                            Text(
                                                                point.address,
                                                                style = MaterialTheme.typography.bodySmall,
                                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                                            )
                                                        }
                                                    },
                                                    leadingContent = {
                                                        Icon(
                                                            imageVector = Icons.Default.Place,
                                                            contentDescription = null,
                                                            tint = MaterialTheme.colorScheme.primary
                                                        )
                                                    },
                                                    colors = ListItemDefaults.colors(
                                                        containerColor = Color.Transparent
                                                    ),
                                                    modifier = Modifier.clickable {
                                                        if (uiState.isRoutePlanningMode) {
                                                            viewModel.addWaypoint(LocationPoint(point.latitude, point.longitude, point.name))
                                                        } else {
                                                            val dummyPoi = PoiEntity(
                                                                title = point.name,
                                                                description = point.address,
                                                                latitude = point.latitude,
                                                                longitude = point.longitude
                                                            )
                                                            viewModel.selectPoi(dummyPoi)
                                                        }
                                                        isSearchActive = false
                                                        searchQuery = ""
                                                        viewModel.search("")
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                                else -> {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 18.dp, vertical = 16.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Search,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Text(
                                            text = "Keine Orte für \"${searchQuery.trim()}\" gefunden",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 3. Location Center & Offline Download FABs
            val fabBottomPadding = when {
                uiState.isRoutePlanningMode && uiState.isRoutePlannerMinimized -> 100.dp
                uiState.isRoutePlanningMode -> 380.dp
                uiState.activeRoute != null || uiState.selectedPoi != null -> 220.dp
                else -> 24.dp
            }
            
            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(bottom = bottomPadding + fabBottomPadding, end = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                FloatingActionButton(
                    onClick = {
                        mapController?.resetNorth()
                    },
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.primary,
                    elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Explore,
                        contentDescription = "Karte nach Norden ausrichten",
                        modifier = Modifier.rotate(-mapBearing)
                    )
                }

                if (userSettings.isFuelSearchConfigured && !userSettings.offlineModeEnabled) {
                    FloatingActionButton(
                        onClick = {
                            viewModel.loadNearbyFuelStations()
                            showFuelStationsDialog = true
                        },
                        containerColor = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.primary,
                        elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 6.dp)
                    ) {
                        Icon(Icons.Default.LocalGasStation, contentDescription = "Günstig tanken")
                    }
                }

                FloatingActionButton(
                    onClick = {
                        viewModel.refreshOfflineCacheSize(context)
                        showOfflineManagerDialog = true
                    },
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.primary,
                    elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 6.dp)
                ) {
                    Icon(Icons.Default.CloudDownload, contentDescription = "Offline-Karten & Speicher")
                }

                FloatingActionButton(
                    onClick = { viewModel.centerOnCurrentLocation() },
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.primary,
                    elevation = FloatingActionButtonDefaults.elevation(defaultElevation = 6.dp)
                ) {
                    Icon(Icons.Default.MyLocation, contentDescription = "Mein Standort")
                }
            }

            // 4. POI Details Popup OR Route Card Overlay at Bottom
            if (uiState.isRoutePlanningMode) {
                RoutePlannerCard(
                    waypoints = uiState.plannedWaypoints,
                    route = uiState.activeRoute,
                    routeWeather = uiState.routeWeather,
                    isLoadingRouteWeather = uiState.isLoadingRouteWeather,
                    currentTravelMode = uiState.travelMode,
                    isCalculatingRoute = uiState.isCalculatingRoute,
                    isMinimized = uiState.isRoutePlannerMinimized,
                    isSavedRoute = uiState.loadedSavedRoute != null,
                    routeTimePlan = uiState.routeTimePlan,
                    onOpenTimePlanner = { showTimePlannerSheet = true },
                    onOpenTurnList = { showTurnListSheet = true },
                    onModeChange = { viewModel.setTravelMode(it) },
                    onRemoveWaypoint = { viewModel.removeWaypoint(it) },
                    onMoveWaypoint = { from, to -> viewModel.moveWaypoint(from, to) },
                    onStartNavigation = { viewModel.startNavigation() },
                    onSaveRoute = { showSaveRouteDialog = true },
                    onDeleteSavedRoute = { viewModel.deleteLoadedSavedRoute() },
                    onClosePlanner = { viewModel.exitRoutePlanningMode() },
                    onToggleMinimize = { viewModel.toggleRoutePlannerMinimized() },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .onGloballyPositioned { bottomOverlayHeightPx = it.size.height }
                        .padding(bottom = bottomPadding)
                )
            } else if (uiState.activeRoute != null) {
                RouteCard(
                    route = uiState.activeRoute!!,
                    alternativeRoutes = uiState.alternativeRoutes,
                    trafficIncidents = trafficIncidents,
                    routeWeather = uiState.routeWeather,
                    isLoadingRouteWeather = uiState.isLoadingRouteWeather,
                    selectedPoi = uiState.selectedPoi,
                    currentTravelMode = uiState.travelMode,
                    isNavigating = uiState.isNavigating,
                    currentStepIndex = uiState.currentRouteStepIndex,
                    touristModeEnabled = userSettings.touristModeEnabled,
                    isOfflineMode = userSettings.offlineModeEnabled,
                    routeAvoidance = uiState.routeAvoidance,
                    routeTimePlan = uiState.routeTimePlan,
                    onToggleAvoidMotorways = { viewModel.toggleAvoidMotorways() },
                    onToggleAvoidTolls = { viewModel.toggleAvoidTolls() },
                    onToggleAvoidFerries = { viewModel.toggleAvoidFerries() },
                    onOpenTimePlanner = { showTimePlannerSheet = true },
                    onOpenTurnList = { showTurnListSheet = true },
                    onToggleTouristMode = {
                        viewModel.userSettingsRepository.setTouristModeEnabled(!userSettings.touristModeEnabled)
                    },
                    onSelectAlternativeRoute = { viewModel.selectAlternativeRoute(it) },
                    onModeChange = { mode ->
                        viewModel.setTravelMode(mode)
                    },
                    onStartNavigation = { viewModel.startNavigation() },
                    onStopNavigation = { viewModel.stopNavigation() },
                    onToggleFavorite = { poi ->
                        if (!poi.isFavorite) {
                            openPoiNamingDialog(poi)
                        } else {
                            viewModel.toggleFavorite(poi)
                        }
                    },
                    onEditPoi = openPoiNamingDialog,
                    onDeletePoi = { poi -> viewModel.deletePoi(poi) },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .onGloballyPositioned { bottomOverlayHeightPx = it.size.height }
                        .padding(bottom = bottomPadding)
                )
            } else if (uiState.selectedPoi != null) {
                PoiDetailsCard(
                    poi = uiState.selectedPoi!!,
                    isCalculatingRoute = uiState.isCalculatingRoute,
                    poiDetails = uiState.selectedPoiDetails,
                    isLoadingDetails = uiState.isLoadingPoiDetails,
                    onStartRoute = { mode ->
                        viewModel.startRouteToPoi(uiState.selectedPoi!!, mode)
                    },
                    onStartRoutePlanner = { viewModel.enterRoutePlanningMode() },
                    onClose = { viewModel.selectPoi(null) },
                    onToggleFavorite = { poi ->
                        if (!poi.isFavorite) {
                            openPoiNamingDialog(poi)
                        } else {
                            viewModel.toggleFavorite(poi)
                        }
                    },
                    onEditPoi = openPoiNamingDialog,
                    onDeletePoi = { poi -> viewModel.deletePoi(poi) },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = bottomPadding)
                )
            }
        }

        // 5. New POI Candidate Dialog
        uiState.newPoiCandidate?.let { candidate ->
            AlertDialog(
                onDismissRequest = {
                    viewModel.dismissNewPoiCandidate()
                    poiTitleInput = ""
                    poiDescInput = ""
                    poiIconInput = "place"
                },
                icon = {
                    Icon(
                        Icons.Default.AddLocation,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                },
                title = {
                    Text(
                        "Neuen Ort speichern",
                        style = MaterialTheme.typography.headlineSmall
                    )
                },
                text = {
                    Column {
                        Text(
                            "Möchten Sie diesen Standort als Favorit/POI speichern?",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        OutlinedTextField(
                            value = poiTitleInput,
                            onValueChange = { poiTitleInput = it },
                            label = { Text("Name / Titel") },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = poiDescInput,
                            onValueChange = { poiDescInput = it },
                            label = { Text("Beschreibung (optional)") },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        IconPicker(
                            selectedIconKey = poiIconInput,
                            onIconSelected = { poiIconInput = it }
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        androidx.compose.material3.HorizontalDivider()
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = "Oder als Straßensperrung / Baustelle markieren:",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(7, 14, 30).forEach { days ->
                                OutlinedButton(
                                    onClick = {
                                        viewModel.markCandidateAsRoadClosure(days)
                                        poiTitleInput = ""
                                        poiDescInput = ""
                                        poiIconInput = "place"
                                        android.widget.Toast.makeText(
                                            context,
                                            "Sperrung für $days Tage gespeichert",
                                            android.widget.Toast.LENGTH_SHORT
                                        ).show()
                                    },
                                    modifier = Modifier.weight(1f),
                                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 6.dp)
                                ) {
                                    Text("${days} T.", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            viewModel.saveCandidateAsPoi(poiTitleInput, poiDescInput, poiIconInput)
                            poiTitleInput = ""
                            poiDescInput = ""
                            poiIconInput = "place"
                        }
                    ) {
                        Text("Speichern", style = MaterialTheme.typography.labelLarge)
                    }
                },
                dismissButton = {
                    TextButton(onClick = {
                        viewModel.dismissNewPoiCandidate()
                        poiTitleInput = ""
                        poiDescInput = ""
                        poiIconInput = "place"
                    }) {
                        Text("Abbrechen", style = MaterialTheme.typography.labelLarge)
                    }
                },
                shape = RoundedCornerShape(28.dp),
                containerColor = MaterialTheme.colorScheme.surface
            )
        }

        // 5b. Edit / Name Favorite Dialog
        editingPoiTarget?.let { targetPoi ->
            AlertDialog(
                onDismissRequest = { editingPoiTarget = null },
                icon = {
                    Icon(
                        imageVector = if (targetPoi.isFavorite) Icons.Default.Edit else Icons.Default.Favorite,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                },
                title = {
                    Text(
                        text = if (targetPoi.isFavorite) "Favorit bearbeiten" else "Favorit speichern & benennen",
                        style = MaterialTheme.typography.headlineSmall
                    )
                },
                text = {
                    Column {
                        Text(
                            text = if (targetPoi.isFavorite)
                                "Passen Sie den Namen, die Notiz oder das Symbol des Favoriten an:"
                            else
                                "Geben Sie diesem Favoriten einen Namen und wählen Sie optional ein Symbol:",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        OutlinedTextField(
                            value = editPoiTitleInput,
                            onValueChange = { editPoiTitleInput = it },
                            label = { Text("Name des Favoriten") },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = editPoiDescInput,
                            onValueChange = { editPoiDescInput = it },
                            label = { Text("Notiz / Beschreibung (optional)") },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        IconPicker(
                            selectedIconKey = editPoiIconInput,
                            onIconSelected = { editPoiIconInput = it }
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            viewModel.savePoiAsFavorite(
                                poi = targetPoi,
                                customTitle = editPoiTitleInput.trim(),
                                description = editPoiDescInput.trim(),
                                iconName = editPoiIconInput
                            )
                            editingPoiTarget = null
                        }
                    ) {
                        Text("Speichern", style = MaterialTheme.typography.labelLarge)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { editingPoiTarget = null }) {
                        Text("Abbrechen", style = MaterialTheme.typography.labelLarge)
                    }
                },
                shape = RoundedCornerShape(28.dp),
                containerColor = MaterialTheme.colorScheme.surface
            )
        }

        // 6. Save Route Dialog
        if (showSaveRouteDialog && uiState.activeRoute != null) {
            AlertDialog(
                onDismissRequest = { showSaveRouteDialog = false },
                title = { Text("Route in Favoriten speichern", style = MaterialTheme.typography.titleLarge) },
                text = {
                    Column {
                        OutlinedTextField(
                            value = saveRouteTitleInput,
                            onValueChange = { saveRouteTitleInput = it },
                            label = { Text("Titel der Route") },
                            placeholder = { Text("z.B. Waldspaziergang oder Fahrradtour") },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            viewModel.saveActiveRoute(saveRouteTitleInput)
                            saveRouteTitleInput = ""
                            showSaveRouteDialog = false
                        }
                    ) {
                        Text("Speichern", style = MaterialTheme.typography.labelLarge)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showSaveRouteDialog = false }) {
                        Text("Abbrechen", style = MaterialTheme.typography.labelLarge)
                    }
                },
                shape = RoundedCornerShape(28.dp),
                containerColor = MaterialTheme.colorScheme.surface
            )
        }

        // 7. Full-Screen Offline Center (Regions + Search Index + BRouter Routing Catalog)
        if (showOfflineManagerDialog) {
            com.example.nagivator.ui.offline.OfflineManagerScreen(
                viewModel = viewModel,
                mapController = mapController,
                onBack = {
                    showOfflineManagerDialog = false
                    viewModel.dismissOfflineDownloadStatus()
                }
            )
        }

        // 8. Pre-Download Confirmation & Size Estimate Dialog
        uiState.pendingDownloadEstimate?.let { estimate ->
            var alsoDownloadRouting by remember(estimate) { mutableStateOf(false) }
            val centerLat = (estimate.minLat + estimate.maxLat) / 2.0
            val centerLon = (estimate.minLon + estimate.maxLon) / 2.0
            val routingTileFile = remember(estimate) {
                com.example.nagivator.data.repository.OfflineRoutingRepository.segmentNameFor(centerLat, centerLon)
            }
            val routingTileDesc = remember(routingTileFile) {
                com.example.nagivator.data.repository.OfflineRoutingCatalog.describeSegment(routingTileFile)
            }
            val isRoutingAlreadyInstalled = uiState.installedRoutingSegments.any { it.fileName == routingTileFile }

            LaunchedEffect(estimate) {
                regionNameInput = estimate.suggestedName
            }
            AlertDialog(
                onDismissRequest = { viewModel.dismissDownloadEstimate() },
                icon = {
                    Icon(Icons.Default.CloudDownload, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                },
                title = { Text("Kartenbereich herunterladen?", style = MaterialTheme.typography.titleLarge) },
                text = {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = regionNameInput,
                            onValueChange = { regionNameInput = it },
                            label = { Text("Name der Region") },
                            placeholder = { Text("z.B. Düsseldorf oder Berlin") },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "Der gewählte Bildschirmausschnitt wird inkl. lokalem Offline-Suchindex gespeichert.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Text("Anzahl Kacheln: ${estimate.totalTiles}", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                Spacer(modifier = Modifier.height(4.dp))
                                Text("Geschätzte Größe: ca. %.1f MB".format(estimate.estimatedSizeMB), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                Spacer(modifier = Modifier.height(4.dp))
                                Text("Zoomstufen: ${estimate.minZoom} bis ${estimate.maxZoom}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f))
                            }
                        }
                        if (!isRoutingAlreadyInstalled) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { alsoDownloadRouting = !alsoDownloadRouting },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                androidx.compose.material3.Checkbox(
                                    checked = alsoDownloadRouting,
                                    onCheckedChange = { alsoDownloadRouting = it }
                                )
                                Column(modifier = Modifier.padding(start = 4.dp)) {
                                    Text(
                                        text = "Offline-Routing mitladen (${routingTileDesc.title})",
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Text(
                                        text = "$routingTileFile • ca. 100–185 MB (WLAN empfohlen)",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            mapController?.let { controller ->
                                viewModel.confirmOfflineMapDownload(
                                    context = context,
                                    controller = controller,
                                    customRegionName = regionNameInput,
                                    alsoDownloadRoutingTile = alsoDownloadRouting
                                )
                            }
                        },
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Text("Jetzt herunterladen")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { viewModel.dismissDownloadEstimate() }) {
                        Text("Abbrechen", style = MaterialTheme.typography.labelLarge)
                    }
                },
                shape = RoundedCornerShape(28.dp),
                containerColor = MaterialTheme.colorScheme.surface
            )
        }

        if (showFuelStationsDialog) {
            val fuelLabel = userSettings.fuelType?.label ?: "Tanken"
            val hasActiveRoute = uiState.activeRoute != null && (uiState.activeRoute?.waypoints?.size ?: 0) >= 2
            AlertDialog(
                onDismissRequest = { showFuelStationsDialog = false },
                title = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Günstig tanken ($fuelLabel)", style = MaterialTheme.typography.titleMedium)
                        IconButton(onClick = { viewModel.loadNearbyFuelStations(forceRefresh = true) }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Aktualisieren")
                        }
                    }
                },
                text = {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        when {
                            uiState.isLoadingFuelStations -> {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 20.dp),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Text("Lade Live-Preise…")
                                }
                            }
                            uiState.fuelStations.isEmpty() -> {
                                Text(
                                    text = uiState.fuelStationsError ?: "Keine geöffneten Tankstellen gefunden.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            else -> {
                                LazyColumn(modifier = Modifier.heightIn(max = 340.dp)) {
                                    items(uiState.fuelStations) { station ->
                                        val priceStr = com.example.nagivator.data.repository.FuelPriceRepository
                                            .formatGermanFuelPrice(station.priceEur)
                                        val distStr = String.format(Locale.GERMANY, "%.1f km", station.distanceKm)
                                        ListItem(
                                            headlineContent = {
                                                Text(
                                                    text = "$priceStr • ${station.displayTitle}",
                                                    style = MaterialTheme.typography.titleSmall
                                                )
                                            },
                                            supportingContent = {
                                                Text(
                                                    text = listOf(distStr, station.formattedAddress)
                                                        .filter { it.isNotBlank() }
                                                        .joinToString(" • "),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            },
                                            trailingContent = {
                                                TextButton(
                                                    onClick = {
                                                        showFuelStationsDialog = false
                                                        viewModel.navigateToFuelStation(station, asWaypoint = hasActiveRoute)
                                                    }
                                                ) {
                                                    Text(if (hasActiveRoute) "+ Stopp" else "Route")
                                                }
                                            },
                                            colors = ListItemDefaults.colors(containerColor = Color.Transparent)
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Preise: Tankerkönig / MTS-K (CC BY 4.0)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showFuelStationsDialog = false }) {
                        Text("Schließen")
                    }
                },
                shape = RoundedCornerShape(28.dp),
                containerColor = MaterialTheme.colorScheme.surface
            )
        }

        if (showCorridorSearchSheet && uiState.activeRoute != null) {
            CorridorSearchSheet(
                selectedCategory = uiState.selectedCorridorCategory,
                results = uiState.corridorResults,
                isLoading = uiState.isLoadingCorridor,
                errorMessage = uiState.corridorError,
                onSelectCategory = { viewModel.searchCorridorCategory(it) },
                onFreeTextSearch = { viewModel.searchCorridorFreeText(it) },
                onInsertWaypoint = { poi ->
                    viewModel.insertWaypointAlongRoute(poi)
                    showCorridorSearchSheet = false
                },
                onDismiss = { showCorridorSearchSheet = false }
            )
        }

        if (showTurnListSheet && uiState.activeRoute != null) {
            TurnByTurnSheet(
                steps = uiState.activeRoute!!.steps,
                currentStepIndex = uiState.currentRouteStepIndex,
                isNavigating = uiState.isNavigating,
                onDismiss = { showTurnListSheet = false }
            )
        }

        if (showTimePlannerSheet) {
            com.example.nagivator.ui.components.RouteTimePlannerSheet(
                currentPlan = uiState.routeTimePlan,
                routeDurationSeconds = uiState.activeRoute?.totalDurationSeconds ?: 0.0,
                onApplyPlan = { plan ->
                    showTimePlannerSheet = false
                    viewModel.setRouteTimePlan(plan)
                },
                onDismiss = { showTimePlannerSheet = false }
            )
        }
    }
}

@Composable
private fun SearchLoadingPlaceholder(
    query: String,
    isOffline: Boolean
) {
    val infiniteTransition = rememberInfiniteTransition(label = "search_shimmer")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.65f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 750),
            repeatMode = RepeatMode.Reverse
        ),
        label = "shimmer_alpha"
    )
    val shimmerColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = pulseAlpha)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.2.dp,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = if (isOffline) {
                    "Suche lokal nach \"$query\"…"
                } else {
                    "Suche nach \"$query\"…"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }

        val widths = listOf(0.68f, 0.54f, 0.62f)
        widths.forEach { titleFraction ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(shimmerColor)
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(titleFraction)
                            .height(12.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(shimmerColor)
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(titleFraction * 0.72f)
                            .height(9.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(shimmerColor.copy(alpha = pulseAlpha * 0.75f))
                    )
                }
            }
        }
    }
}
