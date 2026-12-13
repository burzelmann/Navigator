package com.example.nagivator.data.repository

import com.example.nagivator.domain.PredictedDestination
import com.example.nagivator.domain.RoutePredictionUseCase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class CalendarDestinationHelperTest {

    private val berlinTz = TimeZone.getTimeZone("Europe/Berlin")

    private fun millisAt(year: Int, monthZeroBased: Int, day: Int, hour: Int, minute: Int): Long {
        return Calendar.getInstance(berlinTz).apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, monthZeroBased)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    @Test
    fun `computeTimeWindow spans from now to end of next day`() {
        val now = millisAt(2026, Calendar.DECEMBER, 12, 16, 15)
        val (start, end) = CalendarDestinationHelper.computeTimeWindow(now, berlinTz)

        assertEquals(now, start)
        val endCal = Calendar.getInstance(berlinTz).apply { timeInMillis = end }
        assertEquals(2026, endCal.get(Calendar.YEAR))
        assertEquals(Calendar.DECEMBER, endCal.get(Calendar.MONTH))
        assertEquals(13, endCal.get(Calendar.DAY_OF_MONTH))
        assertEquals(23, endCal.get(Calendar.HOUR_OF_DAY))
        assertEquals(59, endCal.get(Calendar.MINUTE))
        assertEquals(59, endCal.get(Calendar.SECOND))
        assertEquals(999, endCal.get(Calendar.MILLISECOND))
    }

    @Test
    fun `isNavigableLocation accepts physical addresses and rejects online links or placeholders`() {
        assertTrue(CalendarDestinationHelper.isNavigableLocation("Marktstraße 12, 47546 Kalkar"))
        assertTrue(CalendarDestinationHelper.isNavigableLocation("Düsseldorf Hbf"))
        assertTrue(CalendarDestinationHelper.isNavigableLocation("Praxis Dr. Müller, Kleve"))

        assertFalse(CalendarDestinationHelper.isNavigableLocation(null))
        assertFalse(CalendarDestinationHelper.isNavigableLocation(""))
        assertFalse(CalendarDestinationHelper.isNavigableLocation("  "))
        assertFalse(CalendarDestinationHelper.isNavigableLocation("https://teams.microsoft.com/l/meetup-join/123"))
        assertFalse(CalendarDestinationHelper.isNavigableLocation("https://zoom.us/j/987654321"))
        assertFalse(CalendarDestinationHelper.isNavigableLocation("meet.google.com/abc-defg-hij"))
        assertFalse(CalendarDestinationHelper.isNavigableLocation("Online"))
        assertFalse(CalendarDestinationHelper.isNavigableLocation("Homeoffice"))
        assertFalse(CalendarDestinationHelper.isNavigableLocation("+49 2824 123456"))
    }

    @Test
    fun `formatEventDisplayTitle and formatEventReason show title as headline and time plus calendar address below`() {
        val now = millisAt(2026, Calendar.DECEMBER, 12, 16, 15)
        val todayEvening = millisAt(2026, Calendar.DECEMBER, 12, 18, 30)
        val tomorrowMorning = millisAt(2026, Calendar.DECEMBER, 13, 9, 15)

        assertEquals(
            "Zahnarzt",
            CalendarDestinationHelper.formatEventDisplayTitle("Zahnarzt", "Marktstraße 12\n47546 Kalkar")
        )
        assertEquals(
            "Marktstraße 12, 47546 Kalkar",
            CalendarDestinationHelper.formatEventDisplayTitle("", "Marktstraße 12\n47546 Kalkar")
        )

        assertEquals(
            "Heute 18:30 • Marktstraße 12, 47546 Kalkar",
            CalendarDestinationHelper.formatEventReason("Zahnarzt", "Marktstraße 12\n47546 Kalkar", todayEvening, now, false, berlinTz)
        )
        assertEquals(
            "Morgen 09:15 • Stadionweg 5, Kleve",
            CalendarDestinationHelper.formatEventReason("Fußball", "Stadionweg 5, Kleve", tomorrowMorning, now, false, berlinTz)
        )
        assertEquals(
            "Morgen (ganztägig) • Xanten",
            CalendarDestinationHelper.formatEventReason("Ausflug", "Xanten", tomorrowMorning, now, true, berlinTz)
        )
        assertEquals(
            "Termin: Heute 18:30",
            CalendarDestinationHelper.formatEventReason("", "Marktstraße 12, Kalkar", todayEvening, now, false, berlinTz)
        )
    }

    @Test
    fun `scoreForEvent ranks sooner events higher than later events`() {
        val now = millisAt(2026, Calendar.DECEMBER, 12, 10, 0)
        val inOneHour = millisAt(2026, Calendar.DECEMBER, 12, 11, 0)
        val tonight = millisAt(2026, Calendar.DECEMBER, 12, 20, 0)
        val tomorrow = millisAt(2026, Calendar.DECEMBER, 13, 10, 0)

        val s1 = CalendarDestinationHelper.scoreForEvent(inOneHour, now, berlinTz)
        val s2 = CalendarDestinationHelper.scoreForEvent(tonight, now, berlinTz)
        val s3 = CalendarDestinationHelper.scoreForEvent(tomorrow, now, berlinTz)

        assertTrue(s1 > s2)
        assertTrue(s2 > s3)
    }

    @Test
    fun `mergeWithCalendar prioritizes calendar events and deduplicates nearby history destinations`() {
        val calDest = PredictedDestination(
            name = "Büro Kleve",
            latitude = 51.7890,
            longitude = 6.1350,
            score = 110.0,
            reason = "Heute 17:00 • Meeting",
            tripCount = 0,
            isCalendarEvent = true
        )
        val duplicateHistory = PredictedDestination(
            name = "Büro Kleve (alt)",
            latitude = 51.7891, // ~11 m away -> duplicate
            longitude = 6.1350,
            score = 12.0,
            reason = "Übliche Strecke um diese Uhrzeit",
            tripCount = 5
        )
        val otherHistory = PredictedDestination(
            name = "Supermarkt Kalkar",
            latitude = 51.7390,
            longitude = 6.2920,
            score = 8.0,
            reason = "Häufiges Ziel (4×)",
            tripCount = 4
        )

        val merged = RoutePredictionUseCase.mergeWithCalendar(
            historyPredictions = listOf(duplicateHistory, otherHistory),
            calendarPredictions = listOf(calDest),
            maxResults = 3
        )

        assertEquals(2, merged.size)
        assertEquals("Büro Kleve", merged[0].name)
        assertTrue(merged[0].isCalendarEvent)
        assertEquals("Supermarkt Kalkar", merged[1].name)
        assertFalse(merged[1].isCalendarEvent)
    }
}
