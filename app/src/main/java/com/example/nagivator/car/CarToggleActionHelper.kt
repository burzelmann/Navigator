package com.example.nagivator.car

import androidx.annotation.DrawableRes
import androidx.car.app.CarContext
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.core.graphics.drawable.IconCompat
import com.example.nagivator.R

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
 * ("Ton", "Fahrt") and clearly visualize active vs. inactive state via icon + accent/muted tint.
 */
object CarToggleActionHelper {

    const val SOUND_LABEL = "Ton"
    const val MAP_MODE_LABEL = "Fahrt"

    private const val ACTIVE_SOUND_LIGHT = 0xFF2E7D32.toInt() // Material Green 800
    private const val ACTIVE_SOUND_DARK = 0xFF66BB6A.toInt()  // Material Green 400

    private const val ACTIVE_MAP_LIGHT = 0xFF1565C0.toInt()   // Material Blue 800
    private const val ACTIVE_MAP_DARK = 0xFF64B5F6.toInt()    // Material Blue 300

    private const val INACTIVE_LIGHT = 0xFF757575.toInt()     // Material Grey 600
    private const val INACTIVE_DARK = 0xFF9E9E9E.toInt()      // Material Grey 500

    fun soundToggleSpec(isSoundEnabled: Boolean): CarToggleVisualSpec {
        return CarToggleVisualSpec(
            title = SOUND_LABEL,
            iconRes = if (isSoundEnabled) R.drawable.ic_volume_up else R.drawable.ic_volume_off,
            tintColorLight = if (isSoundEnabled) ACTIVE_SOUND_LIGHT else INACTIVE_LIGHT,
            tintColorDark = if (isSoundEnabled) ACTIVE_SOUND_DARK else INACTIVE_DARK,
            isActive = isSoundEnabled
        )
    }

    fun mapModeToggleSpec(isHeadingUp: Boolean): CarToggleVisualSpec {
        return CarToggleVisualSpec(
            title = MAP_MODE_LABEL,
            iconRes = if (isHeadingUp) R.drawable.ic_navigation_heading else R.drawable.ic_explore,
            tintColorLight = if (isHeadingUp) ACTIVE_MAP_LIGHT else INACTIVE_LIGHT,
            tintColorDark = if (isHeadingUp) ACTIVE_MAP_DARK else INACTIVE_DARK,
            isActive = isHeadingUp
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
