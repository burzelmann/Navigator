package com.example.nagivator.data.repository

import com.example.nagivator.domain.model.LocationPoint
import com.example.nagivator.domain.model.TravelMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TouristGuideHelperTest {

    @Test
    fun `classifyRelativeSide handles left, right, ahead, behind and north wraparound`() {
        assertEquals(RelativeSide.AHEAD, TouristGuideHelper.classifyRelativeSide(0.0, 12.0))
        assertEquals(RelativeSide.AHEAD, TouristGuideHelper.classifyRelativeSide(350.0, 5.0))
        assertEquals(RelativeSide.LEFT, TouristGuideHelper.classifyRelativeSide(0.0, 290.0))
        assertEquals(RelativeSide.LEFT, TouristGuideHelper.classifyRelativeSide(10.0, 320.0))
        assertEquals(RelativeSide.RIGHT, TouristGuideHelper.classifyRelativeSide(0.0, 75.0))
        assertEquals(RelativeSide.RIGHT, TouristGuideHelper.classifyRelativeSide(340.0, 45.0))
        assertEquals(RelativeSide.BEHIND, TouristGuideHelper.classifyRelativeSide(0.0, 180.0))
        assertEquals(RelativeSide.BEHIND, TouristGuideHelper.classifyRelativeSide(90.0, 260.0))
        // Strict ±85° forward viewing cone rejects sights past the B-pillar
        assertEquals(RelativeSide.BEHIND, TouristGuideHelper.classifyRelativeSide(0.0, 95.0))
        assertEquals(RelativeSide.BEHIND, TouristGuideHelper.classifyRelativeSide(0.0, 140.0))
        assertEquals(RelativeSide.BEHIND, TouristGuideHelper.classifyRelativeSide(0.0, 265.0))
        assertEquals(RelativeSide.BEHIND, TouristGuideHelper.classifyRelativeSide(0.0, 220.0))
    }

    @Test
    fun `cleanWikipediaExtract strips pronunciation and footnotes and limits to 2 sentences`() {
        val raw = "Schloss Moyland [ˈmɔɪ̯lant] (anhörenⓘ/?) ist ein Wasserschloss im Ortsteil Till-Moyland der Gemeinde Bedburg-Hau. " +
            "Es gehört zu den bedeutendsten neugotischen Bauwerken in Nordrhein-Westfalen. " +
            "Seit 1997 beherbergt es ein großes Kunstmuseum. Noch ein vierter Satz."

        val cleaned = TouristGuideHelper.cleanWikipediaExtract(raw)

        assertFalse(cleaned.contains("["))
        assertFalse(cleaned.contains("anhören"))
        assertEquals(
            "Schloss Moyland ist ein Wasserschloss im Ortsteil Till-Moyland der Gemeinde Bedburg-Hau. " +
                "Es gehört zu den bedeutendsten neugotischen Bauwerken in Nordrhein-Westfalen.",
            cleaned
        )
    }

    @Test
    fun `buildSpokenAnnouncement formats German direction and rounded distance`() {
        val sight = RawWikiSight(
            pageId = 42L,
            title = "Schloss Moyland",
            latitude = 51.755,
            longitude = 6.236,
            description = "Wasserschloss am Niederrhein",
            extract = "Schloss Moyland ist ein Wasserschloss am Niederrhein. Es beherbergt ein bekanntes Museum.",
            articleLengthBytes = 15_000
        )

        val speech = TouristGuideHelper.buildSpokenAnnouncement(
            sight = sight,
            side = RelativeSide.RIGHT,
            distanceMeters = 3_200.0
        )

        assertTrue(speech.startsWith("Rechts von Ihnen in etwa 3 Kilometern liegt Schloss Moyland."))
        assertTrue(speech.contains("Wasserschloss am Niederrhein"))

        val nearSpeech = TouristGuideHelper.buildSpokenAnnouncement(
            sight = sight,
            side = RelativeSide.LEFT,
            distanceMeters = 1_100.0
        )
        assertTrue(nearSpeech.startsWith("Links von Ihnen in etwa einem Kilometer liegt Schloss Moyland."))

        val closeSpeech = TouristGuideHelper.buildSpokenAnnouncement(
            sight = sight,
            side = RelativeSide.RIGHT,
            distanceMeters = 520.0
        )
        assertTrue(closeSpeech.startsWith("Rechts von Ihnen in rund 500 Metern liegt Schloss Moyland."))
    }

    @Test
    fun `classifyVisibility separates prominent far, near, flat landmarks and rejects towns and substring traps`() {
        fun sight(title: String, desc: String) = RawWikiSight(
            pageId = 10L,
            title = title,
            latitude = 51.75,
            longitude = 6.23,
            description = desc,
            extract = "Ausführlicher Beschreibungstext mit mehr als sechzig Zeichen für den Test.",
            articleLengthBytes = 10_000
        )

        assertEquals(SightVisibilityClass.PROMINENT_FAR_LANDMARK, TouristGuideHelper.classifyVisibility(sight("Rheinturm", "Fernsehturm in Düsseldorf")))
        assertEquals(SightVisibilityClass.PROMINENT_FAR_LANDMARK, TouristGuideHelper.classifyVisibility(sight("Rheinbrücke Emmerich", "Hängebrücke")))
        assertEquals(SightVisibilityClass.PROMINENT_FAR_LANDMARK, TouristGuideHelper.classifyVisibility(sight("Festung Ehrenbreitstein", "Zitadelle oberhalb von Koblenz")))
        assertEquals(SightVisibilityClass.PROMINENT_FAR_LANDMARK, TouristGuideHelper.classifyVisibility(sight("Kölner Dom", "Gotische Kathedrale")))
        assertEquals(SightVisibilityClass.PROMINENT_FAR_LANDMARK, TouristGuideHelper.classifyVisibility(sight("Drachenfels", "Berg im Siebengebirge")))

        assertEquals(SightVisibilityClass.NEAR_LANDMARK, TouristGuideHelper.classifyVisibility(sight("Schloss Moyland", "Wasserschloss in der Gemeinde Bedburg-Hau")))
        assertEquals(SightVisibilityClass.NEAR_LANDMARK, TouristGuideHelper.classifyVisibility(sight("St. Nicolai", "Gotische Kirche in Kalkar")))
        assertEquals(SightVisibilityClass.NEAR_LANDMARK, TouristGuideHelper.classifyVisibility(sight("Kalkarer Mühle", "Windmühle am Stadtrand")))

        assertEquals(SightVisibilityClass.NEAR_FLAT_LANDSCAPE, TouristGuideHelper.classifyVisibility(sight("Wisseler See", "Badesee am Niederrhein")))
        assertEquals(SightVisibilityClass.NEAR_FLAT_LANDSCAPE, TouristGuideHelper.classifyVisibility(sight("Xantener Kurpark", "Stadtpark")))

        // Place-name substring traps & generic heritage/park tags must be rejected
        assertEquals(SightVisibilityClass.NOT_VISIBLE, TouristGuideHelper.classifyVisibility(sight("Rheinberg", "Stadt im Kreis Wesel")))
        assertEquals(SightVisibilityClass.NOT_VISIBLE, TouristGuideHelper.classifyVisibility(sight("Bedburg-Hau", "Gemeinde im Kreis Kleve")))
        assertEquals(SightVisibilityClass.NOT_VISIBLE, TouristGuideHelper.classifyVisibility(sight("Duisburg", "Großstadt in Nordrhein-Westfalen")))
        assertEquals(SightVisibilityClass.NOT_VISIBLE, TouristGuideHelper.classifyVisibility(sight("Saarbrücken", "")))
        assertEquals(SightVisibilityClass.NOT_VISIBLE, TouristGuideHelper.classifyVisibility(sight("Gewerbepark Nord", "Gewerbegebiet")))
        assertEquals(SightVisibilityClass.NOT_VISIBLE, TouristGuideHelper.classifyVisibility(sight("Altes Fachwerkhaus", "Baudenkmal in der Altstadtstraße")))
        assertEquals(SightVisibilityClass.NOT_VISIBLE, TouristGuideHelper.classifyVisibility(sight("Dechenhöhle", "Tropfsteinhöhle in Iserlohn")))
        assertEquals(SightVisibilityClass.NOT_VISIBLE, TouristGuideHelper.classifyVisibility(sight("Stadtarchiv", "Archiv der Stadt")))
        assertEquals(SightVisibilityClass.NOT_VISIBLE, TouristGuideHelper.classifyVisibility(sight("Heimatmuseum", "Museum in der Innenstadt")))
        assertEquals(SightVisibilityClass.NOT_VISIBLE, TouristGuideHelper.classifyVisibility(sight("Gedenktafel Altmarkt", "Gedenktafel")))
        assertEquals(SightVisibilityClass.NOT_VISIBLE, TouristGuideHelper.classifyVisibility(sight("Musterdorf", "Stadtteil")))
    }

    @Test
    fun `evaluateLineOfSight checks terrain obstruction, forest cover, hilltop advantage and flat berm`() {
        // Flat plain + prominent tower (40 m) at 2.6 km -> clearly visible
        val flatTower = TouristGuideHelper.evaluateLineOfSight(
            elevationsMeters = listOf(20.0, 20.0, 21.0, 20.0, 19.0, 20.0, 20.0),
            totalDistanceMeters = 2_600.0,
            targetHeightMeters = SightVisibilityClass.PROMINENT_FAR_LANDMARK.estimatedHeightMeters
        )
        assertTrue(flatTower.isVisible)

        // Flat plain + near windmill (16 m) at 900 m -> clearly visible
        val flatMill = TouristGuideHelper.evaluateLineOfSight(
            elevationsMeters = listOf(20.0, 20.0, 20.0, 21.0, 20.0, 20.0, 20.0),
            totalDistanceMeters = 900.0,
            targetHeightMeters = SightVisibilityClass.NEAR_LANDMARK.estimatedHeightMeters
        )
        assertTrue(flatMill.isVisible)

        // Flat plain + 40 m tower behind a 22 m forest belt -> blocked
        val towerBehindForest = TouristGuideHelper.evaluateLineOfSight(
            elevationsMeters = listOf(20.0, 20.0, 20.0, 20.0, 20.0, 20.0, 20.0),
            totalDistanceMeters = 2_000.0,
            targetHeightMeters = SightVisibilityClass.PROMINENT_FAR_LANDMARK.estimatedHeightMeters,
            intermediateCoverObstacleMeters = 22.0
        )
        assertFalse(towerBehindForest.isVisible)

        // Hilltop castle/mountain (+100 m) rising cleanly above a 22 m forest belt -> visible
        val hilltopAboveForest = TouristGuideHelper.evaluateLineOfSight(
            elevationsMeters = listOf(20.0, 25.0, 35.0, 50.0, 75.0, 95.0, 120.0),
            totalDistanceMeters = 2_200.0,
            targetHeightMeters = SightVisibilityClass.PROMINENT_FAR_LANDMARK.estimatedHeightMeters,
            intermediateCoverObstacleMeters = 22.0
        )
        assertTrue(hilltopAboveForest.isVisible)

        // Intervening ridge (90 m) blocking a landmark in a valley (20 m)
        val blockedCastle = TouristGuideHelper.evaluateLineOfSight(
            elevationsMeters = listOf(20.0, 35.0, 80.0, 90.0, 75.0, 30.0, 20.0),
            totalDistanceMeters = 2_500.0,
            targetHeightMeters = SightVisibilityClass.PROMINENT_FAR_LANDMARK.estimatedHeightMeters
        )
        assertFalse(blockedCastle.isVisible)

        // Hilltop landmark (110 m) above valley (25 m) -> visible with positive advantage
        val hilltopCastle = TouristGuideHelper.evaluateLineOfSight(
            elevationsMeters = listOf(25.0, 30.0, 38.0, 48.0, 62.0, 85.0, 110.0),
            totalDistanceMeters = 2_500.0,
            targetHeightMeters = SightVisibilityClass.PROMINENT_FAR_LANDMARK.estimatedHeightMeters
        )
        assertTrue(hilltopCastle.isVisible)
        assertTrue(hilltopCastle.targetElevationAdvantageMeters > 80.0)

        // Flat lake (3 m) behind a 12 m berm -> blocked
        val blockedLake = TouristGuideHelper.evaluateLineOfSight(
            elevationsMeters = listOf(20.0, 22.0, 32.0, 32.0, 26.0, 21.0, 20.0),
            totalDistanceMeters = 900.0,
            targetHeightMeters = SightVisibilityClass.NEAR_FLAT_LANDSCAPE.estimatedHeightMeters
        )
        assertFalse(blockedLake.isVisible)
    }

    @Test
    fun `parseObserverEnvironmentJson and sightline cover parser handle OSM tags and html errors`() {
        assertEquals(
            ObserverEnvironment.FOREST,
            TouristGuideHelper.parseObserverEnvironmentJson("""{"elements":[{"type":"way","tags":{"landuse":"forest"}}]}""")
        )
        assertEquals(
            ObserverEnvironment.FOREST,
            TouristGuideHelper.parseObserverEnvironmentJson("""{"elements":[{"type":"way","tags":{"natural":"wood"}}]}""")
        )
        assertEquals(
            ObserverEnvironment.BUILT_UP,
            TouristGuideHelper.parseObserverEnvironmentJson("""{"elements":[{"type":"area","tags":{"landuse":"residential"}}]}""")
        )
        assertEquals(
            ObserverEnvironment.ENCLOSED_ROAD,
            TouristGuideHelper.parseObserverEnvironmentJson("""{"elements":[{"type":"way","tags":{"barrier":"noise_barrier"}}]}""")
        )
        assertEquals(
            ObserverEnvironment.ENCLOSED_ROAD,
            TouristGuideHelper.parseObserverEnvironmentJson("""{"elements":[{"type":"way","tags":{"tunnel":"yes"}}]}""")
        )
        assertEquals(
            ObserverEnvironment.ENCLOSED_ROAD,
            TouristGuideHelper.parseObserverEnvironmentJson("""{"elements":[{"type":"way","tags":{"cutting":"yes"}}]}""")
        )
        assertEquals(
            ObserverEnvironment.OPEN,
            TouristGuideHelper.parseObserverEnvironmentJson("""{"elements":[]}""")
        )
        assertEquals(
            ObserverEnvironment.UNKNOWN,
            TouristGuideHelper.parseObserverEnvironmentJson("<html>502 Bad Gateway</html>")
        )

        assertEquals(22.0, TouristGuideHelper.parseSightlineCoverObstacleMetersJson("""{"elements":[{"type":"area","tags":{"natural":"wood"}}]}""")!!, 0.01)
        assertEquals(12.0, TouristGuideHelper.parseSightlineCoverObstacleMetersJson("""{"elements":[{"type":"area","tags":{"landuse":"commercial"}}]}""")!!, 0.01)
        assertEquals(2.0, TouristGuideHelper.parseSightlineCoverObstacleMetersJson("""{"elements":[]}""")!!, 0.01)
        assertNull(TouristGuideHelper.parseSightlineCoverObstacleMetersJson("<html>error</html>"))
    }

    @Test
    fun `isAllowedInObserverEnvironment enforces forest, enclosed road and unknown fail-safe`() {
        val sampleSight = RawWikiSight(
            pageId = 99L,
            title = "Rheinturm",
            latitude = 51.75,
            longitude = 6.23,
            description = "Fernsehturm",
            extract = "Ein hoher Fernsehturm, der weit über die umgebende Landschaft hinausragt.",
            articleLengthBytes = 15_000
        )
        val farTower = RankedSightCandidate(
            sight = sampleSight,
            side = RelativeSide.RIGHT,
            visibilityClass = SightVisibilityClass.PROMINENT_FAR_LANDMARK,
            distanceMeters = 2_200.0,
            relativeAngleDeg = 40.0,
            baseScore = 40.0
        )
        val closeSight = farTower.copy(distanceMeters = 300.0, visibilityClass = SightVisibilityClass.NEAR_LANDMARK)
        val midSight = farTower.copy(distanceMeters = 1_200.0, visibilityClass = SightVisibilityClass.NEAR_LANDMARK)
        val flatLos = LineOfSightResult(isVisible = true, minClearanceMeters = 10.0, targetElevationAdvantageMeters = 0.0)
        val toweringLos = LineOfSightResult(isVisible = true, minClearanceMeters = 25.0, targetElevationAdvantageMeters = 70.0)

        assertFalse(TouristGuideHelper.isAllowedInObserverEnvironment(ObserverEnvironment.ENCLOSED_ROAD, closeSight, flatLos))
        assertFalse(TouristGuideHelper.isAllowedInObserverEnvironment(ObserverEnvironment.FOREST, farTower, flatLos))
        assertFalse(TouristGuideHelper.isAllowedInObserverEnvironment(ObserverEnvironment.FOREST, midSight, flatLos))
        assertTrue(TouristGuideHelper.isAllowedInObserverEnvironment(ObserverEnvironment.FOREST, closeSight, flatLos))
        assertTrue(TouristGuideHelper.isAllowedInObserverEnvironment(ObserverEnvironment.FOREST, farTower, toweringLos))
        assertFalse(TouristGuideHelper.isAllowedInObserverEnvironment(ObserverEnvironment.UNKNOWN, farTower, flatLos))
        assertTrue(TouristGuideHelper.isAllowedInObserverEnvironment(ObserverEnvironment.UNKNOWN, closeSight, flatLos))
    }

    @Test
    fun `selectBestSight excludes roads, lists, stubs, already spoken, behind, and respects tighter distances`() {
        val origin = LocationPoint(51.7500, 6.2000)
        val nearSight = TouristGuideHelper.projectPoint(origin, 65.0, 850.0)
        val farSight = TouristGuideHelper.projectPoint(origin, 65.0, 2_200.0)
        val tooFarSight = TouristGuideHelper.projectPoint(origin, 65.0, 3_500.0)

        val candidates = listOf(
            // Excluded: highway
            RawWikiSight(
                pageId = 1L,
                title = "Bundesautobahn 57",
                latitude = nearSight.latitude,
                longitude = nearSight.longitude,
                description = "Autobahn in Deutschland",
                extract = "Die Bundesautobahn 57 verläuft von der niederländischen Grenze bis Köln und ist eine wichtige Verkehrsachse.",
                articleLengthBytes = 50_000
            ),
            // Excluded: short stub
            RawWikiSight(
                pageId = 2L,
                title = "Kleiner Weiler",
                latitude = nearSight.latitude,
                longitude = nearSight.longitude,
                description = "Ortsteil",
                extract = "Ein kleiner Weiler mit nur kurzem Eintrag.",
                articleLengthBytes = 900
            ),
            // Excluded: already spoken
            RawWikiSight(
                pageId = 3L,
                title = "Schloss Rheydt",
                latitude = nearSight.latitude,
                longitude = nearSight.longitude,
                description = "Renaissanceschloss",
                extract = "Schloss Rheydt ist eine der besterhaltenen Renaissanceanlagen am Niederrhein mit großem Park.",
                articleLengthBytes = 25_000
            ),
            // Excluded: non-sight district
            RawWikiSight(
                pageId = 4L,
                title = "Musterdorf",
                latitude = nearSight.latitude,
                longitude = nearSight.longitude,
                description = "Stadtteil",
                extract = "Musterdorf ist ein kleinerer Stadtteil im Westen der Region mit rund dreihundert Einwohnern.",
                articleLengthBytes = 4_000
            ),
            // Valid near castle sight on the right at 850 m
            RawWikiSight(
                pageId = 5L,
                title = "Schloss Moyland",
                latitude = nearSight.latitude,
                longitude = nearSight.longitude,
                description = "Wasserschloss",
                extract = "Schloss Moyland ist ein bedeutendes neugotisches Wasserschloss mit einem umfangreichen Schlosspark.",
                articleLengthBytes = 12_000
            ),
            // Excluded: behind origin (south, 180 deg while heading north 0 deg)
            RawWikiSight(
                pageId = 6L,
                title = "Burg im Rücken",
                latitude = TouristGuideHelper.projectPoint(origin, 180.0, 800.0).latitude,
                longitude = TouristGuideHelper.projectPoint(origin, 180.0, 800.0).longitude,
                description = "Historische Burg",
                extract = "Diese Burg liegt leider hinter dem aktuellen Standort und wird während der Vorbeifahrt ignoriert.",
                articleLengthBytes = 90_000
            )
        )

        val picked = TouristGuideHelper.selectBestSight(
            candidates = candidates,
            currentLocation = origin,
            headingDeg = 0.0,
            alreadySpokenPageIds = setOf(3L)
        )

        assertNotNull(picked)
        assertEquals(5L, picked?.first?.pageId)
        assertEquals(RelativeSide.RIGHT, picked?.second)

        // Same castle at 3.5 km is rejected
        val castleTooFar = candidates[4].copy(latitude = tooFarSight.latitude, longitude = tooFarSight.longitude)
        assertNull(
            TouristGuideHelper.selectBestSight(
                candidates = listOf(castleTooFar),
                currentLocation = origin,
                headingDeg = 0.0,
                alreadySpokenPageIds = emptySet()
            )
        )

        // Prominent far landmark (TV tower) at 2.2 km is accepted
        val towerFar = RawWikiSight(
            pageId = 7L,
            title = "Rheinturm",
            latitude = farSight.latitude,
            longitude = farSight.longitude,
            description = "Fernsehturm in Düsseldorf",
            extract = "Der Rheinturm ist mit zweihundertvierzig Metern das höchste Bauwerk der Landeshauptstadt.",
            articleLengthBytes = 20_000
        )
        val pickedTower = TouristGuideHelper.selectBestSight(
            candidates = listOf(towerFar),
            currentLocation = origin,
            headingDeg = 0.0,
            alreadySpokenPageIds = emptySet()
        )
        assertNotNull(pickedTower)
        assertEquals(7L, pickedTower?.first?.pageId)

        val noneIfSpoken = TouristGuideHelper.selectBestSight(
            candidates = listOf(candidates[0], candidates[1], candidates[5]),
            currentLocation = origin,
            headingDeg = 0.0,
            alreadySpokenPageIds = emptySet()
        )
        assertNull(noneIfSpoken)
    }

    @Test
    fun `shouldTriggerLookup enforces speed, maneuver clearance, offline lock, warmup and frequency`() {
        val baseStart = 1_000_000L
        val afterWarmup = baseStart + 150_000L // +2.5 min

        // Allowed after warmup at 100 km/h and 3 km before next turn
        assertTrue(
            TouristGuideHelper.shouldTriggerLookup(
                touristModeEnabled = true,
                offlineModeEnabled = false,
                voiceMuted = false,
                travelMode = TravelMode.CAR,
                speedKmh = 100.0,
                distanceToNextManeuverMeters = 3_000f,
                isSpeaking = false,
                tripStartedMs = baseStart,
                lastAnnouncementMs = 0L,
                distanceSinceLastAnnouncementMeters = Double.MAX_VALUE,
                frequency = TouristModeFrequency.NORMAL,
                nowMs = afterWarmup
            )
        )

        // Blocked if speed < 60 km/h
        assertFalse(
            TouristGuideHelper.shouldTriggerLookup(
                touristModeEnabled = true,
                offlineModeEnabled = false,
                voiceMuted = false,
                travelMode = TravelMode.CAR,
                speedKmh = 52.0,
                distanceToNextManeuverMeters = 3_000f,
                isSpeaking = false,
                tripStartedMs = baseStart,
                lastAnnouncementMs = 0L,
                distanceSinceLastAnnouncementMeters = Double.MAX_VALUE,
                frequency = TouristModeFrequency.NORMAL,
                nowMs = afterWarmup
            )
        )

        // Blocked if maneuver is < 1.5 km away
        assertFalse(
            TouristGuideHelper.shouldTriggerLookup(
                touristModeEnabled = true,
                offlineModeEnabled = false,
                voiceMuted = false,
                travelMode = TravelMode.CAR,
                speedKmh = 110.0,
                distanceToNextManeuverMeters = 1_200f,
                isSpeaking = false,
                tripStartedMs = baseStart,
                lastAnnouncementMs = 0L,
                distanceSinceLastAnnouncementMeters = Double.MAX_VALUE,
                frequency = TouristModeFrequency.NORMAL,
                nowMs = afterWarmup
            )
        )

        // Blocked in offline mode or when muted or walking
        assertFalse(
            TouristGuideHelper.shouldTriggerLookup(
                touristModeEnabled = true,
                offlineModeEnabled = true,
                voiceMuted = false,
                travelMode = TravelMode.CAR,
                speedKmh = 110.0,
                distanceToNextManeuverMeters = 5_000f,
                isSpeaking = false,
                tripStartedMs = baseStart,
                lastAnnouncementMs = 0L,
                distanceSinceLastAnnouncementMeters = Double.MAX_VALUE,
                frequency = TouristModeFrequency.NORMAL,
                nowMs = afterWarmup
            )
        )

        // Frequency cooldowns: FREQUENT allows after 5 min & 6 km, NORMAL blocks at 6 min
        val prevAnn = afterWarmup
        assertTrue(
            TouristGuideHelper.shouldTriggerLookup(
                touristModeEnabled = true,
                offlineModeEnabled = false,
                voiceMuted = false,
                travelMode = TravelMode.CAR,
                speedKmh = 100.0,
                distanceToNextManeuverMeters = 5_000f,
                isSpeaking = false,
                tripStartedMs = baseStart,
                lastAnnouncementMs = prevAnn,
                distanceSinceLastAnnouncementMeters = 7_500.0,
                frequency = TouristModeFrequency.FREQUENT,
                nowMs = prevAnn + 6L * 60_000L
            )
        )
        assertFalse(
            TouristGuideHelper.shouldTriggerLookup(
                touristModeEnabled = true,
                offlineModeEnabled = false,
                voiceMuted = false,
                travelMode = TravelMode.CAR,
                speedKmh = 100.0,
                distanceToNextManeuverMeters = 5_000f,
                isSpeaking = false,
                tripStartedMs = baseStart,
                lastAnnouncementMs = prevAnn,
                distanceSinceLastAnnouncementMeters = 7_500.0,
                frequency = TouristModeFrequency.NORMAL,
                nowMs = prevAnn + 6L * 60_000L
            )
        )
    }
}
