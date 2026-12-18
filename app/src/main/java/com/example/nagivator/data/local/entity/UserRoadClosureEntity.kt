package com.example.nagivator.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "user_road_closures")
data class UserRoadClosureEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val label: String,
    val latitude: Double,
    val longitude: Double,
    val radiusMeters: Float = 220f,
    val createdAtMs: Long,
    val expiresAtMs: Long
)
