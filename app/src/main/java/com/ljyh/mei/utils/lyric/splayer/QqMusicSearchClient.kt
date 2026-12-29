package com.ljyh.mei.utils.lyric.splayer

import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import timber.log.Timber
import java.math.BigInteger
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/**
 * QQ Music search using SPlayer-Next's signed musics.fcg protocol.
 *
 * The old musicu.fcg request in the legacy repository no longer returns songs
 * (DoSearchForQQMusicLite responds with zero hits), so lyric candidate matching
 * has to follow SPlayer's signed search request.
 */
@Singleton
class QqMusicSearchClient @Inject constructor(
    private val gson: Gson,
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .build()

    suspend fun searchCandidates(keyword: String, limit: Int = 25): List<LyricCandidate> =
        withContext(Dispatchers.IO) {
            if (keyword.isBlank()) return@withContext emptyList()
            try {
                val body = buildRequestBody(keyword, limit)
                val payload = gson.toJson(body)
                val sign = computeZzcSign(payload)
                val url = "$MUSICS_URL?sign=$sign"
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", USER_AGENT)
                    .header("Referer", "https://y.qq.com")
                    .header("Cookie", "tmeLoginType=-1;")
                    .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        Timber.tag(TAG).w("QQ search HTTP ${response.code}")
                        return@withContext emptyList()
                    }
                    val raw = response.body.string()
                    parseResponse(raw)
                }
            } catch (error: Exception) {
                Timber.tag(TAG).w(error, "QQ signed search failed")
                emptyList()
            }
        }

    private fun buildRequestBody(keyword: String, limit: Int): Map<String, Any> {
        val comm = linkedMapOf<String, Any>(
            "ct" to 11,
            "cv" to "1003006",
            "v" to "1003006",
            "chid" to "10003505",
            "os_ver" to "15",
            "phonetype" to "24122RKC7C",
            "tmeAppID" to "qqmusiclight",
            "nettype" to "NETWORK_WIFI",
            "udid" to "0",
            "OpenUDID" to "0",
            "QIMEI36" to "0",
            "uin" to "0",
        )
        val param = linkedMapOf<String, Any>(
            "search_id" to createSearchId(),
            "remoteplace" to "search.android.keyboard",
            "query" to keyword,
            "page_num" to 1,
            "num_per_page" to limit,
            "search_type" to 0,
            "highlight" to 0,
            "nqc_flag" to 0,
            "page_id" to 1,
            "grp" to 1,
        )
        return linkedMapOf(
            "comm" to comm,
            "request" to linkedMapOf(
                "module" to "music.search.SearchCgiService",
                "method" to "DoSearchForQQMusicLite",
                "param" to param,
            ),
        )
    }

    private fun parseResponse(raw: String): List<LyricCandidate> {
        val root = JSONObject(raw)
        val outerCode = root.optInt("code", 0)
        val request = root.optJSONObject("request")
        val innerCode = request?.optInt("code", 0) ?: 0
        if (outerCode != 0 || innerCode != 0) {
            Timber.tag(TAG).w("QQ search error outer=$outerCode inner=$innerCode")
            return emptyList()
        }
        val songs = request
            ?.optJSONObject("data")
            ?.optJSONObject("body")
            ?.optJSONArray("item_song")
            ?: return emptyList()
        return buildList {
            for (index in 0 until songs.length()) {
                val song = songs.optJSONObject(index) ?: continue
                val id = song.optString("id").takeIf { it.isNotBlank() } ?: continue
                val name = song.optString("title").ifBlank { song.optString("name") }.trim()
                if (name.isBlank()) continue
                val mid = song.optString("mid")
                val singerArray = song.optJSONArray("singer")
                val artists = buildList {
                    if (singerArray != null) {
                        for (i in 0 until singerArray.length()) {
                            val singer = singerArray.optJSONObject(i) ?: continue
                            singer.optString("name").trim().takeIf { it.isNotEmpty() }?.let(::add)
                        }
                    }
                }
                val albumObject = song.optJSONObject("album")
                val album = albumObject?.optString("name")
                    ?.ifBlank { albumObject.optString("title") }
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                val durationMs = song.optLong("interval", 0L).takeIf { it > 0L }?.times(1000L)
                add(
                    LyricCandidate(
                        name = name,
                        artist = artists.joinToString(" / "),
                        album = album,
                        durationMs = durationMs,
                        id = id,
                        mid = mid.takeIf { it.isNotBlank() },
                    ),
                )
            }
        }
    }

    companion object {
        private const val TAG = "QqMusicSearch"
        private const val MUSICS_URL = "https://u.y.qq.com/cgi-bin/musics.fcg"
        private const val USER_AGENT = "QQMusic 14090008(android 15)"

        private val SIGN_MASK = intArrayOf(
            89, 39, 179, 150, 218, 82, 58, 252, 177, 52, 186, 123, 120, 64, 242, 133, 143, 161, 121, 179,
        )

        /** SPlayer-Next's zzc signature: SHA-1 of the exact JSON payload + XOR mask. */
        internal fun computeZzcSign(payload: String): String {
            val hashBytes = MessageDigest.getInstance("SHA-1").digest(payload.toByteArray(Charsets.UTF_8))
            val hash = hashBytes.joinToString("") { "%02x".format(it) }
            val prefix = listOf(23, 14, 6, 36, 16, 7, 19).joinToString("") { hash[it].toString() }
            val suffix = listOf(16, 1, 32, 12, 19, 27, 8, 5).joinToString("") { hash[it].toString() }
            val masked = ByteArray(SIGN_MASK.size) { index ->
                val byte = hash.substring(index * 2, index * 2 + 2).toInt(16)
                (SIGN_MASK[index] xor byte).toByte()
            }
            val middle = Base64.getEncoder().encodeToString(masked).replace(Regex("[/+=]"), "")
            return "zzc$prefix$middle$suffix".lowercase()
        }

        internal fun createSearchId(): String {
            val group = Random.nextInt(1, 21).toLong()
            val random = Random.nextInt(0, 4_194_305).toLong()
            val todayMs = System.currentTimeMillis() % 86_400_000L
            return BigInteger.valueOf(group)
                .multiply(BigInteger.valueOf(18_014_398_509_481_984L))
                .add(BigInteger.valueOf(random).multiply(BigInteger.valueOf(4_294_967_296L)))
                .add(BigInteger.valueOf(todayMs))
                .toString()
        }
    }
}
