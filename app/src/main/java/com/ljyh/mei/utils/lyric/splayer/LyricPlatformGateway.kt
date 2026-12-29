package com.ljyh.mei.utils.lyric.splayer

import com.google.gson.Gson
import com.ljyh.mei.data.network.Resource
import com.ljyh.mei.data.repository.PlayerRepository
import com.ljyh.mei.data.repository.SearchRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Platform adapters (NetEase / QQ Music / Kugou) and candidate searches,
 * ported from SPlayer-Next's main-process lyric services.
 */
@Singleton
class LyricPlatformGateway @Inject constructor(
    private val playerRepository: PlayerRepository,
    private val searchRepository: SearchRepository,
    private val cacheRepository: LyricCacheRepository,
    private val ttmlClient: LyricTtmlClient,
    private val gson: Gson,
    private val qqSearchClient: QqMusicSearchClient,
) {
    private val kugouClient = KugouSPlayerClient()
    private val deduper = LyricRequestDeduper()

    suspend fun matchById(
        platform: LyricPlatform,
        id: String,
        track: LyricTrack?,
        mid: String? = null,
        prefetch: Boolean = true,
    ): LyricMatchResult? {
        if (id.isBlank()) return null
        return deduper.dedup("byId:${platform.wire}:$id") {
            getByPlatformId(platform, id, track, mid, prefetch)
        }
    }

    private suspend fun getByPlatformId(
        platform: LyricPlatform,
        id: String,
        track: LyricTrack?,
        mid: String?,
        prefetch: Boolean,
    ): LyricMatchResult? = when (platform) {
        LyricPlatform.Netease -> {
            if (prefetch) ttmlClient.prefetchTTML(LyricPlatform.Netease, listOf(id))
            cacheRepository.withRawCache(LyricPlatform.Netease, id) { fetchNeteaseLyric(id) }
        }
        LyricPlatform.QqMusic -> {
            if (prefetch) ttmlClient.prefetchTTML(LyricPlatform.QqMusic, listOfNotNull(mid, id))
            cacheRepository.withRawCache(LyricPlatform.QqMusic, id) { fetchQqLyric(id, track, mid) }
        }
        LyricPlatform.Kugou -> {
            cacheRepository.withRawCache(LyricPlatform.Kugou, id) {
                kugouClient.fetchLyric(
                    hash = id,
                    name = track?.title,
                    durationMs = track?.durationMs,
                )
            }
        }
    }

    private suspend fun fetchNeteaseLyric(id: String): LyricMatchResult? {
        val lyric = (playerRepository.getLyricV1(id) as? Resource.Success)?.data ?: return null
        val yrc = lyric.yrc?.lyric?.trim().orEmpty()
        val lrc = lyric.lrc?.lyric?.trim().orEmpty()
        val main = when {
            yrc.isNotEmpty() -> LyricInput(yrc, LyricFormat.YRC)
            lrc.isNotEmpty() -> LyricInput(lrc, LyricFormat.LRC)
            else -> return null
        }
        val translation = lyric.ytlrc?.lyric?.trim()?.takeIf { it.isNotEmpty() }
            ?: lyric.tlyric?.lyric?.trim()?.takeIf { it.isNotEmpty() }
        val romaji = lyric.yromalrc?.lyric?.trim()?.takeIf { it.isNotEmpty() }
            ?: lyric.romalrc?.lyric?.trim()?.takeIf { it.isNotEmpty() }
        return LyricMatchResult(
            platform = LyricPlatform.Netease,
            format = main.format ?: LyricFormat.LRC,
            content = main.content,
            translation = translation,
            translationFormat = translation?.let { LyricFormat.LRC },
            romaji = romaji,
            romajiFormat = romaji?.let { LyricFormat.LRC },
            pureMusic = lyric.pureMusic == true,
        )
    }

    private suspend fun fetchQqLyric(id: String, track: LyricTrack?, mid: String?): LyricMatchResult? {
        val songId = id.toLongOrNull() ?: return null
        val title = track?.title.orEmpty()
        val artists = track?.artistText.orEmpty()
        val album = track?.album.orEmpty()
        val durationSeconds = (track?.durationMs ?: 0L) / 1000L
        val result = playerRepository.getLyricNew(
            title = title,
            album = album,
            artist = artists,
            duration = durationSeconds,
            id = songId,
        ) as? Resource.Success ?: return null
        val data = result.data.musicMusichallSongPlayLyricInfoGetPlayLyricInfo.data
        val decodedLyric = runCatching { com.ljyh.mei.utils.encrypt.QRCUtils.decodeLyric(data.lyric) }
            .getOrDefault("")
            .trim()
        if (decodedLyric.isEmpty()) return null
        val detected = LyricFormatTools.detect(
            decodedLyric,
            fallback = if (data.qrcT != 0) LyricFormat.QRC else LyricFormat.LRC,
        )
        val format = when {
            data.qrcT != 0 && detected == LyricFormat.QRC -> LyricFormat.QRC
            detected == LyricFormat.TTML || detected == LyricFormat.YRC || detected == LyricFormat.QRC -> detected
            else -> LyricFormat.LRC
        }
        val translation = runCatching { com.ljyh.mei.utils.encrypt.QRCUtils.decodeLyric(data.trans, true) }
            .getOrDefault("")
            .trim()
            .takeIf { it.isNotEmpty() }
        val romaji = runCatching { com.ljyh.mei.utils.encrypt.QRCUtils.decodeLyric(data.roma) }
            .getOrDefault("")
            .trim()
            .takeIf { it.isNotEmpty() }
        return LyricMatchResult(
            platform = LyricPlatform.QqMusic,
            format = format,
            content = decodedLyric,
            translation = translation,
            translationFormat = translation?.let { LyricFormat.LRC },
            romaji = romaji,
            romajiFormat = romaji?.let { LyricFormat.LRC },
            extra = mid?.let { LyricMatchExtra(mid = it) },
        )
    }

    suspend fun searchCandidates(platform: LyricPlatform, keyword: String): List<LyricCandidate> {
        if (keyword.isBlank()) return emptyList()
        return when (platform) {
            LyricPlatform.Netease -> searchNeteaseCandidates(keyword)
            LyricPlatform.QqMusic -> searchQqCandidates(keyword)
            LyricPlatform.Kugou -> kugouClient.searchSongs(keyword, limit = 25).map { song ->
                LyricCandidate(
                    name = song.title,
                    artist = song.artist,
                    album = song.album,
                    durationMs = song.durationMs.takeIf { it > 0L },
                    id = song.hash,
                )
            }
        }
    }

    private suspend fun searchNeteaseCandidates(keyword: String): List<LyricCandidate> {
        val result = searchRepository.search(keyword, type = 1, limit = 20) as? Resource.Success ?: return emptyList()
        return result.data.result.songs.orEmpty().map { song ->
            LyricCandidate(
                name = song.name,
                artist = song.artists.joinToString(" / ") { it.name },
                album = song.album.name,
                durationMs = song.duration,
                id = song.id.toString(),
            )
        }
    }

    private suspend fun searchQqCandidates(keyword: String): List<LyricCandidate> {
        // SPlayer-Next's signed musics.fcg request; the legacy musicu.fcg request
        // now returns zero hits and is kept only as a best-effort fallback.
        val signed = qqSearchClient.searchCandidates(keyword)
        if (signed.isNotEmpty()) return signed
        val result = playerRepository.searchNew(keyword) as? Resource.Success ?: return emptyList()
        return result.data.request.data.body.itemSong.map { song ->
            LyricCandidate(
                name = song.name,
                artist = song.singer.joinToString(" / ") { it.name },
                album = song.album.name,
                durationMs = song.interval * 1000L,
                id = song.id.toString(),
                mid = song.mid,
            )
        }
    }

    suspend fun getByQuery(platform: LyricPlatform, track: LyricTrack): LyricMatchResult? {
        val fingerprint = LyricFingerprint.buildFingerprint(track)
        val cached = cacheRepository.getMatch(fingerprint, platform)
        if (cached != null) {
            val cachedMid = cached.extra?.let { gson.fromJson(it, LyricMatchExtra::class.java) }?.mid
            return getByPlatformId(platform, cached.platformId, track, cachedMid, prefetch = true)
        }
        val keyword = LyricMatchPolicy.buildLyricSearchKeyword(track)
        if (keyword.isBlank()) return null
        val candidates = try {
            searchCandidates(platform, keyword)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Timber.tag(TAG).w(error, "[lyric:%s] search failed", platform.wire)
            return null
        }
        val best = LyricMatchPolicy.pickBestCandidate(candidates, track)
        Timber.tag(TAG).d(
            "[lyric:%s] fuzzy \"%s\" -> %d hits, best=%s",
            platform.wire,
            keyword,
            candidates.size,
            best?.name ?: "none",
        )
        if (best == null) return null
        cacheRepository.setMatch(
            fingerprint,
            platform,
            best.id,
            LyricMatchExtra(mid = best.mid),
        )
        val matchedTrack = track.copy(
            title = best.name,
            artists = best.artist.split('/', '&', '、', '，', ',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .ifEmpty { track.artists },
            album = best.album ?: track.album,
            durationMs = best.durationMs ?: track.durationMs,
        )
        return getByPlatformId(platform, best.id, matchedTrack, best.mid, prefetch = true)
    }

    suspend fun requestPlatformMatch(
        platform: LyricPlatform,
        track: LyricTrack,
        candidate: LyricCandidate,
    ): OnlineLyric? {
        val matchedTrack = track.copy(
            source = platform,
            id = candidate.id,
            extId = candidate.mid ?: track.extId,
            title = candidate.name,
            artists = candidate.artist.split('/', '&', '、', '，', ',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .ifEmpty { track.artists },
            album = candidate.album ?: track.album,
            durationMs = candidate.durationMs ?: track.durationMs,
        )
        val result = matchById(
            platform = platform,
            id = candidate.id,
            track = matchedTrack,
            mid = candidate.mid,
            prefetch = true,
        )
        return result?.let { toOnlineLyric(it) }
    }

    suspend fun resolvePlatformLyric(platform: LyricPlatform, track: LyricTrack): OnlineLyric? {
        val result = if (track.source == platform) {
            val mid = if (platform == LyricPlatform.QqMusic) {
                track.extId?.takeIf { it.toLongOrNull() == null }
            } else null
            matchById(platform, track.id, track, mid = mid, prefetch = true)
        } else {
            getByQuery(platform, track)
        }
        return result?.let { toOnlineLyric(it) }
    }

    suspend fun forgetMatch(track: LyricTrack, platform: LyricPlatform) {
        cacheRepository.forgetMatch(LyricFingerprint.buildFingerprint(track), platform)
    }

    suspend fun rememberMatch(track: LyricTrack, platform: LyricPlatform, platformId: String, mid: String? = null) {
        cacheRepository.setMatch(
            LyricFingerprint.buildFingerprint(track),
            platform,
            platformId,
            LyricMatchExtra(mid = mid),
        )
    }

    suspend fun searchManualCandidates(
        source: LyricCandidateSource,
        keyword: String,
        track: LyricTrack,
    ): List<LyricSearchCandidate> {
        val candidates = when (source) {
            LyricCandidateSource.Ttml -> ttmlClient.searchTTMLCandidates(keyword, track)
            else -> searchCandidates(source.platform!!, keyword)
        }
        val best = LyricMatchPolicy.pickBestCandidate(candidates, track)
        val fingerprint = LyricFingerprint.buildFingerprint(track)
        val autoIds: List<String> = if (source == LyricCandidateSource.Ttml) {
            emptyList()
        } else {
            val platform = source.platform!!
            listOfNotNull(
                cacheRepository.getMatch(fingerprint, platform)?.platformId,
                if (track.source == platform) track.id else null,
                if (track.source == platform) track.extId else null,
            )
        }
        return candidates.map { candidate ->
            val tags = LyricMatchPolicy.getCandidateTags(candidate, track)
            val isBest = best != null && candidate.id == best.id && candidate.name == best.name
            val autoMatched = if (source == LyricCandidateSource.Ttml) {
                isBest
            } else {
                candidate.id in autoIds
            }
            LyricSearchCandidate(
                platform = source,
                id = candidate.id,
                name = candidate.name,
                artist = candidate.artist,
                album = candidate.album,
                durationMs = candidate.durationMs,
                tags = tags,
                best = isBest,
                autoMatched = autoMatched,
            )
        }
    }

    suspend fun requestManualLyric(track: LyricTrack, match: LyricManualMatch): ResolvedLyric? {
        if (match.platform == LyricCandidateSource.Ttml) {
            val ttml = ttmlClient.fetchTTMLById(match.id) ?: return null
            return ResolvedLyric(
                source = LyricSourceInfo(
                    source = LyricSourceType.Online,
                    format = LyricFormat.TTML,
                    wordTimed = true,
                ),
                input = LyricInput(ttml, LyricFormat.TTML),
                pinned = true,
            )
        }
        val platform = match.platform.platform ?: return null
        val matchTrack = track.copy(
            title = match.name,
            artists = match.artist.split('/', '&', '、', '，', ',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .ifEmpty { track.artists },
            durationMs = match.durationMs ?: track.durationMs,
        )
        val result = matchById(
            platform = platform,
            id = match.id,
            track = matchTrack,
            mid = null,
            prefetch = false,
        ) ?: return null
        val online = toOnlineLyric(result)
        return ResolvedLyric(online.source, online.input, pinned = true)
    }

    suspend fun toOnlineLyric(result: LyricMatchResult): OnlineLyric = withContext(Dispatchers.Default) {
        val input = LyricInput(
            content = result.content,
            format = result.format,
            translation = result.translation,
            translationFormat = result.translationFormat,
            romaji = result.romaji,
            romajiFormat = result.romajiFormat,
        )
        OnlineLyric(
            source = LyricSourceInfo(
                source = LyricSourceType.Online,
                format = result.format,
                wordTimed = LyricFormatTools.hasWordTiming(result.content),
                platform = result.platform,
                pureMusic = result.pureMusic,
            ),
            input = input,
        )
    }

    fun decodeCachedMid(extra: String?): String? =
        extra?.let { runCatching { gson.fromJson(it, LyricMatchExtra::class.java) }.getOrNull()?.mid }

    private companion object {
        const val TAG = "LyricPlatform"
    }
}
