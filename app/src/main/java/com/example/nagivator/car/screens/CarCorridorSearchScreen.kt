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
import com.example.nagivator.car.CarNavigationHelper
import com.example.nagivator.car.surface.CarMapSurfaceRenderer
import com.example.nagivator.data.repository.RouteCorridorPoiRepository
import com.example.nagivator.data.repository.RoutingRepository
import com.example.nagivator.data.repository.UserSettingsRepository
import com.example.nagivator.domain.NavigationStateHolder
import com.example.nagivator.domain.model.CorridorPoiResult
import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.PoiSearchCategory
import com.example.nagivator.domain.model.TravelMode
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Android Auto category picker for searching POIs along the active route corridor (max 6 entries).
 */
class CarCorridorSearchScreen(
    carContext: CarContext,
    private val surfaceRenderer: CarMapSurfaceRenderer
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val categories = listOf(
            PoiSearchCategory.FUEL,
            PoiSearchCategory.PARKING,
            PoiSearchCategory.REST_AREA,
            PoiSearchCategory.FOOD,
            PoiSearchCategory.SUPERMARKET,
            PoiSearchCategory.CHARGING
        )

        val listBuilder = ItemList.Builder()
        categories.forEach { category ->
            listBuilder.addItem(
                Row.Builder()
                    .setTitle(category.label)
                    .setBrowsable(true)
                    .setOnClickListener {
                        if (category == PoiSearchCategory.FUEL &&
                            UserSettingsRepository.getInstance(carContext).settings.value.isFuelSearchConfigured
                        ) {
                            screenManager.push(CarFuelStationsScreen(carContext, surfaceRenderer))
                        } else {
                            screenManager.push(CarCorridorResultsScreen(carContext, surfaceRenderer, category))
                        }
                    }
                    .build()
            )
        }

        return ListTemplate.Builder()
            .setTitle("Entlang der Route")
            .setHeaderAction(Action.BACK)
            .setSingleList(listBuilder.build())
            .build()
    }
}

/**
 * Android Auto results list for a chosen corridor category; tapping inserts the POI as next waypoint.
 */
class CarCorridorResultsScreen(
    carContext: CarContext,
    private val surfaceRenderer: CarMapSurfaceRenderer,
    private val category: PoiSearchCategory
) : Screen(carContext) {

    private val repo = RouteCorridorPoiRepository()
    private val routingRepository = RoutingRepository()
    private val userSettingsRepository = UserSettingsRepository.getInstance(carContext)

    private var results: List<CorridorPoiResult> = emptyList()
    private var isLoading = true
    private var isRouting = false
    private var errorMessage: String? = null

    init {
        loadResults()
    }

    private fun loadResults() {
        val route = NavigationStateHolder.activeRoute.value
        if (route == null || route.geometryPoints.size < 2) {
            isLoading = false
            errorMessage = "Keine aktive Route verfügbar."
            invalidate()
            return
        }
        if (UserSettingsRepository.isOfflineModeEnabled) {
            isLoading = false
            errorMessage = "Im Offline-Modus nicht verfügbar."
            invalidate()
            return
        }

        lifecycleScope.launch {
            isLoading = true
            errorMessage = null
            invalidate()
            val res = repo.searchCategoryAlongRoute(
                route = route,
                currentLocation = NavigationStateHolder.currentLocation.value,
                category = category,
                userSettings = userSettingsRepository.settings.value
            )
            res.onSuccess { list ->
                results = list
                if (list.isEmpty()) {
                    errorMessage = "Keine Treffer direkt entlang der Route."
                }
            }.onFailure { err ->
                errorMessage = err.localizedMessage ?: "Suche fehlgeschlagen."
            }
            isLoading = false
            invalidate()
        }
    }

    private fun insertWaypoint(item: CorridorPoiResult) {
        val activeRoute = NavigationStateHolder.activeRoute.value ?: return
        val currentLoc = NavigationStateHolder.currentLocation.value
            ?: activeRoute.geometryPoints.firstOrNull()
            ?: return
        if (isRouting) return

        lifecycleScope.launch {
            isRouting = true
            invalidate()
            val remaining = CarNavigationHelper.pruneRemainingWaypoints(currentLoc, activeRoute)
            val stopPoint = LocationPoint(
                latitude = item.latitude,
                longitude = item.longitude,
                name = item.name,
                address = item.subtitle
            )
            val waypoints = if (remaining.size >= 2) {
                listOf(remaining.first(), stopPoint) + remaining.drop(1)
            } else {
                listOf(currentLoc, stopPoint)
            }
            val carPref = userSettingsRepository.settings.value.carSpeed
            val newRouteRes = routingRepository.getRoute(waypoints, TravelMode.CAR, carSpeedPref = carPref)
            newRouteRes.onSuccess { newRoute ->
                NavigationStateHolder.updateRoute(newRoute)
                NavigationStateHolder.updateStepIndex(CarNavigationHelper.initialStepIndex(newRoute.steps))
                surfaceRenderer.updateRoute(newRoute)
                CarToast.makeText(carContext, "Zwischenstopp: ${item.name}", CarToast.LENGTH_SHORT).show()
                screenManager.popTo(CarNavigationScreen.SCREEN_MARKER)
            }.onFailure {
                CarToast.makeText(carContext, "Route konnte nicht aktualisiert werden", CarToast.LENGTH_SHORT).show()
            }
            isRouting = false
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val builder = ListTemplate.Builder()
            .setTitle(category.label)
            .setHeaderAction(Action.BACK)

        if (isLoading || isRouting) {
            return builder.setLoading(true).build()
        }

        val listBuilder = ItemList.Builder()
        if (results.isEmpty()) {
            listBuilder.setNoItemsMessage(errorMessage ?: "Keine Orte gefunden.")
        } else {
            results.take(6).forEach { item ->
                val detourLabel = item.estimatedDetourKm?.let { km ->
                    val min = item.estimatedDetourMinutes?.let { " • +$it Min." }.orEmpty()
                    String.format(Locale.GERMANY, "+%.1f km%s", km, min)
                }.orEmpty()
                val secondLine = listOfNotNull(
                    detourLabel.takeIf { it.isNotBlank() },
                    item.subtitle.takeIf { it.isNotBlank() }
                ).joinToString(" • ").ifBlank { "Als Zwischenstopp einfügen" }

                listBuilder.addItem(
                    Row.Builder()
                        .setTitle(item.name)
                        .addText(secondLine)
                        .setOnClickListener { insertWaypoint(item) }
                        .build()
                )
            }
        }
        return builder.setSingleList(listBuilder.build()).build()
    }
}
