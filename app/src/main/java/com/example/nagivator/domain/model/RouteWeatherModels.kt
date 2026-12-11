package com.example.nagivator.domain.model

enum class WeatherHazardLevel {
    NONE,
    ADVISORY,
    WARNING
}

data class RouteWeatherSamplePoint(
    val kmFromStart: Double,
    val etaOffsetSeconds: Double,
    val latitude: Double,
    val longitude: Double,
    val label: String
)

data class RouteWeatherPoint(
    val kmFromStart: Double,
    val etaMillis: Long,
    val label: String,
    val temperatureC: Double,
    val precipitationProbabilityPct: Int,
    val precipitationMm: Double,
    val windSpeedKmh: Double,
    val windGustsKmh: Double,
    val wmoCode: Int,
    val conditionLabel: String,
    val iconEmoji: String,
    val hazardLevel: WeatherHazardLevel,
    val hazardLabel: String? = null
)

data class RouteWeatherForecast(
    val points: List<RouteWeatherPoint>,
    val highestHazard: WeatherHazardLevel,
    val hazardSummary: String? = null
)
