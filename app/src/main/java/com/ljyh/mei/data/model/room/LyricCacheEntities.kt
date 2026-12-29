package com.ljyh.mei.data.model.room

import androidx.room.ColumnInfo
import androidx.room.Entity

/** Raw platform lyric response cache. */
@Entity(tableName = "lyric_cache", primaryKeys = ["platform", "platform_id"])
data class LyricCacheEntity(
    val platform: String,
    @ColumnInfo(name = "platform_id") val platformId: String,
    val data: String,
    @ColumnInfo(name = "fetched_at") val fetchedAt: Long,
)

/** Automatic fuzzy-match id cache, 30 day TTL. */
@Entity(tableName = "lyric_match_cache", primaryKeys = ["fingerprint", "platform"])
data class LyricMatchCacheEntity(
    val fingerprint: String,
    val platform: String,
    @ColumnInfo(name = "platform_id") val platformId: String,
    val extra: String? = null,
    @ColumnInfo(name = "matched_at") val matchedAt: Long,
)

/** User manual lyric choice, never expires. */
@Entity(tableName = "lyric_manual_match", primaryKeys = ["track_key"])
data class LyricManualMatchEntity(
    @ColumnInfo(name = "track_key") val trackKey: String,
    val platform: String,
    @ColumnInfo(name = "platform_id") val platformId: String,
    val name: String,
    val artist: String,
    val duration: Long? = null,
    @ColumnInfo(name = "picked_at") val pickedAt: Long,
)

/** AMLL TTML DB cache; null content is a negative cache entry. */
@Entity(tableName = "lyric_ttml_cache", primaryKeys = ["platform", "id"])
data class LyricTtmlCacheEntity(
    val platform: String,
    val id: String,
    val content: String?,
    @ColumnInfo(name = "fetched_at") val fetchedAt: Long,
)
