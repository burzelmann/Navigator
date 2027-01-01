package com.example.nagivator.data.repository

import android.util.Log
import com.example.nagivator.car.CarNavigationHelper
import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.TravelMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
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

enum class ObserverEnvironment {
    OPEN,
    BUILT_UP,
    FOREST,
    ENCLOSED_ROAD,
    UNKNOWN
}

enum class SightVisibilityClass(
    val maxVisibleDistanceMeters: Double,
    val maxLateralDistanceMeters: Double,
    val estimatedHeightMeters: Double,
    val scoreBonus: Double
) {
    PROMINENT_FAR_LANDMARK(
        maxVisibleDistanceMeters = 2_800.0,
        maxLateralDistanceMeters = 1_800.0,
        estimatedHeightMeters = 40.0,
        scoreBonus = 18.0
    ),
    NEAR_LANDMARK(
        maxVisibleDistanceMeters = 1_000.0,
        maxLateralDistanceMeters = 650.0,
        estimatedHeightMeters = 16.0,
        scoreBonus = 12.0
    ),
    NEAR_FLAT_LANDSCAPE(
        maxVisibleDistanceMeters = 900.0,
        maxLateralDistanceMeters = 500.0,
        estimatedHeightMeters = 3.0,
        scoreBonus = 8.0
    ),
    NOT_VISIBLE(
        maxVisibleDistanceMeters = 0.0,
        maxLateralDistanceMeters = 0.0,
        estimatedHeightMeters = 0.0,
        scoreBonus = 0.0
    )
}

data class RankedSightCandidate(
    val sight: RawWikiSight,
    val side: RelativeSide,
    val visibilityClass: SightVisibilityClass,
    val distanceMeters: Double,
    val relativeAngleDeg: Double,
    val baseScore: Double,
    val requiresHilltopElevation: Boolean = false
)

data class LineOfSightResult(
    val isVisible: Boolean,
    val minClearanceMeters: Double,
    val targetElevationAdvantageMeters: Double
)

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

@Serializable
private data class OpenMeteoElevationResponse(
    val elevation: List<Double> = emptyList()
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
        "umspannwerk",
        "höhle",
        "stollen",
        "bergwerk",
        "ausgrabung",
        "bodendenkmal",
        "gräberfeld",
        "hügelgrab",
        "stolperstein",
        "gedenktafel",
        "wegekreuz",
        "bildstock",
        "friedhof",
        "quelle",
        "brunnen",
        "archiv",
        "bibliothek",
        "theater",
        "kino",
        "galerie",
        "verein",
        "verband",
        "unternehmen",
        "firma",
        "behörde",
        "amtsgericht",
        "schlacht",
        "gefecht"
    )

    // Matches German Wikipedia short descriptions whose *subject* is a town/settlement/district
    // (e.g. "Stadt im Kreis Wesel", "Gemeinde im Kreis Kleve", "Ortsteil von ...") without falsely
    // rejecting landmarks located *in* a city like "Fernsehturm in Düsseldorf" or
    // "Wasserschloss in der Gemeinde Bedburg-Hau".
    private val SETTLEMENT_DESC_REGEX = Regex(
        "^(?:ehemalig(?:e|er|es)\\s+|kreisfrei(?:e|er|es)\\s+|große\\s+|kleine\\s+|historisch(?:e|er|es)\\s+|amtlich(?:e|er|es)\\s+|bayerisch(?:e|er|es)\\s+|preußisch(?:e|er|es)\\s+)?" +
            "(?:stadt|großstadt|kreisstadt|kleinstadt|gemeinde|ortsteil|stadtteil|dorf|ortschaft|stadtbezirk|bezirk|kommune|landkreis|samtgemeinde|verbandsgemeinde|verwaltungsgemeinschaft|kurort)\\b"
    )

    private val SETTLEMENT_EXTRACT_REGEX = Regex(
        "\\bist\\s+(?:ein|eine)\\s+(?:ehemalig(?:e|er|es)\\s+|kreisfrei(?:e|er|es)\\s+)?" +
            "(?:stadt|großstadt|kreisstadt|kleinstadt|gemeinde|ortsteil|stadtteil|dorf|ortschaft|stadtbezirk|kommune|landkreis|kurort)\\b"
    )

    private val GENERIC_NON_LANDMARK_EXCLUSIONS = listOf(
        "gewerbepark",
        "industriepark",
        "technologiepark",
        "wohnpark",
        "einkaufszentrum",
        "fachmarktzentrum"
    )

    private val PROMINENT_FAR_KEYWORDS = listOf(
        "fernsehturm",
        "funkturm",
        "sendeturm",
        "aussichtsturm",
        "leuchtturm",
        "kühlturm",
        "kraftwerk",
        "gasometer",
        "förderturm",
        "halde",
        "windpark",
        "kathedrale",
        "basilika",
        "talbrücke",
        "schrägseilbrücke",
        "hängebrücke",
        "rheinbrücke",
        "elbebrücke",
        "donaubrücke",
        "moselbrücke",
        "autobahnbrücke",
        "eisenbahnbrücke",
        "viadukt",
        "aquädukt",
        "schiffshebewerk",
        "talsperre",
        "staumauer",
        "festung",
        "zitadelle",
        "höhenburg",
        "gipfel",
        "vulkan",
        "felsen",
        "klippe",
        "stadion",
        "arena"
    )

    private val PROMINENT_FAR_REGEXES = listOf(
        Regex("\\bdom\\b"),
        Regex("\\bmünster\\b")
    )

    private val ELEVATION_DESC_REGEXES = listOf(
        Regex("\\bberg\\b"),
        Regex("\\berhebung\\b"),
        Regex("\\banhöhe\\b"),
        Regex("\\bgebirge\\b"),
        Regex("\\bhöhenzug\\b"),
        Regex("\\btafelberg\\b"),
        Regex("\\binselberg\\b")
    )

    private val NEAR_LANDMARK_KEYWORDS = listOf(
        "schloss",
        "wasserschloss",
        "palast",
        "palais",
        "residenz",
        "burgruine",
        "wasserburg",
        "kloster",
        "abtei",
        "wallfahrtskirche",
        "kirche",
        "kapelle",
        "windmühle",
        "wassermühle",
        "mühle",
        "wasserturm",
        "rathaus",
        "stadttor",
        "stadtmauer",
        "zeche",
        "speicher",
        "gutshof",
        "herrenhaus",
        "ruine",
        "therme",
        "monument",
        "siegessäule",
        "reiterdenkmal",
        "kriegerdenkmal",
        "nationaldenkmal"
    )

    private val NEAR_LANDMARK_REGEXES = listOf(
        Regex("\\bburg\\b"),
        Regex("\\bturm\\b"),
        Regex("\\baltstadt\\b"),
        Regex("\\b[a-zäöüß]*brücke\\b")
    )

    private val STREET_COMPOUND_REGEX = Regex(
        "\\b[a-zäöüß-]+(?:straße|strasse|weg|gasse|allee|platz|ring|chaussee)\\b"
    )

    private val NEAR_FLAT_LANDSCAPE_KEYWORDS = listOf(
        "stausee",
        "wasserfall",
        "schlucht",
        "hafen",
        "schleuse",
        "freizeitpark",
        "zoo",
        "tierpark",
        "kurpark",
        "schlosspark",
        "stadtpark",
        "botanischer garten"
    )

    private val NEAR_FLAT_LANDSCAPE_REGEXES = listOf(
        Regex("\\bsee\\b")
    )

    private val HILLTOP_UPGRADE_KEYWORDS = listOf(
        "schloss",
        "kloster",
        "abtei",
        "kirche",
        "burgruine"
    )

    private val HILLTOP_UPGRADE_REGEX = Regex("\\bburg\\b")

    private val parserJson = Json { ignoreUnknownKeys = true }

    fun classifyVisibility(sight: RawWikiSight): SightVisibilityClass {
        val titleLower = sight.title.lowercase(Locale.GERMANY)
        val descLower = sight.description.lowercase(Locale.GERMANY)
        val metaText = "$titleLower $descLower"

        if (EXCLUDED_KEYWORDS.any { metaText.contains(it) }) {
            return SightVisibilityClass.NOT_VISIBLE
        }
        if (GENERIC_NON_LANDMARK_EXCLUSIONS.any { metaText.contains(it) }) {
            return SightVisibilityClass.NOT_VISIBLE
        }
        if (descLower.isNotBlank() && SETTLEMENT_DESC_REGEX.containsMatchIn(descLower)) {
            return SightVisibilityClass.NOT_VISIBLE
        }

        val searchTextRaw = if (descLower.isBlank() && sight.extract.isNotBlank()) {
            val firstSentence = Regex("(?<=[.!?])\\s+").split(sight.extract.trim()).firstOrNull().orEmpty()
            val firstLower = firstSentence.lowercase(Locale.GERMANY)
            if (EXCLUDED_KEYWORDS.any { firstLower.contains(it) } ||
                GENERIC_NON_LANDMARK_EXCLUSIONS.any { firstLower.contains(it) }
            ) {
                return SightVisibilityClass.NOT_VISIBLE
            }
            if (SETTLEMENT_EXTRACT_REGEX.containsMatchIn(firstLower)) {
                return SightVisibilityClass.NOT_VISIBLE
            }
            "$titleLower $firstLower"
        } else {
            metaText
        }

        // Do not let generic heritage tags like "Baudenkmal" / "Kulturdenkmal" or street names
        // like "Altstadtstraße" / "Schlossallee" / "Mühlenweg" act as visible landmarks.
        val searchText = searchTextRaw
            .replace(STREET_COMPOUND_REGEX, " ")
            .replace("baudenkmal", " ")
            .replace("kulturdenkmal", " ")

        val isElevationDesc = descLower.isNotBlank() && ELEVATION_DESC_REGEXES.any { it.containsMatchIn(descLower) }

        return when {
            isElevationDesc ||
                PROMINENT_FAR_KEYWORDS.any { searchText.contains(it) } ||
                PROMINENT_FAR_REGEXES.any { it.containsMatchIn(searchText) } -> SightVisibilityClass.PROMINENT_FAR_LANDMARK

            NEAR_LANDMARK_KEYWORDS.any { searchText.contains(it) } ||
                NEAR_LANDMARK_REGEXES.any { it.containsMatchIn(searchText) } -> SightVisibilityClass.NEAR_LANDMARK

            NEAR_FLAT_LANDSCAPE_KEYWORDS.any { searchText.contains(it) } ||
                NEAR_FLAT_LANDSCAPE_REGEXES.any { it.containsMatchIn(searchText) } -> SightVisibilityClass.NEAR_FLAT_LANDSCAPE

            else -> SightVisibilityClass.NOT_VISIBLE
        }
    }

    private fun supportsHilltopUpgrade(sight: RawWikiSight): Boolean {
        val metaText = "${sight.title} ${sight.description}".lowercase(Locale.GERMANY)
        return HILLTOP_UPGRADE_KEYWORDS.any { metaText.contains(it) } ||
            HILLTOP_UPGRADE_REGEX.containsMatchIn(metaText)
    }

    fun parseObserverEnvironmentJson(rawJson: String): ObserverEnvironment {
        val trimmed = rawJson.trimStart()
        if (!trimmed.startsWith("{")) return ObserverEnvironment.UNKNOWN
        val root = runCatching { parserJson.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
            ?: return ObserverEnvironment.UNKNOWN
        val elements = root["elements"] as? JsonArray ?: return ObserverEnvironment.OPEN

        var hasForest = false
        var hasBuiltUp = false

        for (el in elements) {
            val tags = (el as? JsonObject)?.get("tags") as? JsonObject ?: continue
            val tunnel = tags["tunnel"]?.jsonPrimitive?.content?.lowercase(Locale.ROOT)
            val cutting = tags["cutting"]?.jsonPrimitive?.content?.lowercase(Locale.ROOT)
            val barrier = tags["barrier"]?.jsonPrimitive?.content?.lowercase(Locale.ROOT)
            if (tunnel == "yes" || cutting == "yes" || barrier == "noise_barrier" || barrier == "wall") {
                return ObserverEnvironment.ENCLOSED_ROAD
            }
            val landuse = tags["landuse"]?.jsonPrimitive?.content?.lowercase(Locale.ROOT)
            val natural = tags["natural"]?.jsonPrimitive?.content?.lowercase(Locale.ROOT)
            if (landuse == "forest" || natural == "wood") {
                hasForest = true
            } else if (landuse == "residential" || landuse == "industrial" || landuse == "commercial" || landuse == "retail") {
                hasBuiltUp = true
            }
        }

        return when {
            hasForest -> ObserverEnvironment.FOREST
            hasBuiltUp -> ObserverEnvironment.BUILT_UP
            else -> ObserverEnvironment.OPEN
        }
    }

    fun parseSightlineCoverObstacleMetersJson(rawJson: String): Double? {
        val trimmed = rawJson.trimStart()
        if (!trimmed.startsWith("{")) return null
        val root = runCatching { parserJson.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
            ?: return null
        val elements = root["elements"] as? JsonArray ?: return 2.0

        var maxObstacle = 2.0
        for (el in elements) {
            val tags = (el as? JsonObject)?.get("tags") as? JsonObject ?: continue
            val landuse = tags["landuse"]?.jsonPrimitive?.content?.lowercase(Locale.ROOT)
            val natural = tags["natural"]?.jsonPrimitive?.content?.lowercase(Locale.ROOT)
            when {
                landuse == "forest" || natural == "wood" -> return 22.0
                landuse == "residential" || landuse == "industrial" || landuse == "commercial" || landuse == "retail" -> {
                    if (12.0 > maxObstacle) maxObstacle = 12.0
                }
            }
        }
        return maxObstacle
    }

    fun isAllowedInObserverEnvironment(
        env: ObserverEnvironment,
        candidate: RankedSightCandidate,
        los: LineOfSightResult?
    ): Boolean {
        return when (env) {
            ObserverEnvironment.ENCLOSED_ROAD -> false

            ObserverEnvironment.FOREST -> {
                candidate.distanceMeters <= 350.0 || (
                    candidate.visibilityClass == SightVisibilityClass.PROMINENT_FAR_LANDMARK &&
                        los != null &&
                        los.isVisible &&
                        los.targetElevationAdvantageMeters >= 55.0 &&
                        los.minClearanceMeters >= 15.0
                    )
            }

            ObserverEnvironment.BUILT_UP -> {
                candidate.distanceMeters <= 650.0 || (
                    candidate.visibilityClass == SightVisibilityClass.PROMINENT_FAR_LANDMARK &&
                        candidate.distanceMeters <= 1_400.0 &&
                        los != null &&
                        los.isVisible &&
                        los.minClearanceMeters >= 12.0
                    )
            }

            ObserverEnvironment.OPEN -> true

            ObserverEnvironment.UNKNOWN -> {
                candidate.distanceMeters <= 1_000.0 || (
                    candidate.visibilityClass == SightVisibilityClass.PROMINENT_FAR_LANDMARK &&
                        candidate.distanceMeters <= 1_500.0 &&
                        los != null &&
                        los.isVisible &&
                        los.targetElevationAdvantageMeters >= 35.0
                    )
            }
        }
    }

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
            delta in -18.0..18.0 -> RelativeSide.AHEAD
            delta >= -85.0 && delta < -18.0 -> RelativeSide.LEFT
            delta > 18.0 && delta <= 85.0 -> RelativeSide.RIGHT
            else -> RelativeSide.BEHIND
        }
    }

    fun rankVisibleCandidates(
        candidates: List<RawWikiSight>,
        currentLocation: LocationPoint,
        headingDeg: Double,
        alreadySpokenPageIds: Set<Long>,
        routePoints: List<LocationPoint> = emptyList()
    ): List<RankedSightCandidate> {
        val upcomingRoute = if (routePoints.size >= 2) {
            var closestIdx = 0
            var minDist = Double.MAX_VALUE
            for (i in routePoints.indices) {
                val d = CarNavigationHelper.haversineMeters(
                    currentLocation.latitude, currentLocation.longitude,
                    routePoints[i].latitude, routePoints[i].longitude
                )
                if (d < minDist) {
                    minDist = d
                    closestIdx = i
                }
            }
            routePoints.subList(closestIdx, routePoints.size)
        } else {
            emptyList()
        }

        val ranked = mutableListOf<RankedSightCandidate>()
        for (candidate in candidates) {
            if (candidate.pageId in alreadySpokenPageIds) continue
            if (candidate.title.isBlank()) continue
            if (candidate.articleLengthBytes < 2_500) continue

            val visClass = classifyVisibility(candidate)
            if (visClass == SightVisibilityClass.NOT_VISIBLE) continue

            val cleanedExtract = cleanWikipediaExtract(candidate.extract)
            if (cleanedExtract.length < 60) continue

            val distMeters = CarNavigationHelper.haversineMeters(
                currentLocation.latitude, currentLocation.longitude,
                candidate.latitude, candidate.longitude
            )
            if (distMeters < 200.0) continue

            val isHilltopUpgradeCandidate = visClass == SightVisibilityClass.NEAR_LANDMARK &&
                distMeters > visClass.maxVisibleDistanceMeters &&
                distMeters <= 2_200.0 &&
                supportsHilltopUpgrade(candidate)
            if (distMeters > visClass.maxVisibleDistanceMeters && !isHilltopUpgradeCandidate) continue

            val bearingToSight = bearingDegrees(
                currentLocation.latitude, currentLocation.longitude,
                candidate.latitude, candidate.longitude
            )
            val relativeAngleDeg = ((bearingToSight - headingDeg + 540.0) % 360.0) - 180.0
            val side = classifyRelativeSide(headingDeg, bearingToSight)
            if (side == RelativeSide.BEHIND) continue

            if (upcomingRoute.size >= 2) {
                val lateralDist = minLateralDistanceToRouteMeters(
                    candidate.latitude,
                    candidate.longitude,
                    upcomingRoute
                )
                val maxLateral = if (isHilltopUpgradeCandidate) 1_300.0 else visClass.maxLateralDistanceMeters
                if (lateralDist > maxLateral) continue
            }

            var score = ln(candidate.articleLengthBytes.toDouble().coerceAtLeast(1.0)) * 4.0
            score += visClass.scoreBonus
            if (kotlin.math.abs(relativeAngleDeg) in 15.0..65.0) {
                score += 5.0
            }
            score -= (distMeters / 1_000.0) * 1.8

            ranked.add(
                RankedSightCandidate(
                    sight = candidate,
                    side = side,
                    visibilityClass = visClass,
                    distanceMeters = distMeters,
                    relativeAngleDeg = relativeAngleDeg,
                    baseScore = score,
                    requiresHilltopElevation = isHilltopUpgradeCandidate
                )
            )
        }

        return ranked.sortedByDescending { it.baseScore }
    }

    fun selectBestSight(
        candidates: List<RawWikiSight>,
        currentLocation: LocationPoint,
        headingDeg: Double,
        alreadySpokenPageIds: Set<Long>
    ): Pair<RawWikiSight, RelativeSide>? {
        return rankVisibleCandidates(
            candidates = candidates,
            currentLocation = currentLocation,
            headingDeg = headingDeg,
            alreadySpokenPageIds = alreadySpokenPageIds
        ).firstOrNull()?.let { it.sight to it.side }
    }

    fun sampleSightlinePoints(
        observer: LocationPoint,
        target: LocationPoint,
        intermediateSteps: Int = 5
    ): List<LocationPoint> {
        val steps = intermediateSteps.coerceAtLeast(1)
        val totalSegments = steps + 1
        return (0..totalSegments).map { i ->
            val f = i.toDouble() / totalSegments.toDouble()
            LocationPoint(
                latitude = observer.latitude + (target.latitude - observer.latitude) * f,
                longitude = observer.longitude + (target.longitude - observer.longitude) * f
            )
        }
    }

    fun evaluateLineOfSight(
        elevationsMeters: List<Double>,
        totalDistanceMeters: Double,
        targetHeightMeters: Double,
        observerEyeHeightMeters: Double = 1.5,
        intermediateCoverObstacleMeters: Double = 2.0,
        nearFieldObstacleMeters: Double = 0.0
    ): LineOfSightResult {
        if (elevationsMeters.size < 2 || totalDistanceMeters <= 0.0) {
            return LineOfSightResult(
                isVisible = true,
                minClearanceMeters = Double.MAX_VALUE,
                targetElevationAdvantageMeters = 0.0
            )
        }

        val hObs = elevationsMeters.first() + observerEyeHeightMeters
        val hTargetTop = elevationsMeters.last() + targetHeightMeters
        val lastIdx = elevationsMeters.lastIndex
        var minClearance = Double.MAX_VALUE
        var isVisible = true

        for (i in 1 until lastIdx) {
            val f = i.toDouble() / lastIdx.toDouble()
            val d1 = totalDistanceMeters * f
            val d2 = totalDistanceMeters * (1.0 - f)
            val earthCurvatureDrop = (d1 * d2) / (2.0 * EARTH_RADIUS_METERS)
            val rayHeight = hObs + (hTargetTop - hObs) * f - earthCurvatureDrop
            val obstacle = when {
                f < 0.25 -> nearFieldObstacleMeters
                f <= 0.75 -> intermediateCoverObstacleMeters
                else -> minOf(intermediateCoverObstacleMeters, 4.0)
            }
            val clearance = rayHeight - (elevationsMeters[i] + obstacle)
            if (clearance < minClearance) {
                minClearance = clearance
            }
            if (clearance < 0.0) {
                isVisible = false
            } else if (totalDistanceMeters > 1_200.0 && f in 0.25..0.75 && clearance < 3.0) {
                isVisible = false
            }
        }

        return LineOfSightResult(
            isVisible = isVisible,
            minClearanceMeters = if (minClearance == Double.MAX_VALUE) Double.MAX_VALUE else minClearance,
            targetElevationAdvantageMeters = elevationsMeters.last() - elevationsMeters.first()
        )
    }

    private fun minLateralDistanceToRouteMeters(
        lat: Double,
        lon: Double,
        routePoints: List<LocationPoint>
    ): Double {
        if (routePoints.size == 1) {
            return CarNavigationHelper.haversineMeters(lat, lon, routePoints[0].latitude, routePoints[0].longitude)
        }
        val cosLat = cos(Math.toRadians(lat)).coerceAtLeast(0.1)
        val metersPerLat = 111_320.0
        val metersPerLon = 111_320.0 * cosLat
        var best = Double.MAX_VALUE
        for (i in 0 until routePoints.lastIndex) {
            val a = routePoints[i]
            val b = routePoints[i + 1]
            val ax = (a.longitude - lon) * metersPerLon
            val ay = (a.latitude - lat) * metersPerLat
            val bx = (b.longitude - lon) * metersPerLon
            val by = (b.latitude - lat) * metersPerLat
            val dx = bx - ax
            val dy = by - ay
            val lenSq = dx * dx + dy * dy
            val t = if (lenSq > 1e-6) (-(ax * dx + ay * dy) / lenSq).coerceIn(0.0, 1.0) else 0.0
            val px = ax + t * dx
            val py = ay + t * dy
            val d = kotlin.math.sqrt(px * px + py * py)
            if (d < best) best = d
        }
        return best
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
        val distPhrase = when {
            distanceMeters < 900.0 -> {
                val roundedMeters = ((distanceMeters / 100.0).roundToInt().coerceAtLeast(2)) * 100
                "in rund $roundedMeters Metern"
            }
            distanceMeters < 1_400.0 -> "in etwa einem Kilometer"
            else -> {
                val km = (distanceMeters / 1_000.0).roundToInt().coerceAtLeast(2)
                "in etwa $km Kilometern"
            }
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

    private val overpassClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .callTimeout(4, TimeUnit.SECONDS)
        .build()

    suspend fun fetchObserverEnvironment(point: LocationPoint): ObserverEnvironment = withContext(Dispatchers.IO) {
        if (UserSettingsRepository.isOfflineModeEnabled) {
            return@withContext ObserverEnvironment.UNKNOWN
        }
        val coord = String.format(Locale.US, "%.4f,%.4f", point.latitude, point.longitude)
        val query = "[out:json][timeout:3];" +
            "is_in($coord)->.a;" +
            "(area.a[\"landuse\"~\"forest|residential|industrial|commercial|retail\"];" +
            "area.a[\"natural\"=\"wood\"];" +
            "way(around:75,$coord)[\"landuse\"=\"forest\"];" +
            "way(around:75,$coord)[\"natural\"=\"wood\"];" +
            "way(around:45,$coord)[\"barrier\"~\"noise_barrier|wall\"];" +
            "way(around:35,$coord)[\"tunnel\"=\"yes\"];" +
            "way(around:35,$coord)[\"cutting\"=\"yes\"];);" +
            "out tags;"
        val body = executeOverpassQuery(query) ?: return@withContext ObserverEnvironment.UNKNOWN
        TouristGuideHelper.parseObserverEnvironmentJson(body)
    }

    suspend fun fetchSightlineCoverObstacleMeters(
        observer: LocationPoint,
        target: LocationPoint
    ): Double? = withContext(Dispatchers.IO) {
        if (UserSettingsRepository.isOfflineModeEnabled) {
            return@withContext null
        }
        val p1Lat = observer.latitude + (target.latitude - observer.latitude) * 0.35
        val p1Lon = observer.longitude + (target.longitude - observer.longitude) * 0.35
        val p2Lat = observer.latitude + (target.latitude - observer.latitude) * 0.65
        val p2Lon = observer.longitude + (target.longitude - observer.longitude) * 0.65
        val c1 = String.format(Locale.US, "%.4f,%.4f", p1Lat, p1Lon)
        val c2 = String.format(Locale.US, "%.4f,%.4f", p2Lat, p2Lon)
        val query = "[out:json][timeout:3];" +
            "is_in($c1)->.a;is_in($c2)->.b;" +
            "(area.a[\"landuse\"~\"forest|residential|industrial|commercial|retail\"];" +
            "area.a[\"natural\"=\"wood\"];" +
            "area.b[\"landuse\"~\"forest|residential|industrial|commercial|retail\"];" +
            "area.b[\"natural\"=\"wood\"];);" +
            "out tags;"
        val body = executeOverpassQuery(query) ?: return@withContext null
        TouristGuideHelper.parseSightlineCoverObstacleMetersJson(body)
    }

    private fun executeOverpassQuery(query: String): String? {
        val request = Request.Builder()
            .url("https://overpass-api.de/api/interpreter")
            .header("User-Agent", "Nagivator/1.0 (Android App; com.verhuelsdonk.navigator)")
            .header("Accept", "application/json")
            .post(FormBody.Builder().add("data", query).build())
            .build()
        return try {
            overpassClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body()?.string().orEmpty()
                if (!body.trimStart().startsWith("{")) null else body
            }
        } catch (e: Exception) {
            Log.w(TAG, "Overpass land-cover check failed: ${e.localizedMessage}")
            null
        }
    }

    suspend fun fetchNearbySights(
        latitude: Double,
        longitude: Double,
        radiusMeters: Int = 2_200,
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

    /**
     * Fetches terrain elevations (meters above sea level) for a batch of points via
     * Open-Meteo Elevation API. Returns null on offline mode, network error, or mismatch.
     */
    suspend fun fetchElevationsBatch(points: List<LocationPoint>): List<Double>? = withContext(Dispatchers.IO) {
        if (UserSettingsRepository.isOfflineModeEnabled || points.isEmpty()) {
            return@withContext null
        }

        val lats = points.joinToString(",") { String.format(Locale.US, "%.4f", it.latitude) }
        val lons = points.joinToString(",") { String.format(Locale.US, "%.4f", it.longitude) }
        val url = "https://api.open-meteo.com/v1/elevation?latitude=$lats&longitude=$lons"

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Nagivator/1.0 (Android App; com.verhuelsdonk.navigator)")
            .build()

        try {
            val body = okHttpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("Elevation HTTP ${resp.code()}")
                resp.body()?.string().orEmpty()
            }
            if (body.isBlank()) return@withContext null
            val parsed = json.decodeFromString<OpenMeteoElevationResponse>(body)
            if (parsed.elevation.size != points.size) return@withContext null
            parsed.elevation
        } catch (e: Exception) {
            Log.w(TAG, "Open-Meteo elevation check failed: ${e.localizedMessage}")
            null
        }
    }

    companion object {
        private const val TAG = "TouristGuideRepo"
    }
}
