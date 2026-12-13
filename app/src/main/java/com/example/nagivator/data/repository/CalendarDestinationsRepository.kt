package com.example.nagivator.data.repository

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.nagivator.car.CarNavigationHelper
import com.example.nagivator.data.local.entity.PoiEntity
import com.example.nagivator.domain.PredictedDestination
import com.example.nagivator.domain.model.LocationPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

data class UpcomingCalendarEvent(
    val title: String,
    val rawLocation: String,
    val beginMs: Long,
    val allDay: Boolean
)

/**
 * Pure helper functions for filtering, windowing, scoring, and formatting
 * calendar events into predicted navigation destinations.
 */
object CalendarDestinationHelper {

    private val NON_PHYSICAL_KEYWORDS = setOf(
        "online",
        "remote",
        "telefon",
        "telefonisch",
        "phone",
        "call",
        "video",
        "videocall",
        "videoanruf",
        "homeoffice",
        "home office",
        "home-office",
        "zuhause",
        "zu hause",
        "tbd",
        "n/a",
        "virtual",
        "virtuell",
        "teams",
        "zoom",
        "webex",
        "meet",
        "discord",
        "skype"
    )

    private val ONLINE_URL_MARKERS = listOf(
        "http://",
        "https://",
        "www.",
        "zoom.us",
        "teams.microsoft",
        "teams.live",
        "meet.google",
        "webex.com",
        "gotomeeting",
        "jitsi",
        "facetime",
        "skype.com"
    )

    /**
     * Returns [nowMs, endOfNextDayMs] in the given timezone.
     * Example: Saturday 16:15 -> [Saturday 16:15:00.000, Sunday 23:59:59.999].
     */
    fun computeTimeWindow(
        nowMs: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Pair<Long, Long> {
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMs
            add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, 23)
            set(Calendar.MINUTE, 59)
            set(Calendar.SECOND, 59)
            set(Calendar.MILLISECOND, 999)
        }
        return nowMs to cal.timeInMillis
    }

    /**
     * Checks whether a calendar event location string likely refers to a physical,
     * navigable place rather than an online meeting link, phone number, or placeholder.
     */
    fun isNavigableLocation(rawLocation: String?): Boolean {
        val trimmed = rawLocation?.trim().orEmpty()
        if (trimmed.length < 3) return false

        val lower = trimmed.lowercase(Locale.GERMANY)
        if (lower in NON_PHYSICAL_KEYWORDS) return false
        if (ONLINE_URL_MARKERS.any { lower.contains(it) }) return false

        // Reject pure phone/dial-in numbers (no letters at all)
        if (trimmed.none { it.isLetter() }) return false

        return true
    }

    /**
     * Computes a priority score for an upcoming calendar event so imminent events
     * appear prominently at the top of "Vorschläge für jetzt".
     */
    fun scoreForEvent(
        beginMs: Long,
        nowMs: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Double {
        val deltaMinutes = ((beginMs - nowMs) / 60_000.0).coerceAtLeast(0.0)
        val sameDay = isSameCalendarDay(beginMs, nowMs, timeZone)
        return when {
            sameDay && deltaMinutes <= 180.0 -> 120.0 - (deltaMinutes / 180.0) * 20.0
            sameDay -> 85.0 - (deltaMinutes / 1440.0) * 15.0
            else -> 55.0 - (deltaMinutes / 2880.0) * 15.0
        }
    }

    /**
     * Returns the primary display title for a calendar destination:
     * the event title, falling back to the cleaned calendar location if untitled.
     */
    fun formatEventDisplayTitle(title: String, rawLocation: String): String {
        val cleanTitle = title.trim()
        if (cleanTitle.isNotEmpty()) return cleanTitle
        return cleanLocationText(rawLocation)
    }

    /**
     * Formats a concise German subtitle containing time + calendar address, e.g.:
     * - "Heute 18:00 • Marktstraße 12, 47546 Kalkar"
     * - "Morgen 09:30 • Hauptstraße 5, Kleve"
     * - "Morgen (ganztägig) • Beispielweg 1, Xanten"
     * If the event had no title (so the address is already shown as the headline),
     * avoids repeating the address.
     */
    fun formatEventReason(
        title: String,
        rawLocation: String,
        beginMs: Long,
        nowMs: Long,
        allDay: Boolean,
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val dayPrefix = if (isSameCalendarDay(beginMs, nowMs, timeZone)) "Heute" else "Morgen"
        val timePart = if (allDay) {
            "$dayPrefix (ganztägig)"
        } else {
            val fmt = SimpleDateFormat("HH:mm", Locale.GERMANY).apply { this.timeZone = timeZone }
            "$dayPrefix ${fmt.format(Date(beginMs))}"
        }
        val cleanTitle = title.trim()
        val cleanLoc = cleanLocationText(rawLocation)
        return if (cleanTitle.isNotEmpty() && cleanLoc.isNotEmpty()) {
            "$timePart • $cleanLoc"
        } else {
            "Termin: $timePart"
        }
    }

    private fun cleanLocationText(rawLocation: String): String =
        rawLocation
            .replace("\r\n", ", ")
            .replace("\n", ", ")
            .replace(Regex(",\\s*,"), ",")
            .trim()

    private fun isSameCalendarDay(aMs: Long, bMs: Long, timeZone: TimeZone): Boolean {
        val calA = Calendar.getInstance(timeZone).apply { timeInMillis = aMs }
        val calB = Calendar.getInstance(timeZone).apply { timeInMillis = bMs }
        return calA.get(Calendar.YEAR) == calB.get(Calendar.YEAR) &&
            calA.get(Calendar.DAY_OF_YEAR) == calB.get(Calendar.DAY_OF_YEAR)
    }
}

/**
 * Reads upcoming calendar events between now and the end of the next day and resolves
 * their physical locations to [PredictedDestination] entries.
 *
 * Privacy & offline-friendly:
 * - Requires runtime [Manifest.permission.READ_CALENDAR]; returns empty list if not granted.
 * - Matches local favorites first (100% offline).
 * - Uses in-memory geocoding cache (6 h TTL) and respects [UserSettingsRepository.isOfflineModeEnabled].
 */
class CalendarDestinationsRepository(
    private val context: Context,
    private val routingRepository: RoutingRepository = RoutingRepository()
) {

    fun hasCalendarPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CALENDAR
        ) == PackageManager.PERMISSION_GRANTED
    }

    suspend fun loadUpcomingDestinations(
        currentLocation: LocationPoint?,
        favorites: List<PoiEntity> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
        maxEventsToResolve: Int = 5
    ): List<PredictedDestination> = withContext(Dispatchers.IO) {
        if (!hasCalendarPermission()) return@withContext emptyList()

        val events = queryUpcomingEvents(nowMs)
        if (events.isEmpty()) return@withContext emptyList()

        val results = mutableListOf<PredictedDestination>()
        var resolvedCount = 0

        for (event in events) {
            if (resolvedCount >= maxEventsToResolve) break

            val resolved = resolveLocation(
                rawLocation = event.rawLocation,
                currentLocation = currentLocation,
                favorites = favorites,
                nowMs = nowMs
            ) ?: continue

            resolvedCount++

            // Skip destinations we are already standing right at (< 150 m)
            if (currentLocation != null) {
                val dist = CarNavigationHelper.haversineMeters(
                    currentLocation.latitude, currentLocation.longitude,
                    resolved.latitude, resolved.longitude
                )
                if (dist < 150.0) continue
            }

            val displayName = CalendarDestinationHelper.formatEventDisplayTitle(
                title = event.title,
                rawLocation = event.rawLocation
            )
            results.add(
                PredictedDestination(
                    name = displayName,
                    latitude = resolved.latitude,
                    longitude = resolved.longitude,
                    score = CalendarDestinationHelper.scoreForEvent(event.beginMs, nowMs),
                    reason = CalendarDestinationHelper.formatEventReason(
                        title = event.title,
                        rawLocation = event.rawLocation,
                        beginMs = event.beginMs,
                        nowMs = nowMs,
                        allDay = event.allDay
                    ),
                    tripCount = 0,
                    isCalendarEvent = true
                )
            )
        }

        results
    }

    private fun queryUpcomingEvents(nowMs: Long): List<UpcomingCalendarEvent> {
        val (windowStart, windowEnd) = CalendarDestinationHelper.computeTimeWindow(nowMs)
        val projection = arrayOf(
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.STATUS,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS
        )

        val events = mutableListOf<UpcomingCalendarEvent>()
        try {
            CalendarContract.Instances.query(
                context.contentResolver,
                projection,
                windowStart,
                windowEnd
            )?.use { cursor ->
                val idxTitle = cursor.getColumnIndex(CalendarContract.Instances.TITLE)
                val idxLoc = cursor.getColumnIndex(CalendarContract.Instances.EVENT_LOCATION)
                val idxBegin = cursor.getColumnIndex(CalendarContract.Instances.BEGIN)
                val idxAllDay = cursor.getColumnIndex(CalendarContract.Instances.ALL_DAY)
                val idxStatus = cursor.getColumnIndex(CalendarContract.Instances.STATUS)
                val idxSelfStatus = cursor.getColumnIndex(CalendarContract.Instances.SELF_ATTENDEE_STATUS)

                while (cursor.moveToNext()) {
                    val status = if (idxStatus >= 0) cursor.getInt(idxStatus) else CalendarContract.Events.STATUS_CONFIRMED
                    if (status == CalendarContract.Events.STATUS_CANCELED) continue

                    val selfStatus = if (idxSelfStatus >= 0) cursor.getInt(idxSelfStatus) else CalendarContract.Attendees.ATTENDEE_STATUS_NONE
                    if (selfStatus == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue

                    val beginMs = if (idxBegin >= 0) cursor.getLong(idxBegin) else continue
                    // Only events starting between now and end of next day
                    if (beginMs < windowStart || beginMs > windowEnd) continue

                    val rawLoc = if (idxLoc >= 0) cursor.getString(idxLoc).orEmpty().trim() else ""
                    if (!CalendarDestinationHelper.isNavigableLocation(rawLoc)) continue

                    val title = if (idxTitle >= 0) cursor.getString(idxTitle).orEmpty().trim() else ""
                    val allDay = if (idxAllDay >= 0) cursor.getInt(idxAllDay) != 0 else false

                    events.add(
                        UpcomingCalendarEvent(
                            title = title,
                            rawLocation = rawLoc,
                            beginMs = beginMs,
                            allDay = allDay
                        )
                    )
                }
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "Missing READ_CALENDAR permission", e)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to query calendar instances", e)
        }

        return events.sortedBy { it.beginMs }
    }

    private suspend fun resolveLocation(
        rawLocation: String,
        currentLocation: LocationPoint?,
        favorites: List<PoiEntity>,
        nowMs: Long
    ): LocationPoint? {
        val cleaned = rawLocation.replace("\n", ", ").trim()
        val cacheKey = cleaned.lowercase(Locale.GERMANY)

        // 1. Check in-memory cache
        geocodeCache[cacheKey]?.let { entry ->
            if (nowMs - entry.cachedAtMs <= CACHE_TTL_MS) {
                return entry.point
            }
        }

        // 2. Match against local favorites (100% offline)
        val favMatch = favorites.firstOrNull { poi ->
            val titleLower = poi.displayTitle.trim().lowercase(Locale.GERMANY)
            val descLower = poi.description.trim().lowercase(Locale.GERMANY)
            (titleLower.length >= 3 && (cacheKey == titleLower || cacheKey.contains(titleLower))) ||
                (descLower.length >= 5 && cacheKey.contains(descLower))
        }
        if (favMatch != null) {
            val point = LocationPoint(
                latitude = favMatch.latitude,
                longitude = favMatch.longitude,
                name = favMatch.displayTitle,
                address = favMatch.description
            )
            geocodeCache[cacheKey] = CacheEntry(point, nowMs)
            return point
        }

        // 3. Respect offline mode before hitting network geocoder
        if (UserSettingsRepository.isOfflineModeEnabled) {
            return null
        }

        // 4. Online geocoding via RoutingRepository (Photon / Nominatim with location bias)
        val searchResult = routingRepository.searchPlaces(
            query = cleaned,
            biasLat = currentLocation?.latitude,
            biasLon = currentLocation?.longitude
        )
        val matched = searchResult.getOrNull()?.firstOrNull()
        geocodeCache[cacheKey] = CacheEntry(matched, nowMs)
        return matched
    }

    private data class CacheEntry(
        val point: LocationPoint?,
        val cachedAtMs: Long
    )

    companion object {
        private const val TAG = "CalendarDestRepo"
        private const val CACHE_TTL_MS = 6L * 60 * 60 * 1000 // 6 hours
        private val geocodeCache = ConcurrentHashMap<String, CacheEntry>()
    }
}
