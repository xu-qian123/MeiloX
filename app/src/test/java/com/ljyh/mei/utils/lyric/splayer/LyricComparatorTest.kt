package com.ljyh.mei.utils.lyric.splayer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricComparatorTest {
    private fun lines(vararg items: Pair<String, Long>) =
        items.map { ParsedMainLine(text = it.first, startMs = it.second, endMs = it.second + 2000) }

    private val baseline = lines(
        "第一句话在这里" to 1000L,
        "第二句话也在这里" to 3000L,
        "第三句开始唱起来" to 5000L,
        "第四句慢慢接上来" to 7000L,
    )

    @Test
    fun `identical lyrics are same version`() {
        val result = LyricComparator.compareLyrics(baseline, baseline)
        assertEquals(LyricComparisonVerdict.Same, result.verdict)
    }

    @Test
    fun `uniformly shifted lyrics are detected with offset`() {
        val shifted = baseline.map { it.copy(startMs = it.startMs + 2000L) }
        val result = LyricComparator.compareLyrics(baseline, shifted)
        assertEquals(LyricComparisonVerdict.Shifted, result.verdict)
        assertEquals(2000L, result.offsetMs)
    }

    @Test
    fun `less than ten tokens is unknown`() {
        val short = lines("短句" to 1000L, "另一句" to 3000L)
        val result = LyricComparator.compareLyrics(short, short)
        assertEquals(LyricComparisonVerdict.Unknown, result.verdict)
    }

    @Test
    fun `unrelated content is different`() {
        val other = lines(
            "完全不同的一句歌词" to 1000L,
            "这里也是另外的内容" to 3000L,
            "再看一眼别的东西" to 5000L,
            "最后一句也不相同" to 7000L,
        )
        val result = LyricComparator.compareLyrics(baseline, other)
        assertEquals(LyricComparisonVerdict.Different, result.verdict)
        assertTrue(result.baselineCoverage < 0.6)
    }
}
