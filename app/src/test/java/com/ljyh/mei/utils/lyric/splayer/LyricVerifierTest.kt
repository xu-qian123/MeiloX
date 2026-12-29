package com.ljyh.mei.utils.lyric.splayer

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class LyricVerifierTest {
    private val track = LyricTrack(
        source = LyricPlatform.Netease,
        id = "1",
        title = "Song",
        artists = listOf("Artist"),
        durationMs = 200_000L,
    )

    private val baseline = listOf(
        ParsedMainLine("第一句歌词内容", 1000L, 2500L),
        ParsedMainLine("第二句歌词内容", 3000L, 4500L),
        ParsedMainLine("第三句歌词内容", 5000L, 6500L),
        ParsedMainLine("第四句歌词内容", 7000L, 8500L),
    )

    private fun online(lines: List<ParsedMainLine>, platform: LyricPlatform = LyricPlatform.QqMusic): OnlineLyric =
        OnlineLyric(
            source = LyricSourceInfo(LyricSourceType.Online, LyricFormat.QRC, true, platform),
            input = LyricInput("[1000,2000]第一句歌词内容", LyricFormat.QRC),
        )

    @Test
    fun `same version is accepted`() = runTest {
        val candidate = online(baseline)
        val accepted = LyricVerifier.verifyCandidate(baseline, baseline, candidate, track) {}
        assertNotNull(accepted)
        assertEquals(0L, accepted?.source?.timeShiftMs)
    }

    @Test
    fun `shifted candidate gets negative offset correction`() = runTest {
        val shifted = baseline.map { it.copy(startMs = it.startMs + 2000L) }
        val candidate = online(shifted)
        val accepted = LyricVerifier.verifyCandidate(baseline, shifted, candidate, track) {}
        assertNotNull(accepted)
        assertEquals(-2000L, accepted?.source?.timeShiftMs)
    }

    @Test
    fun `different version is rejected and forgets mapping`() = runTest {
        var forgot: LyricPlatform? = null
        val other = listOf(
            ParsedMainLine("完全不同的第一句", 1000L, 2000L),
            ParsedMainLine("完全不同的第二句", 3000L, 4000L),
            ParsedMainLine("完全不同的第三句", 5000L, 6000L),
            ParsedMainLine("完全不同的第四句", 7000L, 8000L),
        )
        val accepted = LyricVerifier.verifyCandidate(baseline, other, online(other), track) { forgot = it }
        assertNull(accepted)
        assertEquals(LyricPlatform.QqMusic, forgot)
    }

    @Test
    fun `shift beyond ten seconds is rejected`() = runTest {
        val shifted = baseline.map { it.copy(startMs = it.startMs + 12_000L) }
        val accepted = LyricVerifier.verifyCandidate(baseline, shifted, online(shifted), track) {}
        assertNull(accepted)
    }
}
