package com.example.nagivator.data.repository

import android.content.Context
import com.example.nagivator.data.local.NagivatorDatabase
import com.example.nagivator.data.local.dao.UserRoadClosureDao
import com.example.nagivator.data.local.entity.UserRoadClosureEntity
import com.example.nagivator.domain.model.TrafficIncident
import com.example.nagivator.domain.model.TrafficIncidentType
import kotlinx.coroutines.flow.Flow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class UserRoadClosureRepository(
    private val dao: UserRoadClosureDao
) {
    fun observeActiveClosures(nowMs: Long = System.currentTimeMillis()): Flow<List<UserRoadClosureEntity>> {
        return dao.observeActive(nowMs)
    }

    suspend fun getActiveClosuresOnce(nowMs: Long = System.currentTimeMillis()): List<UserRoadClosureEntity> {
        dao.deleteExpired(nowMs)
        return dao.getActiveOnce(nowMs)
    }

    suspend fun addClosure(
        label: String,
        latitude: Double,
        longitude: Double,
        durationDays: Int = 14,
        nowMs: Long = System.currentTimeMillis()
    ): UserRoadClosureEntity {
        val safeDays = durationDays.coerceIn(1, 90)
        val expiresAtMs = nowMs + safeDays.toLong() * 24L * 60L * 60L * 1000L
        val entity = UserRoadClosureEntity(
            label = label.ifBlank { "Eigene Sperrung" },
            latitude = latitude,
            longitude = longitude,
            radiusMeters = 220f,
            createdAtMs = nowMs,
            expiresAtMs = expiresAtMs
        )
        val id = dao.insert(entity)
        return entity.copy(id = id)
    }

    suspend fun deleteClosure(id: Long) {
        dao.deleteById(id)
    }

    suspend fun deleteAll() {
        dao.deleteAll()
    }

    companion object {
        @Volatile
        private var INSTANCE: UserRoadClosureRepository? = null

        fun getInstance(context: Context): UserRoadClosureRepository {
            return INSTANCE ?: synchronized(this) {
                val db = NagivatorDatabase.getDatabase(context.applicationContext)
                val repo = UserRoadClosureRepository(db.userRoadClosureDao())
                INSTANCE = repo
                repo
            }
        }
    }
}

fun UserRoadClosureEntity.toTrafficIncident(): TrafficIncident {
    val dateLabel = SimpleDateFormat("dd.MM.", Locale.GERMANY).format(Date(expiresAtMs))
    return TrafficIncident(
        id = "user_closure_$id",
        roadId = label.ifBlank { "Eigene Sperrung" },
        type = TrafficIncidentType.CLOSURE,
        title = "Eigene Sperrung",
        subtitle = "Aktiv bis $dateLabel",
        description = "Vom Nutzer bis $dateLabel als gesperrt markiert",
        latitude = latitude,
        longitude = longitude,
        isBlocked = true,
        source = "Eigene Sperrung"
    )
}
