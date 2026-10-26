package com.ljyh.mei.utils.lyric.match

import com.ljyh.mei.utils.lyric.match.providers.fetchLyricDetails
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricDetailRequestsTest {
    @Test
    fun automaticFallbackFinishesEachDetailBeforeStartingTheNext() = runBlocking {
        val events = mutableListOf<String>()
        val result = fetchLyricDetails(listOf(1, 2, 3), manualSearch = false) {
            events += "start $it"
            kotlinx.coroutines.yield()
            events += "end $it"
            it
        }
        assertEquals(listOf(1, 2, 3), result)
        assertEquals(listOf("start 1", "end 1", "start 2", "end 2", "start 3", "end 3"), events)
    }

    @Test
    fun manualSearchStartsDetailsTogetherAndPreservesResultOrder() = runBlocking {
        withTimeout(5_000) {
            val started = Channel<Int>(Channel.UNLIMITED)
            val release = CompletableDeferred<Unit>()
            val result = async {
                fetchLyricDetails(listOf(1, 2, 3), manualSearch = true) {
                    started.send(it)
                    release.await()
                    it
                }
            }
            try {
                val allStarted = List(3) { started.receive() }.toSet()
                assertEquals(setOf(1, 2, 3), allStarted)
                assertTrue(!result.isCompleted)
                release.complete(Unit)
                assertEquals(listOf(1, 2, 3), result.await())
            } finally {
                release.complete(Unit)
                result.cancel()
                started.close()
            }
        }
    }
}
