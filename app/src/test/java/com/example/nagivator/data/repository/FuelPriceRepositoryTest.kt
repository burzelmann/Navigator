package com.example.nagivator.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class FuelPriceRepositoryTest {

    @Test
    fun `formatGermanFuelPrice renders comma and superscript tenth cent`() {
        assertEquals("1,68⁹ €", FuelPriceRepository.formatGermanFuelPrice(1.689))
        assertEquals("1,70⁰ €", FuelPriceRepository.formatGermanFuelPrice(1.700))
        assertEquals("1,54⁴ €", FuelPriceRepository.formatGermanFuelPrice(1.544))
        assertEquals("– €", FuelPriceRepository.formatGermanFuelPrice(null))
    }

    @Test
    fun `parseStationsJson filters closed stations and sorts open stations cheapest first`() {
        val sampleJson = """
            {
              "ok": true,
              "stations": [
                {
                  "id": "1",
                  "name": "Aral Station",
                  "brand": "ARAL",
                  "street": "Gocher Str.",
                  "houseNumber": "10",
                  "postCode": 47546,
                  "place": "Kalkar",
                  "lat": 51.738,
                  "lng": 6.292,
                  "dist": 1.2,
                  "price": 1.759,
                  "isOpen": true
                },
                {
                  "id": "2",
                  "name": "Closed Cheap",
                  "brand": "bft",
                  "street": "Hauptstr.",
                  "houseNumber": "5",
                  "postCode": 47546,
                  "place": "Kalkar",
                  "lat": 51.739,
                  "lng": 6.291,
                  "dist": 0.8,
                  "price": 1.629,
                  "isOpen": false
                },
                {
                  "id": "3",
                  "name": "JET Tankstelle",
                  "brand": "JET",
                  "street": "Kleve Str.",
                  "houseNumber": "22",
                  "postCode": 47533,
                  "place": "Kleve",
                  "lat": 51.789,
                  "lng": 6.135,
                  "dist": 4.5,
                  "price": 1.689,
                  "isOpen": true
                }
              ]
            }
        """.trimIndent()

        val stations = FuelPriceRepository.parseStationsJson(sampleJson, FuelType.E10)
        assertEquals(2, stations.size)
        assertEquals("JET", stations[0].displayTitle)
        assertEquals(1.689, stations[0].priceEur ?: 0.0, 0.0001)
        assertEquals("ARAL", stations[1].displayTitle)
        assertEquals("Gocher Str. 10, Kalkar", stations[1].formattedAddress)
    }

    @Test
    fun `cacheKey buckets nearby coordinates and separates fuel types`() {
        val k1 = FuelPriceRepository.cacheKey(51.7381, 6.2921, 10, FuelType.E10)
        val k2 = FuelPriceRepository.cacheKey(51.7385, 6.2924, 10, FuelType.E10)
        val k3 = FuelPriceRepository.cacheKey(51.7381, 6.2921, 10, FuelType.E5)
        assertEquals(k1, k2)
        assertNotEquals(k1, k3)
    }

    @Test
    fun `filterStationsAlongRoute keeps stations within corridor and excludes far off-route stations`() {
        val route = listOf(
            com.example.nagivator.domain.model.LocationPoint(51.74, 6.29),
            com.example.nagivator.domain.model.LocationPoint(51.50, 6.29)
        )
        val onRoute = FuelStation("1", "OnRoute", "SB", "Str", "1", "47546", "Kalkar", 51.62, 6.295, 5.0, 1.729, true, FuelType.E10)
        val farOff = FuelStation("2", "FarOff", "JET", "Str", "2", "47533", "Kleve", 51.62, 6.10, 6.0, 1.659, true, FuelType.E10)

        val result = FuelPriceRepository.filterStationsAlongRoute(listOf(farOff, onRoute), route, maxDetourKm = 3.5)
        assertEquals(1, result.size)
        assertEquals("SB", result.first().displayTitle)
    }
}
