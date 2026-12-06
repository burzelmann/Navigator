package com.example.nagivator.car

import com.example.nagivator.R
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
    fun `map mode toggle keeps constant label and distinguishes heading up vs north up visually`() {
        val headingUp = CarToggleActionHelper.mapModeToggleSpec(isHeadingUp = true)
        val northUp = CarToggleActionHelper.mapModeToggleSpec(isHeadingUp = false)

        assertEquals("Fahrt", headingUp.title)
        assertEquals("Fahrt", northUp.title)
        assertTrue(headingUp.isActive)
        assertFalse(northUp.isActive)
        assertEquals(R.drawable.ic_navigation_heading, headingUp.iconRes)
        assertEquals(R.drawable.ic_explore, northUp.iconRes)
        assertNotEquals(headingUp.tintColorLight, northUp.tintColorLight)
        assertNotEquals(headingUp.tintColorDark, northUp.tintColorDark)
    }
}
