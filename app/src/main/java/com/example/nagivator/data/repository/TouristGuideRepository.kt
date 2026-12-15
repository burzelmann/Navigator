package com.example.nagivator.data.repository

import android.util.Log
import com.example.nagivator.car.CarNavigationHelper
import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.TravelMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin

enum class RelativeSide(val spokenPrefix: String, val shortLabel: String) {
    LEFT("Links von Ihnen", "Links"),
    RIGHT("Rechts von Ihnen", "Rechts"),
    AHEAD("Voraus", "Voraus"),
    BEHIND("", "")
}

data class RawWikiSight(
    val pageId: Long,
    val title: String,
    val latitude: Double,
    val longitude: Double,
    val description: String = "",
    val extract: String = "",
    val articleLengthBytes: Int = 0
)

data class TouristAnnouncement(
    val pageId: Long,
    val title: String,
    val side: RelativeSide,
    val distanceMeters: Double,
    val spokenText: String,
    val timestampMs: Long = System.currentTimeMillis()
)

@Serializable
private data class WikiGeoCoordinate(
    val lat: Double = 0.0,
    val lon: Double = 0.0
)

@Serializable
private data class WikiPageV2(
    val pageid: Long = 0L,
    val title: String = "",
    val description: String = "",
    val extract: String = "",
    val length: Int = 0,
    val coordinates: List<WikiGeoCoordinate> = emptyList()
)

@Serializable
private data class WikiQueryV2(
    val pages: List<WikiPageV2> = emptyList()
)

@Serializable
private data class WikiResponseV2(
    val query: WikiQueryV2? = null
)

/**
 * Pure, JVM-testable logic for the highway/country-road tourist guide:
 * - Trigger guards & frequency cooldowns
 * - Lookahead calculation along the route polyline
 * - Left / right / ahead bearing classification
 * - Filtering out non-sightseeing Wikipedia articles (roads, lists, schools, stubs)
 * - Cleaning Wikipedia extracts into natural 1-2 sentence German speech
 */
object TouristGuideHelper {

    private const val EARTH_RADIUS_METERS = 6_371_000.0
    private const val FIRST_ANNOUNCEMENT_WARMUP_MS = 2L * 60_000L
    private const val MIN_SPEED_KMH = 60.0
    private const val MIN_MANEUVER_DISTANCE_METERS = 1_500f

    private val EXCLUDED_KEYWORDS = listOf(
        "liste der",
        "liste von",
        "kategorie:",
        "begriffsklärung",
        "bahnstrecke",
        "bundesautobahn",
        "bundesstraße",
        "landesstraße",
        "kreisstraße",
        "anschlussstelle",
        "autobahnkreuz",
        "autobahndreieck",
        "raststätte",
        "haltestelle",
        "wahlkreis",
        "landtagswahl",
        "sportverein",
        "fußballverein",
        "fußball",
        "gymnasium",
        "gesamtschule",
        "realschule",
        "grundschule",
        "krankenhaus",
        "klinikum",
        "justizvollzug",
        "gewerbegebiet",
        "industriegebiet",
        "sendemast",
        "umspannwerk"
    )

    private val SIGHT_BONUS_KEYWORDS = listOf(
        "schloss",
        "burg",
        "festung",
        "ruine",
        "dom",
        "kathedrale",
        "kloster",
        "abtei",
        "basilika",
        "museum",
        "denkmal",
        "monument",
        "turm",
        "brücke",
        "viadukt",
        "talsperre",
        "stausee",
        "see",
        "insel",
        "berg",
        "gebirge",
        "vulkan",
        "naturpark",
        "nationalpark",
        "unesco",
        "weltkulturerbe",
        "altstadt",
        "historisch",
        "park",
        "garten",
        "freizeitpark",
        "zoo",
        "palast",
        "residenz",
        "therme",
        "wasserfall",
        "schlucht",
        "höhle",
        "zeche",
        "schiffshebewerk",
        "palais",
        "wasserburg"
    )

    fun shouldTriggerLookup(
        touristModeEnabled: Boolean,
        offlineModeEnabled: Boolean,
        voiceMuted: Boolean,
        travelMode: TravelMode,
        speedKmh: Double,
        distanceToNextManeuverMeters: Float,
        isSpeaking: Boolean,
        tripStartedMs: Long,
        lastAnnouncementMs: Long,
        distanceSinceLastAnnouncementMeters: Double,
        frequency: TouristModeFrequency,
        nowMs: Long
    ): Boolean {
        if (!touristModeEnabled || offlineModeEnabled || voiceMuted) return false
        if (travelMode != TravelMode.CAR) return false
        if (isSpeaking) return false
        if (speedKmh < MIN_SPEED_KMH) return false
        if (distanceToNextManeuverMeters < MIN_MANEUVER_DISTANCE_METERS) return false

        if (lastAnnouncementMs <= 0L) {
            return (nowMs - tripStartedMs) >= FIRST_ANNOUNCEMENT_WARMUP_MS
        }

        val elapsed = nowMs - lastAnnouncementMs
        return elapsed >= frequency.minIntervalMs &&
            distanceSinceLastAnnouncementMeters >= frequency.minDistanceMeters
    }

    /**
     * Finds a point ~[lookaheadMeters] ahead along [routePoints] from [currentLocation]
     * and computes the route travel heading in degrees [0, 360).
     */
    fun computeLookaheadPoint(
        currentLocation: LocationPoint,
        routePoints: List<LocationPoint>,
        lookaheadMeters: Double = 3_000.0
    ): Pair<LocationPoint, Double> {
        if (routePoints.size >= 2) {
            var closestIdx = 0
            var minDist = Double.MAX_VALUE
            for (i in routePoints.indices) {
                val d = CarNavigationHelper.haversineMeters(
                    currentLocation.latitude,
                    currentLocation.longitude,
                    routePoints[i].latitude,
                    routePoints[i].longitude
                )
                if (d < minDist) {
                    minDist = d
                    closestIdx = i
                }
            }

            if (closestIdx < routePoints.lastIndex) {
                var accumulated = 0.0
                var targetPoint = routePoints.last()
                for (i in closestIdx until routePoints.lastIndex) {
                    val segStart = routePoints[i]
                    val segEnd = routePoints[i + 1]
                    val segLen = CarNavigationHelper.haversineMeters(
                        segStart.latitude, segStart.longitude,
                        segEnd.latitude, segEnd.longitude
                    )
                    if (accumulated + segLen >= lookaheadMeters && segLen > 1.0) {
                        val frac = ((lookaheadMeters - accumulated) / segLen).coerceIn(0.0, 1.0)
                        targetPoint = LocationPoint(
                            latitude = segStart.latitude + (segEnd.latitude - segStart.latitude) * frac,
                            longitude = segStart.longitude + (segEnd.longitude - segStart.longitude) * frac
                        )
                        break
                    }
                    accumulated += segLen
                    targetPoint = segEnd
                }

                val headingRefStart = routePoints[closestIdx]
                val distRef = CarNavigationHelper.haversineMeters(
                    headingRefStart.latitude, headingRefStart.longitude,
                    targetPoint.latitude, targetPoint.longitude
                )
                if (distRef >= 50.0) {
                    val heading = bearingDegrees(
                        headingRefStart.latitude, headingRefStart.longitude,
                        targetPoint.latitude, targetPoint.longitude
                    )
                    return targetPoint to heading
                }
            }
        }

        val fallbackHeading = ((currentLocation.bearing.toDouble() % 360.0) + 360.0) % 360.0
        val projected = projectPoint(currentLocation, fallbackHeading, lookaheadMeters)
        return projected to fallbackHeading
    }

    fun projectPoint(
        origin: LocationPoint,
        bearingDeg: Double,
        distanceMeters: Double
    ): LocationPoint {
        val angularDist = distanceMeters / EARTH_RADIUS_METERS
        val brng = Math.toRadians(bearingDeg)
        val lat1 = Math.toRadians(origin.latitude)
        val lon1 = Math.toRadians(origin.longitude)

        val lat2 = asin(
            sin(lat1) * cos(angularDist) +
                cos(lat1) * sin(angularDist) * cos(brng)
        )
        val lon2 = lon1 + atan2(
            sin(brng) * sin(angularDist) * cos(lat1),
            cos(angularDist) - sin(lat1) * sin(lat2)
        )
        return LocationPoint(
            latitude = Math.toDegrees(lat2),
            longitude = Math.toDegrees(lon2)
        )
    }

    fun bearingDegrees(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val phi1 = Math.toRadians(lat1)
        val phi2 = Math.toRadians(lat2)
        val dLambda = Math.toRadians(lon2 - lon1)
        val y = sin(dLambda) * cos(phi2)
        val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLambda)
        val raw = Math.toDegrees(atan2(y, x))
        return ((raw % 360.0) + 360.0) % 360.0
    }

    fun classifyRelativeSide(headingDeg: Double, bearingToPoiDeg: Double): RelativeSide {
        val delta = ((bearingToPoiDeg - headingDeg + 540.0) % 360.0) - 180.0
        return when {
            delta in -20.0..20.0 -> RelativeSide.AHEAD
            delta >= -145.0 && delta < -20.0 -> RelativeSide.LEFT
            delta > 20.0 && delta <= 145.0 -> RelativeSide.RIGHT
            else -> RelativeSide.BEHIND
        }
    }

    fun selectBestSight(
        candidates: List<RawWikiSight>,
        currentLocation: LocationPoint,
        headingDeg: Double,
        alreadySpokenPageIds: Set<Long>
    ): Pair<RawWikiSight, RelativeSide>? {
        var bestSight: RawWikiSight? = null
        var bestSide: RelativeSide? = null
        var bestScore = Double.NEGATIVE_INFINITY

        for (candidate in candidates) {
            if (candidate.pageId in alreadySpokenPageIds) continue
            if (candidate.title.isBlank()) continue
            if (candidate.articleLengthBytes < 2_500) continue

            val combinedMeta = "${candidate.title} ${candidate.description}".lowercase(Locale.GERMANY)
            if (EXCLUDED_KEYWORDS.any { combinedMeta.contains(it) }) continue

            val cleanedExtract = cleanWikipediaExtract(candidate.extract)
            if (cleanedExtract.length < 60) continue

            val distMeters = CarNavigationHelper.haversineMeters(
                currentLocation.latitude, currentLocation.longitude,
                candidate.latitude, candidate.longitude
            )
            if (distMeters < 250.0 || distMeters > 9_000.0) continue

            val bearingToSight = bearingDegrees(
                currentLocation.latitude, currentLocation.longitude,
                candidate.latitude, candidate.longitude
            )
            val side = classifyRelativeSide(headingDeg, bearingToSight)
            if (side == RelativeSide.BEHIND) continue

            var score = ln(candidate.articleLengthBytes.toDouble().coerceAtLeast(1.0)) * 4.0
            if (SIGHT_BONUS_KEYWORDS.any { combinedMeta.contains(it) }) {
                score += 12.0
            }
            score -= (distMeters / 1_000.0) * 1.2

            if (score > bestScore) {
                bestScore = score
                bestSight = candidate
                bestSide = side
            }
        }

        val winner = bestSight ?: return null
        val winnerSide = bestSide ?: return null
        return winner to winnerSide
    }

    fun cleanWikipediaExtract(
        rawExtract: String,
        maxSentences: Int = 2,
        maxChars: Int = 280
    ): String {
        if (rawExtract.isBlank()) return ""
        val withoutBrackets = rawExtract
            .replace(Regex("\\[[^\\]]*\\]"), " ")
            .replace(Regex("\\([^)]*(?:anhören|Aussprache|ⓘ|ˌ|ˈ|\\*\\s*\\d{4})[^)]*\\)"), " ")
            .replace(Regex("\\s+"), " ")
            .replace(Regex("\\s+([.,;!?])"), "$1")
            .trim()
        if (withoutBrackets.isBlank()) return ""

        // Split cleanly into up to maxSentences sentences
        val sentences = Regex("(?<=[.!?])\\s+")
            .split(withoutBrackets)
            .map { it.trim() }
            .filter { it.isNotEmpty() }

        val joined = if (sentences.isEmpty()) {
            withoutBrackets
        } else {
            sentences.take(maxSentences).joinToString(" ")
        }

        if (joined.length <= maxChars) return joined
        val clipped = joined.substring(0, maxChars)
        val lastSpace = clipped.lastIndexOf(' ')
        val base = if (lastSpace > maxChars / 2) clipped.substring(0, lastSpace) else clipped
        return base.trimEnd('.', ',', ';', ' ') + "."
    }

    fun buildSpokenAnnouncement(
        sight: RawWikiSight,
        side: RelativeSide,
        distanceMeters: Double
    ): String {
        val distPhrase = if (distanceMeters < 1_400.0) {
            "in etwa einem Kilometer"
        } else {
            val km = (distanceMeters / 1_000.0).roundToInt().coerceAtLeast(2)
            "in etwa $km Kilometern"
        }
        val intro = "${side.spokenPrefix} $distPhrase liegt ${sight.title}."
        val cleaned = cleanWikipediaExtract(sight.extract)
        return if (cleaned.isNotBlank()) "$intro $cleaned" else intro
    }
}

/**
 * Fetches notable nearby sights from German Wikipedia using a single combined geosearch query.
 * Strictly respects the offline mode lock.
 */
class TouristGuideRepository {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    private val okHttpClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .build()

    suspend fun fetchNearbySights(
        latitude: Double,
        longitude: Double,
        radiusMeters: Int = 6_000,
        limit: Int = 15
    ): List<RawWikiSight> = withContext(Dispatchers.IO) {
        if (UserSettingsRepository.isOfflineModeEnabled) {
            return@withContext emptyList()
        }

        val coord = String.format(Locale.US, "%.4f|%.4f", latitude, longitude)
        val clampedRadius = radiusMeters.coerceIn(1_000, 10_000)
        val url = "https://de.wikipedia.org/w/api.php" +
            "?action=query" +
            "&generator=geosearch" +
            "&ggscoord=$coord" +
            "&ggsradius=$clampedRadius" +
            "&ggslimit=$limit" +
            "&prop=coordinates|description|extracts|info" +
            "&exintro=1" +
            "&explaintext=1" +
            "&exsentences=2" +
            "&inprop=length" +
            "&format=json" +
            "&formatversion=2"

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Nagivator/1.0 (Android App; com.verhuelsdonk.navigator)")
            .build()

        try {
            val body = okHttpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("Wikipedia HTTP ${resp.code()}")
                resp.body()?.string().orEmpty()
            }
            if (body.isBlank()) return@withContext emptyList()
            val parsed = json.decodeFromString<WikiResponseV2>(body)
            val pages = parsed.query?.pages.orEmpty()
            pages.mapNotNull { page ->
                val c = page.coordinates.firstOrNull() ?: return@mapNotNull null
                if (page.pageid <= 0L || page.title.isBlank()) return@mapNotNull null
                RawWikiSight(
                    pageId = page.pageid,
                    title = page.title,
                    latitude = c.lat,
                    longitude = c.lon,
                    description = page.description,
                    extract = page.extract,
                    articleLengthBytes = page.length
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Wikipedia geosearch failed: ${e.localizedMessage}")
            emptyList()
        }
    }

    companion object {
        private const val TAG = "TouristGuideRepo"
    }
}
