package com.ljyh.mei.utils.lyric.splayer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import timber.log.Timber
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * AMLL TTML DB client ported from SPlayer-Next:
 * official api.amll.dev, optional mirror template (%p / %s), 8s timeout,
 * positive 7-day / negative 72-hour cache, inflight dedup and prefetch.
 */
@Singleton
class LyricTtmlClient @Inject constructor(
    private val cacheRepository: LyricCacheRepository,
    private val settingsRepository: LyricSettingsRepository,
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .writeTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val deduper = LyricRequestDeduper()

    suspend fun fetchTTML(platform: LyricPlatform, ids: List<String>): String? {
        if (platform != LyricPlatform.Netease && platform != LyricPlatform.QqMusic) return null
        for (id in ids) {
            if (id.isBlank()) continue
            val result = fetchOne(platform, id)
            if (!result.isNullOrBlank()) return result
        }
        return null
    }

    fun prefetchTTML(platform: LyricPlatform, ids: List<String>) {
        if (platform != LyricPlatform.Netease && platform != LyricPlatform.QqMusic) return
        scope.launch {
            runCatching { fetchTTML(platform, ids) }
                .onFailure { Timber.tag(TAG).d(it, "TTML prefetch failed") }
        }
    }

    private suspend fun fetchOne(platform: LyricPlatform, id: String): String? {
        val settings = settingsRepository.current()
        if (!settings.enableOnlineTtml) return null
        return deduper.dedup("ttml:${platform.wire}:$id") {
            val cached = cacheRepository.getTtmlCache(platform.wire, id)
            if (cached != null && cached.first) return@dedup cached.second
            val stale = cached?.second
            val (url, official) = buildUrl(platform, id, settings.amllDbServer)
            try {
                withContext(Dispatchers.IO) {
                    val request = Request.Builder()
                        .url(url)
                        .header("User-Agent", USER_AGENT)
                        .build()
                    client.newCall(request).execute().use { response ->
                        when {
                            response.isSuccessful -> {
                                val body = response.body?.string().orEmpty()
                                val content = if (official) {
                                    runCatching { JSONObject(body).getJSONObject("data").optString("lyrics") }
                                        .getOrNull()
                                } else body
                                if (content.isNullOrBlank()) {
                                    cacheRepository.setTtmlCache(platform.wire, id, null)
                                    null
                                } else {
                                    cacheRepository.setTtmlCache(platform.wire, id, content)
                                    content
                                }
                            }
                            response.code == 404 -> {
                                cacheRepository.setTtmlCache(platform.wire, id, null)
                                null
                            }
                            else -> {
                                Timber.tag(TAG).w("${platform.wire}:$id HTTP ${response.code}")
                                stale
                            }
                        }
                    }
                }
            } catch (error: Exception) {
                Timber.tag(TAG).w(error, "TTML fetch failed ${platform.wire}:$id")
                stale
            }
        }
    }

    private fun buildUrl(platform: LyricPlatform, id: String, mirrorTemplate: String): Pair<String, Boolean> {
        val mirror = mirrorTemplate.trim()
        if (mirror.isNotEmpty()) {
            val path = if (platform == LyricPlatform.Netease) "ncm-lyrics" else "qq-lyrics"
            val url = mirror
                .replace("%p", path)
                .replace("%s", URLEncoder.encode(id, Charsets.UTF_8.name()))
            return url to false
        }
        val param = if (platform == LyricPlatform.Netease) "ncmMusicId" else "qqMusicId"
        val url = OFFICIAL_API.toHttpUrl().newBuilder()
            .addPathSegment("get")
            .addQueryParameter(param, id)
            .build()
            .toString()
        return url to true
    }

    suspend fun fetchTTMLById(id: String): String? {
        if (id.isBlank()) return null
        val settings = settingsRepository.current()
        if (!settings.enableOnlineTtml) return null
        return deduper.dedup("ttmlById:$id") {
            val cached = cacheRepository.getTtmlCache("amll", id)
            if (cached != null && cached.first) return@dedup cached.second
            val stale = cached?.second
            try {
                val lyrics = requestOfficial("get?id=${URLEncoder.encode(id, Charsets.UTF_8.name())}")
                    .optString("lyrics")
                    .takeIf { it.isNotBlank() }
                if (lyrics != null) cacheRepository.setTtmlCache("amll", id, lyrics)
                lyrics ?: stale
            } catch (error: Exception) {
                Timber.tag(TAG).w(error, "TTML get by id failed $id")
                stale
            }
        }
    }

    suspend fun searchTTMLCandidates(keyword: String, track: LyricTrack): List<LyricCandidate> {
        if (!settingsRepository.current().enableOnlineTtml) return emptyList()
        val queryText = LyricMatchPolicy.getTtmlSearchText(keyword, track)
        val url = OFFICIAL_API.toHttpUrl().newBuilder()
            .addPathSegment("search")
            .addQueryParameter("q", queryText)
            .addQueryParameter("pageSize", "50")
            .build()
            .toString()
        val items = requestOfficialUrl(url).optJSONArray("items") ?: return emptyList()
        val title = LyricMatchPolicy.normalize(track.title)
        return buildList {
            for (index in 0 until items.length()) {
                val item = items.optJSONObject(index) ?: continue
                val names = item.optStringList("musicNames")
                val artists = item.optStringList("artistNames")
                val albums = item.optStringList("albumNames")
                val name = names.firstOrNull { LyricMatchPolicy.normalize(it) == title } ?: names.firstOrNull()
                if (name.isNullOrBlank()) continue
                add(
                    LyricCandidate(
                        name = name,
                        artist = artists.joinToString(" / "),
                        album = albums.firstOrNull(),
                        durationMs = null,
                        id = item.optString("id"),
                    ),
                )
            }
        }
    }

    suspend fun searchTTML(track: LyricTrack): String? {
        if (!settingsRepository.current().enableOnlineTtml || track.title.isBlank()) return null
        val fingerprint = LyricFingerprint.buildFingerprint(track)
        return deduper.dedup("ttmlSearch:$fingerprint") {
            val cached = cacheRepository.getTtmlCache("search", fingerprint)
            if (cached != null && cached.first) return@dedup cached.second
            val stale = cached?.second
            try {
                val url = OFFICIAL_API.toHttpUrl().newBuilder()
                    .addPathSegment("search")
                    .addQueryParameter("musicName", track.title)
                    .addQueryParameter("pageSize", "50")
                    .build()
                    .toString()
                val items = requestOfficialUrl(url).optJSONArray("items")
                val candidates = buildList {
                    if (items != null) {
                        for (index in 0 until items.length()) {
                            val item = items.optJSONObject(index) ?: continue
                            val artist = item.optStringList("artistNames").joinToString("&")
                            val album = item.optStringList("albumNames").firstOrNull()
                            val id = item.optString("id")
                            item.optStringList("musicNames").forEach { name ->
                                add(
                                    LyricCandidate(
                                        name = name,
                                        artist = artist,
                                        album = album,
                                        durationMs = null,
                                        id = id,
                                    ),
                                )
                            }
                        }
                    }
                }
                val best = LyricMatchPolicy.pickBestCandidate(candidates, track)
                val content = best?.let { candidate ->
                    requestOfficial("get?id=${URLEncoder.encode(candidate.id, Charsets.UTF_8.name())}")
                        .optString("lyrics")
                        .takeIf { it.isNotBlank() }
                }
                cacheRepository.setTtmlCache("search", fingerprint, content)
                content ?: stale
            } catch (error: Exception) {
                Timber.tag(TAG).w(error, "TTML search failed ${track.title}")
                stale
            }
        }
    }

    private suspend fun requestOfficial(pathAndQuery: String): JSONObject {
        val url = "$OFFICIAL_API/$pathAndQuery"
        return requestOfficialUrl(url)
    }

    private suspend fun requestOfficialUrl(url: String): JSONObject = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code} $url")
            val body = response.body?.string().orEmpty()
            JSONObject(body).optJSONObject("data") ?: JSONObject()
        }
    }

    private fun JSONObject.optStringList(key: String): List<String> {
        val array = optJSONArray(key) ?: return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val value = array.optString(index).trim()
                if (value.isNotEmpty()) add(value)
            }
        }
    }

    private companion object {
        const val TAG = "LyricTtml"
        const val OFFICIAL_API = "https://api.amll.dev/v1/lyrics"
        const val TIMEOUT_MS = 8_000L
        const val USER_AGENT = "SPlayer-Next/1.2.1 (https://github.com/SPlayer-Dev/SPlayer-Next)"
    }
}
