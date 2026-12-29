package com.ljyh.mei.utils.lyric.splayer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

class OnlinePreferenceOptions(
    val local: ResolvedLyric? = null,
    val onCandidate: (suspend (OnlineLyric) -> Unit)? = null,
    val shouldContinue: () -> Boolean = { true },
    val sequential: Boolean = false,
)

/**
 * SPlayer-Next lyric resolver ported to Kotlin:
 * manual/local repo override -> source preference and format priority ->
 * verified online search and AMLL TTML overlay.
 */
@Singleton
class LyricResolver @Inject constructor(
    private val gateway: LyricPlatformGateway,
    private val cacheRepository: LyricCacheRepository,
    private val settingsRepository: LyricSettingsRepository,
    private val ttmlClient: LyricTtmlClient,
    private val localLyricSource: LocalLyricSource,
) {
    private val platformMainFormats: Map<LyricPlatform, List<LyricFormat>> = mapOf(
        LyricPlatform.Netease to listOf(LyricFormat.YRC, LyricFormat.LRC),
        LyricPlatform.QqMusic to listOf(LyricFormat.QRC, LyricFormat.LRC),
        LyricPlatform.Kugou to listOf(LyricFormat.KRC, LyricFormat.LRC),
    )

    suspend fun resolveUserLyric(track: LyricTrack, settings: LyricSettings? = null): ResolvedLyric? {
        val manual = cacheRepository.getManualMatch(LyricFingerprint.buildTrackIdentity(track))
        val lyric = manual?.let { gateway.requestManualLyric(track, it) }
        if (lyric != null) return lyric
        return localLyricSource.matchLocalRepo(track, settings ?: settingsRepository.current())
    }

    suspend fun resolveLocalRepoLyric(track: LyricTrack, settings: LyricSettings): ResolvedLyric? =
        localLyricSource.matchLocalRepo(track, settings)

    suspend fun resolveOnlineByPreference(
        track: LyricTrack,
        options: OnlinePreferenceOptions = OnlinePreferenceOptions(),
    ): OnlineLyric? {
        val settings = settingsRepository.current()
        return resolveOnlineByPreference(track, options, settings)
    }

    suspend fun resolveOnlineByPreference(
        track: LyricTrack,
        options: OnlinePreferenceOptions,
        settings: LyricSettings,
    ): OnlineLyric? {
        val isCurrent = options.shouldContinue
        val preference = settings.sourcePreference
        if (preference == LyricSourcePreference.Self) {
            val source = track.source ?: return null
            return gateway.resolvePlatformLyric(source, track)
        }
        if (preference != LyricSourcePreference.Auto) {
            val preferredPlatform = preference.platform ?: return null
            val preferred = gateway.resolvePlatformLyric(preferredPlatform, track)
            if (!isCurrent()) return null
            if (preferred != null) return preferred
        }

        var candidates: List<LyricPlatform> = if (preference == LyricSourcePreference.Auto) {
            settings.sourceOrder
        } else {
            settings.sourceOrder.filter { it != preference.platform }
        }
        val local = options.local
        if (local != null) {
            if (!settings.smartPreferOnline) return null
            candidates = candidates.filter { platform ->
                platformCanUpgrade(platform, local.source.format, settings.formatOrder)
            }
            if (candidates.isEmpty()) return null
        }
        if (settings.smartPreferOnline) {
            return resolveVerifiedOnline(track, candidates, options, settings)
        }
        val ownFirst = candidates.sortedWith(
            compareByDescending<LyricPlatform> { it == track.source },
        )
        for (platform in ownFirst) {
            val result = gateway.resolvePlatformLyric(platform, track)
            if (!isCurrent()) return null
            if (result != null) return result
        }
        return null
    }

    private fun platformCanUpgrade(
        platform: LyricPlatform,
        localFormat: LyricFormat,
        formatOrder: List<LyricFormat>,
    ): Boolean {
        val localIndex = formatOrder.indexOf(localFormat)
        if (localIndex == -1) return true
        return platformMainFormats[platform].orEmpty().any { format ->
            val index = formatOrder.indexOf(format)
            index != -1 && index < localIndex
        }
    }

    /**
     * Resolve multiple candidate platforms with content verification.
     * The authoritative baseline (local/own platform) is committed first; once
     * verified, at most one better candidate replaces it during playback.
     */
    private suspend fun resolveVerifiedOnline(
        track: LyricTrack,
        platforms: List<LyricPlatform>,
        options: OnlinePreferenceOptions,
        settings: LyricSettings,
    ): OnlineLyric? = coroutineScope {
        val isCurrent = options.shouldContinue
        val formatRank = { format: LyricFormat -> settings.formatRank(format) }
        val ownPlatform = platforms.firstOrNull { it == track.source }
        val others = platforms.filter { it != ownPlatform }
        val requests = if (options.sequential) {
            emptyMap()
        } else {
            others.associateWith { platform ->
                async { gateway.resolvePlatformLyric(platform, track) }
            }
        }
        val own = ownPlatform?.let { gateway.resolvePlatformLyric(it, track) }
        if (!isCurrent()) return@coroutineScope null
        if (own != null) options.onCandidate?.invoke(own)

        val baselineSource = options.local?.source ?: own?.source
        val baselineInput = options.local?.input ?: own?.input
        val baselineLines = if (baselineSource != null && baselineInput != null) {
            parseMainLines(baselineSource.format, baselineInput.content)
        } else {
            emptyList()
        }
        val hasBaseline = baselineSource != null && baselineLines.isNotEmpty()
        var best: OnlineLyric? = own
        var bestRank = if (hasBaseline) formatRank(baselineSource!!.format) else Int.MAX_VALUE
        var committed: OnlineLyric? = own
        val pending = others.toMutableSet()
        fun canBeatBest(platform: LyricPlatform): Boolean =
            platformMainFormats[platform].orEmpty().any { format -> formatRank(format) < bestRank }

        suspend fun evaluate(platform: LyricPlatform) {
            val result = if (options.sequential) {
                gateway.resolvePlatformLyric(platform, track)
            } else {
                requests[platform]?.await()
            }
            if (!isCurrent()) return
            if (result != null) {
                val parsed = parseCandidateLines(result.source.format, result.input.content)
                val rank = formatRank(if (parsed.second) result.source.format else LyricFormat.LRC)
                if (parsed.first.isNotEmpty() && rank < bestRank) {
                    var accepted: OnlineLyric? = if (hasBaseline) {
                        LyricVerifier.verifyCandidate(
                            baselineLines,
                            parsed.first,
                            result,
                            track,
                            onForgetMatch = { forgotPlatform -> gateway.forgetMatch(track, forgotPlatform) },
                        )
                    } else result
                    var acceptedRank = rank
                    if (!isCurrent()) return
                    if (accepted == null && hasBaseline) {
                        val fallback = resolveFallbackCandidate(platform, track, baselineLines, isCurrent)
                        if (!isCurrent()) return
                        if (fallback != null) {
                            accepted = fallback.first
                            val fallbackParsed = parseCandidateLines(fallback.first.source.format, fallback.first.input.content)
                            acceptedRank = formatRank(
                                if (fallbackParsed.second) fallback.first.source.format else LyricFormat.LRC,
                            )
                        }
                    }
                    if (accepted != null && acceptedRank < bestRank) {
                        best = accepted
                        bestRank = acceptedRank
                    }
                }
            }
            pending.remove(platform)
            if (best != null && best != committed && (!hasBaseline || pending.none(::canBeatBest))) {
                committed = best
                options.onCandidate?.invoke(best!!)
            }
        }

        if (options.sequential) {
            for (platform in others) {
                if (!isCurrent()) return@coroutineScope null
                if (canBeatBest(platform)) evaluate(platform)
            }
        } else {
            others.forEach { platform ->
                if (isCurrent()) evaluate(platform)
            }
        }
        if (isCurrent()) best else null
    }

    private suspend fun resolveFallbackCandidate(
        platform: LyricPlatform,
        track: LyricTrack,
        baselineLines: List<ParsedMainLine>,
        isCurrent: () -> Boolean,
    ): Pair<OnlineLyric, List<ParsedMainLine>>? {
        val keyword = listOf(track.title) + track.artists
        val resp = try {
            gateway.searchCandidates(platform, keyword.joinToString(" "))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Timber.tag(TAG).w(error, "fallback candidate search failed: ${platform.wire}")
            return null
        }
        if (!isCurrent()) return null
        val title = track.title.lowercase()
        val best = LyricMatchPolicy.pickBestCandidate(resp, track)
        val candidates = resp
            .filter { candidate ->
                (best == null || candidate != best) &&
                    LyricMatchPolicy.getCandidateTags(candidate, track).contains(LyricCandidateTag.Artist) &&
                    candidate.name.lowercase().contains(title)
            }
            .take(FALLBACK_CANDIDATE_LIMIT)
        for (candidate in candidates) {
            val result = gateway.requestPlatformMatch(platform, track, candidate) ?: continue
            if (!isCurrent()) return null
            val parsed = parseCandidateLines(result.source.format, result.input.content)
            if (parsed.first.isEmpty()) continue
            val accepted = LyricVerifier.verifyCandidate(
                baselineLines,
                parsed.first,
                result,
                track,
                onForgetMatch = { forgotPlatform -> gateway.forgetMatch(track, forgotPlatform) },
            )
            if (!isCurrent()) return null
            if (accepted != null) {
                gateway.rememberMatch(track, platform, candidate.id, candidate.mid)
                return accepted to parsed.first
            }
        }
        return null
    }

    private fun shouldTryTtmlByFormat(mainFormat: LyricFormat?, settings: LyricSettings): Boolean {
        if (!settings.enableOnlineTtml) return false
        if (settings.sourcePreference == LyricSourcePreference.Self) return false
        val ttmlIndex = settings.formatOrder.indexOf(LyricFormat.TTML)
        if (ttmlIndex == -1) return false
        val mainIndex = mainFormat?.let { settings.formatOrder.indexOf(it) } ?: -1
        return mainIndex == -1 || ttmlIndex < mainIndex
    }

    suspend fun resolveTTMLOverlay(
        track: LyricTrack,
        baseline: Pair<LyricFormat, String>?,
        settings: LyricSettings? = null,
        shouldContinue: () -> Boolean = { true },
    ): ResolvedLyric? {
        val effectiveSettings = settings ?: settingsRepository.current()
        if (!shouldTryTtmlByFormat(baseline?.first, effectiveSettings)) return null
        val fingerprint = LyricFingerprint.buildFingerprint(track)
        val cachedNetEase = cacheRepository.getMatch(fingerprint, LyricPlatform.Netease)
        val cachedQq = cacheRepository.getMatch(fingerprint, LyricPlatform.QqMusic)
        fun addId(list: MutableList<String>, value: String?) {
            if (!value.isNullOrBlank() && value !in list) list += value
        }
        val neteaseIds = mutableListOf<String>()
        if (track.source == LyricPlatform.Netease) {
            addId(neteaseIds, track.id)
            addId(neteaseIds, track.extId)
        }
        addId(neteaseIds, cachedNetEase?.platformId)
        val qqIds = mutableListOf<String>()
        addId(qqIds, gateway.decodeCachedMid(cachedQq?.extra))
        if (track.source == LyricPlatform.QqMusic) {
            addId(qqIds, track.id)
            addId(qqIds, track.extId)
        }
        addId(qqIds, cachedQq?.platformId)

        val candidates = coroutineScope {
            val netease = async {
                if (neteaseIds.isNotEmpty()) ttmlClient.fetchTTML(LyricPlatform.Netease, neteaseIds) else null
            }
            val qq = async {
                if (qqIds.isNotEmpty()) ttmlClient.fetchTTML(LyricPlatform.QqMusic, qqIds) else null
            }
            listOf(
                LyricPlatform.Netease to netease.await(),
                LyricPlatform.QqMusic to qq.await(),
            )
        }
        if (!shouldContinue()) return null
        val found = candidates.firstOrNull { !it.second.isNullOrBlank() }
        if (found != null) {
            return ResolvedLyric(
                source = LyricSourceInfo(
                    source = LyricSourceType.Online,
                    format = LyricFormat.TTML,
                    wordTimed = true,
                    platform = found.first,
                ),
                input = LyricInput(found.second!!.trim(), LyricFormat.TTML),
            )
        }
        val searched = ttmlClient.searchTTML(track) ?: return null
        if (!shouldContinue()) return null
        val lyric = OnlineLyric(
            source = LyricSourceInfo(
                source = LyricSourceType.Online,
                format = LyricFormat.TTML,
                wordTimed = true,
            ),
            input = LyricInput(searched.trim(), LyricFormat.TTML),
        )
        val baselineLines = baseline?.let { parseMainLines(it.first, it.second) }.orEmpty()
        if (baselineLines.isEmpty()) {
            return ResolvedLyric(lyric.source, lyric.input)
        }
        val candidateLines = parseMainLines(LyricFormat.TTML, searched)
        val accepted = LyricVerifier.verifyCandidate(
            baselineLines,
            candidateLines,
            lyric,
            track,
            onForgetMatch = { forgotPlatform -> gateway.forgetMatch(track, forgotPlatform) },
        ) ?: return null
        return ResolvedLyric(accepted.source, accepted.input)
    }

    suspend fun resolveLyricForPreload(track: LyricTrack): ResolvedLyric? {
        if (track.isLocal) return null
        val settings = settingsRepository.current()
        resolveUserLyric(track, settings)?.let { return it }
        val online = resolveOnlineByPreference(
            track,
            OnlinePreferenceOptions(sequential = true),
            settings,
        ) ?: return null
        return ResolvedLyric(online.source, online.input)
    }

    private suspend fun parseMainLines(format: LyricFormat, content: String): List<ParsedMainLine> =
        withContext(Dispatchers.Default) {
            LyricParserAdapter.parseMainLines(format, content)
        }

    private suspend fun parseCandidateLines(
        format: LyricFormat,
        content: String,
    ): Pair<List<ParsedMainLine>, Boolean> = withContext(Dispatchers.Default) {
        val synced = LyricParserAdapter.parseSyncedLyrics(format, content)
            ?: return@withContext emptyList<ParsedMainLine>() to false
        LyricParserAdapter.extractMainLines(synced) to LyricParserAdapter.hasWordTiming(synced)
    }

    private companion object {
        const val TAG = "LyricResolver"
        const val FALLBACK_CANDIDATE_LIMIT = 3
    }
}
