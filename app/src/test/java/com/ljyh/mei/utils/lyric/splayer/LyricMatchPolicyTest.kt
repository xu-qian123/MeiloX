package com.ljyh.mei.utils.lyric.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricMatchPolicyTest {
    private val track = LyricTrack(
        source = LyricPlatform.Netease,
        id = "123",
        title = "光年之外",
        artists = listOf("G.E.M. 邓紫棋"),
        album = "光年之外",
        durationMs = 235_000L,
    )

    @Test
    fun `normalization strips punctuation and case`() {
        assertEquals("光年之外gem邓紫棋", LyricMatchPolicy.normalize("光年之外 (G.E.M. 邓紫棋)"))
        assertEquals("hello", LyricMatchPolicy.normalize("  HELLO!  "))
    }

    @Test
    fun `pickBestCandidate prefers exact title and artist`() {
        val candidates = listOf(
            LyricCandidate("光年之外 (Live)", "G.E.M. 邓紫棋", "光年之外", 235_000L, "1"),
            LyricCandidate("光年之外", "G.E.M. 邓紫棋", "光年之外", 236_000L, "2"),
            LyricCandidate("光年之外", "Other Singer", "Other", 235_000L, "3"),
        )
        val best = LyricMatchPolicy.pickBestCandidate(candidates, track)
        assertNotNull(best)
        assertEquals("2", best?.id)
    }

    @Test
    fun `pickBestCandidate rejects duration far apart`() {
        val candidates = listOf(
            LyricCandidate("光年之外", "G.E.M. 邓紫棋", "光年之外", 400_000L, "1"),
        )
        assertNull(LyricMatchPolicy.pickBestCandidate(candidates, track))
    }

    @Test
    fun `pickBestCandidate rejects unrelated artist`() {
        val candidates = listOf(
            LyricCandidate("光年之外", "Somebody Else", "光年之外", 235_000L, "1"),
        )
        assertNull(LyricMatchPolicy.pickBestCandidate(candidates, track))
    }

    @Test
    fun `pickBestCandidate rejects too-short title substring`() {
        val longTrack = track.copy(title = "一首非常非常非常长的歌曲名字")
        val candidates = listOf(
            LyricCandidate("歌", "G.E.M. 邓紫棋", "", 235_000L, "1"),
        )
        assertNull(LyricMatchPolicy.pickBestCandidate(candidates, longTrack))
    }

    @Test
    fun `candidate tags reflect name artist duration`() {
        val candidate = LyricCandidate("光年之外", "G.E.M. 邓紫棋", "光年之外", 236_000L, "1")
        val tags = LyricMatchPolicy.getCandidateTags(candidate, track)
        assertTrue(LyricCandidateTag.Name in tags)
        assertTrue(LyricCandidateTag.Artist in tags)
        assertTrue(LyricCandidateTag.Duration in tags)
    }

    @Test
    fun `fingerprint buckets duration and includes artists`() {
        val a = LyricFingerprint.buildFingerprint(track)
        val b = LyricFingerprint.buildFingerprint(track.copy(durationMs = 237_000L))
        val c = LyricFingerprint.buildFingerprint(track.copy(durationMs = 250_000L))
        assertEquals(a, b)
        assertTrue(a.startsWith("v2|"))
        assertTrue(a != c)
    }
}
