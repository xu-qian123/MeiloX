package com.ljyh.mei.utils

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.ljyh.mei.data.model.Lyric
import com.ljyh.mei.di.NeteaseInterceptor
import com.ljyh.mei.playback.DownloadWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber
import java.util.concurrent.TimeUnit

object LyricFetcher {

    private val neteaseClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .addInterceptor(NeteaseInterceptor())
        .build()

    private val amllClient = DownloadWorker.getDownloadClient().newBuilder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .connectionPool(DownloadWorker.getDownloadClient().connectionPool)
        .build()

    private val gson = Gson()

    suspend fun fetchBestLyric(songId: String): String? = withContext(Dispatchers.IO) {
        val amll = fetchAMLL(songId)
        if (!amll.isNullOrBlank()) return@withContext amll

        val netease = fetchNeteaseLyric(songId)
        val yrc = netease?.yrc?.lyric
        if (!yrc.isNullOrBlank()) return@withContext yrc

        val lrc = netease?.lrc?.lyric
        if (!lrc.isNullOrBlank()) return@withContext lrc

        null
    }

    private fun fetchAMLL(songId: String): String? {
        return try {
            val url = "https://api.amll.dev/v1/lyrics/get?ncmMusicId=${java.net.URLEncoder.encode(songId, "UTF-8")}"
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "SPlayer-Next/1.2.1 (https://github.com/SPlayer-Dev/SPlayer-Next)")
                .build()
            amllClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) return null
                val content = org.json.JSONObject(body).optJSONObject("data")?.optString("lyrics")
                content?.takeIf { it.isNotBlank() }
            }
        } catch (e: Exception) {
            Timber.tag("LyricFetcher").w(e, "AMLL fetch failed for $songId")
            null
        }
    }

    private fun fetchNeteaseLyric(songId: String): Lyric? {
        return try {
            val body = FormBody.Builder()
                .add("id", songId)
                .add("cp", "false")
                .add("tv", "0")
                .add("lv", "0")
                .add("rv", "0")
                .add("kv", "0")
                .add("yv", "0")
                .add("ytv", "0")
                .add("yrv", "0")
                .build()

            val request = Request.Builder()
                .url("https://interface.music.163.com/api/song/lyric/v1")
                .post(body)
                .build()

            neteaseClient.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    gson.fromJson(response.body?.string(), Lyric::class.java)
                } else null
            }
        } catch (e: Exception) {
            Timber.tag("LyricFetcher").w(e, "Netease lyric fetch failed for $songId")
            null
        }
    }
}
