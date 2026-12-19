package com.example.nagivator.domain.model

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.Date

data class RouteAvoidanceOptions(
    val avoidMotorways: Boolean = false,
    val avoidTolls: Boolean = false,
    val avoidFerries: Boolean = false
) {
    val hasAnyAvoidance: Boolean
        get() = avoidMotorways || avoidTolls || avoidFerries

    fun activeLabels(): List<String> = buildList {
        if (avoidMotorways) add("Ohne Autobahn")
        if (avoidTolls) add("Ohne Maut")
        if (avoidFerries) add("Ohne Fähre")
    }
}

enum class RouteTimeMode(val label: String) {
    NOW("Jetzt"),
    DEPART_AT("Abfahrt ab"),
    ARRIVE_BY("Ankunft bis")
}

data class RouteTimePlan(
    val mode: RouteTimeMode = RouteTimeMode.NOW,
    val targetEpochMillis: Long? = null
) {
    val isPlanned: Boolean
        get() = mode != RouteTimeMode.NOW && targetEpochMillis != null

    fun resolveDepartureMillis(
        durationSeconds: Double,
        nowMillis: Long = System.currentTimeMillis()
    ): Long {
        val target = targetEpochMillis ?: return nowMillis
        return when (mode) {
            RouteTimeMode.NOW -> nowMillis
            RouteTimeMode.DEPART_AT -> target
            RouteTimeMode.ARRIVE_BY -> (target - (durationSeconds * 1000.0).toLong()).coerceAtLeast(nowMillis)
        }
    }

    fun resolveArrivalMillis(
        durationSeconds: Double,
        nowMillis: Long = System.currentTimeMillis()
    ): Long {
        val target = targetEpochMillis
        return when {
            mode == RouteTimeMode.ARRIVE_BY && target != null -> target
            else -> resolveDepartureMillis(durationSeconds, nowMillis) + (durationSeconds * 1000.0).toLong()
        }
    }

    /**
     * Converts this plan to Valhalla's `date_time` request tuple `(type, "yyyy-MM-dd'T'HH:mm")`.
     * Type 1 = depart at, Type 2 = arrive by.
     */
    fun toValhallaDateTimeValue(
        zoneId: TimeZone = TimeZone.getDefault()
    ): Pair<Int, String>? {
        val target = targetEpochMillis ?: return null
        val type = when (mode) {
            RouteTimeMode.NOW -> return null
            RouteTimeMode.DEPART_AT -> 1
            RouteTimeMode.ARRIVE_BY -> 2
        }
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US).apply {
            timeZone = zoneId
        }
        return type to sdf.format(Date(target))
    }

    fun shortChipLabel(): String {
        val target = targetEpochMillis
        if (mode == RouteTimeMode.NOW || target == null) return "Jetzt"
        val timeText = SimpleDateFormat("HH:mm", Locale.GERMANY).format(Date(target))
        return when (mode) {
            RouteTimeMode.NOW -> "Jetzt"
            RouteTimeMode.DEPART_AT -> "Ab $timeText"
            RouteTimeMode.ARRIVE_BY -> "Bis $timeText"
        }
    }
}
