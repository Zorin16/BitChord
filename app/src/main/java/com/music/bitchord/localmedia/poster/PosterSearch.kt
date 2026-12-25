/*
 * ArchiveTune (2026)
 * © Rukamori — github.com/rukamori
 * GPL-3.0 License | Contributors: see git history
 * Do not remove or alter this notice. - Per GPL-3.0 Section 4 & Section 5
 *
 * Ported into this BitChord fork (Zorin16/BitChord, by Zayn Stark) from
 * Loda's ArchiveTune fork for lyrics/poster embedding; logic unchanged
 * apart from package name and logging.
 */

package com.music.bitchord.localmedia.poster

import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

/** One poster (cover art) candidate found online. Nothing is applied until
 *  the user explicitly picks one and confirms embedding it. */
data class PosterCandidate(
    /** Human-readable source label, e.g. "Apple Music", "Deezer". */
    val source: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    /** Smaller image for the candidate grid. */
    val thumbnailUrl: String,
    /** High-resolution image that gets downloaded and embedded. */
    val fullUrl: String,
)

/**
 * Result of a poster search. [failedSources] names the providers that could
 * not be reached/parsed, so the UI can say "some sources unavailable"
 * instead of silently showing fewer results. When every source failed and
 * [candidates] is empty, the UI shows a no-network style error.
 */
data class PosterSearchOutcome(
    val candidates: List<PosterCandidate>,
    val failedSources: List<String>,
)

/**
 * Searches free, no-API-key sources for high-resolution cover art:
 *  - iTunes Search API (`artworkUrl100` upscaled to 1000x1000),
 *  - Deezer API (`album.cover_xl`, 1000x1000),
 *  - MusicBrainz recording search + Cover Art Archive (`front-1200`).
 *
 * Sources are queried in parallel; one failing source never blocks the
 * others. Results are interleaved (best of each source first) and deduped
 * by normalized artwork URL, so the same album cover returned for ten
 * tracks of one album appears once.
 */
object PosterSearch {
    const val SOURCE_APPLE = "Apple Music"
    const val SOURCE_DEEZER = "Deezer"
    const val SOURCE_MUSICBRAINZ = "MusicBrainz"

    private const val MAX_PER_SOURCE = 24
    private const val MAX_MUSICBRAINZ_RELEASES = 8
    private const val USER_AGENT =
        "BitChord/1.13 (local music player; poster search)"

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    suspend fun search(query: String): PosterSearchOutcome {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return PosterSearchOutcome(emptyList(), emptyList())
        return withContext(Dispatchers.IO) {
            coroutineScope {
                val jobs =
                    listOf(
                        async { runSource(SOURCE_APPLE) { searchITunes(trimmed) } },
                        async { runSource(SOURCE_DEEZER) { searchDeezer(trimmed) } },
                        async { runSource(SOURCE_MUSICBRAINZ) { searchMusicBrainz(trimmed) } },
                    )
                val results = jobs.awaitAll()
                PosterSearchOutcome(
                    candidates = interleaveAndDedupe(results.map { it.second }),
                    failedSources = results.filter { it.first }.map { it.third },
                )
            }
        }
    }

    /** Returns (failed, candidates, sourceName); never throws except on cancel. */
    private suspend fun runSource(
        source: String,
        block: suspend () -> List<PosterCandidate>,
    ): Triple<Boolean, List<PosterCandidate>, String> =
        try {
            Triple(false, block(), source)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("BitChord", "Poster search failed for source $source", e)
            Triple(true, emptyList(), source)
        }

    // ------------------------------------------------------------- iTunes

    private fun searchITunes(query: String): List<PosterCandidate> {
        val url =
            "https://itunes.apple.com/search?term=${encode(query)}" +
                "&media=music&entity=song&limit=$MAX_PER_SOURCE"
        val results = getJson(url).optJSONArray("results") ?: return emptyList()
        val candidates = mutableListOf<PosterCandidate>()
        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            val artwork = item.optString("artworkUrl100").takeIf { it.isNotBlank() } ?: continue
            candidates +=
                PosterCandidate(
                    source = SOURCE_APPLE,
                    title = item.optString("trackName"),
                    artist = item.optString("artistName"),
                    album = item.optString("collectionName").takeIf { it.isNotBlank() },
                    thumbnailUrl = upscaleITunesArtwork(artwork, 300),
                    fullUrl = upscaleITunesArtwork(artwork, 1000),
                )
        }
        return candidates
    }

    /** `.../100x100bb.jpg` -> `.../1000x1000bb.jpg` (Apple CDN size swap). */
    private fun upscaleITunesArtwork(url: String, size: Int): String =
        url.replace(Regex("""\d+x\d+bb"""), "${size}x${size}bb")

    // ------------------------------------------------------------- Deezer

    private fun searchDeezer(query: String): List<PosterCandidate> {
        val url = "https://api.deezer.com/search?q=${encode(query)}&limit=$MAX_PER_SOURCE"
        val data = getJson(url).optJSONArray("data") ?: return emptyList()
        val candidates = mutableListOf<PosterCandidate>()
        for (i in 0 until data.length()) {
            val item = data.optJSONObject(i) ?: continue
            val album = item.optJSONObject("album") ?: continue
            val full =
                album.optString("cover_xl").takeIf { it.isNotBlank() }
                    ?: album.optString("cover_big").takeIf { it.isNotBlank() }
                    ?: continue
            val thumb =
                album.optString("cover_medium").takeIf { it.isNotBlank() } ?: full
            candidates +=
                PosterCandidate(
                    source = SOURCE_DEEZER,
                    title = item.optString("title"),
                    artist = item.optJSONObject("artist")?.optString("name").orEmpty(),
                    album = album.optString("title").takeIf { it.isNotBlank() },
                    thumbnailUrl = thumb,
                    fullUrl = full,
                )
        }
        return candidates
    }

    // -------------------------------------------------------- MusicBrainz

    private suspend fun searchMusicBrainz(query: String): List<PosterCandidate> {
        // Plain terms only: strip Lucene syntax so arbitrary user text
        // (brackets, quotes, colons in titles) cannot break the query.
        val luceneQuery = query.replace(Regex("""[+\-&|!(){}[\]^"~*?:\\/]"""), " ")
            .replace(Regex("""\s+"""), " ").trim()
        if (luceneQuery.isEmpty()) return emptyList()
        val url =
            "https://musicbrainz.org/ws/2/recording/?query=${encode(luceneQuery)}" +
                "&fmt=json&limit=15"
        val recordings = getJson(url).optJSONArray("recordings") ?: return emptyList()

        // First release of each recording, deduped by release id.
        data class ReleaseHit(val releaseId: String, val title: String, val artist: String, val album: String?)
        val hits = mutableListOf<ReleaseHit>()
        val seenReleases = mutableSetOf<String>()
        for (i in 0 until recordings.length()) {
            if (hits.size >= MAX_MUSICBRAINZ_RELEASES) break
            val recording = recordings.optJSONObject(i) ?: continue
            val releases = recording.optJSONArray("releases") ?: continue
            val artist =
                recording.optJSONArray("artist-credit")
                    ?.let { credits ->
                        (0 until credits.length()).mapNotNull { index ->
                            credits.optJSONObject(index)?.optString("name")?.takeIf { it.isNotBlank() }
                        }.joinToString(", ")
                    }.orEmpty()
            for (r in 0 until releases.length()) {
                val release = releases.optJSONObject(r) ?: continue
                val releaseId = release.optString("id").takeIf { it.isNotBlank() } ?: continue
                if (!seenReleases.add(releaseId)) continue
                hits +=
                    ReleaseHit(
                        releaseId = releaseId,
                        title = recording.optString("title"),
                        artist = artist,
                        album = release.optString("title").takeIf { it.isNotBlank() },
                    )
                break // one release per recording is enough
            }
        }
        if (hits.isEmpty()) return emptyList()

        // Cover Art Archive 404s when a release has no front cover; probe
        // with HEAD (in parallel) so the grid never shows dead tiles.
        return coroutineScope {
            hits.map { hit ->
                async(Dispatchers.IO) {
                    val thumb = "https://coverartarchive.org/release/${hit.releaseId}/front-500"
                    if (!headOk(thumb)) {
                        null
                    } else {
                        PosterCandidate(
                            source = SOURCE_MUSICBRAINZ,
                            title = hit.title,
                            artist = hit.artist,
                            album = hit.album,
                            thumbnailUrl = thumb,
                            fullUrl = "https://coverartarchive.org/release/${hit.releaseId}/front-1200",
                        )
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    // -------------------------------------------------------------- helpers

    private fun getJson(url: String): JSONObject {
        val request =
            Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code} for poster search")
            }
            val body = response.body?.string() ?: throw IllegalStateException("Empty response")
            return JSONObject(body)
        }
    }

    private fun headOk(url: String): Boolean =
        runCatching {
            val request =
                Request.Builder()
                    .url(url)
                    .head()
                    .header("User-Agent", USER_AGENT)
                    .build()
            client.newCall(request).execute().use { it.isSuccessful }
        }.getOrDefault(false)

    private fun encode(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name())

    /**
     * Round-robin across sources (best hit of each first) and dedupe by
     * normalized full-size URL. iTunes/Deezer return the same album cover
     * for every track of an album; those collapse to one candidate.
     */
    private fun interleaveAndDedupe(perSource: List<List<PosterCandidate>>): List<PosterCandidate> {
        val seen = mutableSetOf<String>()
        val merged = mutableListOf<PosterCandidate>()
        val maxSize = perSource.maxOfOrNull { it.size } ?: 0
        for (index in 0 until maxSize) {
            for (sourceResults in perSource) {
                val candidate = sourceResults.getOrNull(index) ?: continue
                if (seen.add(normalizeArtworkUrl(candidate.fullUrl))) {
                    merged += candidate
                }
            }
        }
        return merged
    }

    private fun normalizeArtworkUrl(url: String): String =
        url.substringBefore('?')
            .replace(Regex("""\d+x\d+bb"""), "SIZEbb")
            .lowercase()
}
