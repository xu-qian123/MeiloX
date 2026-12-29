package com.ljyh.mei.ui.model

import com.mocharealm.accompanist.lyrics.core.model.SyncedLyrics

data class LyricData(
    val isVerbatim: Boolean = false,
    val isPureMusic: Boolean = false,
    val source: LyricSource = LyricSource.Empty,
    val lyricLine: SyncedLyrics,
    /** Raw text of the lyric source, when known. */
    val rawLyrics: String? = null,
    /** Raw translation text of the lyric source, when known. */
    val rawTranslation: String? = null,
)

enum class LyricSource {
    Empty,
    NetEaseCloudMusic,
    QQMusic,
    AM,
    Custom,
    Kugou,
    Local,
    Loading
}