package com.ljyh.mei.utils.lyric.splayer

import com.ljyh.mei.ui.model.LyricData
import com.ljyh.mei.ui.model.LyricSource
import com.ljyh.mei.utils.lyric.EnhancedLRCParser
import com.ljyh.mei.utils.lyric.LRCParser
import com.ljyh.mei.utils.lyric.QRCParser
import com.ljyh.mei.utils.lyric.TTMLParser
import com.ljyh.mei.utils.lyric.YRCParser
import com.ljyh.mei.utils.lyric.edit.LyricFormatDetector
import com.ljyh.mei.utils.lyric.edit.normalizeLegacyLrcTimestamps
import com.mocharealm.accompanist.lyrics.core.model.ISyncedLine
import com.mocharealm.accompanist.lyrics.core.model.SyncedLyrics
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeLine
import com.mocharealm.accompanist.lyrics.core.model.synced.SyncedLine

data class ParsedMainLine(
    val text: String,
    val startMs: Long,
    val endMs: Long,
)

/** Adapter between SPlayer-style raw lyric payloads and MeiloX's existing parsers/UI model. */
object LyricParserAdapter {
    private val enhancedTagRegex = Regex("""<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>""")

    fun parseSyncedLyrics(
        format: LyricFormat?,
        raw: String,
        translation: String? = null,
        romanization: String? = null,
        durationMs: Long = 0L,
        allowPlainFallback: Boolean = false,
    ): SyncedLyrics? {
        if (raw.isBlank()) return null
        val normalized = normalizeLegacyLrcTimestamps(raw)
        val translated = translation?.takeIf { it.isNotBlank() }?.let(::normalizeLegacyLrcTimestamps)
        val roma = romanization?.takeIf { it.isNotBlank() }?.let(::normalizeLegacyLrcTimestamps)
        val effectiveFormat = format ?: LyricFormatTools.detect(normalized, LyricFormat.LRC)
        val parsed = runCatching {
            when (effectiveFormat) {
                LyricFormat.TTML -> TTMLParser().parse(normalized)
                LyricFormat.YRC, LyricFormat.KRC -> YRCParser.parse(normalized, translated, roma)
                LyricFormat.QRC -> QRCParser.parse(normalized, translated, roma)
                LyricFormat.LRC -> {
                    if (enhancedTagRegex.containsMatchIn(normalized)) {
                        EnhancedLRCParser.parse(normalized, translated, roma)
                    } else {
                        LRCParser.parse(normalized, translated, roma)
                    }
                }
                // LYS/ASS/SRT are not supported by the retained parsers; fail gracefully.
                else -> null
            }
        }.getOrNull()
        if (parsed != null && parsed.lines.isNotEmpty()) return parsed
        if (!allowPlainFallback) return null

        // Local plain-text lyrics (sidecar/embedded/repo) may have no timestamps at all.
        // Online platform responses with only credit JSON must NOT become pseudo-LRC lines.
        return runCatching {
            LyricFormatDetector.parseForDisplay(
                raw = normalized,
                translatedLyrics = translated,
                durationMs = durationMs,
                romanizationLyrics = roma,
            )?.lyricLine
        }.getOrNull()?.takeIf { it.lines.isNotEmpty() }
    }

    fun parseMainLines(
        format: LyricFormat,
        content: String,
    ): List<ParsedMainLine> {
        val synced = parseSyncedLyrics(format, content) ?: return emptyList()
        return extractMainLines(synced)
    }

    fun extractMainLines(synced: SyncedLyrics): List<ParsedMainLine> =
        synced.lines.mapNotNull { line -> toMainLine(line) }.sortedBy { it.startMs }

    private fun toMainLine(line: ISyncedLine): ParsedMainLine? {
        val karaoke = line as? KaraokeLine
        if (karaoke is KaraokeLine.AccompanimentKaraokeLine) return null
        val start = line.start.toLong()
        val end = line.end.toLong()
        if (karaoke != null) {
            val text = karaoke.syllables.joinToString("") { it.content }
            if (text.isBlank()) return null
            return ParsedMainLine(text = text, startMs = start, endMs = end)
        }
        val syncedLine = line as? SyncedLine
        val text = syncedLine?.content.orEmpty()
        if (text.isBlank()) return null
        return ParsedMainLine(text = text, startMs = start, endMs = end)
    }

    fun hasWordTiming(synced: SyncedLyrics): Boolean =
        synced.lines.any { line ->
            val karaoke = line as? KaraokeLine ?: return@any false
            if (karaoke is KaraokeLine.AccompanimentKaraokeLine) return@any false
            val timed = karaoke.syllables.filter { it.end > it.start }
            timed.size >= 2 && timed.map { it.start }.distinct().size > 1
        }

    fun toUiLyricData(
        resolved: ResolvedLyric,
        durationMs: Long = 0L,
        pureMusic: Boolean = false,
    ): LyricData? {
        val input = resolved.input
        val synced = parseSyncedLyrics(
            format = resolved.source.format,
            raw = input.content,
            translation = input.translation,
            romanization = input.romaji,
            durationMs = durationMs,
            allowPlainFallback = resolved.source.source != LyricSourceType.Online,
        ) ?: return null
        if (synced.lines.isEmpty()) return null
        val uiSource = when (resolved.source.source) {
            LyricSourceType.External, LyricSourceType.Embedded -> LyricSource.Local
            LyricSourceType.Online -> when (resolved.source.platform) {
                LyricPlatform.Netease -> LyricSource.NetEaseCloudMusic
                LyricPlatform.QqMusic -> LyricSource.QQMusic
                LyricPlatform.Kugou -> LyricSource.Kugou
                null -> LyricSource.AM
            }
        }
        val isVerbatim = resolved.source.format in setOf(
            LyricFormat.TTML,
            LyricFormat.YRC,
            LyricFormat.QRC,
            LyricFormat.KRC,
        ) || hasWordTiming(synced)
        return LyricData(
            isVerbatim = isVerbatim,
            isPureMusic = pureMusic || resolved.source.pureMusic,
            source = uiSource,
            lyricLine = synced,
            rawLyrics = input.content,
            rawTranslation = input.translation,
        )
    }
}
