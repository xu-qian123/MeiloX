package com.ljyh.mei.utils.lyric

import com.ljyh.mei.ui.model.LyricData
import com.ljyh.mei.ui.model.LyricSource

fun createDefaultLyricData(
    message: String,
    isPureMusic: Boolean = false,
    source: LyricSource = LyricSource.Empty
): LyricData {
    return LyricData(
        isVerbatim = false,
        isPureMusic = isPureMusic,
        source = source,
        lyricLine = LRCParser.parse("[00:00.00]${message}", null)
    )
}

fun String.parseAsTime(): Int {
    fun parseSecondsAndMillis(part: String): Int {
        val timeParts = part.split('.', limit = 2)
        val seconds = timeParts[0].toIntOrNull()?.times(1000) ?: 0
        if (timeParts.size == 1) return seconds
        val millisStr = timeParts[1]
        val normalizedMillisStr = millisStr.padEnd(3, '0').substring(0, 3)
        val millis = normalizedMillisStr.toIntOrNull() ?: 0
        return seconds + millis
    }

    return try {
        val parts = this.split(":")
        when (parts.size) {
            3 -> {
                if (parts[2].contains('.')) {
                    val hours = parts[0].toIntOrNull()?.times(3600 * 1000) ?: 0
                    val minutes = parts[1].toIntOrNull()?.times(60 * 1000) ?: 0
                    val secondsAndMillis = parseSecondsAndMillis(parts[2])
                    hours + minutes + secondsAndMillis
                } else {
                    val minutes = parts[0].toIntOrNull()?.times(60 * 1000) ?: 0
                    val seconds = parts[1].toIntOrNull()?.times(1000) ?: 0
                    val centis = parts[2].toIntOrNull()?.times(10) ?: 0
                    minutes + seconds + centis
                }
            }
            2 -> {
                val minutes = parts[0].toIntOrNull()?.times(60 * 1000) ?: 0
                val secondsAndMillis = parseSecondsAndMillis(parts[1])
                minutes + secondsAndMillis
            }
            1 -> parseSecondsAndMillis(parts[0])
            else -> 0
        }
    } catch (_: Exception) {
        0
    }
}
