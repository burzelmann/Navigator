package com.example.nagivator.data.repository

import com.example.nagivator.ui.map.stripDuplicateOpeningHours
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PoiDetailsParserTest {

    @Test
    fun `parsePoiRichDetailsJson prefers name match, normalizes website and builds badges`() {
        val json = """
            {
              "elements": [
                {
                  "type": "node",
                  "id": 1,
                  "tags": {
                    "name": "Nachbarladen",
                    "opening_hours": "Mo-Fr 09:00-18:00"
                  }
                },
                {
                  "type": "way",
                  "id": 2,
                  "tags": {
                    "name": "Café am Markt",
                    "opening_hours": "Di-So 09:00-19:00",
                    "contact:phone": "+49 2824 12345",
                    "contact:website": "www.cafe-am-markt.de",
                    "cuisine": "cake;coffee_shop",
                    "wheelchair": "yes",
                    "fee": "no",
                    "capacity": "40"
                  }
                }
              ]
            }
        """.trimIndent()

        val details = PoiDetailsRepository.parsePoiRichDetailsJson(json, "Café am Markt")
        assertTrue(details != null)
        assertEquals("Di-So 09:00-19:00", details!!.openingHours)
        assertEquals("+49 2824 12345", details.phone)
        assertEquals("https://www.cafe-am-markt.de", details.website)
        val badges = details.badges()
        assertTrue("Barrierefrei" in badges)
        assertTrue("Kostenlos" in badges)
        assertTrue("Küche: Cake" in badges)
        assertTrue("Plätze: 40" in badges)
    }

    @Test
    fun `parsePoiRichDetailsJson returns null when no elements carry detail tags`() {
        val json = """
            {
              "elements": [
                { "type": "node", "id": 1, "tags": { "name": "Unbekannt" } }
              ]
            }
        """.trimIndent()
        assertNull(PoiDetailsRepository.parsePoiRichDetailsJson(json, "Unbekannt"))
    }

    @Test
    fun `parseNominatimDetailsJson parses extratags and ignores non-json html`() {
        assertNull(PoiDetailsRepository.parseNominatimDetailsJson("<html>502</html>", "ALDI Süd"))
        val json = """
            [
              {
                "name": "ALDI Süd",
                "extratags": {
                  "opening_hours": "Mo-Sa 08:00-20:00",
                  "wheelchair": "yes",
                  "contact:phone": "+49 800 1234",
                  "contact:website": "filialen.aldi-sued.de/kalkar"
                }
              }
            ]
        """.trimIndent()
        val details = PoiDetailsRepository.parseNominatimDetailsJson(json, "ALDI Süd")
        assertTrue(details != null)
        assertEquals("Mo-Sa 08:00-20:00", details!!.openingHours)
        assertEquals("https://filialen.aldi-sued.de/kalkar", details.website)
        assertTrue("Barrierefrei" in details.badges())
    }

    @Test
    fun `stripDuplicateOpeningHours removes redundant opening hours cleanly`() {
        assertEquals(
            "Xantener Straße 15, Kalkar",
            stripDuplicateOpeningHours("Xantener Straße 15, Kalkar • Mo-Sa 08:00-20:00", "Mo-Sa 08:00-20:00")
        )
        assertEquals(
            "Xantener Straße 15, Kalkar",
            stripDuplicateOpeningHours("Mo-Sa 08:00-20:00 • Xantener Straße 15, Kalkar", "Mo-Sa 08:00-20:00")
        )
        assertEquals(
            "",
            stripDuplicateOpeningHours("Mo-Sa 08:00-20:00", "Mo-Sa 08:00-20:00")
        )
        assertEquals(
            "Xantener Straße 15, Kalkar",
            stripDuplicateOpeningHours("Xantener Straße 15, Kalkar", null)
        )
        assertEquals(
            "Bahnhofstraße 44, Kalkar",
            stripDuplicateOpeningHours("Bahnhofstraße 44, Kalkar", "Mo-Sa 08:00-20:00")
        )
    }
}
