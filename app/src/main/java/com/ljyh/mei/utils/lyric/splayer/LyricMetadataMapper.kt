package com.ljyh.mei.utils.lyric.splayer

import com.ljyh.mei.data.model.MediaMetadata
import com.ljyh.mei.data.model.stableKey

/** Converts MeiloX's player metadata into SPlayer-Next's Track shape. */
fun MediaMetadata.toLyricTrack(): LyricTrack {
    val appKey = stableKey()
    val artists = artists.map { it.name }.filter { it.isNotBlank() }
    return if (isLocal) {
        LyricTrack(
            source = null,
            id = appKey,
            extId = null,
            title = title,
            artists = artists,
            album = album.title,
            durationMs = duration,
            isLocal = true,
            trackKey = appKey,
        )
    } else {
        LyricTrack(
            source = LyricPlatform.Netease,
            id = id.toString(),
            extId = null,
            title = title,
            artists = artists,
            album = album.title,
            durationMs = duration,
            isLocal = false,
            trackKey = appKey,
        )
    }
}
