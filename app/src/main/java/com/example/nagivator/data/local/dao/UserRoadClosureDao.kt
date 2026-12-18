package com.example.nagivator.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.example.nagivator.data.local.entity.UserRoadClosureEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface UserRoadClosureDao {
    @Query("SELECT * FROM user_road_closures WHERE expiresAtMs > :nowMs ORDER BY createdAtMs DESC")
    fun observeActive(nowMs: Long): Flow<List<UserRoadClosureEntity>>

    @Query("SELECT * FROM user_road_closures WHERE expiresAtMs > :nowMs ORDER BY createdAtMs DESC")
    suspend fun getActiveOnce(nowMs: Long): List<UserRoadClosureEntity>

    @Insert
    suspend fun insert(entity: UserRoadClosureEntity): Long

    @Query("DELETE FROM user_road_closures WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM user_road_closures WHERE expiresAtMs <= :nowMs")
    suspend fun deleteExpired(nowMs: Long)

    @Query("DELETE FROM user_road_closures")
    suspend fun deleteAll()
}
