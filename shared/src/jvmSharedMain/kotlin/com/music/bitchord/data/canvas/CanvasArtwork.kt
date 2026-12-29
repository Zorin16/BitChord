package com.music.bitchord.data.canvas

import java.text.Normalizer
import java.util.Locale

/**
 * Which provider a clip came from — read in one place, by
 * [CanvasArtworkPlayer][com.music.bitchord.ui.player.CanvasArtworkPlayer]'s
 * caller, to decide whether the backdrop should keep re-tinting itself off
 * the clip as it loops rather than settling on its first frame. See that
 * call site for why Spotify's Canvas gets the periodic re-tint and the other
 * three don't.
 */
enum class CanvasSource { SPOTIFY, APPLE, YANDEX, OTHER }

/**
 * A looping video that stands in for a track's cover art — what Spotify calls
 * a Canvas and Apple calls motion artwork.
 *
 * [url] is what the player mounts; [fallbackUrl] is tried once if that errors,
 * which is how the Apple provider hands over a second rendition of the same
 * clip when the preferred one won't decode. The three metadata fields are not
 * decoration: providers search by free text and will happily return the wrong
 * album's clip, so [matches] re-checks the answer against what's playing.
 */
data class CanvasArtwork(
    val url: String,
    val fallbackUrl: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val source: CanvasSource = CanvasSource.OTHER,
    /**
     * The same clip framed 3:4, when the provider has one. Only the phone
     * player takes it (it runs the clip under the whole screen); everywhere
     * else keeps the square [url].
     */
    val portraitUrl: String? = null,
    /** The catalogue track's own duration, when the provider states one. */
    val durationMs: Long = 0,
) {
    /**
     * Whether this clip really belongs to the track we asked about.
     *
     * Morphe-style soft matching (user-confirmed 2026-12-29): the primary
     * artist must be credited and the title must line up (exact or one
     * containing the other, so "(feat. …)"/edition packaging on one side
     * doesn't reject the right clip), and the duration must agree within
     * [DURATION_TOLERANCE_MS] when both sides state one. The album is a
     * scoring signal inside providers, never a gate here — requiring every
     * credited artist plus the exact album was rejecting collaborations and
     * single/deluxe editions whose clip plainly existed.
     */
    fun matches(
        wantTitle: String,
        wantArtist: String,
        wantAlbum: String?,
        wantDurationMs: Long = 0,
    ): Boolean {
        val gotTitle = title?.normalizeForMatch().orEmpty()
        val wantedTitle = wantTitle.normalizeForMatch()
        val titleOk = title == null || wantedTitle.isBlank() || gotTitle.isBlank() ||
            gotTitle == wantedTitle || gotTitle.contains(wantedTitle) || wantedTitle.contains(gotTitle)

        val primary = splitArtists(wantArtist).firstOrNull()
        val credited = splitArtists(artist.orEmpty())
        val artistOk = artist == null || primary == null || credited.isEmpty() ||
            credited.any { it == primary }

        val durationOk = wantDurationMs <= 0 || durationMs <= 0 ||
            kotlin.math.abs(wantDurationMs - durationMs) <= DURATION_TOLERANCE_MS

        return titleOk && artistOk && durationOk
    }

    companion object {
        /** Catalogues round durations; five seconds absorbs that and intro/outro trims. */
        const val DURATION_TOLERANCE_MS = 5_000L
    }

}

/**
 * Case, accents and punctuation all differ between YouTube Music, Apple and
 * Tidal for the same release — "Beyoncé - CRAZY IN LOVE (feat. JAY-Z)" against
 * "Beyonce Crazy in Love feat Jay Z". Fold all three away before comparing.
 */
fun String.normalizeForMatch(): String =
    Normalizer.normalize(this, Normalizer.Form.NFD)
        .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
        .lowercase(Locale.ROOT)
        .replace(Regex("[^a-z0-9\\s]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

/**
 * One credit string into its individual artists. Every service picks its own
 * separator — commas, ampersands, "feat.", a bare "x" between collaborators —
 * so comparing the joined strings would fail on formatting alone.
 */
fun splitArtists(raw: String): List<String> =
    raw.split(ARTIST_SEPARATORS)
        .map { it.normalizeForMatch() }
        .filter { it.isNotBlank() }

private val ARTIST_SEPARATORS = Regex(
    "(?:\\s*,\\s*|\\s*&\\s*|\\s+×\\s+|\\s+x\\s+|\\bfeat\\.?\\b|\\bft\\.?\\b|\\bfeaturing\\b|\\bwith\\b)",
    RegexOption.IGNORE_CASE,
)
