package com.example.nagivator.data.repository

import android.util.Log
import com.example.nagivator.domain.RouteWeatherSampler
import com.example.nagivator.domain.model.RouteResult
import com.example.nagivator.domain.model.RouteWeatherForecast
import com.example.nagivator.domain.model.RouteWeatherPoint
import com.example.nagivator.domain.model.WeatherHazardLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.decodeFromJsonElement
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

@Serializable
private data class OpenMeteoHourly(
    val time: List<Long> = emptyList(),
    val temperature_2m: List<Double?> = emptyList(),
    val precipitation_probability: List<Int?> = emptyList(),
    val precipitation: List<Double?> = emptyList(),
    val weather_code: List<Int?> = emptyList(),
    val wind_speed_10m: List<Double?> = emptyList(),
    val wind_gusts_10m: List<Double?> = emptyList()
)

@Serializable
private data class OpenMeteoResponse(
    val hourly: OpenMeteoHourly = OpenMeteoHourly()
)

/**
 * Fetches keyless route weather forecasts along long-distance CAR routes (>= 100 km)
 * using Open-Meteo's batch multi-coordinate API (DWD ICON-D2 / ICON-EU in Germany/Europe).
 * Strictly respects the global offline mode lock.
 */
class RouteWeatherRepository {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    private val okHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS)
        .callTimeout(9, TimeUnit.SECONDS)
        .build()

    suspend fun fetchRouteWeather(
        route: RouteResult,
        departureTimeMillis: Long = System.currentTimeMillis()
    ): Result<RouteWeatherForecast> = withContext(Dispatchers.IO) {
        runCatching {
            if (UserSettingsRepository.isOfflineModeEnabled) {
                throw IOException("Offline-Modus aktiv")
            }
            val samples = RouteWeatherSampler.sampleRoutePoints(route)
            if (samples.isEmpty()) {
                throw IllegalArgumentException("Route unter 100 km oder keine Geometrie")
            }

            val lats = samples.joinToString(",") { String.format(Locale.US, "%.4f", it.latitude) }
            val lons = samples.joinToString(",") { String.format(Locale.US, "%.4f", it.longitude) }
            val url = "https://api.open-meteo.com/v1/forecast" +
                "?latitude=$lats&longitude=$lons" +
                "&hourly=temperature_2m,precipitation_probability,precipitation,weather_code,wind_speed_10m,wind_gusts_10m" +
                "&forecast_days=5&timezone=UTC&timeformat=unixtime"

            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "Nagivator/1.0 (Android App; com.verhuelsdonk.navigator)")
                .build()

            val body = okHttpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("Open-Meteo HTTP ${resp.code()}")
                resp.body()?.string() ?: throw IOException("Leere Open-Meteo Antwort")
            }

            val parsedElement = json.parseToJsonElement(body)
            val responses: List<OpenMeteoResponse> = if (parsedElement is JsonArray) {
                parsedElement.map { json.decodeFromJsonElement<OpenMeteoResponse>(it) }
            } else {
                listOf(json.decodeFromJsonElement<OpenMeteoResponse>(parsedElement))
            }

            val weatherPoints = samples.mapIndexedNotNull { idx, sample ->
                val hourly = responses.getOrNull(idx)?.hourly ?: return@mapIndexedNotNull null
                if (hourly.time.isEmpty()) return@mapIndexedNotNull null

                val etaMillis = departureTimeMillis + (sample.etaOffsetSeconds * 1000.0).toLong()
                val etaEpochSec = etaMillis / 1000L
                val hourIdx = findClosestHourIndex(hourly.time, etaEpochSec)

                val temp = hourly.temperature_2m.getOrNull(hourIdx) ?: return@mapIndexedNotNull null
                val precipProb = hourly.precipitation_probability.getOrNull(hourIdx) ?: 0
                val precipMm = hourly.precipitation.getOrNull(hourIdx) ?: 0.0
                val wmo = hourly.weather_code.getOrNull(hourIdx) ?: 0
                val wind = hourly.wind_speed_10m.getOrNull(hourIdx) ?: 0.0
                val gusts = hourly.wind_gusts_10m.getOrNull(hourIdx) ?: wind

                val (emoji, condLabel) = mapWmoCode(wmo)
                val (hazardLevel, hazardLabel) = evaluateHazard(
                    wmoCode = wmo,
                    temperatureC = temp,
                    precipitationMm = precipMm,
                    windGustsKmh = gusts
                )

                RouteWeatherPoint(
                    kmFromStart = sample.kmFromStart,
                    etaMillis = etaMillis,
                    label = sample.label,
                    temperatureC = temp,
                    precipitationProbabilityPct = precipProb.coerceIn(0, 100),
                    precipitationMm = precipMm.coerceAtLeast(0.0),
                    windSpeedKmh = wind.coerceAtLeast(0.0),
                    windGustsKmh = gusts.coerceAtLeast(0.0),
                    wmoCode = wmo,
                    conditionLabel = condLabel,
                    iconEmoji = emoji,
                    hazardLevel = hazardLevel,
                    hazardLabel = hazardLabel
                )
            }

            if (weatherPoints.isEmpty()) {
                throw IOException("Keine Wetterdaten für die Route verfügbar")
            }

            val highestHazard = weatherPoints.maxOfOrNull { it.hazardLevel } ?: WeatherHazardLevel.NONE
            val firstHazardPoint = weatherPoints.firstOrNull { it.hazardLevel == highestHazard && it.hazardLabel != null }
            val hazardSummary = if (highestHazard != WeatherHazardLevel.NONE && firstHazardPoint != null) {
                val where = if (firstHazardPoint.label == "Start") "am Start"
                else if (firstHazardPoint.label == "Ziel") "am Ziel"
                else "ab ${firstHazardPoint.label}"
                "${firstHazardPoint.hazardLabel} $where"
            } else {
                null
            }

            Log.i(TAG, "Fetched route weather: ${weatherPoints.size} points, hazard=$highestHazard ($hazardSummary)")
            RouteWeatherForecast(
                points = weatherPoints,
                highestHazard = highestHazard,
                hazardSummary = hazardSummary
            )
        }
    }

    companion object {
        private const val TAG = "RouteWeatherRepo"

        fun findClosestHourIndex(epochTimesSec: List<Long>, targetEpochSec: Long): Int {
            if (epochTimesSec.isEmpty()) return 0
            var bestIdx = 0
            var bestDiff = Long.MAX_VALUE
            for (i in epochTimesSec.indices) {
                val diff = abs(epochTimesSec[i] - targetEpochSec)
                if (diff < bestDiff) {
                    bestDiff = diff
                    bestIdx = i
                }
            }
            return bestIdx
        }

        fun mapWmoCode(wmoCode: Int): Pair<String, String> = when (wmoCode) {
            0 -> "☀️" to "Klar"
            1 -> "🌤️" to "Meist klar"
            2 -> "⛅" to "Teilw. bewölkt"
            3 -> "☁️" to "Bewölkt"
            45, 48 -> "🌫️" to "Nebel"
            51, 53, 55 -> "🌦️" to "Nieselregen"
            56, 57 -> "🌨️" to "Gefr. Niesel"
            61, 63 -> "🌧️" to "Regen"
            65 -> "🌧️" to "Starkregen"
            66, 67 -> "🌨️" to "Gefr. Regen"
            71, 73, 75, 77 -> "❄️" to "Schnee"
            80, 81 -> "🌦️" to "Schauer"
            82 -> "⛈️" to "Starke Schauer"
            85, 86 -> "❄️" to "Schneeschauer"
            95, 96, 99 -> "⛈️" to "Gewitter"
            else -> "⛅" to "Wechselhaft"
        }

        fun evaluateHazard(
            wmoCode: Int,
            temperatureC: Double,
            precipitationMm: Double,
            windGustsKmh: Double
        ): Pair<WeatherHazardLevel, String?> {
            val hasPrecip = precipitationMm >= 0.2 || wmoCode in 51..86 || wmoCode in 95..99
            return when {
                wmoCode in listOf(56, 57, 66, 67) ->
                    WeatherHazardLevel.WARNING to "Glatteisgefahr"
                temperatureC <= 1.0 && hasPrecip ->
                    WeatherHazardLevel.WARNING to "Glättegefahr (${temperatureC.roundToInt()} °C)"
                wmoCode in 95..99 ->
                    WeatherHazardLevel.WARNING to "Gewitter"
                wmoCode in listOf(65, 82) || precipitationMm >= 4.0 ->
                    WeatherHazardLevel.WARNING to "Starkregen"
                windGustsKmh >= 65.0 ->
                    WeatherHazardLevel.WARNING to "Sturmböen (${windGustsKmh.roundToInt()} km/h)"
                wmoCode in listOf(45, 48) ->
                    WeatherHazardLevel.ADVISORY to "Nebel"
                wmoCode in listOf(71, 73, 75, 77, 85, 86) ->
                    WeatherHazardLevel.ADVISORY to "Schneefall"
                temperatureC <= 0.0 ->
                    WeatherHazardLevel.ADVISORY to "Frost (${temperatureC.roundToInt()} °C)"
                windGustsKmh >= 50.0 ->
                    WeatherHazardLevel.ADVISORY to "Starke Böen (${windGustsKmh.roundToInt()} km/h)"
                else ->
                    WeatherHazardLevel.NONE to null
            }
        }
    }
}
