package com.ljyh.mei.utils.lyric.splayer

import com.ljyh.mei.data.network.kugou.KugouSongSearchResult
import com.ljyh.mei.data.network.kugou.convertKugouKrcToEditableYrc
import com.ljyh.mei.data.network.kugou.decryptKugouKrcPayload
import com.ljyh.mei.data.network.kugou.extractKugouKrcRomaLyrics
import com.ljyh.mei.data.network.kugou.extractKugouKrcTranslatedLyrics
import com.ljyh.mei.data.network.kugou.parseKugouSearchResults
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import timber.log.Timber
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Kugou lyric client following SPlayer-Next's hash + name + duration flow.
 * KRC is decoded to MeiloX's existing editable YRC syntax, while the logical
 * format stays KRC so SPlayer's format priority still applies.
 */
class KugouSPlayerClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun searchSongs(keyword: String, limit: Int = 25): List<KugouSongSearchResult> =
        withContext(Dispatchers.IO) {
            if (keyword.isBlank()) return@withContext emptyList()
            runCatching {
                val url = "http://mobilecdn.kugou.com/api/v3/search/song".toHttpUrl().newBuilder()
                    .addQueryParameter("format", "json")
                    .addQueryParameter("keyword", keyword)
                    .addQueryParameter("page", "1")
                    .addQueryParameter("pagesize", limit.coerceIn(1, 25).toString())
                    .addQueryParameter("showtype", "1")
                    .build()
                val body = execute(url.toString(), USER_AGENT, lyricHeaders = false) ?: return@runCatching emptyList()
                parseKugouSearchResults(body)
            }.onFailure { Timber.tag(TAG).w(it, "Kugou search failed") }.getOrDefault(emptyList())
        }

    suspend fun fetchLyric(
        hash: String,
        name: String?,
        durationMs: Long?,
    ): LyricMatchResult? = withContext(Dispatchers.IO) {
        if (hash.isBlank()) return@withContext null
        runCatching {
            val seconds = durationMs?.takeIf { it > 0L }?.div(1000L) ?: 0L
            val searchUrl = "http://lyrics.kugou.com/search".toHttpUrl().newBuilder()
                .addQueryParameter("ver", "1")
                .addQueryParameter("man", "yes")
                .addQueryParameter("client", "pc")
                .addQueryParameter("lrctxt", "1")
                .addQueryParameter("keyword", name.orEmpty())
                .addQueryParameter("hash", hash)
                .addQueryParameter("timelength", seconds.toString())
                .build()
            val searchBody = execute(searchUrl.toString(), LYRIC_USER_AGENT, lyricHeaders = true) ?: return@runCatching null
            val candidates = JSONObject(searchBody).optJSONArray("candidates") ?: return@runCatching null
            if (candidates.length() == 0) return@runCatching null
            val candidate = candidates.optJSONObject(0) ?: return@runCatching null
            val id = candidate.optString("id")
            val accessKey = candidate.optString("accesskey").ifBlank { candidate.optString("accessKey") }
            if (id.isBlank() || accessKey.isBlank()) return@runCatching null
            val format = if (candidate.optInt("krctype", 0) == 1 && candidate.optInt("contenttype", 0) != 1) {
                "krc"
            } else {
                "lrc"
            }
            val downloadUrl = "http://lyrics.kugou.com/download".toHttpUrl().newBuilder()
                .addQueryParameter("ver", "1")
                .addQueryParameter("client", "pc")
                .addQueryParameter("charset", "utf8")
                .addQueryParameter("id", id)
                .addQueryParameter("accesskey", accessKey)
                .addQueryParameter("fmt", format)
                .build()
            val downloadBody = execute(downloadUrl.toString(), LYRIC_USER_AGENT, lyricHeaders = true) ?: return@runCatching null
            val json = JSONObject(downloadBody)
            val content = json.optString("content").takeIf { it.isNotBlank() } ?: return@runCatching null
            val actualFormat = json.optString("fmt").ifBlank { format }
            if (actualFormat.equals("krc", ignoreCase = true)) {
                val encrypted = Base64.getDecoder().decode(content)
                val rawKrc = decryptKugouKrcPayload(encrypted) ?: return@runCatching null
                val converted = convertKugouKrcToEditableYrc(rawKrc).takeIf { it.isNotBlank() }
                    ?: return@runCatching null
                return@runCatching LyricMatchResult(
                    platform = LyricPlatform.Kugou,
                    format = LyricFormat.KRC,
                    content = converted,
                    translation = extractKugouKrcTranslatedLyrics(rawKrc),
                    translationFormat = LyricFormat.LRC,
                    romaji = extractKugouKrcRomaLyrics(rawKrc),
                    romajiFormat = LyricFormat.LRC,
                )
            }
            val lrc = String(Base64.getDecoder().decode(content), Charsets.UTF_8)
                .removePrefix("\uFEFF")
                .trim()
                .takeIf { it.isNotBlank() }
                ?: return@runCatching null
            LyricMatchResult(
                platform = LyricPlatform.Kugou,
                format = LyricFormat.LRC,
                content = lrc,
            )
        }.onFailure { Timber.tag(TAG).w(it, "Kugou lyric fetch failed") }.getOrNull()
    }

    private fun execute(url: String, userAgent: String, lyricHeaders: Boolean): String? {
        val requestBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
        if (lyricHeaders) {
            requestBuilder
                .header("KG-RC", "1")
                .header("KG-THash", "expand_search_manager.cpp:852736169:451")
        }
        val request = requestBuilder.build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            response.body.string().takeIf { it.isNotBlank() }
        }
    }

    private companion object {
        const val TAG = "KugouSPlayer"
        const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:137.0) Gecko/20100101 Firefox/137.0"
        const val LYRIC_USER_AGENT = "KuGou2012-9020-ExpandSearchManager"
    }
}
