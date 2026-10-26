package com.ljyh.mei.utils.lyric.match.providers

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope

/** Manual search may fan out; playback fallback retains its original sequential workload. */
internal suspend fun <T, R : Any> fetchLyricDetails(
    items: List<T>,
    manualSearch: Boolean,
    fetch: suspend (T) -> R?,
): List<R> {
    suspend fun fetchSafely(item: T): R? = try {
        fetch(item)
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }
    if (!manualSearch) return items.mapNotNull { fetchSafely(it) }
    return supervisorScope {
        items.map { item -> async(Dispatchers.IO) { fetchSafely(item) } }
            .awaitAll().filterNotNull()
    }
}
