package com.example.nagivator.car

import com.example.nagivator.car.screens.CarSearchHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarSearchHelperTest {

    @Test
    fun `sanitizeQuery strips trailing punctuation and German voice prefixes`() {
        assertEquals("Kalkar", CarSearchHelper.sanitizeQuery("Kalkar"))
        assertEquals("Kalkar", CarSearchHelper.sanitizeQuery("Kalkar."))
        assertEquals("Kalkar", CarSearchHelper.sanitizeQuery("  Kalkar!  "))
        assertEquals("Kalkar", CarSearchHelper.sanitizeQuery("Navigiere nach Kalkar."))
        assertEquals("Bergisch Gladbach", CarSearchHelper.sanitizeQuery("Fahre nach Bergisch Gladbach"))
        assertEquals("Bocholt", CarSearchHelper.sanitizeQuery("Nach Bocholt"))
        assertEquals("", CarSearchHelper.sanitizeQuery("   ...  "))
    }

    @Test
    fun `extractQueryFromGeoUri parses standard Android Auto geo intents`() {
        assertEquals("Kalkar", CarSearchHelper.extractQueryFromGeoUri("geo:0,0?q=Kalkar"))
        assertEquals(
            "Bergisch Gladbach",
            CarSearchHelper.extractQueryFromGeoUri("geo:0,0?q=Bergisch+Gladbach")
        )
        assertEquals(
            "Kalkar Markt",
            CarSearchHelper.extractQueryFromGeoUri("geo:51.7388,6.2927?q=51.7388,6.2927(Kalkar+Markt)")
        )
        assertEquals(
            "Kalkar",
            CarSearchHelper.extractQueryFromGeoUri("geo:51.7388,6.2927(Kalkar)")
        )
        assertNull(CarSearchHelper.extractQueryFromGeoUri("https://example.com"))
        assertNull(CarSearchHelper.extractQueryFromGeoUri(null))
    }
}
