package com.example.nagivator.data.repository

import com.example.nagivator.data.local.entity.LearnedRouteEntity
import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LearnedRouteMatchingTest {

    @Test
    fun `isSameOriginDest matches start within 1200m radius when starting after departure`() {
        val entity = LearnedRouteEntity(
            id = 1L,
            startName = "Kalkar",
            startLatitude = 51.7388,
            startLongitude = 6.2927,
            destinationName = "Uedem",
            destinationLatitude = 51.6660,
            destinationLongitude = 6.2770,
            travelMode = TravelMode.CAR.name,
            anchorLatitude = 51.7000,
            anchorLongitude = 6.3100,
            confirmationCount = 3,
            lastUsedMs = 1_000L
        )

        // ~850m south of original start (e.g. started navigation while already driving)
        val shiftedOrigin = LocationPoint(51.7312, 6.2927, "Aktueller Standort")
        val sameDest = LocationPoint(51.6665, 6.2772, "Uedem")
        // ~2.5km away -> must NOT match
        val farOrigin = LocationPoint(51.7160, 6.2927, "Appeldorn")

        assertTrue(LearnedRouteRepository.isSameOriginDest(entity, shiftedOrigin, sameDest))
        assertFalse(LearnedRouteRepository.isSameOriginDest(entity, farOrigin, sameDest))
    }

    @Test
    fun `isPlaceholderName detects generic GPS placeholder labels`() {
        assertTrue(LearnedRouteRepository.isPlaceholderName("Aktueller Standort"))
        assertTrue(LearnedRouteRepository.isPlaceholderName("Mein Standort"))
        assertTrue(LearnedRouteRepository.isPlaceholderName("Start"))
        assertTrue(LearnedRouteRepository.isPlaceholderName("   "))
        assertFalse(LearnedRouteRepository.isPlaceholderName("Kalkar"))
        assertFalse(LearnedRouteRepository.isPlaceholderName("Zuhause"))
    }

    @Test
    fun `selectStaleCandidateIds prunes old single-shot entries but keeps active routes`() {
        val now = 100L * 24 * 60 * 60 * 1000 // day 100
        val oldTime = now - (35L * 24 * 60 * 60 * 1000) // 35 days old
        val freshTime = now - (2L * 24 * 60 * 60 * 1000) // 2 days old

        val entries = listOf(
            LearnedRouteEntity(1L, "A", 51.0, 6.0, "B", 51.1, 6.1, TravelMode.CAR.name, 51.05, 6.05, null, null, 3, oldTime),
            LearnedRouteEntity(2L, "A", 51.0, 6.0, "C", 51.2, 6.2, TravelMode.CAR.name, 51.1, 6.1, null, null, 1, oldTime),
            LearnedRouteEntity(3L, "A", 51.0, 6.0, "D", 51.3, 6.3, TravelMode.CAR.name, 51.15, 6.15, null, null, 1, freshTime)
        )

        val staleIds = LearnedRouteRepository.selectStaleCandidateIds(entries, now)
        assertEquals(listOf(2L), staleIds)
    }
}
