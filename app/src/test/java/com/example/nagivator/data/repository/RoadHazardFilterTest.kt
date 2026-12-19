package com.example.nagivator.data.repository

import com.example.nagivator.domain.model.RoadHazardType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar

class RoadHazardFilterTest {

    @Test
    fun `strictly blocks all speed camera, radar, and enforcement OSM tags`() {
        assertNull(
            RoadContextRepository.parseHazardFromOsmTags(
                id = "cam1",
                lat = 51.75,
                lon = 6.26,
                tags = mapOf("highway" to "speed_camera", "maxspeed" to "50")
            )
        )
        assertNull(
            RoadContextRepository.parseHazardFromOsmTags(
                id = "cam2",
                lat = 51.75,
                lon = 6.26,
                tags = mapOf("enforcement" to "maxspeed", "highway" to "crossing")
            )
        )
        assertNull(
            RoadContextRepository.parseHazardFromOsmTags(
                id = "cam3",
                lat = 51.75,
                lon = 6.26,
                tags = mapOf("man_made" to "monitoring_station", "hazard" to "radar")
            )
        )
        assertNull(
            RoadContextRepository.parseHazardFromOsmTags(
                id = "cam4",
                lat = 51.75,
                lon = 6.26,
                tags = mapOf("railway" to "level_crossing", "enforcement:maxspeed" to "yes")
            )
        )
    }

    @Test
    fun `recognizes physical road hazards accurately`() {
        val crossing = RoadContextRepository.parseHazardFromOsmTags(
            id = "lc1",
            lat = 51.75,
            lon = 6.26,
            tags = mapOf("railway" to "level_crossing")
        )
        assertNotNull(crossing)
        assertEquals(RoadHazardType.LEVEL_CROSSING, crossing!!.type)

        val animals = RoadContextRepository.parseHazardFromOsmTags(
            id = "an1",
            lat = 51.75,
            lon = 6.26,
            tags = mapOf("hazard" to "animals")
        )
        assertEquals(RoadHazardType.ANIMAL_CROSSING, animals?.type)

        val curve = RoadContextRepository.parseHazardFromOsmTags(
            id = "cv1",
            lat = 51.75,
            lon = 6.26,
            tags = mapOf("hazard" to "sharp_curve")
        )
        assertEquals(RoadHazardType.SHARP_CURVE, curve?.type)

        val rocks = RoadContextRepository.parseHazardFromOsmTags(
            id = "rk1",
            lat = 51.75,
            lon = 6.26,
            tags = mapOf("hazard" to "falling_rocks")
        )
        assertEquals(RoadHazardType.FALLING_ROCKS, rocks?.type)
    }

    @Test
    fun `school zone only activates on weekdays during school hours`() {
        val mondayMorning = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 21, 8, 30, 0) // Monday
        }
        val sundayMorning = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 20, 8, 30, 0) // Sunday
        }
        val mondayEvening = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 21, 20, 0, 0) // Monday 20:00
        }

        val activeSchool = RoadContextRepository.parseHazardFromOsmTags(
            id = "s1",
            lat = 51.77,
            lon = 6.29,
            tags = mapOf("amenity" to "school", "name" to "Grundschule Wissel"),
            nowCalendar = mondayMorning
        )
        assertEquals(RoadHazardType.SCHOOL_ZONE, activeSchool?.type)
        assertEquals("Schulzone: Grundschule Wissel", activeSchool?.label)

        assertNull(
            RoadContextRepository.parseHazardFromOsmTags(
                id = "s1",
                lat = 51.77,
                lon = 6.29,
                tags = mapOf("amenity" to "school"),
                nowCalendar = sundayMorning
            )
        )
        assertNull(
            RoadContextRepository.parseHazardFromOsmTags(
                id = "s1",
                lat = 51.77,
                lon = 6.29,
                tags = mapOf("amenity" to "school"),
                nowCalendar = mondayEvening
            )
        )
    }
}
