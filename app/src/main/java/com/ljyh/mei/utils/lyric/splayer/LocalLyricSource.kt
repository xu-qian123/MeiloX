package com.ljyh.mei.utils.lyric.splayer

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.ljyh.mei.di.repository.SongRepository
import com.ljyh.mei.utils.lyric.resolveLocalLyricSidecars
import com.ljyh.mei.utils.lyric.readSidecarText
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withContext
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.json.JSONObject
import timber.log.Timber
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.Charset
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Local lyric sources:
 * - audio sidecar files (kept from MeiloX)
 * - embedded tag lyrics (FieldKey.LYRICS)
 * - SAF local lyric repository, indexed like SPlayer-Next's localLyricRepo
 */
@Singleton
class LocalLyricSource @Inject constructor(
    @ApplicationContext private val context: Context,
    private val songRepository: SongRepository,
    private val settingsRepository: LyricSettingsRepository,
    private val cacheRepository: LyricCacheRepository,
) {
    private data class RepoIndex(val byKey: Map<String, List<RepoCandidate>>)

    private data class RepoCandidate(
        val uri: Uri,
        val format: LyricFormat,
        val artist: String,
    )

    @Volatile
    private var cachedIndexes: Pair<List<String>, Map<String, RepoIndex>>? = null

    suspend fun resolveLocalFile(track: LyricTrack): ResolvedLyric? = withContext(Dispatchers.IO) {
        val songKey = track.trackKey.ifBlank { track.id }
        val path = songRepository.getSong(songKey).firstOrNull()?.path?.takeIf { it.isNotBlank() }
            ?: return@withContext null
        readSidecar(path)?.let { return@withContext it }
        readEmbedded(path)
    }

    private fun readSidecar(path: String): ResolvedLyric? {
        val sidecars = resolveLocalLyricSidecars(path)
        val main = sidecars.lyric?.readSidecarText() ?: return null
        val translation = sidecars.translation?.readSidecarText()
        val romanization = sidecars.romanization?.readSidecarText()
        return ResolvedLyric(
            source = LyricSourceInfo(
                source = LyricSourceType.External,
                format = LyricFormatTools.detect(main, LyricFormat.LRC),
                wordTimed = LyricFormatTools.hasWordTiming(main),
            ),
            input = LyricInput(
                content = main,
                translation = translation,
                translationFormat = translation?.let { LyricFormat.LRC },
                romaji = romanization,
                romajiFormat = romanization?.let { LyricFormat.LRC },
            ),
        )
    }

    private fun readEmbedded(path: String): ResolvedLyric? = runCatching {
        val file = File(path)
        if (!file.isFile) return@runCatching null
        val tag = AudioFileIO.read(file).tag ?: return@runCatching null
        val lyric = tag.getFirst(FieldKey.LYRICS)?.takeIf { it.isNotBlank() } ?: return@runCatching null
        ResolvedLyric(
            source = LyricSourceInfo(
                source = LyricSourceType.Embedded,
                format = LyricFormatTools.detect(lyric, LyricFormat.LRC),
                wordTimed = LyricFormatTools.hasWordTiming(lyric),
            ),
            input = LyricInput(content = lyric),
        )
    }.onFailure { Timber.tag(TAG).d(it, "Cannot read embedded lyric") }.getOrNull()

    /** Match the configured local lyric repositories. */
    suspend fun matchLocalRepo(track: LyricTrack, settings: LyricSettings): ResolvedLyric? =
        withContext(Dispatchers.IO) {
            if (!settings.enableLocalRepo || settings.localRepoDirs.isEmpty()) return@withContext null
            val indexes = getIndexes(settings.localRepoDirs)
            if (indexes.isEmpty()) return@withContext null
            val attempted = mutableSetOf<Uri>()

            suspend fun readMatch(keys: List<String>, artist: String = ""): ResolvedLyric? {
                val candidates = ArrayList<RepoCandidate>()
                for (index in indexes) {
                    for (key in keys) {
                        index.byKey[key]?.let { candidates += it }
                    }
                }
                val formatOrder = settings.formatOrder.ifEmpty { defaultLyricFormatOrder }
                fun artistRank(name: String): Int {
                    if (artist.isBlank() || name == artist) return if (artist.isBlank()) 0 else 0
                    return if (name.isNotBlank() && (artist.contains(name) || name.contains(artist))) 1 else 2
                }
                candidates.sortWith(
                    compareBy<RepoCandidate> { artistRank(it.artist) }
                        .thenBy { candidate ->
                            val index = formatOrder.indexOf(candidate.format)
                            if (index == -1) formatOrder.size else index
                        },
                )
                for (candidate in candidates) {
                    if (!attempted.add(candidate.uri)) continue
                    val text = readUriText(candidate.uri) ?: continue
                    if (text.isBlank()) continue
                    return ResolvedLyric(
                        source = LyricSourceInfo(
                            source = LyricSourceType.External,
                            format = candidate.format,
                            wordTimed = LyricFormatTools.hasWordTiming(text),
                        ),
                        input = LyricInput(content = text),
                    )
                }
                return null
            }

            suspend fun readById(platform: LyricPlatform, id: String, extraId: String? = null): ResolvedLyric? {
                val keys = mutableListOf("${platform.wire}:$id")
                if (!extraId.isNullOrBlank()) keys += "${platform.wire}:$extraId"
                val numericId = if (platform == LyricPlatform.QqMusic && !extraId.isNullOrBlank() && extraId.all { it.isDigit() }) {
                    extraId
                } else {
                    id
                }
                if (numericId.all { it.isDigit() } && numericId.isNotEmpty()) keys += "file:$numericId"
                return readMatch(keys)
            }

            val source = track.source
            if (source == LyricPlatform.Netease || source == LyricPlatform.QqMusic) {
                val extraId = if (source == LyricPlatform.QqMusic) track.extId else null
                readById(source, track.id, extraId)?.let { return@withContext it }
            }
            val titleKey = "title:${LyricMatchPolicy.normalize(track.title)}"
            val firstArtist = LyricMatchPolicy.normalize(track.artists.firstOrNull())
            readMatch(listOf(titleKey), firstArtist)?.let { return@withContext it }

            val fingerprint = LyricFingerprint.buildFingerprint(track)
            for (platform in listOf(LyricPlatform.Netease, LyricPlatform.QqMusic)) {
                val match = cacheRepository.getMatch(fingerprint, platform) ?: continue
                val mid = parseMid(match.extra)
                readById(platform, match.platformId, mid)?.let { return@withContext it }
            }
            null
        }

    fun clearIndexCache() {
        cachedIndexes = null
    }

    private suspend fun getIndexes(dirs: List<String>): List<RepoIndex> {
        val existing = cachedIndexes
        if (existing != null && existing.first == dirs) return existing.second.values.toList()
        val built = LinkedHashMap<String, RepoIndex>()
        for (dir in dirs) {
            built[dir] = runCatching { buildIndex(Uri.parse(dir)) }
                .onFailure { Timber.tag(TAG).w(it, "Cannot index lyric repo $dir") }
                .getOrElse { RepoIndex(emptyMap()) }
        }
        cachedIndexes = dirs to built
        return built.values.toList()
    }

    private fun buildIndex(treeUri: Uri): RepoIndex {
        val resolver = context.contentResolver
        val index = HashMap<String, MutableList<RepoCandidate>>()
        val rootDocumentId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return RepoIndex(emptyMap())

        fun put(key: String, candidate: RepoCandidate) {
            index.getOrPut(key) { ArrayList() }.add(candidate)
        }

        fun visit(documentId: String) {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
            )
            val children = ArrayList<Triple<String, String, String>>()
            resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0)
                    val name = cursor.getString(1) ?: continue
                    val mime = cursor.getString(2).orEmpty()
                    children += Triple(id, name, mime)
                }
            }
            for ((id, name, mime) in children) {
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    visit(id)
                    continue
                }
                val format = when {
                    name.endsWith(".ttml", ignoreCase = true) -> LyricFormat.TTML
                    name.endsWith(".lrc", ignoreCase = true) -> LyricFormat.LRC
                    else -> continue
                }
                val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                val text = readUriText(uri) ?: continue
                val keys = ArrayList<String>()
                var title: String? = null
                var artist: String? = null
                if (format == LyricFormat.TTML) {
                    val meta = extractTtmlMeta(text)
                    meta.ncmIds.forEach { keys += "netease:$it" }
                    meta.qqIds.forEach { keys += "qqmusic:$it" }
                    title = meta.name
                    artist = meta.artist
                } else {
                    val tags = parseLrcTags(text)
                    title = tags.first
                    artist = tags.second
                }
                if (keys.isEmpty()) {
                    val fileId = Regex("""(?:^|\.)(\d+)\.[^.]+${'$'}""").find(name)?.groupValues?.getOrNull(1)
                    if (!fileId.isNullOrBlank()) keys += "file:$fileId"
                }
                val normalizedTitle = title?.let { LyricMatchPolicy.normalize(it) }.orEmpty()
                if (normalizedTitle.isNotEmpty()) keys += "title:$normalizedTitle"
                val candidate = RepoCandidate(uri, format, LyricMatchPolicy.normalize(artist))
                for (key in keys) put(key, candidate)
            }
        }

        visit(rootDocumentId)
        return RepoIndex(index.mapValues { it.value.toList() })
    }

    private data class TtmlMeta(
        val name: String? = null,
        val artist: String? = null,
        val ncmIds: List<String> = emptyList(),
        val qqIds: List<String> = emptyList(),
    )

    private fun extractTtmlMeta(text: String): TtmlMeta {
        val bodyAt = text.indexOf("<body")
        val head = if (bodyAt > 0) text.substring(0, bodyAt) else text.take(8000)
        var name: String? = null
        var artist: String? = null
        val ncmIds = ArrayList<String>()
        val qqIds = ArrayList<String>()
        val regex = Regex("""<amll:meta\b[^>]*>""", RegexOption.IGNORE_CASE)
        for (match in regex.findAll(head)) {
            val tag = match.value
            val key = readXmlAttr(tag, "key") ?: continue
            val value = readXmlAttr(tag, "value") ?: continue
            when (key) {
                "musicName" -> if (name == null) name = value
                "artists" -> if (artist == null) artist = value
                "ncmMusicId" -> ncmIds += value
                "qqMusicId" -> qqIds += value
            }
        }
        return TtmlMeta(name, artist, ncmIds, qqIds)
    }

    private fun readXmlAttr(tag: String, name: String): String? {
        val match = Regex("""\b$name\s*=\s*(?:"([^"]*)"|'([^']*)')""", RegexOption.IGNORE_CASE).find(tag)
            ?: return null
        val raw = match.groupValues[1].ifEmpty { match.groupValues[2] }
        return decodeXmlEntities(raw)
    }

    private fun decodeXmlEntities(text: String): String {
        if (!text.contains('&')) return text
        return text
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#039;", "'")
            .replace("&nbsp;", " ")
    }

    private fun parseLrcTags(text: String): Pair<String?, String?> {
        var title: String? = null
        var artist: String? = null
        val regex = Regex("""^[ \t]*\[(ti|ar):(.+?)][ \t]*\r?${'$'}""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))
        for (match in regex.findAll(text.take(4096))) {
            val value = match.groupValues[2].trim()
            if (value.isEmpty()) continue
            if (match.groupValues[1].equals("ti", ignoreCase = true)) title = value else artist = value
        }
        return title to artist
    }

    private fun readUriText(uri: Uri): String? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val bytes = input.readBytes()
            decodeBytes(bytes)
        }
    }.onFailure { Timber.tag(TAG).d(it, "Cannot read lyric document $uri") }.getOrNull()

    private fun decodeBytes(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val hasUtf8Bom = bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        if (hasUtf8Bom) return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        val utf8 = String(bytes, Charsets.UTF_8)
        if ('\uFFFD' !in utf8) return utf8
        return runCatching { String(bytes, Charset.forName("GB18030")) }.getOrDefault(utf8)
    }

    private fun parseMid(extra: String?): String? {
        if (extra.isNullOrBlank()) return null
        return runCatching { JSONObject(extra).optString("mid").takeIf { it.isNotBlank() } }.getOrNull()
    }

    private companion object {
        const val TAG = "LocalLyricSource"
    }
}
