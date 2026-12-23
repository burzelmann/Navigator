package com.example.nagivator.domain.model

enum class PoiSearchCategory(
    val label: String,
    val shortLabel: String,
    val iconName: String,
    val overpassFilter: String,
    val nominatimQuery: String,
    val nearbyVisible: Boolean
) {
    PARKING("Parken", "Parken", "parking", "[\"amenity\"=\"parking\"]", "parking", true),
    FUEL("Tanken", "Tanken", "gas", "[\"amenity\"=\"fuel\"]", "fuel", true),
    FOOD("Essen & Café", "Essen", "food", "[\"amenity\"~\"^(restaurant|fast_food|cafe|bakery)$\"]", "restaurant", true),
    SUPERMARKET("Supermarkt", "Supermarkt", "shopping", "[\"shop\"~\"^(supermarket|convenience)$\"]", "supermarket", true),
    PHARMACY("Apotheke", "Apotheke", "pharmacy", "[\"amenity\"=\"pharmacy\"]", "pharmacy", true),
    CHARGING("E-Ladesäulen", "E-Laden", "ev", "[\"amenity\"=\"charging_station\"]", "charging_station", true),
    REST_AREA("Raststätte & WC", "Raststätte", "rest", "[\"highway\"~\"^(services|rest_area)$\"]", "rest_area", false)
}

data class CorridorPoiResult(
    val id: String,
    val name: String,
    val subtitle: String,
    val category: PoiSearchCategory?,
    val latitude: Double,
    val longitude: Double,
    val distanceMeters: Double,
    val estimatedDetourKm: Double? = null,
    val estimatedDetourMinutes: Int? = null,
    val priceEur: Double? = null,
    val isOpen: Boolean? = null,
    val openingHours: String? = null,
    val richDetails: PoiRichDetails? = null
)

data class PoiRichDetails(
    val openingHours: String? = null,
    val phone: String? = null,
    val website: String? = null,
    val cuisine: String? = null,
    val wheelchair: String? = null,
    val fee: String? = null,
    val brand: String? = null,
    val capacity: String? = null
) {
    fun hasAnyInfo(): Boolean {
        return !openingHours.isNullOrBlank() ||
            !phone.isNullOrBlank() ||
            !website.isNullOrBlank() ||
            !cuisine.isNullOrBlank() ||
            !wheelchair.isNullOrBlank() ||
            !fee.isNullOrBlank() ||
            !brand.isNullOrBlank() ||
            !capacity.isNullOrBlank()
    }

    fun badges(): List<String> = buildList {
        when (wheelchair?.lowercase()?.trim()) {
            "yes", "designated" -> add("Barrierefrei")
            "limited" -> add("Eingeschränkt barrierefrei")
        }
        when (fee?.lowercase()?.trim()) {
            "no" -> add("Kostenlos")
            "yes" -> add("Gebührenpflichtig")
        }
        cuisine?.takeIf { it.isNotBlank() }?.let { raw ->
            val clean = raw.split(";").firstOrNull()?.replace('_', ' ')?.trim().orEmpty()
            if (clean.isNotBlank()) {
                add("Küche: ${clean.replaceFirstChar { it.uppercaseChar() }}")
            }
        }
        capacity?.takeIf { it.isNotBlank() }?.let { cap ->
            add("Plätze: $cap")
        }
    }
}
