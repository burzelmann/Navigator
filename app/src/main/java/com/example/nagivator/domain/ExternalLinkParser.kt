package com.example.nagivator.domain

import com.example.nagivator.data.repository.UserSettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

sealed class ParsedNavigationLink {
    data class Coordinates(
        val latitude: Double,
        val longitude: Double,
        val label: String? = null
    ) : ParsedNavigationLink()

    data class SearchQuery(val query: String) : ParsedNavigationLink()
}

/**
 * Parses `geo:` URIs, Google Maps links (including `!3d`/`!4d` pin coordinates, `@lat,lon`,
 * `?q=...`, `/place/...`, `/dir/...`), and shared WhatsApp/Chrome text messages into
 * structured navigation destinations.
 *
 * Shortlinks (`maps.app.goo.gl`, `goo.gl/maps`) are resolved strictly via HTTP `Location`
 * redirect headers without downloading or scraping HTML pages.
 */
object ExternalLinkParser {

    private val URL_REGEX = Regex("""(geo:[^\s]+|https?://[^\s]+)""", RegexOption.IGNORE_CASE)
    private val LAT_LON_PAIR_REGEX = Regex("""^\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)\s*(?:\(([^)]*)\))?\s*$""")
    private val PIN_3D_4D_REGEX = Regex("""!3d(-?\d+(?:\.\d+)?)!4d(-?\d+(?:\.\d+)?)""")
    private val AT_COORDS_REGEX = Regex("""@(-?\d+(?:\.\d+)?),(-?\d+(?:\.\d+)?)""")
    private val PLACE_NAME_REGEX = Regex("""/maps/place/([^/?#]+)""", RegexOption.IGNORE_CASE)
    private val DIR_DEST_REGEX = Regex("""/maps/dir/[^/]*/([^/?#]+)""", RegexOption.IGNORE_CASE)

    private val defaultHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    fun extractFirstUrl(rawInput: String): String? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null
        var value = URL_REGEX.find(trimmed)?.value?.trimEnd('.', ',', ';') ?: return null
        while (value.endsWith(')') && value.count { it == ')' } > value.count { it == '(' }) {
            value = value.dropLast(1)
        }
        return value
    }

    fun extractLeadingLabel(rawInput: String): String? {
        val firstLine = rawInput.lines()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("http", true) && !it.startsWith("geo:", true) }
            ?: return null
        return firstLine.trimEnd(':', '-', '•').trim().takeIf { it.length in 2..80 }
    }

    fun needsRedirectResolution(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("://maps.app.goo.gl/") ||
            lower.contains("://goo.gl/maps/") ||
            lower.contains("://g.co/kgs/")
    }

    fun parseUrlOrText(input: String, fallbackLabel: String? = null): ParsedNavigationLink? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null

        val leadingLabel = fallbackLabel ?: extractLeadingLabel(trimmed)
        val extracted = extractFirstUrl(trimmed) ?: run {
            return if (trimmed.length >= 3) ParsedNavigationLink.SearchQuery(trimmed) else null
        }

        if (extracted.startsWith("geo:", ignoreCase = true)) {
            return parseGeoUri(extracted, leadingLabel)
        }

        return parseGoogleMapsUrl(extracted, leadingLabel)
    }

    suspend fun resolveAndParse(
        rawInput: String,
        client: OkHttpClient? = null
    ): ParsedNavigationLink? = withContext(Dispatchers.IO) {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return@withContext null

        val leadingLabel = extractLeadingLabel(trimmed)
        val extracted = extractFirstUrl(trimmed)
        if (extracted == null) {
            return@withContext parseUrlOrText(trimmed, leadingLabel)
        }
        if (!needsRedirectResolution(extracted)) {
            return@withContext parseUrlOrText(extracted, leadingLabel)
        }
        if (UserSettingsRepository.isOfflineModeEnabled) {
            return@withContext null
        }

        val http = client ?: defaultHttpClient
        var currentUrl: String = extracted
        for (hop in 0 until 5) {
            val locationHeader = runCatching {
                val req = Request.Builder()
                    .url(currentUrl)
                    .header("User-Agent", "Nagivator/1.0 (Android App; com.verhuelsdonk.navigator)")
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (resp.code() in 300..399) resp.header("Location") else null
                }
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: break

            val resolved: String = runCatching {
                URI(currentUrl).resolve(locationHeader).toString()
            }.getOrNull() ?: locationHeader

            currentUrl = resolved
            if (!needsRedirectResolution(currentUrl)) {
                return@withContext parseUrlOrText(currentUrl, leadingLabel)
            }
        }
        parseUrlOrText(currentUrl, leadingLabel)
    }

    private fun parseGeoUri(uriStr: String, fallbackLabel: String?): ParsedNavigationLink? {
        val afterScheme = uriStr.substringAfter(":", "")
        val pathPart = afterScheme.substringBefore("?").trim()
        val queryPart = afterScheme.substringAfter("?", "")
        val params = parseQueryParams(queryPart)
        val qValue = params["q"]?.trim()

        // 1. geo:0,0?q=lat,lon(Label) or geo:0,0?q=Address
        if (!qValue.isNullOrBlank()) {
            val pairMatch = LAT_LON_PAIR_REGEX.matchEntire(qValue)
            if (pairMatch != null) {
                val lat = pairMatch.groupValues[1].toDoubleOrNull()
                val lon = pairMatch.groupValues[2].toDoubleOrNull()
                val label = pairMatch.groupValues[3].trim().ifBlank { fallbackLabel }
                if (isValidLatLon(lat, lon)) {
                    return ParsedNavigationLink.Coordinates(lat!!, lon!!, label)
                }
            } else if (pathPart == "0,0" || pathPart.isBlank()) {
                return ParsedNavigationLink.SearchQuery(qValue)
            }
        }

        // 2. geo:lat,lon?q=Label
        val pathCoords = pathPart.split(",")
        if (pathCoords.size >= 2) {
            val lat = pathCoords[0].trim().toDoubleOrNull()
            val lon = pathCoords[1].trim().toDoubleOrNull()
            if (isValidLatLon(lat, lon)) {
                val label = qValue?.takeIf { it.isNotBlank() } ?: fallbackLabel
                return ParsedNavigationLink.Coordinates(lat!!, lon!!, label)
            }
        }
        return null
    }

    private fun parseGoogleMapsUrl(urlStr: String, fallbackLabel: String?): ParsedNavigationLink? {
        val decodedUrl = urlDecodeSafe(urlStr)
        val uri = runCatching { URI(urlStr) }.getOrNull()
        val host = uri?.host?.lowercase().orEmpty()
        val path = uri?.rawPath.orEmpty()

        val isGoogleMaps = host.startsWith("maps.google.") ||
            ((host.contains("google.") || host == "goo.gl") && path.contains("/maps", ignoreCase = true))
        if (!isGoogleMaps) return null

        val params = parseQueryParams(uri?.rawQuery.orEmpty())
        val placeLabel = PLACE_NAME_REGEX.find(path)?.groupValues?.getOrNull(1)
            ?.let { urlDecodeSafe(it.replace('+', ' ')).trim() }
            ?.takeIf { it.isNotBlank() }
            ?: fallbackLabel

        // 1. Exact pin coordinates (!3d<lat>!4d<lon>) always beat @viewport coordinates
        PIN_3D_4D_REGEX.find(decodedUrl)?.let { m ->
            val lat = m.groupValues[1].toDoubleOrNull()
            val lon = m.groupValues[2].toDoubleOrNull()
            if (isValidLatLon(lat, lon)) {
                return ParsedNavigationLink.Coordinates(lat!!, lon!!, placeLabel)
            }
        }

        // 2. Query params: q, query, destination, ll, daddr
        for (key in listOf("q", "query", "destination", "ll", "daddr")) {
            val value = params[key]?.trim()?.takeIf { it.isNotBlank() } ?: continue
            val pairMatch = LAT_LON_PAIR_REGEX.matchEntire(value)
            if (pairMatch != null) {
                val lat = pairMatch.groupValues[1].toDoubleOrNull()
                val lon = pairMatch.groupValues[2].toDoubleOrNull()
                val label = pairMatch.groupValues[3].trim().ifBlank { placeLabel }
                if (isValidLatLon(lat, lon)) {
                    return ParsedNavigationLink.Coordinates(lat!!, lon!!, label)
                }
            } else if (key != "ll") {
                return ParsedNavigationLink.SearchQuery(value)
            }
        }

        // 3. /maps/dir/.../<destination>
        DIR_DEST_REGEX.find(path)?.groupValues?.getOrNull(1)?.let { rawDest ->
            val dest = urlDecodeSafe(rawDest.replace('+', ' ')).trim()
            val pairMatch = LAT_LON_PAIR_REGEX.matchEntire(dest)
            if (pairMatch != null) {
                val lat = pairMatch.groupValues[1].toDoubleOrNull()
                val lon = pairMatch.groupValues[2].toDoubleOrNull()
                if (isValidLatLon(lat, lon)) {
                    return ParsedNavigationLink.Coordinates(lat!!, lon!!, placeLabel)
                }
            } else if (dest.isNotBlank() && !dest.startsWith("@")) {
                return ParsedNavigationLink.SearchQuery(dest)
            }
        }

        // 4. Viewport @lat,lon fallback
        AT_COORDS_REGEX.find(decodedUrl)?.let { m ->
            val lat = m.groupValues[1].toDoubleOrNull()
            val lon = m.groupValues[2].toDoubleOrNull()
            if (isValidLatLon(lat, lon)) {
                return ParsedNavigationLink.Coordinates(lat!!, lon!!, placeLabel)
            }
        }

        // 5. Place name alone
        if (!placeLabel.isNullOrBlank()) {
            return ParsedNavigationLink.SearchQuery(placeLabel)
        }
        return null
    }

    private fun parseQueryParams(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in rawQuery.split("&")) {
            val eqIdx = pair.indexOf('=')
            if (eqIdx <= 0) continue
            val k = urlDecodeSafe(pair.substring(0, eqIdx)).lowercase()
            val v = urlDecodeSafe(pair.substring(eqIdx + 1))
            if (k !in out) out[k] = v
        }
        return out
    }

    private fun urlDecodeSafe(value: String): String {
        return runCatching {
            URLDecoder.decode(value, StandardCharsets.UTF_8.name())
        }.getOrDefault(value)
    }

    private fun isValidLatLon(lat: Double?, lon: Double?): Boolean {
        return lat != null && lon != null &&
            lat.isFinite() && lon.isFinite() &&
            lat in -90.0..90.0 && lon in -180.0..180.0 &&
            !(lat == 0.0 && lon == 0.0)
    }
}
