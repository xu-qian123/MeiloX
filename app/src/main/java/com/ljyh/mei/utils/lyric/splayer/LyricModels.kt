package com.ljyh.mei.utils.lyric.splayer

/** Formats understood by SPlayer-Next's lyric pipeline. */
enum class LyricFormat(val wire: String, val supported: Boolean) {
    TTML("ttml", true),
    LYS("lys", false),
    QRC("qrc", true),
    KRC("krc", true),
    YRC("yrc", true),
    LRC("lrc", true),
    ASS("ass", false),
    SRT("srt", false);

    companion object {
        fun fromWire(value: String?): LyricFormat? =
            entries.firstOrNull { it.wire.equals(value, ignoreCase = true) || it.name.equals(value, ignoreCase = true) }
    }
}

/** SPlayer's default format priority (highest first). */
val defaultLyricFormatOrder: List<LyricFormat> = listOf(
    LyricFormat.TTML,
    LyricFormat.LYS,
    LyricFormat.QRC,
    LyricFormat.KRC,
    LyricFormat.YRC,
    LyricFormat.LRC,
    LyricFormat.ASS,
    LyricFormat.SRT,
)

/** Formats currently renderable by MeiloX's existing parsers. */
val supportedLyricFormatOrder: List<LyricFormat> =
    defaultLyricFormatOrder.filter { it.supported }

enum class LyricSourceType { External, Embedded, Online }

enum class LyricPlatform(val wire: String) {
    Netease("netease"),
    QqMusic("qqmusic"),
    Kugou("kugou");

    companion object {
        fun fromWire(value: String?): LyricPlatform? =
            entries.firstOrNull { it.wire.equals(value, ignoreCase = true) }
    }
}

/** User preference for online lyric source. */
enum class LyricSourcePreference(val storage: String) {
    Auto("auto"),
    Netease("netease"),
    QqMusic("qqmusic"),
    Kugou("kugou"),
    Self("self");

    val platform: LyricPlatform?
        get() = when (this) {
            Netease -> LyricPlatform.Netease
            QqMusic -> LyricPlatform.QqMusic
            Kugou -> LyricPlatform.Kugou
            Auto, Self -> null
        }

    companion object {
        fun fromStorage(value: String?): LyricSourcePreference = when (value?.lowercase()) {
            "netease", "cloud_music" -> Netease
            "qqmusic", "qq_music" -> QqMusic
            "kugou" -> Kugou
            "self" -> Self
            // Old enum stored Automatic / AMLL_TTML. Both migrate to auto.
            else -> Auto
        }
    }
}

data class LyricTrack(
    /** Platform that owns the playable track, null for local files. */
    val source: LyricPlatform?,
    val id: String,
    val extId: String? = null,
    val title: String,
    val artists: List<String>,
    val album: String = "",
    val durationMs: Long = 0L,
    val isLocal: Boolean = false,
    /** Stable app key used for local song lookup / caches. */
    val trackKey: String = id,
) {
    val artistText: String get() = artists.joinToString(" / ")
}

data class LyricMatchExtra(
    /** QQ Music song mid, used for AMLL TTML DB lookups. */
    val mid: String? = null,
)

/** Raw lyric payload returned by a platform or local source. */
data class LyricMatchResult(
    val platform: LyricPlatform?,
    val format: LyricFormat,
    val content: String,
    val translation: String? = null,
    val translationFormat: LyricFormat? = null,
    val romaji: String? = null,
    val romajiFormat: LyricFormat? = null,
    val extra: LyricMatchExtra? = null,
    val pureMusic: Boolean = false,
)

/** Unified raw lyric input handed to the display adapter. */
data class LyricInput(
    val content: String,
    val format: LyricFormat? = null,
    val translation: String? = null,
    val translationFormat: LyricFormat? = null,
    val romaji: String? = null,
    val romajiFormat: LyricFormat? = null,
)

data class LyricSourceInfo(
    val source: LyricSourceType,
    val format: LyricFormat,
    val wordTimed: Boolean = false,
    /** Only meaningful for source=Online. */
    val platform: LyricPlatform? = null,
    /** Correction added to lyric timestamps (same convention as SPlayer). */
    val timeShiftMs: Long = 0L,
    val pureMusic: Boolean = false,
)

data class OnlineLyric(
    val source: LyricSourceInfo,
    val input: LyricInput,
)

data class ResolvedLyric(
    val source: LyricSourceInfo,
    val input: LyricInput,
    /** User manual match: never upgraded by TTML overlay. */
    val pinned: Boolean = false,
)

data class LyricCandidate(
    val name: String,
    val artist: String,
    val album: String? = null,
    val durationMs: Long? = null,
    val id: String,
    val mid: String? = null,
)

enum class LyricCandidateTag { Name, Artist, Duration }

enum class LyricCandidateSource(val wire: String) {
    Netease("netease"),
    QqMusic("qqmusic"),
    Kugou("kugou"),
    Ttml("ttml");

    val platform: LyricPlatform?
        get() = when (this) {
            Netease -> LyricPlatform.Netease
            QqMusic -> LyricPlatform.QqMusic
            Kugou -> LyricPlatform.Kugou
            Ttml -> null
        }

    companion object {
        fun fromWire(value: String?): LyricCandidateSource? = when (value?.lowercase()) {
            "netease", "cloud_music" -> Netease
            "qqmusic", "qq_music" -> QqMusic
            "kugou" -> Kugou
            "ttml", "amll", "amll_ttml" -> Ttml
            else -> null
        }

        fun fromPlatform(platform: LyricPlatform): LyricCandidateSource = when (platform) {
            LyricPlatform.Netease -> Netease
            LyricPlatform.QqMusic -> QqMusic
            LyricPlatform.Kugou -> Kugou
        }
    }
}

data class LyricSearchCandidate(
    val platform: LyricCandidateSource,
    val id: String,
    val name: String,
    val artist: String,
    val album: String? = null,
    val durationMs: Long? = null,
    val tags: Set<LyricCandidateTag> = emptySet(),
    val best: Boolean = false,
    val autoMatched: Boolean = false,
)

data class LyricManualMatch(
    val platform: LyricCandidateSource,
    val id: String,
    val name: String,
    val artist: String,
    val durationMs: Long? = null,
)

/** Snapshot of all lyric loading preferences. */
data class LyricSettings(
    val sourcePreference: LyricSourcePreference = LyricSourcePreference.Auto,
    val sourceOrder: List<LyricPlatform> = listOf(
        LyricPlatform.Netease,
        LyricPlatform.QqMusic,
        LyricPlatform.Kugou,
    ),
    val formatOrder: List<LyricFormat> = supportedLyricFormatOrder,
    val smartPreferOnline: Boolean = true,
    val enableOnlineTtml: Boolean = false,
    val amllDbServer: String = "",
    val enableLocalRepo: Boolean = false,
    val localRepoDirs: List<String> = emptyList(),
) {
    fun formatRank(format: LyricFormat): Int {
        val index = formatOrder.indexOf(format)
        return if (index == -1) Int.MAX_VALUE else index
    }

    fun isBetterFormat(candidate: LyricFormat, current: LyricFormat?): Boolean {
        if (current == null) return true
        val currentRank = formatRank(current)
        val candidateRank = formatRank(candidate)
        return candidateRank < currentRank
    }
}
