package com.example.nagivator.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalLinkParserTest {

    @Test
    fun `parses geo uri with direct coordinates and label`() {
        val res = ExternalLinkParser.parseUrlOrText("geo:51.7389,6.2922?q=Kalkar")
        assertTrue(res is ParsedNavigationLink.Coordinates)
        val c = res as ParsedNavigationLink.Coordinates
        assertEquals(51.7389, c.latitude, 1e-4)
        assertEquals(6.2922, c.longitude, 1e-4)
        assertEquals("Kalkar", c.label)
    }

    @Test
    fun `parses geo uri with 0,0 and coordinates in q parameter`() {
        val res = ExternalLinkParser.parseUrlOrText("geo:0,0?q=51.7389,6.2922(Marktplatz)")
        assertTrue(res is ParsedNavigationLink.Coordinates)
        val c = res as ParsedNavigationLink.Coordinates
        assertEquals(51.7389, c.latitude, 1e-4)
        assertEquals(6.2922, c.longitude, 1e-4)
        assertEquals("Marktplatz", c.label)
    }

    @Test
    fun `prioritizes exact 3d-4d pin coordinates over viewport @ coordinates`() {
        val url = "https://www.google.com/maps/place/Burg+Moyland/@51.7540,6.2370,15z/data=!3m1!4b1!4m6!3m5!1s0x0!8m2!3d51.7548!4d6.2367"
        val res = ExternalLinkParser.parseUrlOrText(url)
        assertTrue(res is ParsedNavigationLink.Coordinates)
        val c = res as ParsedNavigationLink.Coordinates
        assertEquals(51.7548, c.latitude, 1e-4)
        assertEquals(6.2367, c.longitude, 1e-4)
        assertEquals("Burg Moyland", c.label)
    }

    @Test
    fun `parses Google Maps address search query`() {
        val url = "https://maps.google.com/?q=Berk%27sche+Stra%C3%9Fe+9,+Bedburg-Hau"
        val res = ExternalLinkParser.parseUrlOrText(url)
        assertTrue(res is ParsedNavigationLink.SearchQuery)
        assertEquals("Berk'sche Straße 9, Bedburg-Hau", (res as ParsedNavigationLink.SearchQuery).query)
    }

    @Test
    fun `detects WhatsApp shared shortlink requiring redirect resolution and extracts label`() {
        val shared = "Treffpunkt:\nhttps://maps.app.goo.gl/xyz123"
        val url = ExternalLinkParser.extractFirstUrl(shared)
        assertEquals("https://maps.app.goo.gl/xyz123", url)
        assertTrue(ExternalLinkParser.needsRedirectResolution(url!!))
        assertEquals("Treffpunkt", ExternalLinkParser.extractLeadingLabel(shared))
        assertFalse(ExternalLinkParser.needsRedirectResolution("https://www.google.com/maps/place/Kalkar/@51.73,6.29,14z"))
    }
}
