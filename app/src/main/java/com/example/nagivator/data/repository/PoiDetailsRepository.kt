package com.example.nagivator.data.repository

import com.example.nagivator.domain.model.PoiRichDetails
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Fetches rich OpenStreetMap metadata (opening hours, phone, website, wheelchair, fee, cuisine)
 * for a selected POI with strict 2.5 s timeout, in-memory cache, and offline-mode respect.
 */
class PoiDetailsRepository {

    private val client = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val req = chain.request().newBuilder()
                .header("User-Agent", "Nagivator/1.0 (Android App; com.verhuelsdonk.navigator)")
                .build()
            chain.proceed(req)
        }
        .connectTimeout(2_000, TimeUnit.MILLISECONDS)
        .readTimeout(2_500, TimeUnit.MILLISECONDS)
        .callTimeout(2_500, TimeUnit.MILLISECONDS)
        .build()

    private data class CacheEntry(
        val timestampMs: Long,
        val details: PoiRichDetails?
    )

    suspend fun fetchDetails(
        latitude: Double,
        longitude: Double,
        targetName: String
    ): PoiRichDetails? = withContext(Dispatchers.IO) {
        if (UserSettingsRepository.isOfflineModeEnabled) return@withContext null

        val key = String.format(
            Locale.US,
            "%.4f,%.4f|%s",
            latitude,
            longitude,
            targetName.trim().lowercase(Locale.GERMANY)
        )
        val now = System.currentTimeMillis()
        cache[key]?.let { entry ->
            if ((now - entry.timestampMs) < CACHE_TTL_MS) {
                return@withContext entry.details
            }
        }

        // 1. Primary: fast bounded Nominatim lookup with extratags=1
        val nomBody = if (targetName.isNotBlank()) {
            val viewbox = String.format(
                Locale.US,
                "%.5f,%.5f,%.5f,%.5f",
                longitude - 0.006,
                latitude + 0.004,
                longitude + 0.006,
                latitude - 0.004
            )
            val nomUrl = "https://nominatim.openstreetmap.org/search?format=json" +
                "&q=${URLEncoder.encode(targetName, "UTF-8")}" +
                "&bounded=1&viewbox=$viewbox&extratags=1&limit=5"
            runCatching {
                val req = Request.Builder().url(nomUrl).build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body()?.string()?.trimStart() ?: return@use null
                    body.takeIf { it.startsWith("[") }
                }
            }.getOrNull()
        } else null

        var parsed: PoiRichDetails? = nomBody?.let { parseNominatimDetailsJson(it, targetName) }

        // 2. Fallback: Overpass (strictly JSON-validated)
        if (parsed == null) {
            val query = String.format(
                Locale.US,
                "[out:json][timeout:3];nwr(around:55,%.5f,%.5f);out tags center 8;",
                latitude,
                longitude
            )
            val formBody = okhttp3.FormBody.Builder().add("data", query).build()
            for (endpoint in OVERPASS_ENDPOINTS) {
                val body = runCatching {
                    val req = Request.Builder().url(endpoint).post(formBody).build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val txt = resp.body()?.string()?.trimStart() ?: return@use null
                        txt.takeIf { it.startsWith("{") }
                    }
                }.getOrNull()
                if (!body.isNullOrBlank()) {
                    parsed = parsePoiRichDetailsJson(body, targetName)
                    if (parsed != null) break
                }
            }
        }
        cache[key] = CacheEntry(now, parsed)
        parsed
    }

    companion object {
        private const val CACHE_TTL_MS = 10 * 60 * 1_000L
        private val OVERPASS_ENDPOINTS = listOf(
            "https://overpass-api.de/api/interpreter",
            "https://overpass.kumi.systems/api/interpreter"
        )
        private val parserJson = Json { ignoreUnknownKeys = true }
        private val cache = ConcurrentHashMap<String, CacheEntry>()

        /**
         * Parses a Nominatim JSON array (`extratags=1`) into [PoiRichDetails], preferring name matches.
         */
        fun parseNominatimDetailsJson(rawJson: String, targetName: String): PoiRichDetails? {
            val trimmed = rawJson.trimStart()
            if (!trimmed.startsWith("[")) return null
            val elements = runCatching { parserJson.parseToJsonElement(trimmed).jsonArray }.getOrNull()
                ?: return null
            val needle = targetName.trim().lowercase(Locale.GERMANY)
            var bestDetails: PoiRichDetails? = null
            var bestScore = -1
            for (el in elements) {
                val obj = el as? JsonObject ?: continue
                val extra = obj["extratags"] as? JsonObject ?: continue
                val details = extractDetailsFromJson(extra)
                if (!details.hasAnyInfo()) continue
                val elName = obj["name"]?.jsonPrimitive?.content?.trim().orEmpty().lowercase(Locale.GERMANY)
                val nameScore = when {
                    needle.isNotBlank() && elName == needle -> 100
                    needle.isNotBlank() && elName.isNotBlank() && (elName.contains(needle) || needle.contains(elName)) -> 50
                    else -> 0
                }
                val richness = listOfNotNull(
                    details.openingHours,
                    details.phone,
                    details.website,
                    details.cuisine,
                    details.wheelchair,
                    details.fee,
                    details.capacity
                ).size
                val total = nameScore + richness
                if (total > bestScore) {
                    bestScore = total
                    bestDetails = details
                }
            }
            return bestDetails
        }

        /**
         * Parses an Overpass JSON response into [PoiRichDetails], preferring exact/partial name matches
         * for [targetName] and normalizing websites without a URL scheme to `https://`.
         */
        fun parsePoiRichDetailsJson(rawJson: String, targetName: String): PoiRichDetails? {
            val root = runCatching { parserJson.parseToJsonElement(rawJson).jsonObject }.getOrNull()
                ?: return null
            val elements = root["elements"]?.jsonArray ?: return null
            val needle = targetName.trim().lowercase(Locale.GERMANY)

            var bestDetails: PoiRichDetails? = null
            var bestScore = -1

            for (el in elements) {
                val obj = el as? JsonObject ?: continue
                val tags = obj["tags"]?.jsonObject ?: continue
                val details = extractDetailsFromJson(tags)
                if (!details.hasAnyInfo()) continue

                val elName = tags["name"]?.jsonPrimitive?.content?.trim().orEmpty().lowercase(Locale.GERMANY)
                val nameScore = when {
                    needle.isNotBlank() && elName == needle -> 100
                    needle.isNotBlank() && elName.isNotBlank() && (elName.contains(needle) || needle.contains(elName)) -> 50
                    else -> 0
                }
                val richnessScore = listOfNotNull(
                    details.openingHours,
                    details.phone,
                    details.website,
                    details.cuisine,
                    details.wheelchair,
                    details.fee,
                    details.capacity
                ).size
                val totalScore = nameScore + richnessScore
                if (totalScore > bestScore) {
                    bestScore = totalScore
                    bestDetails = details
                }
            }
            return bestDetails
        }

        fun extractDetailsFromJson(tags: JsonObject): PoiRichDetails {
            fun tag(key: String): String? =
                tags[key]?.jsonPrimitive?.content?.trim()?.takeIf { it.isNotBlank() }

            val rawWebsite = tag("website") ?: tag("contact:website") ?: tag("url")
            val normalizedWebsite = rawWebsite?.let { url ->
                when {
                    url.startsWith("http://", ignoreCase = true) ||
                        url.startsWith("https://", ignoreCase = true) -> url
                    else -> "https://$url"
                }
            }

            return PoiRichDetails(
                openingHours = tag("opening_hours"),
                phone = tag("phone") ?: tag("contact:phone"),
                website = normalizedWebsite,
                cuisine = tag("cuisine"),
                wheelchair = tag("wheelchair"),
                fee = tag("fee"),
                brand = tag("brand"),
                capacity = tag("capacity")
            )
        }
    }
}
