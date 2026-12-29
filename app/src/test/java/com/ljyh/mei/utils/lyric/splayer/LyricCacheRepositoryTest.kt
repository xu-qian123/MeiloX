package com.ljyh.mei.utils.lyric.splayer

import com.google.gson.Gson
import com.ljyh.mei.data.model.room.LyricCacheEntity
import com.ljyh.mei.data.model.room.LyricManualMatchEntity
import com.ljyh.mei.data.model.room.LyricMatchCacheEntity
import com.ljyh.mei.data.model.room.LyricTtmlCacheEntity
import com.ljyh.mei.di.dao.LyricCacheDao
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricCacheRepositoryTest {
    private class FakeDao : LyricCacheDao {
        val raw = HashMap<Pair<String, String>, LyricCacheEntity>()
        val match = HashMap<Pair<String, String>, LyricMatchCacheEntity>()
        val manual = HashMap<String, LyricManualMatchEntity>()
        val ttml = HashMap<Pair<String, String>, LyricTtmlCacheEntity>()

        override suspend fun getRaw(platform: String, platformId: String) = raw[platform to platformId]
        override suspend fun putRaw(entity: LyricCacheEntity) { raw[entity.platform to entity.platformId] = entity }
        override suspend fun clearRaw() = raw.clear()
        override suspend fun getMatch(fingerprint: String, platform: String) = match[fingerprint to platform]
        override suspend fun putMatch(entity: LyricMatchCacheEntity) { match[entity.fingerprint to entity.platform] = entity }
        override suspend fun deleteMatch(fingerprint: String, platform: String) { match.remove(fingerprint to platform) }
        override suspend fun clearMatches() = match.clear()
        override suspend fun getManual(trackKey: String) = manual[trackKey]
        override suspend fun putManual(entity: LyricManualMatchEntity) { manual[entity.trackKey] = entity }
        override suspend fun deleteManual(trackKey: String) { manual.remove(trackKey) }
        override suspend fun getTtml(platform: String, id: String) = ttml[platform to id]
        override suspend fun putTtml(entity: LyricTtmlCacheEntity) { ttml[entity.platform to entity.id] = entity }
        override suspend fun clearTtml() = ttml.clear()
    }

    @Test
    fun `raw cache stores result and falls back to stale on failure`() = runTest {
        val dao = FakeDao()
        val repo = LyricCacheRepository(dao, Gson())
        val payload = LyricMatchResult(
            platform = LyricPlatform.Netease,
            format = LyricFormat.YRC,
            content = "[1000,2000](0,1000,0)hi",
            translation = "[00:01.00]你好",
            extra = LyricMatchExtra(mid = "abc"),
        )
        var calls = 0
        val first = repo.withRawCache(LyricPlatform.Netease, "1") { calls++; payload }
        assertNotNull(first)
        assertEquals(1, calls)
        // Force stale by rewinding fetch time, then let the fetcher fail.
        dao.raw[LyricPlatform.Netease.wire to "1"] = dao.raw.values.first().copy(fetchedAt = 0L)
        val fallback = repo.withRawCache(LyricPlatform.Netease, "1") { calls++; null }
        assertNotNull(fallback)
        assertEquals(2, calls)
        assertEquals(payload.content, fallback?.content)
        assertEquals("abc", fallback?.extra?.mid)
    }

    @Test
    fun `manual match persists and clears by track key`() = runTest {
        val dao = FakeDao()
        val repo = LyricCacheRepository(dao, Gson())
        val match = LyricManualMatch(LyricCandidateSource.QqMusic, "123", "Song", "Artist", 200_000L)
        repo.setManualMatch("track-1", match)
        assertEquals(match, repo.getManualMatch("track-1"))
        repo.clearManualMatch("track-1")
        assertNull(repo.getManualMatch("track-1"))
    }

    @Test
    fun `match cache remembers extra and forgets mapping`() = runTest {
        val dao = FakeDao()
        val repo = LyricCacheRepository(dao, Gson())
        repo.setMatch("fp", LyricPlatform.QqMusic, "42", LyricMatchExtra(mid = "mid-42"))
        val row = repo.getMatch("fp", LyricPlatform.QqMusic)
        assertNotNull(row)
        assertTrue(row!!.extra?.contains("mid-42") == true)
        repo.forgetMatch("fp", LyricPlatform.QqMusic)
        assertNull(repo.getMatch("fp", LyricPlatform.QqMusic))
    }
}
