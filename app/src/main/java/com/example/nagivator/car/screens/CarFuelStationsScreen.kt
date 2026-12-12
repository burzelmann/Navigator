package com.example.nagivator.car.screens

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.lifecycleScope
import com.example.nagivator.car.surface.CarMapSurfaceRenderer
import com.example.nagivator.data.local.NagivatorDatabase
import com.example.nagivator.data.repository.FuelPriceRepository
import com.example.nagivator.data.repository.FuelStation
import com.example.nagivator.data.repository.RoutingRepository
import com.example.nagivator.data.repository.TripHistoryRepository
import com.example.nagivator.data.repository.UserSettingsRepository
import com.example.nagivator.domain.NavigationStateHolder
import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.TravelMode
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Android Auto screen listing the cheapest open fuel stations near the current GPS position
 * via Tankerkönig (MTS-K). Supports direct navigation or 1-tap waypoint insertion during an active trip.
 */
class CarFuelStationsScreen(
    carContext: CarContext,
    private val surfaceRenderer: CarMapSurfaceRenderer
) : Screen(carContext) {

    private val userSettingsRepository = UserSettingsRepository.getInstance(carContext)
    private val fuelPriceRepository = FuelPriceRepository()
    private val routingRepository = RoutingRepository()
    private val tripHistoryRepository = TripHistoryRepository(
        NagivatorDatabase.getDatabase(carContext).tripHistoryDao()
    )

    private var stations: List<FuelStation> = emptyList()
    private var isLoading = true
    private var isCalculating = false
    private var errorMessage: String? = null

    init {
        loadStations()
    }

    private fun loadStations() {
        val settings = userSettingsRepository.settings.value
        val fuelType = settings.fuelType
        val apiKey = settings.tankerkoenigApiKey
        val loc = NavigationStateHolder.currentLocation.value

        if (UserSettingsRepository.isOfflineModeEnabled) {
            isLoading = false
            errorMessage = "Im Offline-Modus sind keine Live-Tankpreise verfügbar."
            invalidate()
            return
        }
        if (apiKey.isBlank() || fuelType == null) {
            isLoading = false
            errorMessage = "Bitte im Smartphone-Profil Tankerkönig API-Key & Kraftstoffsorte festlegen."
            invalidate()
            return
        }
        if (loc == null) {
            isLoading = false
            errorMessage = "Warte auf GPS-Position…"
            invalidate()
            return
        }

        lifecycleScope.launch {
            isLoading = true
            errorMessage = null
            invalidate()

            val activeRoute = NavigationStateHolder.activeRoute.value
            val useRouteCorridor = NavigationStateHolder.isNavigating.value &&
                activeRoute != null &&
                activeRoute.geometryPoints.size >= 2

            val result = if (useRouteCorridor && activeRoute != null) {
                fuelPriceRepository.fetchStationsAlongRoute(
                    route = activeRoute,
                    fuelType = fuelType,
                    apiKey = apiKey
                )
            } else {
                fuelPriceRepository.fetchNearbyStations(
                    latitude = loc.latitude,
                    longitude = loc.longitude,
                    radiusKm = settings.fuelSearchRadiusKm,
                    fuelType = fuelType,
                    apiKey = apiKey
                )
            }
            isLoading = false
            result.onSuccess { list ->
                stations = list.take(6)
                if (stations.isEmpty()) {
                    errorMessage = if (useRouteCorridor) {
                        "Keine geöffneten ${fuelType.label}-Tankstellen entlang der Route gefunden."
                    } else {
                        "Keine geöffneten ${fuelType.label}-Tankstellen im Umkreis von ${settings.fuelSearchRadiusKm} km."
                    }
                }
            }.onFailure { err ->
                errorMessage = err.localizedMessage ?: "Tankpreise konnten nicht geladen werden."
            }
            invalidate()
        }
    }

    private fun navigateToStation(station: FuelStation) {
        val startLoc = NavigationStateHolder.currentLocation.value
        if (startLoc == null) {
            CarToast.makeText(carContext, "Warte auf GPS-Position…", CarToast.LENGTH_SHORT).show()
            return
        }

        val stationPoint = LocationPoint(
            latitude = station.latitude,
            longitude = station.longitude,
            name = "${station.displayTitle} (${FuelPriceRepository.formatGermanFuelPrice(station.priceEur)})",
            address = station.formattedAddress
        )

        val activeRoute = NavigationStateHolder.activeRoute.value
        val isActiveNav = NavigationStateHolder.isNavigating.value && activeRoute != null
        val waypoints = if (isActiveNav && activeRoute != null && activeRoute.waypoints.size >= 2) {
            // Insert fuel station as intermediate stop before final destination
            listOf(startLoc, stationPoint, activeRoute.waypoints.last())
        } else {
            listOf(startLoc, stationPoint)
        }

        isCalculating = true
        invalidate()

        lifecycleScope.launch {
            val carSpeedPref = userSettingsRepository.settings.value.carSpeed
            val result = routingRepository.getRoute(
                waypoints = waypoints,
                mode = TravelMode.CAR,
                carSpeedPref = carSpeedPref
            )
            isCalculating = false
            result.onSuccess { route ->
                if (!isActiveNav) {
                    tripHistoryRepository.recordTrip(startLoc, stationPoint, TravelMode.CAR)
                }
                NavigationStateHolder.startNavigation(route)
                NavigationStateHolder.updateStepIndex(
                    com.example.nagivator.car.CarNavigationHelper.initialStepIndex(route.steps)
                )
                surfaceRenderer.updateRoute(route)
                val toastMsg = if (isActiveNav) {
                    "Tankstopp ${station.displayTitle} eingefügt"
                } else {
                    "Navigation zu ${station.displayTitle} gestartet"
                }
                CarToast.makeText(carContext, toastMsg, CarToast.LENGTH_SHORT).show()
                if (isActiveNav) {
                    screenManager.popTo(CarNavigationScreen.SCREEN_MARKER)
                } else {
                    screenManager.popToRoot()
                }
            }.onFailure { err ->
                invalidate()
                CarToast.makeText(
                    carContext,
                    err.localizedMessage ?: "Routenberechnung fehlgeschlagen",
                    CarToast.LENGTH_LONG
                ).show()
            }
        }
    }

    override fun onGetTemplate(): Template {
        val fuelLabel = userSettingsRepository.settings.value.fuelType?.label ?: "Tanken"
        val isActiveNav = NavigationStateHolder.isNavigating.value

        if (isLoading || isCalculating) {
            return ListTemplate.Builder()
                .setTitle(if (isCalculating) "Route wird berechnet…" else "Günstig tanken ($fuelLabel)")
                .setHeaderAction(Action.BACK)
                .setLoading(true)
                .build()
        }

        val listBuilder = ItemList.Builder()
        if (stations.isEmpty()) {
            listBuilder.setNoItemsMessage(errorMessage ?: "Keine Tankstellen gefunden.")
        } else {
            stations.forEach { st ->
                val priceStr = FuelPriceRepository.formatGermanFuelPrice(st.priceEur)
                val distStr = if (st.routeDetourKm != null) {
                    String.format(Locale.GERMANY, "+%.1f km", st.routeDetourKm)
                } else {
                    String.format(Locale.GERMANY, "%.1f km", st.distanceKm)
                }
                val actionHint = if (isActiveNav) "Als Zwischenstopp" else st.fuelType.label
                val subtitle = listOf(st.formattedAddress, actionHint)
                    .filter { it.isNotBlank() }
                    .joinToString(" • ")

                listBuilder.addItem(
                    Row.Builder()
                        .setTitle("$priceStr • ${st.displayTitle} ($distStr)")
                        .addText(subtitle)
                        .setOnClickListener {
                            if (!isCalculating) {
                                navigateToStation(st)
                            }
                        }
                        .build()
                )
            }
        }

        val screenTitle = if (isActiveNav) {
            "Tanken an der Route ($fuelLabel)"
        } else {
            "Günstig tanken ($fuelLabel)"
        }

        return ListTemplate.Builder()
            .setTitle(screenTitle)
            .setHeaderAction(Action.BACK)
            .setSingleList(listBuilder.build())
            .build()
    }
}
