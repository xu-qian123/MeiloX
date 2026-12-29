package com.ljyh.mei.utils.lyric.splayer

import com.ljyh.mei.ui.model.LyricSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricParserAdapterTest {
    @Test
    fun `parses lrc and yrc with existing parsers`() {
        val lrc = "[00:01.00]hello\n[00:03.50]world"
        val lrcLines = LyricParserAdapter.parseMainLines(LyricFormat.LRC, lrc)
        assertEquals(2, lrcLines.size)
        assertEquals(1000L, lrcLines[0].startMs)

        val yrc = "[1000,2000](0,1000,0)你(1000,1000,0)好"
        val yrcLines = LyricParserAdapter.parseMainLines(LyricFormat.YRC, yrc)
        assertEquals(1, yrcLines.size)
        assertEquals("你好", yrcLines[0].text)
    }

    @Test
    fun `toUiLyricData maps online platform to UI source`() {
        val resolved = ResolvedLyric(
            source = LyricSourceInfo(
                source = LyricSourceType.Online,
                format = LyricFormat.LRC,
                platform = LyricPlatform.Netease,
            ),
            input = LyricInput("[00:01.00]hello\n[00:03.00]world", LyricFormat.LRC),
        )
        val data = LyricParserAdapter.toUiLyricData(resolved)
        assertNotNull(data)
        assertEquals(LyricSource.NetEaseCloudMusic, data?.source)
        assertEquals(2, data?.lyricLine?.lines?.size)
    }

    @Test
    fun `toUiLyricData maps external source to local`() {
        val resolved = ResolvedLyric(
            source = LyricSourceInfo(LyricSourceType.External, LyricFormat.LRC),
            input = LyricInput("[00:01.00]hello", LyricFormat.LRC),
        )
        val data = LyricParserAdapter.toUiLyricData(resolved)
        assertNotNull(data)
        assertEquals(LyricSource.Local, data?.source)
    }

    @Test
    fun `word timing is detected from parsed lines`() {
        val yrc = "[1000,2000](0,1000,0)你(1000,1000,0)好"
        val synced = LyricParserAdapter.parseSyncedLyrics(LyricFormat.YRC, yrc)
        assertTrue(synced != null && LyricParserAdapter.hasWordTiming(synced))
    }

    @Test
    fun `online metadata-only lyric response is rejected`() {
        val creditOnly = """{"t":-1,"c":[{"tx":"作曲: "},{"tx":"误"}]}"""
        val resolved = ResolvedLyric(
            source = LyricSourceInfo(
                source = LyricSourceType.Online,
                format = LyricFormat.LRC,
                platform = LyricPlatform.Netease,
            ),
            input = LyricInput(creditOnly, LyricFormat.LRC),
        )
        assertNull(LyricParserAdapter.toUiLyricData(resolved, durationMs = 150_910L))
        assertTrue(LyricParserAdapter.parseMainLines(LyricFormat.LRC, creditOnly).isEmpty())
    }

    @Test
    fun `local plain text lyric still uses pseudo lrc fallback`() {
        val resolved = ResolvedLyric(
            source = LyricSourceInfo(LyricSourceType.External, LyricFormat.LRC),
            input = LyricInput("first line\nsecond line", LyricFormat.LRC),
        )
        val data = LyricParserAdapter.toUiLyricData(resolved, durationMs = 10_000L)
        assertNotNull(data)
        assertEquals(2, data?.lyricLine?.lines?.size)
    }
}
