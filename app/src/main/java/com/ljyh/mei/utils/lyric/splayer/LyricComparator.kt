package com.ljyh.mei.utils.lyric.splayer

import java.text.Normalizer

data class LyricMatchMetadata(
    val title: String? = null,
    val artists: List<String> = emptyList(),
)

enum class LyricComparisonVerdict { Same, Shifted, Different, Unknown }

data class LyricComparison(
    val verdict: LyricComparisonVerdict,
    val baselineCoverage: Double,
    val candidateCoverage: Double,
    val offsetMs: Long,
    val offsetSpreadMs: Long,
)

/**
 * Lyric version comparison ported from SPlayer's lyric-kit compareLyrics.
 * 误拒只会保留基准歌词，误判会显示错误歌词，因此阈值偏严。
 */
object LyricComparator {
    private const val MIN_BASELINE_TOKENS = 10
    private const val MAX_ALIGN_CELLS = 16_000_000
    private const val MIN_BASELINE_COVERAGE = 0.6
    private const val MIN_CANDIDATE_COVERAGE = 0.4
    private const val MIN_ANCHORS = 3
    private const val MAX_OFFSET_SPREAD_MS = 3_000L
    private const val MIN_SHIFT_MS = 1_000L
    private const val MAX_SHIFT_SPREAD_MS = 1_000L

    private const val ALIGN_DIAGONAL = 0
    private const val ALIGN_UP = 1
    private const val ALIGN_LEFT = 2

    private val fillerTokens: Set<String> = setOf(
        "啊", "嗯", "哦", "噢", "喔", "呀", "哎", "唉", "呃", "哈", "啦", "呵", "嘿",
        "ah", "hey", "hmm", "huh", "la", "mm", "na", "oh", "ooh", "uh", "um",
        "whoa", "woo", "wow", "yeah", "yo",
    )

    private val metadataRegexes = listOf(
        Regex("""(?:【.*?音乐人.*?】|\(.*?音乐人.*?\)|「.*?音乐人.*?」|（.*?音乐人.*?）|『.*?音乐人.*?』)"""),
        Regex(""".*?未经.*?不得.*?"""),
        Regex("""未经(?:授权|许可)"""),
        Regex("""^纯音乐，请欣赏$"""),
        Regex("""^此歌曲为没有填词的(?:纯音乐|DJ舞曲)，请您欣赏$"""),
        Regex("""^DJ音乐[，,]?\s*请(?:您)?欣赏$"""),
        Regex("""^本字幕由\s*TME\s*AI\s*技术生成[。.]?$"""),
        Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}"""),
    )

    private val metadataKeywords: Set<String> = setOf(
        "版权", "版权运营", "版权所有", "编曲", "编", "策划", "统筹", "出品", "出品方", "出品人",
        "词", "词曲", "词曲提供", "曲", "作词", "作曲", "监制", "制作人", "制作", "混音", "混缩",
        "母带", "录音", "录音师", "录音室", "和声", "和音", "演唱", "原唱", "翻唱", "发行", "发行方",
        "发行公司", "发行人", "推广", "营销", "宣发", "企划", "设计", "封面", "吉他", "贝斯",
        "鼓", "钢琴", "键盘", "弦乐", "大提琴", "小提琴", "中提琴", "二胡", "古筝", "笛子",
        "萨克斯", "指挥", "配唱", "配唱制作", "人声", "后期", "翻译", "校对", "演唱者", "歌名", "歌手",
        "Producer", "Composer", "Lyricist", "Arranger", "Arranged By", "Mixing Engineer", "Mixed by",
        "Mastered by", "Mastering Engineer", "Recording Engineer", "Recorded at", "Written by",
        "Published by", "Publisher", "Presented by", "Executive Producer", "Co-Producer",
        "Co-produced by", "A&R", "Vocals by", "Background Vocals", "Guitar", "Bass", "Drums",
        "Piano", "Strings", "OP", "SP", "Division", "Label", "Remix", "Remixer",
    )

    private val noColonSeparators = setOf(":", ",", ".", "!", "-", "_", "(", "[", "{", "【", "『", "「", "。", "·")

    fun compareLyrics(
        baseline: List<ParsedMainLine>,
        candidate: List<ParsedMainLine>,
        metadata: LyricMatchMetadata = LyricMatchMetadata(),
    ): LyricComparison {
        val base = tokenizeLines(baseline, metadata)
        val other = tokenizeLines(candidate, metadata)
        if (
            base.tokens.size < MIN_BASELINE_TOKENS ||
            base.tokens.size.toLong() * other.tokens.size.toLong() > MAX_ALIGN_CELLS
        ) {
            return LyricComparison(
                verdict = LyricComparisonVerdict.Unknown,
                baselineCoverage = 0.0,
                candidateCoverage = 0.0,
                offsetMs = 0L,
                offsetSpreadMs = 0L,
            )
        }

        val aligned = alignTokens(base.tokens, other.tokens)
        val pairsCount = aligned.size
        val baselineCoverage = pairsCount.toDouble() / base.tokens.size
        val candidateCoverage = if (other.tokens.isNotEmpty()) pairsCount.toDouble() / other.tokens.size else 0.0

        val offsets = ArrayList<Long>()
        for (pair in aligned) {
            val baseIndex = pair.first
            val otherIndex = pair.second
            val baseLine = base.tokenLines[baseIndex]
            val otherLine = other.tokenLines[otherIndex]
            if (baseIndex > 0 && base.tokenLines[baseIndex - 1] == baseLine) continue
            if (otherIndex > 0 && other.tokenLines[otherIndex - 1] == otherLine) continue
            val baseLineData = base.contentLines[baseLine]
            val otherLineData = other.contentLines[otherLine]
            offsets += otherLineData.startMs - baseLineData.startMs
        }
        offsets.sort()
        val lastOffsetIndex = offsets.size - 1
        val offsetMs = if (offsets.isNotEmpty()) offsets[offsets.size / 2] else 0L
        val offsetSpreadMs = if (lastOffsetIndex < 0) {
            0L
        } else {
            offsets[Math.floor(lastOffsetIndex * 0.8).toInt()] - offsets[Math.floor(lastOffsetIndex * 0.2).toInt()]
        }

        val verdict = when {
            baselineCoverage < MIN_BASELINE_COVERAGE || candidateCoverage < MIN_CANDIDATE_COVERAGE ->
                LyricComparisonVerdict.Different
            offsets.size < MIN_ANCHORS -> LyricComparisonVerdict.Unknown
            offsetSpreadMs > MAX_OFFSET_SPREAD_MS -> LyricComparisonVerdict.Different
            kotlin.math.abs(offsetMs) < MIN_SHIFT_MS -> LyricComparisonVerdict.Same
            offsetSpreadMs <= MAX_SHIFT_SPREAD_MS -> LyricComparisonVerdict.Shifted
            else -> LyricComparisonVerdict.Different
        }
        return LyricComparison(
            verdict = verdict,
            baselineCoverage = baselineCoverage,
            candidateCoverage = candidateCoverage,
            offsetMs = offsetMs,
            offsetSpreadMs = offsetSpreadMs,
        )
    }

    private data class Tokenized(
        val contentLines: List<ParsedMainLine>,
        val tokens: List<String>,
        val tokenLines: List<Int>,
    )

    private fun tokenizeLines(
        lines: List<ParsedMainLine>,
        metadata: LyricMatchMetadata,
    ): Tokenized {
        val contentLines = stripMetadata(lines, metadata)
        val tokens = ArrayList<String>()
        val tokenLines = ArrayList<Int>()
        contentLines.forEachIndexed { lineIndex, line ->
            val normalized = Normalizer.normalize(line.text, Normalizer.Form.NFKC)
                .lowercase()
                .replace("'", "")
                .replace("’", "")
                .replace("`", "")
            tokenize(normalized).forEach { token ->
                if (token !in fillerTokens) {
                    tokens += token
                    tokenLines += lineIndex
                }
            }
        }
        return Tokenized(contentLines, tokens, tokenLines)
    }

    private fun tokenize(text: String): List<String> {
        val result = ArrayList<String>()
        val word = StringBuilder()
        fun flush() {
            if (word.isNotEmpty()) {
                result += word.toString()
                word.clear()
            }
        }
        var index = 0
        while (index < text.length) {
            val cp = text.codePointAt(index)
            if (isCjk(cp)) {
                flush()
                result += String(Character.toChars(cp))
            } else if (Character.isLetterOrDigit(cp) || isMark(cp)) {
                word.appendCodePoint(cp)
            } else {
                flush()
            }
            index += Character.charCount(cp)
        }
        flush()
        return result
    }

    private fun isCjk(cp: Int): Boolean {
        val script = Character.UnicodeScript.of(cp)
        return script == Character.UnicodeScript.HAN ||
            script == Character.UnicodeScript.HIRAGANA ||
            script == Character.UnicodeScript.KATAKANA ||
            script == Character.UnicodeScript.HANGUL
    }

    private fun isMark(cp: Int): Boolean = when (Character.getType(cp).toByte()) {
        Character.NON_SPACING_MARK,
        Character.COMBINING_SPACING_MARK,
        Character.ENCLOSING_MARK,
        -> true
        else -> false
    }

    private fun alignTokens(baseline: List<String>, candidate: List<String>): List<Pair<Int, Int>> {
        val chapters = IntArray(baseline.size * candidate.size)
        var previous = IntArray(candidate.size + 1)
        var current = IntArray(candidate.size + 1)
        for (row in 1..baseline.size) {
            val rowOffset = (row - 1) * candidate.size
            for (col in 1..candidate.size) {
                val cell = rowOffset + col - 1
                if (baseline[row - 1] == candidate[col - 1]) {
                    current[col] = previous[col - 1] + 1
                    chapters[cell] = ALIGN_DIAGONAL
                } else if (previous[col] >= current[col - 1]) {
                    current[col] = previous[col]
                    chapters[cell] = ALIGN_UP
                } else {
                    current[col] = current[col - 1]
                    chapters[cell] = ALIGN_LEFT
                }
            }
            val swap = previous
            previous = current
            current = swap
        }
        val pairs = ArrayList<Pair<Int, Int>>()
        var row = baseline.size
        var col = candidate.size
        while (row > 0 && col > 0) {
            val direction = chapters[(row - 1) * candidate.size + col - 1]
            when (direction) {
                ALIGN_DIAGONAL -> {
                    row--
                    col--
                    pairs += row to col
                }
                ALIGN_UP -> row--
                else -> col--
            }
        }
        return pairs
    }

    private fun stripMetadata(
        lines: List<ParsedMainLine>,
        metadata: LyricMatchMetadata,
    ): List<ParsedMainLine> {
        val filtered = lines.filterNot { isMetadataLine(it.text) }
        val title = metadata.title?.let { LyricMatchPolicy.normalize(it) }.orEmpty()
        val artists = metadata.artists.map { LyricMatchPolicy.normalize(it) }.filter { it.isNotEmpty() }
        if (title.isEmpty() || artists.isEmpty()) return filtered
        var scanned = 0
        return filtered.filter { line ->
            if (scanned >= 5) return@filter true
            scanned++
            val normalized = LyricMatchPolicy.normalize(line.text)
            val hasTitle = title.isNotEmpty() && normalized.contains(title)
            val hasArtist = artists.any { it.isNotEmpty() && normalized.contains(it) }
            !(hasTitle && hasArtist)
        }
    }

    private fun isMetadataLine(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return false
        if (metadataRegexes.any { it.containsMatchIn(trimmed) }) return true
        val cleaned = cleanWrappingBrackets(trimmed)
        val colonIndex = cleaned.indexOfFirst { it == ':' || it == '：' }
        if (colonIndex >= 0) {
            val key = normalizeKeyword(cleanWrappingBrackets(cleaned.substring(0, colonIndex).trim()))
            if (key.isEmpty()) return false
            if (key in normalizedKeywords) return true
            for (kw in normalizedKeywords) {
                if (key.startsWith(kw)) {
                    val next = key.getOrNull(kw.length)
                    if (next == null || next == '/' || next == '&' || next == '、' || next == '+' || next in 'a'..'z') {
                        return true
                    }
                }
            }
            return false
        }
        val normalizedText = normalizeKeyword(cleaned)
        if (normalizedText.length >= 2 && normalizedText in normalizedKeywords) return true
        for (kw in normalizedKeywords) {
            if (kw.length < 2) continue
            if (normalizedText.startsWith(kw)) {
                val next = normalizedText.getOrNull(kw.length)
                if (next != null && next.toString() in noColonSeparators) return true
            }
        }
        return false
    }

    private val normalizedKeywords: Set<String> = metadataKeywords.map(::normalizeKeyword).toSet()

    private fun normalizeKeyword(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase().replace(Regex("""\s+"""), "")

    private fun cleanWrappingBrackets(text: String): String {
        var processed = text.trim()
        val pairs = listOf(
            "(" to ")", "（" to "）", "【" to "】", "[" to "]", "{" to "}", "『" to "』", "「" to "」",
        )
        var changed = true
        var loops = 0
        while (changed && loops < 5) {
            changed = false
            loops++
            for ((open, close) in pairs) {
                if (processed.startsWith(open)) {
                    if (processed.endsWith(close)) {
                        processed = processed.substring(open.length, processed.length - close.length).trim()
                        changed = true
                        break
                    }
                    val closeIndex = processed.indexOf(close)
                    if (closeIndex >= 0) {
                        val after = processed.substring(closeIndex + close.length).trim()
                        if (after.isNotEmpty()) {
                            processed = after
                            changed = true
                            break
                        }
                    }
                }
            }
        }
        return processed
    }
}
