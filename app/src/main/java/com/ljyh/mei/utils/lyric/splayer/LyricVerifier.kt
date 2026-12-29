package com.ljyh.mei.utils.lyric.splayer

import com.ljyh.mei.utils.lyric.edit.toSimplifiedChinese
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Candidate verification, ported from SPlayer-Next's `verifyCandidate`.
 * Only third-party lyrics from the same version as the baseline are accepted.
 */
object LyricVerifier {
    const val MAX_AUTO_SHIFT_MS = 10_000L

    suspend fun verifyCandidate(
        baselineLines: List<ParsedMainLine>,
        candidateLines: List<ParsedMainLine>,
        candidate: OnlineLyric,
        track: LyricTrack,
        onForgetMatch: suspend (LyricPlatform) -> Unit,
    ): OnlineLyric? = withContext(Dispatchers.Default) {
        if (baselineLines.isEmpty() || candidateLines.isEmpty()) return@withContext null
        val metadata = LyricMatchMetadata(track.title, track.artists)
        var comparison = LyricComparator.compareLyrics(baselineLines, candidateLines, metadata)
        if (comparison.verdict == LyricComparisonVerdict.Different) {
            // Traditional/simplified Chinese differences are common between platforms.
            val baseSimplified = baselineLines.map { it.copy(text = toSimplifiedChinese(it.text)) }
            val candidateSimplified = candidateLines.map { it.copy(text = toSimplifiedChinese(it.text)) }
            comparison = LyricComparator.compareLyrics(baseSimplified, candidateSimplified, metadata)
        }
        when (comparison.verdict) {
            LyricComparisonVerdict.Same -> return@withContext candidate
            LyricComparisonVerdict.Shifted -> {
                if (abs(comparison.offsetMs) <= MAX_AUTO_SHIFT_MS) {
                    return@withContext candidate.copy(
                        source = candidate.source.copy(timeShiftMs = -comparison.offsetMs),
                    )
                }
            }
            LyricComparisonVerdict.Different -> {
                val platform = candidate.source.platform
                if (platform != null) onForgetMatch(platform)
            }
            LyricComparisonVerdict.Unknown -> Unit
        }
        null
    }
}
