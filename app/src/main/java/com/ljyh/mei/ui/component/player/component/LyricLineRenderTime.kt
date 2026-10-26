package com.ljyh.mei.ui.component.player.component

/** lyrics-ui 1.0.19's simple float animation lasts 700 ms; retain its full tail. */
internal fun lyricLineRenderTime(positionMs: Int, startMs: Int, endMs: Int): Int {
    val start = startMs.toLong() - 700L
    val end = maxOf(startMs, endMs).toLong() + 700L
    return positionMs.toLong().coerceIn(start, end)
        .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
}
