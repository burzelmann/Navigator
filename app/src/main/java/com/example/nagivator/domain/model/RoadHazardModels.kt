package com.example.nagivator.domain.model

enum class RoadHazardType(
    val label: String,
    val spokenWarning: String
) {
    LEVEL_CROSSING("Bahnübergang", "Achtung, Bahnübergang voraus"),
    ANIMAL_CROSSING("Wildwechsel", "Achtung, Wildwechsel"),
    SHARP_CURVE("Scharfe Kurve", "Achtung, scharfe Kurve voraus"),
    SCHOOL_ZONE("Schulzone", "Achtung, Schulzone"),
    FALLING_ROCKS("Steinschlag", "Achtung, Steinschlaggefahr"),
    SLIPPERY_ROAD("Glättegefahr", "Achtung, Rutschgefahr"),
    STEEP_GRADE("Steiles Gefälle", "Achtung, steiles Gefälle"),
    ACCIDENT_OR_OBSTACLE("Gefahrenstelle", "Achtung, Gefahrenstelle voraus")
}

data class RoadHazard(
    val id: String,
    val type: RoadHazardType,
    val label: String,
    val latitude: Double,
    val longitude: Double,
    val source: String = "OSM"
)

data class JamDetourProposal(
    val route: RouteResult,
    val timeSavedMinutes: Int,
    val reason: String
)
