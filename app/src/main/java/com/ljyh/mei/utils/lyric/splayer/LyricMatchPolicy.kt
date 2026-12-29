package com.ljyh.mei.utils.lyric.splayer

import com.ljyh.mei.utils.lyric.edit.LyricFormatDetector
import com.ljyh.mei.utils.lyric.edit.LyricTextFormat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/** Cross-platform lyric candidate matching, ported from SPlayer-Next. */
object LyricMatchPolicy {
    private val normalizeRegex = Regex("""[、&;，,/|()·・\s\-_'\"‘’“”`~!?？！.。]+""")
    private val artistSplitRegex = Regex("""[、&;，,/|·・]+""")
    private const val NAME_CONTAIN_MIN_RATIO = 0.34
    private const val DURATION_CLOSE_TOLERANCE_MS = 5_000L
    private const val DURATION_FAR_TOLERANCE_MS = 20_000L

    data class ArtistMatch(val exact: Boolean, val contains: Boolean) {
        val usable: Boolean get() = exact || contains
    }

    fun normalize(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        return text.lowercase().replace(normalizeRegex, "")
    }

    private fun bothContains(left: String, right: String): Boolean =
        left.isNotEmpty() && right.isNotEmpty() && (left.contains(right) || right.contains(left))

    private fun splitArtists(text: String?): List<String> =
        (text ?: "").split(artistSplitRegex).map(::normalize).filter { it.isNotEmpty() }

    fun normalizeTrackArtists(track: LyricTrack): List<String> =
        track.artists.map(::normalize).filter { it.isNotEmpty() }

    /** Search keyword uses all artists, matching SPlayer's request format. */
    fun buildLyricSearchKeyword(track: LyricTrack): String =
        listOf(track.title, track.artists.joinToString(" "))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" ")

    /**
     * TTML search API is unreliable with artist names; the default keyword only
     * searches the title, and artists are compared locally.
     */
    fun getTtmlSearchText(keyword: String, track: LyricTrack): String =
        if (normalize(keyword) == normalize(buildLyricSearchKeyword(track))) track.title else keyword

    fun artistMatches(candidateArtist: String?, trackArtists: List<String>): ArtistMatch {
        if (trackArtists.isEmpty()) return ArtistMatch(false, false)
        val candidateText = candidateArtist ?: ""
        val candidateFull = normalize(candidateText)
        val candidateParts = splitArtists(candidateText)
        if (candidateFull.isEmpty()) return ArtistMatch(false, false)
        if (trackArtists.any { it == candidateFull || candidateParts.any { part -> part == it } }) {
            return ArtistMatch(true, false)
        }
        val contains = trackArtists.any { artist ->
            artist.length >= 2 && (
                bothContains(candidateFull, artist) ||
                    candidateParts.any { part -> bothContains(part, artist) }
                )
        }
        return ArtistMatch(false, contains)
    }

    fun durationClose(leftMs: Long?, rightMs: Long?, toleranceMs: Long = DURATION_CLOSE_TOLERANCE_MS): Boolean {
        if (leftMs == null || rightMs == null || leftMs <= 0L || rightMs <= 0L) return false
        return abs(leftMs - rightMs) <= toleranceMs
    }

    fun durationFar(leftMs: Long?, rightMs: Long?, toleranceMs: Long = DURATION_FAR_TOLERANCE_MS): Boolean {
        if (leftMs == null || rightMs == null || leftMs <= 0L || rightMs <= 0L) return false
        return abs(leftMs - rightMs) > toleranceMs
    }

    fun getCandidateTags(candidate: LyricCandidate, track: LyricTrack): Set<LyricCandidateTag> {
        val tags = mutableSetOf<LyricCandidateTag>()
        val candidateName = normalize(candidate.name)
        if (candidateName.isNotEmpty() && candidateName == normalize(track.title)) {
            tags += LyricCandidateTag.Name
        }
        if (artistMatches(candidate.artist, normalizeTrackArtists(track)).usable) {
            tags += LyricCandidateTag.Artist
        }
        if (durationClose(candidate.durationMs, track.durationMs)) {
            tags += LyricCandidateTag.Duration
        }
        return tags
    }

    /**
     * Pick the best matching candidate from one platform's search result.
     *
     * Hard rules:
     * - title exact, or bidirectional contains with shorter/longer >= 0.34
     * - both durations present must not differ by more than 20s
     * - when track has artists, candidate must match at least one artist
     * Score: name exact +10 / contains +4, artist exact +5 / contains +2,
     * album exact +2, duration close +3.
     */
    fun pickBestCandidate(candidates: List<LyricCandidate>, track: LyricTrack): LyricCandidate? {
        val trackName = normalize(track.title)
        val trackArtists = normalizeTrackArtists(track)
        val trackAlbum = normalize(track.album)
        val trackDuration = track.durationMs.takeIf { it > 0L }
        var best: LyricCandidate? = null
        var bestScore = 0

        for (candidate in candidates) {
            val candidateName = normalize(candidate.name)
            val candidateAlbum = normalize(candidate.album)
            val nameExact = candidateName.isNotEmpty() && candidateName == trackName
            if (!nameExact) {
                if (!bothContains(candidateName, trackName)) continue
                val longer = max(candidateName.length, trackName.length)
                val shorter = min(candidateName.length, trackName.length)
                if (longer == 0 || shorter.toDouble() / longer < NAME_CONTAIN_MIN_RATIO) continue
            }
            if (durationFar(candidate.durationMs, trackDuration)) continue

            val artist = artistMatches(candidate.artist, trackArtists)
            if (trackArtists.isNotEmpty() && !artist.usable) continue
            if (!nameExact && !artist.usable && !durationClose(candidate.durationMs, trackDuration)) {
                continue
            }

            var score = if (nameExact) 10 else 4
            if (artist.exact) score += 5 else if (artist.contains) score += 2
            if (trackAlbum.isNotEmpty() && candidateAlbum == trackAlbum) score += 2
            if (durationClose(candidate.durationMs, trackDuration)) score += 3

            if (score > bestScore) {
                bestScore = score
                best = candidate
            }
        }
        return best
    }
}

object LyricFingerprint {
    private const val FINGERPRINT_VERSION = "v2"
    private const val DURATION_BUCKET_MS = 5_000L

    /** Identity shared by manual matches: title + all artists + 5s duration bucket. */
    fun buildTrackIdentity(track: LyricTrack): String {
        val title = LyricMatchPolicy.normalize(track.title)
        val artist = LyricMatchPolicy.normalizeTrackArtists(track).joinToString("")
        val bucket = if (track.durationMs > 0L) {
            (track.durationMs.toDouble() / DURATION_BUCKET_MS).roundToLong()
        } else 0L
        return "$title|$artist|$bucket"
    }

    /** Track fingerprint including match-rule version. */
    fun buildFingerprint(track: LyricTrack): String = "$FINGERPRINT_VERSION|${buildTrackIdentity(track)}"
}

object LyricFormatTools {
    fun detect(raw: String, fallback: LyricFormat = LyricFormat.LRC): LyricFormat {
        if (raw.isBlank()) return fallback
        return when (LyricFormatDetector.detect(raw)) {
            LyricTextFormat.TTML -> LyricFormat.TTML
            LyricTextFormat.YRC -> LyricFormat.YRC
            LyricTextFormat.QRC -> LyricFormat.QRC
            LyricTextFormat.ENHANCED_LRC -> LyricFormat.LRC
            LyricTextFormat.LRC -> LyricFormat.LRC
            LyricTextFormat.PLAIN -> fallback
        }
    }

    fun hasWordTiming(raw: String): Boolean {
        if (raw.isBlank()) return false
        return runCatching { LyricFormatDetector.hasWordTiming(raw) }.getOrDefault(false)
    }
}
