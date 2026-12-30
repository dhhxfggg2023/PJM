package com.dhhxfggg.pjm.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.dhhxfggg.pjm.data.model.ComicProgressEntity

@Dao
interface ComicProgressDao {
    @Query("SELECT * FROM comic_progress WHERE relativePath = :relativePath")
    suspend fun get(relativePath: String): ComicProgressEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(progress: ComicProgressEntity)

    @Query("DELETE FROM comic_progress WHERE relativePath = :relativePath")
    suspend fun delete(relativePath: String)
}
