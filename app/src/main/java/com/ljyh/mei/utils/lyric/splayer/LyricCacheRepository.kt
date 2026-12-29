package com.ljyh.mei.utils.lyric.splayer

import com.google.gson.Gson
import com.ljyh.mei.data.model.room.LyricCacheEntity
import com.ljyh.mei.data.model.room.LyricManualMatchEntity
import com.ljyh.mei.data.model.room.LyricMatchCacheEntity
import com.ljyh.mei.data.model.room.LyricTtmlCacheEntity
import com.ljyh.mei.di.dao.LyricCacheDao
import timber.log.Timber
import javax.inject.Singleton

/**
 * SPlayer-Next's four lyric persistence tables:
 * - raw platform response cache (7 days)
 * - automatic match id cache (30 days)
 * - manual match choices (permanent)
 * - AMLL TTML cache (7 days positive / 72h negative)
 */
@Singleton
class LyricCacheRepository(
    private val dao: LyricCacheDao,
    private val gson: Gson,
) {
    private val rawTtlMs = 7L * 24 * 60 * 60 * 1000
    private val matchTtlMs = 30L * 24 * 60 * 60 * 1000

    suspend fun getRawFresh(platform: LyricPlatform, platformId: String): LyricMatchResult? {
        val cached = readRaw(platform, platformId) ?: return null
        return cached.takeIf { System.currentTimeMillis() - it.first < rawTtlMs }?.second
    }

    suspend fun readRaw(platform: LyricPlatform, platformId: String): Pair<Long, LyricMatchResult>? {
        val row = runCatching { dao.getRaw(platform.wire, platformId) }.getOrNull() ?: return null
        val json = runCatching { com.google.gson.JsonParser.parseString(row.data).asJsonObject }.getOrNull() ?: return null
        val platformNode = json.get("platform")
        val formatNode = json.get("format")
        val contentNode = json.get("content")
        if (platformNode == null || platformNode.isJsonNull) return null
        if (formatNode == null || formatNode.isJsonNull) return null
        if (contentNode == null || !contentNode.isJsonPrimitive || contentNode.asString.isBlank()) return null
        // R8-obfuscated or legacy/corrupt cache rows lack the stable schema keys; treat as a miss.
        val result = runCatching { gson.fromJson(json, LyricMatchResult::class.java) }.getOrNull() ?: return null
        return row.fetchedAt to result
    }

    suspend fun withRawCache(
        platform: LyricPlatform,
        platformId: String,
        fetcher: suspend () -> LyricMatchResult?,
    ): LyricMatchResult? {
        val cached = readRaw(platform, platformId)
        if (cached != null && System.currentTimeMillis() - cached.first < rawTtlMs) return cached.second
        val result = fetcher()
        if (result != null) {
            runCatching {
                dao.putRaw(
                    LyricCacheEntity(
                        platform = platform.wire,
                        platformId = platformId,
                        data = gson.toJson(result),
                        fetchedAt = System.currentTimeMillis(),
                    ),
                )
            }.onFailure { Timber.tag(TAG).w(it, "Cannot write raw lyric cache") }
            return result
        }
        return cached?.second
    }

    suspend fun clearRawCache() = runCatching { dao.clearRaw() }.getOrNull()

    suspend fun getMatch(fingerprint: String, platform: LyricPlatform): LyricMatchCacheEntity? {
        val row = runCatching { dao.getMatch(fingerprint, platform.wire) }.getOrNull() ?: return null
        if (System.currentTimeMillis() - row.matchedAt > matchTtlMs) return null
        return row
    }

    suspend fun setMatch(
        fingerprint: String,
        platform: LyricPlatform,
        platformId: String,
        extra: LyricMatchExtra? = null,
    ) {
        runCatching {
            dao.putMatch(
                LyricMatchCacheEntity(
                    fingerprint = fingerprint,
                    platform = platform.wire,
                    platformId = platformId,
                    extra = extra?.let { gson.toJson(it) },
                    matchedAt = System.currentTimeMillis(),
                ),
            )
        }.onFailure { Timber.tag(TAG).w(it, "Cannot write match cache") }
    }

    suspend fun forgetMatch(fingerprint: String, platform: LyricPlatform) {
        runCatching { dao.deleteMatch(fingerprint, platform.wire) }
    }

    suspend fun clearMatchCache() = runCatching { dao.clearMatches() }.getOrNull()

    suspend fun getManualMatch(trackKey: String): LyricManualMatch? {
        val row = runCatching { dao.getManual(trackKey) }.getOrNull() ?: return null
        val source = LyricCandidateSource.fromWire(row.platform) ?: return null
        return LyricManualMatch(
            platform = source,
            id = row.platformId,
            name = row.name,
            artist = row.artist,
            durationMs = row.duration,
        )
    }

    suspend fun setManualMatch(trackKey: String, match: LyricManualMatch) {
        runCatching {
            dao.putManual(
                LyricManualMatchEntity(
                    trackKey = trackKey,
                    platform = match.platform.wire,
                    platformId = match.id,
                    name = match.name,
                    artist = match.artist,
                    duration = match.durationMs,
                    pickedAt = System.currentTimeMillis(),
                ),
            )
        }.onFailure { Timber.tag(TAG).w(it, "Cannot write manual match") }
    }

    suspend fun clearManualMatch(trackKey: String) {
        runCatching { dao.deleteManual(trackKey) }
    }

    suspend fun getTtmlCache(platform: String, id: String): Pair<Boolean, String?>? {
        val row = runCatching { dao.getTtml(platform, id) }.getOrNull() ?: return null
        val ttl = if (row.content == null) 72L * 60 * 60 * 1000 else 7L * 24 * 60 * 60 * 1000
        return (System.currentTimeMillis() - row.fetchedAt < ttl) to row.content
    }

    suspend fun setTtmlCache(platform: String, id: String, content: String?) {
        runCatching {
            dao.putTtml(
                LyricTtmlCacheEntity(
                    platform = platform,
                    id = id,
                    content = content,
                    fetchedAt = System.currentTimeMillis(),
                ),
            )
        }.onFailure { Timber.tag(TAG).w(it, "Cannot write TTML cache") }
    }

    suspend fun clearTtmlCache() = runCatching { dao.clearTtml() }.getOrNull()

    private companion object {
        const val TAG = "LyricCache"
    }
}

/** In-flight request dedup, keyed like SPlayer's IPC dedup keys. */
class LyricRequestDeduper {
    private val inFlight = HashMap<String, kotlinx.coroutines.CompletableDeferred<Any?>>()

    @Suppress("UNCHECKED_CAST")
    suspend fun <T : Any> dedup(key: String, block: suspend () -> T?): T? {
        val newDeferred = kotlinx.coroutines.CompletableDeferred<Any?>()
        val existing = synchronized(inFlight) {
            val old = inFlight[key]
            if (old != null) old else {
                inFlight[key] = newDeferred
                null
            }
        }
        if (existing != null) {
            return existing.await() as T?
        }
        return try {
            val result = block()
            newDeferred.complete(result)
            result
        } catch (error: kotlinx.coroutines.CancellationException) {
            newDeferred.cancel(error)
            throw error
        } catch (error: Exception) {
            newDeferred.complete(null)
            throw error
        } finally {
            synchronized(inFlight) {
                if (inFlight[key] === newDeferred) inFlight.remove(key)
            }
        }
    }
}
