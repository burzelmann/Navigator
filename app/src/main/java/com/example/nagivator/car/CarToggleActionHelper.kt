package com.example.nagivator.car

import androidx.annotation.DrawableRes
import androidx.car.app.CarContext
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.core.graphics.drawable.IconCompat
import com.example.nagivator.R
import com.example.nagivator.car.surface.CarCameraViewMode

data class CarToggleVisualSpec(
    val title: String,
    @DrawableRes val iconRes: Int,
    val tintColorLight: Int,
    val tintColorDark: Int,
    val isActive: Boolean
) {
    fun toCarColor(): CarColor = CarColor.createCustom(tintColorLight, tintColorDark)
}

/**
 * Shared factory for Android Auto toggle actions that always keep a constant label
 * ("Ton", "Karte") and clearly visualize the active state via distinct icons + accent/muted tints.
 */
object CarToggleActionHelper {

    const val SOUND_LABEL = "Ton"
    const val MAP_MODE_LABEL = "Karte"

    private const val ACTIVE_SOUND_LIGHT = 0xFF2E7D32.toInt()    // Material Green 800
    private const val ACTIVE_SOUND_DARK = 0xFF66BB6A.toInt()     // Material Green 400

    private const val ACTIVE_MAP_LIGHT = 0xFF1565C0.toInt()      // Material Blue 800
    private const val ACTIVE_MAP_DARK = 0xFF64B5F6.toInt()       // Material Blue 300

    private const val ACTIVE_OVERVIEW_LIGHT = 0xFF00796B.toInt() // Material Teal 700
    private const val ACTIVE_OVERVIEW_DARK = 0xFF4DB6AC.toInt()  // Material Teal 300

    private const val INACTIVE_LIGHT = 0xFF757575.toInt()        // Material Grey 600
    private const val INACTIVE_DARK = 0xFF9E9E9E.toInt()         // Material Grey 500

    fun soundToggleSpec(isSoundEnabled: Boolean): CarToggleVisualSpec {
        return CarToggleVisualSpec(
            title = SOUND_LABEL,
            iconRes = if (isSoundEnabled) R.drawable.ic_volume_up else R.drawable.ic_volume_off,
            tintColorLight = if (isSoundEnabled) ACTIVE_SOUND_LIGHT else INACTIVE_LIGHT,
            tintColorDark = if (isSoundEnabled) ACTIVE_SOUND_DARK else INACTIVE_DARK,
            isActive = isSoundEnabled
        )
    }

    fun mapModeToggleSpec(viewMode: CarCameraViewMode): CarToggleVisualSpec {
        return when (viewMode) {
            CarCameraViewMode.HEADING_UP -> CarToggleVisualSpec(
                title = MAP_MODE_LABEL,
                iconRes = R.drawable.ic_navigation_heading,
                tintColorLight = ACTIVE_MAP_LIGHT,
                tintColorDark = ACTIVE_MAP_DARK,
                isActive = true
            )
            CarCameraViewMode.NORTH_UP -> CarToggleVisualSpec(
                title = MAP_MODE_LABEL,
                iconRes = R.drawable.ic_explore,
                tintColorLight = INACTIVE_LIGHT,
                tintColorDark = INACTIVE_DARK,
                isActive = false
            )
            CarCameraViewMode.ROUTE_OVERVIEW -> CarToggleVisualSpec(
                title = MAP_MODE_LABEL,
                iconRes = R.drawable.ic_route_overview,
                tintColorLight = ACTIVE_OVERVIEW_LIGHT,
                tintColorDark = ACTIVE_OVERVIEW_DARK,
                isActive = true
            )
        }
    }

    fun mapModeToggleSpec(isHeadingUp: Boolean): CarToggleVisualSpec {
        return mapModeToggleSpec(
            if (isHeadingUp) CarCameraViewMode.HEADING_UP else CarCameraViewMode.NORTH_UP
        )
    }

    fun buildSoundToggleAction(
        carContext: CarContext,
        isSoundEnabled: Boolean,
        includeTitle: Boolean = true,
        onClick: () -> Unit
    ): Action {
        val spec = soundToggleSpec(isSoundEnabled)
        return buildActionFromSpec(carContext, spec, includeTitle, onClick)
    }

    fun buildMapModeToggleAction(
        carContext: CarContext,
        viewMode: CarCameraViewMode,
        includeTitle: Boolean = true,
        onClick: () -> Unit
    ): Action {
        val spec = mapModeToggleSpec(viewMode)
        return buildActionFromSpec(carContext, spec, includeTitle, onClick)
    }

    fun buildMapModeToggleAction(
        carContext: CarContext,
        isHeadingUp: Boolean,
        includeTitle: Boolean = true,
        onClick: () -> Unit
    ): Action {
        val spec = mapModeToggleSpec(isHeadingUp)
        return buildActionFromSpec(carContext, spec, includeTitle, onClick)
    }

    private fun buildActionFromSpec(
        carContext: CarContext,
        spec: CarToggleVisualSpec,
        includeTitle: Boolean,
        onClick: () -> Unit
    ): Action {
        val icon = CarIcon.Builder(IconCompat.createWithResource(carContext, spec.iconRes))
            .setTint(spec.toCarColor())
            .build()
        val builder = Action.Builder()
            .setIcon(icon)
            .setOnClickListener(onClick)
        if (includeTitle) {
            builder.setTitle(spec.title)
        }
        return builder.build()
    }
}
