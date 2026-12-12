package com.example.nagivator.car

import com.example.nagivator.R
import com.example.nagivator.car.surface.CarCameraViewMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CarToggleActionHelperTest {

    @Test
    fun `sound toggle keeps constant label and distinguishes active vs muted visually`() {
        val active = CarToggleActionHelper.soundToggleSpec(isSoundEnabled = true)
        val muted = CarToggleActionHelper.soundToggleSpec(isSoundEnabled = false)

        assertEquals("Ton", active.title)
        assertEquals("Ton", muted.title)
        assertTrue(active.isActive)
        assertFalse(muted.isActive)
        assertEquals(R.drawable.ic_volume_up, active.iconRes)
        assertEquals(R.drawable.ic_volume_off, muted.iconRes)
        assertNotEquals(active.tintColorLight, muted.tintColorLight)
        assertNotEquals(active.tintColorDark, muted.tintColorDark)
    }

    @Test
    fun `map mode toggle keeps constant label across all 3 equal view modes`() {
        val headingUp = CarToggleActionHelper.mapModeToggleSpec(CarCameraViewMode.HEADING_UP)
        val northUp = CarToggleActionHelper.mapModeToggleSpec(CarCameraViewMode.NORTH_UP)
        val overview = CarToggleActionHelper.mapModeToggleSpec(CarCameraViewMode.ROUTE_OVERVIEW)

        assertEquals("Karte", headingUp.title)
        assertEquals("Karte", northUp.title)
        assertEquals("Karte", overview.title)

        assertTrue(headingUp.isActive)
        assertFalse(northUp.isActive)
        assertTrue(overview.isActive)

        assertEquals(R.drawable.ic_navigation_heading, headingUp.iconRes)
        assertEquals(R.drawable.ic_explore, northUp.iconRes)
        assertEquals(R.drawable.ic_route_overview, overview.iconRes)

        assertNotEquals(headingUp.tintColorLight, northUp.tintColorLight)
        assertNotEquals(overview.tintColorLight, northUp.tintColorLight)
        assertNotEquals(headingUp.tintColorLight, overview.tintColorLight)
    }
}
