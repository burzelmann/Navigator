package com.example.nagivator.car.screens

import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Template
import androidx.lifecycle.lifecycleScope
import com.example.nagivator.car.CarNavigationHelper
import com.example.nagivator.car.surface.CarMapSurfaceRenderer
import com.example.nagivator.data.local.NagivatorDatabase
import com.example.nagivator.data.repository.LearnedRouteRepository
import com.example.nagivator.data.repository.OfflineSearchIndexRepository
import com.example.nagivator.data.repository.PoiRepository
import com.example.nagivator.data.repository.RoutingRepository
import com.example.nagivator.data.repository.TripDiagnosticLogger
import com.example.nagivator.data.repository.TripHistoryRepository
import com.example.nagivator.data.repository.UserSettingsRepository
import com.example.nagivator.domain.NavigationStateHolder
import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.TravelMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Pure helper functions for cleaning Android Auto voice dictation queries and parsing geo: intents.
 */
object CarSearchHelper {
    private val VOICE_PREFIX_REGEX = Regex(
        """^(?:bitte\s+)?(?:navigiere|fahre|route|suche|bring\s+mich|zeig\s+mir|weg)\s+(?:mich\s+)?(?:nach|zu|zum|zur|in\s+die|in\s+den|ins|auf|an)?\s*""",
        RegexOption.IGNORE_CASE
    )
    private val SIMPLE_PREPOSITION_REGEX = Regex(
        """^(?:nach|zum|zur)\s+""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Normalizes raw speech-to-text or typed search queries:
     * trims whitespace, strips trailing punctuation ("Kalkar." -> "Kalkar"),
     * and strips common German voice command prefixes ("Navigiere nach Kalkar" -> "Kalkar").
     */
    fun sanitizeQuery(raw: String): String {
        var cleaned = raw.trim().trimEnd('.', ',', '!', '?', ';', ':').trim()
        if (cleaned.isEmpty()) return ""

        val withoutPrefix = VOICE_PREFIX_REGEX.replaceFirst(cleaned, "").trim()
        if (withoutPrefix.length >= 2) {
            cleaned = withoutPrefix
        }
        val withoutPrep = SIMPLE_PREPOSITION_REGEX.replaceFirst(cleaned, "").trim()
        if (withoutPrep.length >= 2) {
            cleaned = withoutPrep
        }
        return cleaned.trim().trimEnd('.', ',', '!', '?').trim()
    }

    /**
     * Extracts a searchable query string from an Android Auto `ACTION_NAVIGATE` / `geo:` URI.
     * Examples:
     * - `geo:0,0?q=Kalkar` -> `"Kalkar"`
     * - `geo:51.73,6.29?q=51.73,6.29(Kalkar)` -> `"Kalkar"`
     * - `geo:51.73,6.29(Kalkar)` -> `"Kalkar"`
     */
    fun extractQueryFromGeoUri(uriString: String?): String? {
        if (uriString.isNullOrBlank()) return null
        val lower = uriString.lowercase()
        if (!lower.startsWith("geo:")) return null

        val queryIdx = uriString.indexOf("?q=", ignoreCase = true)
        if (queryIdx >= 0) {
            val rawParam = uriString.substring(queryIdx + 3).substringBefore('&')
            val decoded = runCatching { java.net.URLDecoder.decode(rawParam, "UTF-8") }.getOrDefault(rawParam)
            // If formatted as "lat,lon(Label)", extract Label
            val parenStart = decoded.indexOf('(')
            val parenEnd = decoded.lastIndexOf(')')
            if (parenStart >= 0 && parenEnd > parenStart) {
                val label = sanitizeQuery(decoded.substring(parenStart + 1, parenEnd))
                if (label.isNotBlank()) return label
            }
            val cleaned = sanitizeQuery(decoded)
            if (cleaned.isNotBlank()) return cleaned
        }

        // Fallback: geo:lat,lon(Label)
        val parenStart = uriString.indexOf('(')
        val parenEnd = uriString.lastIndexOf(')')
        if (parenStart >= 0 && parenEnd > parenStart) {
            val decoded = runCatching {
                java.net.URLDecoder.decode(uriString.substring(parenStart + 1, parenEnd), "UTF-8")
            }.getOrDefault(uriString.substring(parenStart + 1, parenEnd))
            val cleaned = sanitizeQuery(decoded)
            if (cleaned.isNotBlank()) return cleaned
        }

        return null
    }
}

/**
 * Android Auto SearchTemplate screen for finding destinations via voice dictation or keyboard
 * (online Photon + Nominatim with automatic local favorites/history/offline-index fallback).
 */
class CarSearchScreen(
    carContext: CarContext,
    private val surfaceRenderer: CarMapSurfaceRenderer,
    private val initialQuery: String? = null
) : Screen(carContext) {

    private val db = NagivatorDatabase.getDatabase(carContext)
    private val poiRepository = PoiRepository(db.poiDao(), db.savedRouteDao())
    private val tripHistoryRepository = TripHistoryRepository(db.tripHistoryDao())
    private val offlineSearchIndexRepository = OfflineSearchIndexRepository.getInstance(carContext)
    private val userSettingsRepository = UserSettingsRepository.getInstance(carContext)
    private val tripLogger = TripDiagnosticLogger.getInstance(carContext)
    private val routingRepository = RoutingRepository()

    private var currentQuery: String = initialQuery?.let { CarSearchHelper.sanitizeQuery(it) }.orEmpty()
    private var initialPrefillConsumed: Boolean = initialQuery.isNullOrBlank()
    private var activeSearchQuery: String? = null
    private var lastCompletedQuery: String? = null
    private var lastSubmittedAtMs: Long = 0L

    private var searchResults: List<LocationPoint> = emptyList()
    private var isSearching = false
    private var isCalculatingRoute = false
    private var hasSearched = false
    private var searchJob: Job? = null

    init {
        if (currentQuery.isNotBlank()) {
            lastSubmittedAtMs = System.currentTimeMillis()
            searchJob = lifecycleScope.launch {
                performSearch(currentQuery)
            }
        }
    }

    private val searchCallback = object : SearchTemplate.SearchCallback {
        override fun onSearchTextChanged(searchText: String) {
            val cleaned = CarSearchHelper.sanitizeQuery(searchText)
            Log.i(TAG, "onSearchTextChanged raw='$searchText' cleaned='$cleaned' isSearching=$isSearching active='$activeSearchQuery'")

            if (cleaned.isEmpty()) {
                // Guard against spurious empty-text callbacks right after voice dictation submission
                if (System.currentTimeMillis() - lastSubmittedAtMs < VOICE_CLEAR_GUARD_MS) {
                    Log.i(TAG, "Ignoring transient empty text right after voice submit")
                    return
                }
                searchJob?.cancel()
                activeSearchQuery = null
                lastCompletedQuery = null
                currentQuery = ""
                searchResults = emptyList()
                hasSearched = false
                isSearching = false
                invalidate()
                return
            }

            // Ignore duplicate echo callbacks for a query already in-flight or already displayed
            if (isSearching && cleaned.equals(activeSearchQuery, ignoreCase = true)) {
                return
            }
            if (hasSearched && cleaned.equals(lastCompletedQuery, ignoreCase = true)) {
                return
            }

            currentQuery = cleaned
            searchJob?.cancel()

            if (cleaned.length < 3) {
                return
            }

            searchJob = lifecycleScope.launch {
                delay(350L)
                performSearch(cleaned)
            }
        }

        override fun onSearchSubmitted(searchText: String) {
            val cleaned = CarSearchHelper.sanitizeQuery(searchText)
            Log.i(TAG, "onSearchSubmitted raw='$searchText' cleaned='$cleaned' isSearching=$isSearching active='$activeSearchQuery'")
            tripLogger.logEvent("AA_SEARCH_SUBMIT", "raw='$searchText' cleaned='$cleaned'")

            if (cleaned.isEmpty()) return

            lastSubmittedAtMs = System.currentTimeMillis()
            currentQuery = cleaned

            // If the exact same query is already searching, let it finish instead of cancelling it!
            if (isSearching && cleaned.equals(activeSearchQuery, ignoreCase = true)) {
                return
            }

            searchJob?.cancel()
            searchJob = lifecycleScope.launch {
                performSearch(cleaned)
            }
        }
    }

    private suspend fun performSearch(query: String) {
        activeSearchQuery = query
        isSearching = true
        invalidate()

        val userLoc = NavigationStateHolder.currentLocation.value
        try {
            val onlineResult = routingRepository.searchPlaces(
                query = query,
                biasLat = userLoc?.latitude,
                biasLon = userLoc?.longitude,
                limit = 6
            )

            val onlinePlaces = onlineResult.getOrNull().orEmpty()
            if (onlinePlaces.isNotEmpty()) {
                searchResults = onlinePlaces.take(6)
                Log.i(TAG, "Online search success for '$query': ${searchResults.size} hits")
                tripLogger.logEvent("AA_SEARCH_OK", "query='$query' online=${searchResults.size}")
            } else {
                // Fallback to local favorites, trip history & offline search index on BOTH failure and empty online result
                val localCombined = searchLocalFallback(query, userLoc)
                searchResults = localCombined
                val failed = onlineResult.isFailure
                Log.i(TAG, "Fallback search for '$query' (onlineFailed=$failed): ${localCombined.size} local hits")
                tripLogger.logEvent("AA_SEARCH_FALLBACK", "query='$query' onlineFailed=$failed local=${localCombined.size}")
                if (localCombined.isEmpty() && failed) {
                    val msg = if (UserSettingsRepository.isOfflineModeEnabled) {
                        "Offline-Modus: keine lokalen Treffer"
                    } else {
                        "Kein Internet – keine lokalen Treffer"
                    }
                    CarToast.makeText(carContext, msg, CarToast.LENGTH_SHORT).show()
                }
            }
            hasSearched = true
            lastCompletedQuery = query
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected search error for '$query'", e)
            searchResults = searchLocalFallback(query, userLoc)
            hasSearched = true
            lastCompletedQuery = query
        } finally {
            isSearching = false
            activeSearchQuery = null
            invalidate()
        }
    }

    private suspend fun searchLocalFallback(query: String, userLoc: LocationPoint?): List<LocationPoint> {
        val localPois = runCatching { poiRepository.favoritePois.first() }.getOrDefault(emptyList())
            .filter { it.displayTitle.contains(query, ignoreCase = true) }
            .map {
                LocationPoint(
                    latitude = it.latitude,
                    longitude = it.longitude,
                    name = it.displayTitle,
                    address = "Offline-Favorit"
                )
            }
        val localTrips = runCatching { tripHistoryRepository.recentTripsOnce(50) }.getOrDefault(emptyList())
            .filter { it.destinationName.contains(query, ignoreCase = true) }
            .distinctBy { it.destinationName.lowercase() }
            .map {
                LocationPoint(
                    latitude = it.destinationLatitude,
                    longitude = it.destinationLongitude,
                    name = it.destinationName,
                    address = "Offline-Verlauf"
                )
            }
        val offlineIndexMatches = runCatching {
            offlineSearchIndexRepository.searchOffline(
                query = query,
                biasLat = userLoc?.latitude,
                biasLon = userLoc?.longitude,
                limit = 6
            )
        }.getOrDefault(emptyList())

        return (localPois + localTrips + offlineIndexMatches)
            .distinctBy { "${it.name.lowercase()}|${it.address.lowercase()}" }
            .take(6)
    }

    private fun startNavigationToPlace(destination: LocationPoint) {
        val startLoc = NavigationStateHolder.currentLocation.value
        if (startLoc == null) {
            CarToast.makeText(
                carContext,
                "Warte auf GPS-Position...",
                CarToast.LENGTH_SHORT
            ).show()
            return
        }

        isCalculatingRoute = true
        invalidate()

        lifecycleScope.launch {
            val settings = userSettingsRepository.settings.value
            val learnedPref = if (settings.learnPreferredRoutes) {
                LearnedRouteRepository.getInstance(carContext)
                    .findActivePreference(startLoc, destination, TravelMode.CAR)
            } else null
            val result = routingRepository.getRouteAlternatives(
                waypoints = listOf(startLoc, destination),
                mode = TravelMode.CAR,
                carSpeedPref = settings.carSpeed,
                learnedPreference = learnedPref
            )

            result.onSuccess { routes ->
                isCalculatingRoute = false
                if (routes.size > 1) {
                    invalidate()
                    screenManager.push(
                        CarRoutePreviewScreen(carContext, surfaceRenderer, routes, startLoc, destination)
                    )
                } else {
                    val route = routes.first()
                    tripHistoryRepository.recordTrip(startLoc, destination, TravelMode.CAR)
                    NavigationStateHolder.startNavigation(route)
                    surfaceRenderer.updateRoute(route)
                }
            }.onFailure { error ->
                isCalculatingRoute = false
                invalidate()
                CarToast.makeText(
                    carContext,
                    error.localizedMessage ?: "Routenberechnung fehlgeschlagen",
                    CarToast.LENGTH_LONG
                ).show()
            }
        }
    }

    override fun onGetTemplate(): Template {
        val builder = SearchTemplate.Builder(searchCallback)
            .setHeaderAction(Action.BACK)
            .setSearchHint("Ziel, Adresse oder Ort suchen...")
            .setShowKeyboardByDefault(
                !isSearching && !isCalculatingRoute && !hasSearched && currentQuery.isEmpty() && searchResults.isEmpty()
            )

        // Only set initialSearchText ONCE when launched with an explicit prefill query (e.g. voice intent).
        // Re-sending setInitialSearchText on every invalidate() causes Android Auto hosts to re-emit
        // onSearchTextChanged and cancel in-flight voice searches.
        if (!initialPrefillConsumed && currentQuery.isNotEmpty()) {
            builder.setInitialSearchText(currentQuery)
            initialPrefillConsumed = true
        }

        if (isSearching || isCalculatingRoute) {
            return builder
                .setLoading(true)
                .build()
        }

        val userLoc = NavigationStateHolder.currentLocation.value
        val listBuilder = ItemList.Builder()

        if (searchResults.isEmpty()) {
            val emptyMsg = if (hasSearched && currentQuery.isNotBlank()) {
                "Keine Ziele für \"$currentQuery\" gefunden"
            } else {
                "Ziel, Straße oder Ort eingeben"
            }
            listBuilder.setNoItemsMessage(emptyMsg)
        } else {
            searchResults.take(6).forEach { place ->
                val title = place.name.ifBlank { "Gefundenes Ziel" }
                val subtitle = CarNavigationHelper.formatSearchSubtitle(userLoc, place)
                listBuilder.addItem(
                    Row.Builder()
                        .setTitle(title)
                        .addText(subtitle)
                        .setOnClickListener {
                            if (!isCalculatingRoute) {
                                startNavigationToPlace(place)
                            }
                        }
                        .build()
                )
            }
        }

        return builder
            .setItemList(listBuilder.build())
            .setLoading(false)
            .build()
    }

    companion object {
        private const val TAG = "NagivatorCarSearch"
        private const val VOICE_CLEAR_GUARD_MS = 2_000L
    }
}
