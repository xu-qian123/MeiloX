package com.ljyh.mei.utils.lyric.match

import com.ljyh.mei.utils.lyric.match.providers.LyricMatchSourceProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LyricMatcherTest {
    private val request = LyricMatchRequest("Song Artist", "Song", "Artist", manualSearch = true)

    private fun candidate(source: LyricMatchSource) = LyricMatchCandidate(
        id = source.name, source = source, title = "Song", artist = "Artist",
        lyrics = "[00:01.00]First\n[00:03.00]Second",
    )

    private fun provider(
        source: LyricMatchSource,
        search: suspend () -> List<LyricMatchCandidate>,
    ) = object : LyricMatchSourceProvider {
        override val source = source
        override suspend fun search(request: LyricMatchRequest) = search()
    }

    @Test
    fun fastSourceIsDisplayedWhileAnotherSourceIsStillWaiting() = runBlocking {
        withTimeout(5_000) {
            val slowStarted = CompletableDeferred<Unit>()
            val releaseSlow = CompletableDeferred<Unit>()
            val slow = provider(LyricMatchSource.AMLL_TTML) {
                slowStarted.complete(Unit)
                releaseSlow.await()
                listOf(candidate(LyricMatchSource.AMLL_TTML))
            }
            val fast = provider(LyricMatchSource.QQ_MUSIC) {
                slowStarted.await()
                listOf(candidate(LyricMatchSource.QQ_MUSIC))
            }
            val matcher = LyricMatcher(listOf(slow, fast).associateBy { it.source })
            val updates = Channel<List<RankedLyricMatch>>(Channel.UNLIMITED)
            val result = async { matcher.matchLyrics(request) { updates.send(it) } }
            try {
                assertEquals(LyricMatchSource.QQ_MUSIC, updates.receive().single().candidate.source)
                assertFalse(result.isCompleted)
                releaseSlow.complete(Unit)
                assertEquals(2, result.await().size)
                assertEquals(2, updates.receive().size)
            } finally {
                releaseSlow.complete(Unit)
                result.cancel()
                updates.close()
            }
        }
    }

    @Test
    fun cancellingSearchCancelsItsSourceRequests() = runBlocking {
        withTimeout(5_000) {
            val started = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            val source = provider(LyricMatchSource.QQ_MUSIC) {
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    cancelled.complete(Unit)
                }
            }
            val matcher = LyricMatcher(mapOf(source.source to source))
            val result = async { matcher.matchLyrics(request) }
            started.await()
            result.cancelAndJoin()
            cancelled.await()
            assertEquals(true, result.isCancelled)
        }
    }

    @Test
    fun failingSourceDoesNotDiscardOtherResults() = runBlocking {
        val failed = provider(LyricMatchSource.AMLL_TTML) { error("Unavailable") }
        val good = provider(LyricMatchSource.QQ_MUSIC) { listOf(candidate(LyricMatchSource.QQ_MUSIC)) }
        val matcher = LyricMatcher(listOf(failed, good).associateBy { it.source })
        assertEquals(LyricMatchSource.QQ_MUSIC, matcher.matchLyrics(request).single().candidate.source)
    }
}
