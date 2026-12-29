package com.ljyh.mei.utils.lyric

import com.ljyh.mei.data.model.MediaMetadata
import com.ljyh.mei.data.model.stableKey
import com.ljyh.mei.ui.model.LyricData
import com.ljyh.mei.ui.model.LyricSource
import com.ljyh.mei.utils.lyric.splayer.LyricCacheRepository
import com.ljyh.mei.utils.lyric.splayer.LyricCandidateSource
import com.ljyh.mei.utils.lyric.splayer.LyricFingerprint
import com.ljyh.mei.utils.lyric.splayer.LyricFormat
import com.ljyh.mei.utils.lyric.splayer.LyricManualMatch
import com.ljyh.mei.utils.lyric.splayer.LyricParserAdapter
import com.ljyh.mei.utils.lyric.splayer.LyricPlatformGateway
import com.ljyh.mei.utils.lyric.splayer.LyricResolver
import com.ljyh.mei.utils.lyric.splayer.LyricSearchCandidate
import com.ljyh.mei.utils.lyric.splayer.LyricSettings
import com.ljyh.mei.utils.lyric.splayer.LyricSettingsRepository
import com.ljyh.mei.utils.lyric.splayer.LyricSourceType
import com.ljyh.mei.utils.lyric.splayer.LyricTrack
import com.ljyh.mei.utils.lyric.splayer.LocalLyricSource
import com.ljyh.mei.utils.lyric.splayer.OnlineLyric
import com.ljyh.mei.utils.lyric.splayer.OnlinePreferenceOptions
import com.ljyh.mei.utils.lyric.splayer.ResolvedLyric
import com.ljyh.mei.utils.lyric.splayer.toLyricTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * SPlayer-Next-style lyric loader.
 *
 * Replaces the old three-source concurrent merge: manual/local repo override,
 * source/format preference, verified online candidates, AMLL TTML upgrade and
 * prefetched next-track lyrics all follow the ported SPlayer pipeline.
 */
@Singleton
class LyricManager @Inject constructor(
    private val resolver: LyricResolver,
    private val gateway: LyricPlatformGateway,
    private val cacheRepository: LyricCacheRepository,
    private val settingsRepository: LyricSettingsRepository,
    private val localLyricSource: LocalLyricSource,
) {
    private val tag = "LyricManager"
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())

    private val _lyricData = MutableStateFlow(createDefaultLyricData("歌词加载中", source = LyricSource.Loading))
    val lyricData: StateFlow<LyricData> = _lyricData.asStateFlow()

    /** Auto time-shift from SPlayer's lyric version verification (ms). */
    private val _lyricOffsetMs = MutableStateFlow(0L)
    val lyricOffsetMs: StateFlow<Long> = _lyricOffsetMs.asStateFlow()

    private var loadToken = 0L
    private var loadJob: Job? = null
    private var overlayJob: Job? = null
    private var preloadJob: Job? = null
    private var preloadGeneration = 0L

    private var currentTrack: LyricTrack? = null
    private var currentMetadata: MediaMetadata? = null
    private var currentSongId: String? = null
    val songId: String? get() = currentSongId
    private var activeResolved: ResolvedLyric? = null
    private var staleLyric: LyricData? = null
    private var ttmlTriggeredToken = -1L

    private var preloadedTrackKey: String? = null
    private var preloadedContextKey: String? = null
    private var preloadedLyric: ResolvedLyric? = null

    private var lastSettings: LyricSettings? = null
    private var lastLocalRepoDirs: List<String>? = null
    private var lastLocalRepoEnabled: Boolean? = null

    init {
        scope.launch {
            settingsRepository.settings.collectLatest { settings ->
                val previous = lastSettings
                lastSettings = settings
                if (lastLocalRepoDirs != settings.localRepoDirs || lastLocalRepoEnabled != settings.enableLocalRepo) {
                    lastLocalRepoDirs = settings.localRepoDirs
                    lastLocalRepoEnabled = settings.enableLocalRepo
                    localLyricSource.clearIndexCache()
                }
                if (previous != null && previous != settings && currentTrack != null) {
                    refreshPreference()
                }
            }
        }
    }

    // ==================== Public loading API ====================

    fun loadLyrics(metadata: MediaMetadata, forceReload: Boolean = false) {
        val track = metadata.toLyricTrack()
        val songId = metadata.id.toString()
        if (
            !forceReload &&
            currentSongId == songId &&
            currentTrack == track &&
            currentMetadata?.stableKey() == metadata.stableKey()
        ) {
            return
        }
        val token = beginLoad()
        currentSongId = songId
        currentTrack = track
        currentMetadata = metadata
        _lyricData.value = createDefaultLyricData("歌词加载中", source = LyricSource.Loading)
        _lyricOffsetMs.value = 0L
        loadJob = scope.launch {
            try {
                val settings = settingsRepository.current()
                loadForTrack(token, track, metadata, settings)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Timber.tag(tag).w(error, "loadForTrack failed")
                commitEmpty(token, "没有歌词")
            }
        }
    }

    fun preloadLyrics(metadata: MediaMetadata) {
        val track = metadata.toLyricTrack()
        if (track.isLocal) {
            invalidatePreloaded()
            return
        }
        val generation = ++preloadGeneration
        preloadJob?.cancel()
        preloadedLyric = null
        preloadJob = scope.launch {
            try {
                val settings = settingsRepository.current()
                val trackKey = buildPreloadTrackKey(track)
                val contextKey = buildPreloadContextKey(settings)
                if (preloadedTrackKey == trackKey && preloadedContextKey == contextKey && preloadedLyric != null) return@launch
                preloadedTrackKey = trackKey
                preloadedContextKey = contextKey
                val lyric = resolver.resolveLyricForPreload(track)
                if (generation == preloadGeneration && preloadedTrackKey == trackKey && preloadedContextKey == contextKey) {
                    preloadedLyric = lyric
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Timber.tag(tag).d(error, "Lyric preload failed")
            }
        }
    }

    fun cancelAll() {
        loadToken++
        loadJob?.cancel()
        loadJob = null
        overlayJob?.cancel()
        overlayJob = null
        preloadJob?.cancel()
        preloadJob = null
        preloadGeneration++
        invalidatePreloaded()
        currentSongId = null
        currentTrack = null
        currentMetadata = null
        activeResolved = null
        staleLyric = null
        ttmlTriggeredToken = -1L
    }

    // ==================== Manual match API ====================

    suspend fun searchLyricCandidates(
        metadata: MediaMetadata,
        source: LyricCandidateSource,
        keyword: String,
    ): List<LyricSearchCandidate> {
        val track = metadata.toLyricTrack()
        return gateway.searchManualCandidates(source, keyword, track)
    }

    suspend fun getManualMatch(metadata: MediaMetadata): LyricManualMatch? =
        cacheRepository.getManualMatch(LyricFingerprint.buildTrackIdentity(metadata.toLyricTrack()))

    suspend fun setManualMatch(metadata: MediaMetadata, match: LyricSearchCandidate) {
        val track = metadata.toLyricTrack()
        cacheRepository.setManualMatch(
            LyricFingerprint.buildTrackIdentity(track),
            LyricManualMatch(
                platform = match.platform,
                id = match.id,
                name = match.name,
                artist = match.artist,
                durationMs = match.durationMs,
            ),
        )
        loadLyrics(metadata, forceReload = true)
    }

    suspend fun clearManualMatch(metadata: MediaMetadata) {
        cacheRepository.clearManualMatch(LyricFingerprint.buildTrackIdentity(metadata.toLyricTrack()))
        loadLyrics(metadata, forceReload = true)
    }

    // ==================== Loader state machine ====================

    private fun beginLoad(): Long {
        loadToken++
        loadJob?.cancel()
        loadJob = null
        overlayJob?.cancel()
        overlayJob = null
        ttmlTriggeredToken = -1L
        activeResolved = null
        staleLyric = null
        return loadToken
    }

    private fun isCurrent(token: Long): Boolean = token == loadToken

    private suspend fun loadForTrack(
        token: Long,
        track: LyricTrack,
        metadata: MediaMetadata,
        settings: LyricSettings,
    ) {
        val preloaded = consumePreloadedLyric(track, settings)
        if (preloaded != null) commitCandidate(token, track, preloaded, settings)
        if (tryUserLyric(token, track, metadata.duration, settings)) return
        if (!isCurrent(token)) return

        if (track.isLocal) {
            val localResolved = localLyricSource.resolveLocalFile(track)
            if (!isCurrent(token)) return
            val localOk = localResolved != null && commitExplicit(token, localResolved, metadata.duration)
            applyLocalTtmlOverlay(token, track, settings)
            val online = resolver.resolveOnlineByPreference(
                track = track,
                options = OnlinePreferenceOptions(
                    local = if (localOk) localResolved else null,
                    onCandidate = { candidate ->
                        commitCandidate(token, track, ResolvedLyric(candidate.source, candidate.input), settings)
                    },
                    shouldContinue = { isCurrent(token) },
                ),
                settings = settings,
            )
            if (!isCurrent(token)) return
            if (online != null && tryUserLyric(token, track, metadata.duration, settings)) return
            if (online != null) {
                if (activeResolved?.source?.source == LyricSourceType.Online &&
                    activeResolved?.source?.format == LyricFormat.TTML
                ) {
                    return
                }
                applyOnline(token, track, online, if (localOk) localResolved else null, metadata.duration, settings)
            }
            if (activeResolved == null) {
                commitEmpty(token, "没有歌词")
            }
            return
        }

        val online = resolver.resolveOnlineByPreference(
            track = track,
            options = OnlinePreferenceOptions(
                onCandidate = { candidate ->
                    commitCandidate(token, track, ResolvedLyric(candidate.source, candidate.input), settings)
                },
                shouldContinue = { isCurrent(token) },
            ),
            settings = settings,
        )
        if (!isCurrent(token)) return
        if (online != null) {
            applyOnline(token, track, online, null, metadata.duration, settings)
        }
        if (activeResolved == null) {
            commitEmpty(token, "没有歌词")
        }
    }

    private suspend fun refreshPreference() {
        val track = currentTrack ?: return
        val metadata = currentMetadata ?: return
        val previousResolved = activeResolved
        val showingOnline = previousResolved?.source?.source == LyricSourceType.Online
        val token = beginLoad()
        // Keep the old lyric/offset on screen until the new preference resolves.
        activeResolved = previousResolved
        staleLyric = _lyricData.value
        loadJob = scope.launch {
            try {
                val settings = settingsRepository.current()
                if (tryUserLyric(token, track, metadata.duration, settings)) return@launch
                if (!isCurrent(token)) return@launch
                if (!track.isLocal) {
                    loadPlatformRefreshed(token, track, metadata.duration, settings)
                    return@launch
                }
                val localResolved = localLyricSource.resolveLocalFile(track)
                if (!isCurrent(token)) return@launch
                val online = resolver.resolveOnlineByPreference(
                    track = track,
                    options = OnlinePreferenceOptions(
                        local = localResolved,
                        onCandidate = { candidate ->
                            commitCandidate(token, track, ResolvedLyric(candidate.source, candidate.input), settings)
                        },
                        shouldContinue = { isCurrent(token) },
                    ),
                    settings = settings,
                )
                if (!isCurrent(token)) return@launch
                if (online != null) {
                    applyOnline(token, track, online, localResolved, metadata.duration, settings)
                    return@launch
                }
                if (showingOnline) {
                    if (localResolved != null && commitExplicit(token, localResolved, metadata.duration)) {
                        // local fallback restored
                    } else {
                        commitEmpty(token, "没有歌词")
                    }
                }
                applyLocalTtmlOverlay(token, track, settings)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Timber.tag(tag).w(error, "refreshPreference failed")
            }
        }
    }

    private suspend fun loadPlatformRefreshed(
        token: Long,
        track: LyricTrack,
        durationMs: Long,
        settings: LyricSettings,
    ) {
        val online = resolver.resolveOnlineByPreference(
            track = track,
            options = OnlinePreferenceOptions(
                onCandidate = { candidate ->
                    commitCandidate(token, track, ResolvedLyric(candidate.source, candidate.input), settings)
                },
                shouldContinue = { isCurrent(token) },
            ),
            settings = settings,
        )
        if (!isCurrent(token)) return
        if (online != null) {
            applyOnline(token, track, online, null, durationMs, settings)
        }
        if (activeResolved == null) {
            commitEmpty(token, "没有歌词")
        }
    }

    private suspend fun tryUserLyric(
        token: Long,
        track: LyricTrack,
        durationMs: Long,
        settings: LyricSettings,
    ): Boolean {
        val resolved = resolver.resolveUserLyric(track, settings) ?: return false
        if (!isCurrent(token)) return false
        return commitExplicit(token, resolved, durationMs)
    }

    private fun shownFormat(): LyricFormat? {
        val active = activeResolved ?: return null
        if (_lyricData.value === staleLyric) return null
        return active.source.format
    }

    private suspend fun commitIfBetter(token: Long, resolved: ResolvedLyric, settings: LyricSettings): Boolean {
        if (!isCurrent(token)) return false
        val currentFormat = shownFormat()
        if (currentFormat != null && !settings.isBetterFormat(resolved.source.format, currentFormat)) {
            return false
        }
        val durationMs = currentMetadata?.duration ?: 0L
        val data = withContext(Dispatchers.Default) {
            LyricParserAdapter.toUiLyricData(resolved, durationMs)
        } ?: return false
        if (!isCurrent(token)) return false
        if (data.lyricLine.lines.isEmpty()) return false
        activeResolved = resolved
        _lyricData.value = data
        _lyricOffsetMs.value = -resolved.source.timeShiftMs
        return true
    }

    /** Explicit/user candidate: bypasses format priority (but is still token guarded). */
    private suspend fun commitExplicit(token: Long, resolved: ResolvedLyric, durationMs: Long): Boolean {
        if (!isCurrent(token)) return false
        val data = withContext(Dispatchers.Default) {
            LyricParserAdapter.toUiLyricData(resolved, durationMs)
        } ?: return false
        if (!isCurrent(token)) return false
        if (data.lyricLine.lines.isEmpty()) return false
        activeResolved = resolved
        _lyricData.value = data
        _lyricOffsetMs.value = -resolved.source.timeShiftMs
        return true
    }

    private fun commitEmpty(token: Long, message: String, pureMusic: Boolean = false) {
        if (!isCurrent(token)) return
        activeResolved = null
        staleLyric = null
        _lyricOffsetMs.value = 0L
        _lyricData.value = createDefaultLyricData(message, isPureMusic = pureMusic, source = LyricSource.Empty)
    }

    private suspend fun commitCandidate(
        token: Long,
        track: LyricTrack,
        candidate: ResolvedLyric,
        settings: LyricSettings,
    ) {
        if (!isCurrent(token)) return
        if (commitIfBetter(token, candidate, settings) &&
            candidate.source.source == LyricSourceType.Online &&
            !candidate.pinned
        ) {
            tryApplyTtmlOverlay(
                token,
                track,
                candidate.source.format to candidate.input.content,
                settings,
            )
        }
    }

    private suspend fun applyOnline(
        token: Long,
        track: LyricTrack,
        online: OnlineLyric,
        fallbackLocal: ResolvedLyric?,
        durationMs: Long,
        settings: LyricSettings,
    ) {
        if (!isCurrent(token)) return
        val current = activeResolved
        val alreadyCommitted = current?.source?.source == LyricSourceType.Online &&
            current.source.platform == online.source.platform &&
            current.source.format == online.source.format
        if (alreadyCommitted) {
            if (activeResolved == null && fallbackLocal != null) {
                commitExplicit(token, fallbackLocal, durationMs)
                return
            }
            tryApplyTtmlOverlay(token, track, online.source.format to online.input.content, settings)
            return
        }
        val preference = settings.sourcePreference
        val isExplicit = preference.storage != com.ljyh.mei.utils.lyric.splayer.LyricSourcePreference.Auto.storage
        val shown = shownFormat()
        if (!isExplicit && shown != null && !settings.isBetterFormat(online.source.format, shown)) {
            return
        }
        val resolved = ResolvedLyric(online.source, online.input)
        if (!commitExplicit(token, resolved, durationMs)) {
            if (fallbackLocal != null && activeResolved == null) {
                commitExplicit(token, fallbackLocal, durationMs)
            }
            return
        }
        tryApplyTtmlOverlay(token, track, online.source.format to online.input.content, settings)
    }

    private fun applyLocalTtmlOverlay(
        token: Long,
        track: LyricTrack,
        settings: LyricSettings,
    ) {
        val shown = shownFormat()
        if (shown != null && !settings.smartPreferOnline) return
        val active = activeResolved
        val baseline = if (shown != null && active != null) {
            active.source.format to active.input.content
        } else null
        launchOverlayJob(token, track, baseline, settings)
    }

    private fun tryApplyTtmlOverlay(
        token: Long,
        track: LyricTrack,
        baseline: Pair<LyricFormat, String>,
        settings: LyricSettings,
    ) {
        if (!isCurrent(token) || ttmlTriggeredToken == token) return
        ttmlTriggeredToken = token
        launchOverlayJob(token, track, baseline, settings)
    }

    private fun launchOverlayJob(
        token: Long,
        track: LyricTrack,
        baseline: Pair<LyricFormat, String>?,
        settings: LyricSettings,
    ) {
        overlayJob?.cancel()
        overlayJob = scope.launch {
            try {
                val ttml = resolver.resolveTTMLOverlay(
                    track = track,
                    baseline = baseline,
                    settings = settings,
                    shouldContinue = { isCurrent(token) },
                ) ?: return@launch
                if (!isCurrent(token)) return@launch
                commitIfBetter(token, ttml, settings)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Timber.tag(tag).w(error, "applyTTMLOverlay failed")
            }
        }
    }

    // ==================== Preload state ====================

    private fun consumePreloadedLyric(track: LyricTrack, settings: LyricSettings): ResolvedLyric? {
        val lyric = preloadedLyric
        val trackKey = buildPreloadTrackKey(track)
        val contextKey = buildPreloadContextKey(settings)
        if (lyric == null || preloadedTrackKey != trackKey || preloadedContextKey != contextKey) {
            invalidatePreloaded()
            return null
        }
        invalidatePreloaded()
        return lyric
    }

    private fun invalidatePreloaded() {
        preloadGeneration++
        preloadJob?.cancel()
        preloadJob = null
        preloadedTrackKey = null
        preloadedContextKey = null
        preloadedLyric = null
    }

    private fun buildPreloadTrackKey(track: LyricTrack): String = listOf(
        track.source?.wire.orEmpty(),
        track.id,
        track.extId.orEmpty(),
        track.title,
        track.artists.joinToString("|"),
    ).joinToString("\u001f")

    private fun buildPreloadContextKey(settings: LyricSettings): String = listOf(
        settings.sourcePreference.storage,
        settings.sourceOrder.joinToString(",") { it.wire },
        settings.formatOrder.joinToString(",") { it.wire },
        settings.smartPreferOnline.toString(),
        settings.enableOnlineTtml.toString(),
        settings.amllDbServer,
        settings.enableLocalRepo.toString(),
        settings.localRepoDirs.joinToString("|"),
    ).joinToString("\u001f")
}
