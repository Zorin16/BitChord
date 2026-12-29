package com.music.bitchord.data.canvas

import com.music.bitchord.data.DebugLog as Log
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * Yandex Music's "video shot" — a short looping portrait video without
 * sound, the same idea as Spotify Canvas, with no account needed.
 *
 * Added following the Morphe animated-artwork approach (user-confirmed
 * 2026-12-29); written from the endpoint's own response shape. Yandex Music
 * blocks the search with HTTP 451 in some countries; that answer disables
 * this source for the rest of the process instead of being retried per
 * track, and is reported as [CanvasMissReason.REGION_BLOCKED] so the share
 * sheet can say so.
 *
 * Matching is scored, Morphe-style: primary artist credited, exact title
 * beats partial, the album only adds score, and the duration must agree
 * within [CanvasArtwork.DURATION_TOLERANCE_MS] when both sides state one.
 * The best-scoring track decides — if it has no video shot, a weaker
 * version's clip is not substituted.
 */
object YandexCanvas {

    private const val TAG = "YandexCanvas"
    private const val SEARCH_URL = "https://api.music.yandex.net/search"
    private const val HTTP_REGION_BLOCKED = 451
    private const val MAX_CHECKED_RESULTS = 10
    private const val SCORE_EXACT_TITLE = 20
    private const val SCORE_PARTIAL_TITLE = 8
    private const val SCORE_ALBUM = 10

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    @Volatile
    private var searchBlocked = false

    fun search(title: String, artist: String, album: String?, durationMs: Long = 0): CanvasArtwork? =
        searchWithReason(title, artist, album, durationMs).artwork

    fun searchWithReason(
        title: String,
        artist: String,
        album: String?,
        durationMs: Long = 0,
    ): CanvasLookup {
        if (searchBlocked) return CanvasLookup.miss(CanvasMissReason.REGION_BLOCKED)

        val query = if (title.normalizeForMatch().contains(artist.normalizeForMatch())) {
            title
        } else {
            "$artist $title"
        }
        val url = SEARCH_URL.toHttpUrl().newBuilder()
            .addQueryParameter("type", "track")
            .addQueryParameter("page", "0")
            .addQueryParameter("text", query)
            .build()
            .toString()

        val (code, body) = canvasGetWithStatus(url, mapOf("User-Agent" to YANDEX_UA))
        if (code == HTTP_REGION_BLOCKED) {
            Log.d(TAG, "Yandex Music blocked here (451); not searching again this process")
            searchBlocked = true
            return CanvasLookup.miss(CanvasMissReason.REGION_BLOCKED)
        }
        if (body == null) {
            Log.w(TAG, "search failed, http $code")
            return CanvasLookup.miss(CanvasMissReason.FAILED)
        }

        val results = runCatching {
            json.parseToJsonElement(body).jsonObject["result"]?.jsonObject
                ?.get("tracks")?.jsonObject?.get("results")?.jsonArray
        }.getOrNull() ?: return CanvasLookup.miss(CanvasMissReason.NOT_FOUND)

        var best: CanvasArtwork? = null
        var bestScore = 0
        var bestHasClip = false
        for (element in results.take(MAX_CHECKED_RESULTS)) {
            val track = element as? JsonObject ?: continue
            val trackDuration = track["durationMs"]?.jsonPrimitive?.longOrNull ?: 0
            if (durationMs > 0 && trackDuration > 0 &&
                kotlin.math.abs(durationMs - trackDuration) > CanvasArtwork.DURATION_TOLERANCE_MS
            ) continue

            val score = score(track, title, artist, album)
            if (score <= bestScore) continue
            bestScore = score

            val videoUrl = track["backgroundVideoUri"]?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.startsWith("https://") }
            bestHasClip = videoUrl != null
            best = videoUrl?.let {
                CanvasArtwork(
                    url = it,
                    portraitUrl = it,
                    title = track["title"]?.jsonPrimitive?.contentOrNull,
                    artist = trackArtists(track).joinToString(", ").ifBlank { null },
                    album = trackAlbum(track),
                    source = CanvasSource.YANDEX,
                    durationMs = trackDuration,
                )
            }
        }

        Log.d(TAG, "search '$query' best score $bestScore clip=$bestHasClip")
        return best?.let(CanvasLookup::hit)
            ?: CanvasLookup.miss(CanvasMissReason.NOT_FOUND)
    }

    private fun score(track: JsonObject, title: String, artist: String, album: String?): Int {
        val available = track["available"]?.jsonPrimitive?.booleanOrNull ?: true
        if (!available) return 0

        val primary = splitArtists(artist).firstOrNull() ?: return 0
        val credited = trackArtists(track).flatMap { splitArtists(it) }
        if (credited.none { it == primary }) return 0

        val name = track["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val version = track["version"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val wantTitle = title.normalizeForMatch()
        val gotName = name.normalizeForMatch()
        val gotFull = if (version.isBlank()) gotName else "$name $version".normalizeForMatch()

        var score = when {
            gotFull == wantTitle -> SCORE_EXACT_TITLE
            gotName.isNotBlank() && (wantTitle.contains(gotName) || gotName.contains(wantTitle)) ->
                SCORE_PARTIAL_TITLE
            else -> return 0
        }

        val gotAlbum = trackAlbum(track)
        if (!album.isNullOrBlank() && !gotAlbum.isNullOrBlank() &&
            gotAlbum.normalizeForMatch() == album.normalizeForMatch()
        ) {
            score += SCORE_ALBUM
        }
        return score
    }

    private fun trackArtists(track: JsonObject): List<String> =
        track["artists"]?.jsonArray
            ?.mapNotNull { (it as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull }
            .orEmpty()

    private fun trackAlbum(track: JsonObject): String? =
        track["albums"]?.jsonArray?.firstOrNull()
            ?.let { (it as? JsonObject)?.get("title")?.jsonPrimitive?.contentOrNull }

    private const val YANDEX_UA =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36"
}
