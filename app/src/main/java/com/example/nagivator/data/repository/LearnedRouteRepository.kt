package com.example.nagivator.data.repository

import android.content.Context
import android.util.Log
import com.example.nagivator.car.CarNavigationHelper
import com.example.nagivator.data.local.NagivatorDatabase
import com.example.nagivator.data.local.dao.LearnedRouteDao
import com.example.nagivator.data.local.dao.PoiDao
import com.example.nagivator.data.local.entity.LearnedRouteEntity
import com.example.nagivator.domain.TripDeviationOutcome
import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.TravelMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import java.util.Locale

/**
 * Manages locally learned CAR route preferences (on-device Room DB, opt-in only).
 * A learned corridor becomes active for routing only after [CONFIRMATION_THRESHOLD] (3)
 * repeated intentional deviations on the same origin-area -> destination pair.
 */
class LearnedRouteRepository(
    private val dao: LearnedRouteDao,
    private val poiDao: PoiDao? = null,
    private val routingRepository: RoutingRepository? = null
) {

    val allLearnedRoutes: Flow<List<LearnedRouteEntity>> = dao.observeAll()

    /**
     * Finds the strongest active learned CAR preference (confirmationCount >= 3) matching
     * [origin] (within [START_MATCH_RADIUS_M]) -> [destination] (within [DEST_MATCH_RADIUS_M]).
     */
    suspend fun findActivePreference(
        origin: LocationPoint,
        destination: LocationPoint,
        mode: TravelMode
    ): LearnedRouteEntity? {
        if (mode != TravelMode.CAR) return null
        val all = dao.getByTravelMode(TravelMode.CAR.name)
        return matchActivePreference(all, origin, destination)
    }

    /**
     * Persists a confirmed intentional deviation at trip arrival, incrementing an existing
     * corridor candidate or creating a new one with confirmationCount = 1.
     * Automatically resolves real human-readable start/destination names and prunes stale 1/3 entries.
     */
    suspend fun recordTripOutcome(outcome: TripDeviationOutcome) {
        if (outcome.demoteLearnedRouteId != null) {
            demotePreference(outcome.demoteLearnedRouteId)
        }
        val anchor1 = outcome.anchor1 ?: return
        val existing = dao.getByTravelMode(TravelMode.CAR.name)
        val now = System.currentTimeMillis()

        val match = existing.firstOrNull { candidate ->
            isSameOriginDest(candidate, outcome.origin, outcome.destination) &&
                CarNavigationHelper.haversineMeters(
                    candidate.anchorLatitude, candidate.anchorLongitude,
                    anchor1.latitude, anchor1.longitude
                ) <= ANCHOR_MATCH_RADIUS_M
        }

        if (match != null) {
            val newCount = (match.confirmationCount + 1).coerceAtMost(20)
            // Sliding weighted average keeps anchor centered in the user's preferred corridor
            val weight = 0.35
            val resolvedStartName = if (isPlaceholderName(match.startName)) {
                resolveReadableName(outcome.origin)
            } else {
                match.startName
            }
            val updated = match.copy(
                startName = resolvedStartName,
                anchorLatitude = match.anchorLatitude * (1.0 - weight) + anchor1.latitude * weight,
                anchorLongitude = match.anchorLongitude * (1.0 - weight) + anchor1.longitude * weight,
                anchor2Latitude = outcome.anchor2?.latitude ?: match.anchor2Latitude,
                anchor2Longitude = outcome.anchor2?.longitude ?: match.anchor2Longitude,
                confirmationCount = newCount,
                lastUsedMs = now
            )
            dao.update(updated)
            Log.i(
                TAG,
                "Updated learned route '${updated.startName} -> ${updated.destinationName}' " +
                    "(confirmations=$newCount/$CONFIRMATION_THRESHOLD)"
            )
        } else {
            val startLabel = resolveReadableName(outcome.origin)
            val destLabel = resolveReadableName(outcome.destination)
            val entity = LearnedRouteEntity(
                startName = startLabel,
                startLatitude = outcome.origin.latitude,
                startLongitude = outcome.origin.longitude,
                destinationName = destLabel,
                destinationLatitude = outcome.destination.latitude,
                destinationLongitude = outcome.destination.longitude,
                travelMode = TravelMode.CAR.name,
                anchorLatitude = anchor1.latitude,
                anchorLongitude = anchor1.longitude,
                anchor2Latitude = outcome.anchor2?.latitude,
                anchor2Longitude = outcome.anchor2?.longitude,
                confirmationCount = 1,
                lastUsedMs = now
            )
            dao.insert(entity)
            Log.i(
                TAG,
                "Recorded new learned route candidate '${entity.startName} -> ${entity.destinationName}' (1/$CONFIRMATION_THRESHOLD)"
            )
        }

        pruneStaleCandidates(now)
    }

    /**
     * Cleans up stale 1/3 candidates, consolidates duplicates under the wider start radius,
     * and backfills real place/favorite names for legacy "Aktueller Standort" entries.
     */
    suspend fun cleanupAndBackfillExisting(nowMs: Long = System.currentTimeMillis()) {
        pruneStaleCandidates(nowMs)
        val entries = dao.getByTravelMode(TravelMode.CAR.name)
        val mergedDeletedIds = mutableSetOf<Long>()

        // 1. Consolidate duplicates that match under START_MATCH_RADIUS_M + ANCHOR_MATCH_RADIUS_M
        for (i in entries.indices) {
            val primary = entries[i]
            if (primary.id in mergedDeletedIds) continue
            for (j in (i + 1) until entries.size) {
                val other = entries[j]
                if (other.id in mergedDeletedIds) continue
                val sameEndpoints = isSameOriginDest(
                    primary,
                    LocationPoint(other.startLatitude, other.startLongitude),
                    LocationPoint(other.destinationLatitude, other.destinationLongitude)
                )
                val sameAnchor = CarNavigationHelper.haversineMeters(
                    primary.anchorLatitude, primary.anchorLongitude,
                    other.anchorLatitude, other.anchorLongitude
                ) <= ANCHOR_MATCH_RADIUS_M
                if (sameEndpoints && sameAnchor) {
                    val combinedCount = (primary.confirmationCount + other.confirmationCount).coerceAtMost(20)
                    dao.update(
                        primary.copy(
                            confirmationCount = combinedCount,
                            lastUsedMs = maxOf(primary.lastUsedMs, other.lastUsedMs)
                        )
                    )
                    dao.deleteById(other.id)
                    mergedDeletedIds.add(other.id)
                }
            }
        }

        // 2. Backfill placeholder names ("Aktueller Standort", "Mein Standort", "Start")
        val remaining = dao.getByTravelMode(TravelMode.CAR.name)
        for (entry in remaining) {
            val needStart = isPlaceholderName(entry.startName)
            val needDest = isPlaceholderName(entry.destinationName)
            if (!needStart && !needDest) continue

            val newStart = if (needStart) {
                resolveReadableName(LocationPoint(entry.startLatitude, entry.startLongitude, entry.startName))
            } else entry.startName
            val newDest = if (needDest) {
                resolveReadableName(LocationPoint(entry.destinationLatitude, entry.destinationLongitude, entry.destinationName))
            } else entry.destinationName

            if (newStart != entry.startName || newDest != entry.destinationName) {
                dao.update(entry.copy(startName = newStart, destinationName = newDest))
            }
        }
    }

    private suspend fun pruneStaleCandidates(nowMs: Long = System.currentTimeMillis()) {
        val entries = dao.getByTravelMode(TravelMode.CAR.name)
        val staleIds = selectStaleCandidateIds(entries, nowMs)
        staleIds.forEach { dao.deleteById(it) }
        if (staleIds.isNotEmpty()) {
            Log.i(TAG, "Pruned ${staleIds.size} stale unconfirmed learned route candidates")
        }
    }

    private suspend fun resolveReadableName(point: LocationPoint): String {
        if (!isPlaceholderName(point.name)) {
            return point.name.trim()
        }

        // 1. Check saved favorites / POIs within 350 m (instant, 100% offline)
        val nearbyPoi = runCatching {
            poiDao?.getAllPois()?.first()
                ?.map { poi ->
                    poi to CarNavigationHelper.haversineMeters(
                        poi.latitude, poi.longitude,
                        point.latitude, point.longitude
                    )
                }
                ?.filter { (_, dist) -> dist <= FAVORITE_SNAP_RADIUS_M }
                ?.minByOrNull { (_, dist) -> dist }
                ?.first
        }.getOrNull()
        if (nearbyPoi != null && nearbyPoi.displayTitle.isNotBlank()) {
            return nearbyPoi.displayTitle
        }

        // 2. Reverse geocode when online
        if (!UserSettingsRepository.isOfflineModeEnabled) {
            val rev = runCatching {
                routingRepository?.reverseGeocode(point.latitude, point.longitude)?.getOrNull()
            }.getOrNull()
            if (rev != null) {
                // Prefer city/locality from address or clean name
                val candidate = rev.name.takeIf { !isPlaceholderName(it) }
                    ?: rev.address.split(",").map { it.trim() }.firstOrNull { it.isNotBlank() && !isPlaceholderName(it) }
                if (!candidate.isNullOrBlank()) {
                    return candidate
                }
            }
        }

        // 3. Compact coordinate fallback (never generic "Aktueller Standort")
        return formatCoordinateLabel(point.latitude, point.longitude)
    }

    suspend fun demotePreference(id: Long) {
        val existing = dao.getById(id) ?: return
        val nextCount = existing.confirmationCount - 1
        if (nextCount <= 0) {
            dao.deleteById(id)
        } else {
            dao.update(existing.copy(confirmationCount = nextCount))
        }
    }

    suspend fun deleteById(id: Long) {
        dao.deleteById(id)
    }

    suspend fun deleteUnconfirmed() {
        dao.deleteUnconfirmed(CONFIRMATION_THRESHOLD)
    }

    suspend fun deleteAll() {
        dao.deleteAll()
    }

    companion object {
        private const val TAG = "LearnedRouteRepo"
        const val CONFIRMATION_THRESHOLD = 3
        const val START_MATCH_RADIUS_M = 1_200.0
        const val DEST_MATCH_RADIUS_M = 500.0
        const val ANCHOR_MATCH_RADIUS_M = 600.0
        const val FAVORITE_SNAP_RADIUS_M = 350.0
        const val STALE_CANDIDATE_MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000
        const val MAX_UNCONFIRMED_CANDIDATES = 15

        private val PLACEHOLDER_NAMES = setOf(
            "aktueller standort",
            "mein standort",
            "start",
            "ziel",
            "markierter punkt",
            "markierter ort"
        )

        fun getInstance(context: Context): LearnedRouteRepository {
            val db = NagivatorDatabase.getDatabase(context.applicationContext)
            return LearnedRouteRepository(
                dao = db.learnedRouteDao(),
                poiDao = db.poiDao(),
                routingRepository = RoutingRepository()
            )
        }

        fun isPlaceholderName(name: String?): Boolean {
            val normalized = name?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return normalized.isEmpty() ||
                normalized in PLACEHOLDER_NAMES ||
                normalized.startsWith("markierter ort (")
        }

        fun formatCoordinateLabel(lat: Double, lon: Double): String {
            return String.format(Locale.US, "%.2f°N, %.2f°E", lat, lon)
        }

        fun isSameOriginDest(
            entity: LearnedRouteEntity,
            origin: LocationPoint,
            destination: LocationPoint
        ): Boolean {
            val startDist = CarNavigationHelper.haversineMeters(
                entity.startLatitude, entity.startLongitude,
                origin.latitude, origin.longitude
            )
            val destDist = CarNavigationHelper.haversineMeters(
                entity.destinationLatitude, entity.destinationLongitude,
                destination.latitude, destination.longitude
            )
            return startDist <= START_MATCH_RADIUS_M && destDist <= DEST_MATCH_RADIUS_M
        }

        fun selectStaleCandidateIds(
            entries: List<LearnedRouteEntity>,
            nowMs: Long
        ): List<Long> {
            val singleShot = entries
                .filter { it.confirmationCount <= 1 }
                .sortedByDescending { it.lastUsedMs }

            val expired = singleShot
                .filter { (nowMs - it.lastUsedMs) > STALE_CANDIDATE_MAX_AGE_MS }
                .map { it.id }
                .toSet()

            val overflow = singleShot
                .filter { it.id !in expired }
                .drop(MAX_UNCONFIRMED_CANDIDATES)
                .map { it.id }

            return (expired + overflow).toList()
        }

        fun matchActivePreference(
            candidates: List<LearnedRouteEntity>,
            origin: LocationPoint,
            destination: LocationPoint
        ): LearnedRouteEntity? {
            return candidates
                .filter { entity ->
                    entity.travelMode == TravelMode.CAR.name &&
                        entity.confirmationCount >= CONFIRMATION_THRESHOLD &&
                        isSameOriginDest(entity, origin, destination)
                }
                .maxWithOrNull(
                    compareBy<LearnedRouteEntity>({ it.confirmationCount }, { it.lastUsedMs })
                )
        }
    }
}
