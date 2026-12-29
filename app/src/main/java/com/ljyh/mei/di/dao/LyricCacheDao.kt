package com.ljyh.mei.di.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.ljyh.mei.data.model.room.LyricCacheEntity
import com.ljyh.mei.data.model.room.LyricManualMatchEntity
import com.ljyh.mei.data.model.room.LyricMatchCacheEntity
import com.ljyh.mei.data.model.room.LyricTtmlCacheEntity

@Dao
interface LyricCacheDao {
    @Query("SELECT * FROM lyric_cache WHERE platform = :platform AND platform_id = :platformId LIMIT 1")
    suspend fun getRaw(platform: String, platformId: String): LyricCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putRaw(entity: LyricCacheEntity)

    @Query("DELETE FROM lyric_cache")
    suspend fun clearRaw()

    @Query("SELECT * FROM lyric_match_cache WHERE fingerprint = :fingerprint AND platform = :platform LIMIT 1")
    suspend fun getMatch(fingerprint: String, platform: String): LyricMatchCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putMatch(entity: LyricMatchCacheEntity)

    @Query("DELETE FROM lyric_match_cache WHERE fingerprint = :fingerprint AND platform = :platform")
    suspend fun deleteMatch(fingerprint: String, platform: String)

    @Query("DELETE FROM lyric_match_cache")
    suspend fun clearMatches()

    @Query("SELECT * FROM lyric_manual_match WHERE track_key = :trackKey LIMIT 1")
    suspend fun getManual(trackKey: String): LyricManualMatchEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putManual(entity: LyricManualMatchEntity)

    @Query("DELETE FROM lyric_manual_match WHERE track_key = :trackKey")
    suspend fun deleteManual(trackKey: String)

    @Query("SELECT * FROM lyric_ttml_cache WHERE platform = :platform AND id = :id LIMIT 1")
    suspend fun getTtml(platform: String, id: String): LyricTtmlCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putTtml(entity: LyricTtmlCacheEntity)

    @Query("DELETE FROM lyric_ttml_cache")
    suspend fun clearTtml()
}
