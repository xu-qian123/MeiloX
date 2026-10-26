package com.ljyh.mei.utils.lyric.match

import com.ljyh.mei.utils.lyric.match.providers.AmllLyricProvider
import com.ljyh.mei.utils.lyric.match.providers.KugouLyricProvider
import com.ljyh.mei.utils.lyric.match.providers.LyricMatchSourceProvider
import com.ljyh.mei.utils.lyric.match.providers.NeteaseLyricProvider
import com.ljyh.mei.utils.lyric.match.providers.QqLyricProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Multi-source lyric matcher.
 *
 * Manual search merges every selected source and ranks the result;
 * the automatic word-timed fallback walks [automaticWordTimedLyricSourceOrder]
 * (AMLL first) and adopts the first HIGH-confidence word-timed candidate.
 */
@Singleton
class LyricMatcher internal constructor(
    private val providers: Map<LyricMatchSource, LyricMatchSourceProvider>,
) {
    @Inject
    constructor(
        amllLyricProvider: AmllLyricProvider,
        kugouLyricProvider: KugouLyricProvider,
        neteaseLyricProvider: NeteaseLyricProvider,
        qqLyricProvider: QqLyricProvider,
    ) : this(
        listOf(amllLyricProvider, kugouLyricProvider, neteaseLyricProvider, qqLyricProvider)
            .associateBy { it.source },
    )

    // Providers also decode/decompress lyrics and score candidates after network
    // suspensions. Keep that work off the caller's (usually UI) thread.
    suspend fun matchLyrics(
        request: LyricMatchRequest,
        onResults: suspend (List<RankedLyricMatch>) -> Unit = {},
    ): List<RankedLyricMatch> = withContext(Dispatchers.Default) {
        val candidates = mutableListOf<LyricMatchCandidate>()
        val mutex = Mutex()
        coroutineScope {
            for (source in manualLyricMatchSourceOrder) {
                if (source !in request.sources) continue
                launch(Dispatchers.IO) {
                    val found = searchSource(request, source)
                    mutex.withLock {
                        candidates += found
                        if (found.isNotEmpty()) onResults(rankLyricMatches(request, candidates).take(MAX_RESULTS))
                    }
                }
            }
        }
        rankLyricMatches(request, candidates).take(MAX_RESULTS)
    }

    suspend fun matchHighConfidenceForSource(
        request: LyricMatchRequest,
        source: LyricMatchSource,
    ): List<RankedLyricMatch> = withContext(Dispatchers.Default) {
        rankLyricMatches(request, searchSource(request, source))
    }

    private suspend fun searchSource(
        request: LyricMatchRequest,
        source: LyricMatchSource,
    ): List<LyricMatchCandidate> {
        val provider = providers[source] ?: return emptyList()
        return runCatching { provider.search(request) }
            .onFailure { error ->
                if (error is CancellationException) throw error
                Timber.tag(TAG).w(error, "Lyric match source $source failed")
            }
            .getOrDefault(emptyList())
    }

    private companion object {
        const val TAG = "LyricMatcher"
        const val MAX_RESULTS = 20
    }
}
