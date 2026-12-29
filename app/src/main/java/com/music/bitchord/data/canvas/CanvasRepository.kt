package com.music.bitchord.data.canvas

import android.content.Context
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Finds the looping video that belongs behind a track's or a release's cover
 * art — Spotify's Canvas, Apple's motion artwork.
 *
 * Four sources, asked in turn until one answers. They cover genuinely
 * different ground rather than being four routes to the same catalogue:
 * Apple has the most, Tidal has square covers on a lot of what Apple misses,
 * the community index is the only one that reaches back catalogue, and
 * Spotify has the original Canvas but needs the listener's own session
 * cookie to reach (see [SpotifyCanvas]) and is a free no-op without one.
 * Spotify goes last by default even once it's set up: it's the heaviest of the
 * four to reach (an offscreen WebView, not just a request) and the other three
 * between them already cover most of what it would have answered. The Spotify
 * integration setting can deliberately put it first when its original Canvas
 * is more important to the listener than that lookup cost.
 *
 * Every one of them is a public endpoint belonging to someone else, reached
 * without an account, and all of them will confidently answer a search with
 * the wrong record. So the shape of this is: ask, then re-check the answer
 * against what was asked for ([CanvasArtwork.matches]), and treat any failure
 * — network, parse, mismatch — as simply no canvas. The still art is always
 * underneath, so nothing here can break the player or the album page.
 *
 * Morphe-style caching (user-confirmed 2026-12-29): hits are kept on disk
 * (bounded, [DISK_CACHE_SIZE] lookups) so a found clip is instant next time,
 * and misses are only remembered briefly ([MISS_TTL_MS]) — a miss is never
 * final until restart, the next visit retries. Sources are asked in turn,
 * preferred first, first hit wins; Yandex (no account, portrait video shot)
 * sits after Apple and before Tidal/community, Spotify last unless the
 * listener prioritised it.
 */
object CanvasRepository {

    private const val TAG = "CanvasRepository"
    private const val CACHE_SIZE = 64
    private const val DISK_CACHE_SIZE = 40
    private const val MISS_TTL_MS = 10L * 60 * 1000

    /**
     * How long the preferred source gets alone before the next is asked too.
     *
     * This used to be a 12s deadline after which a source's answer was
     * discarded — and that was the bug behind a player that never showed a
     * clip the share sheet found: Apple's first lookup of a session pays a
     * token scrape (a multi-megabyte JS bundle on a weak phone) plus up to
     * four catalogue round trips, which on Loda's vivo runs past 12s. The
     * slow-but-right answer was thrown away, the remaining sources missed,
     * and the miss was then remembered for [MISS_TTL_MS], so replaying the
     * track stayed still while the share sheet — no deadline, token by then
     * warm — showed Apple colourful. The deadline also never actually moved
     * on early: it wrapped a blocking call in a coroutineScope, which waits
     * for its child however the await times out.
     *
     * So sources are staggered instead: preferred first, each next one joins
     * after this head start, first accepted hit wins, and a late answer is
     * still an answer. Preference is preserved for anything that replies
     * promptly; a hanging source only delays itself.
     */
    private const val SOURCE_STAGGER_MS = 4_000L

    /** Overall ceiling for one lookup, so a hung source cannot hold the lock forever. */
    private const val LOOKUP_TIMEOUT_MS = 60_000L

    /**
     * A settled answer for one track or release.
     *
     * [withAlbum] records whether the album name was known when this was
     * worked out. It is the one thing that can turn a miss into a hit later:
     * the album is what makes the catalogue searches land, and on the player
     * it resolves a beat after the track starts. A miss reached without it is
     * therefore provisional; everything else is final.
     */
    private class Entry(
        val artwork: CanvasArtwork?,
        val withAlbum: Boolean,
        val atMs: Long = System.currentTimeMillis(),
    )

    private val cache = object : LinkedHashMap<String, Entry>(CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>) =
            size > CACHE_SIZE
    }

    // Skipping through a queue fires a lookup per track. Serialising them
    // keeps three providers' worth of requests off the wire at once, and means
    // a track that was already resolved by the time its turn comes up is
    // answered from the cache instead of fetched again.
    private val lock = Mutex()

    // ---- Disk cache of hits ---------------------------------------------
    // Clip bytes already live in CanvasCache; this remembers which clip
    // belongs to which track, so a revisit paints instantly instead of
    // re-running every provider. Bounded and best-effort: any failure here
    // is just a cache miss.

    @Volatile private var diskFile: File? = null
    private var diskLoaded = false
    private val diskHits = LinkedHashMap<String, CanvasArtwork>()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun init(context: Context) {
        diskFile = File(context.cacheDir, "canvas-lookups.json")
    }

    private fun diskHit(key: String): CanvasArtwork? = synchronized(diskHits) {
        loadDiskLocked()
        diskHits[key]
    }

    private fun rememberDiskHit(key: String, artwork: CanvasArtwork) {
        synchronized(diskHits) {
            loadDiskLocked()
            diskHits.remove(key)
            diskHits[key] = artwork
            while (diskHits.size > DISK_CACHE_SIZE) {
                diskHits.remove(diskHits.keys.first())
            }
            saveDiskLocked()
        }
    }

    private fun loadDiskLocked() {
        if (diskLoaded) return
        diskLoaded = true
        val file = diskFile ?: return
        runCatching {
            if (!file.exists()) return
            val root = json.parseToJsonElement(file.readText()).jsonObject
            for ((key, value) in root) {
                val obj = value as? JsonObject ?: continue
                val url = obj["url"]?.jsonPrimitive?.contentOrNull ?: continue
                diskHits[key] = CanvasArtwork(
                    url = url,
                    fallbackUrl = obj["fallbackUrl"]?.jsonPrimitive?.contentOrNull,
                    title = obj["title"]?.jsonPrimitive?.contentOrNull,
                    artist = obj["artist"]?.jsonPrimitive?.contentOrNull,
                    album = obj["album"]?.jsonPrimitive?.contentOrNull,
                    source = runCatching {
                        CanvasSource.valueOf(obj["source"]?.jsonPrimitive?.contentOrNull ?: "OTHER")
                    }.getOrDefault(CanvasSource.OTHER),
                    portraitUrl = obj["portraitUrl"]?.jsonPrimitive?.contentOrNull,
                    durationMs = obj["durationMs"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0,
                )
            }
            while (diskHits.size > DISK_CACHE_SIZE) diskHits.remove(diskHits.keys.first())
        }.onFailure { Log.d(TAG, "disk canvas cache unreadable: ${it.message}") }
    }

    private fun saveDiskLocked() {
        val file = diskFile ?: return
        runCatching {
            val root = buildJsonObject {
                for ((key, art) in diskHits) {
                    put(key, buildJsonObject {
                        put("url", art.url)
                        art.fallbackUrl?.let { put("fallbackUrl", it) }
                        art.title?.let { put("title", it) }
                        art.artist?.let { put("artist", it) }
                        art.album?.let { put("album", it) }
                        put("source", art.source.name)
                        art.portraitUrl?.let { put("portraitUrl", it) }
                        put("durationMs", art.durationMs.toString())
                    })
                }
            }
            file.writeText(root.toString())
        }.onFailure { Log.d(TAG, "disk canvas cache unwritable: ${it.message}") }
    }

    /** "3:45" / "1:02:03" duration text to millis; 0 when unstated. */
    internal fun durationMsOf(song: Song): Long {
        val text = song.durationText?.trim().orEmpty()
        if (text.isBlank()) return 0
        val parts = text.split(":").map { it.trim().toLongOrNull() ?: return 0 }
        return when (parts.size) {
            2 -> (parts[0] * 60 + parts[1]) * 1000
            3 -> ((parts[0] * 60 + parts[1]) * 60 + parts[2]) * 1000
            else -> 0
        }
    }

    /**
     * The canvas for [song], or null when there isn't one. Never throws.
     *
     * A local file with no catalogue identity (no [Song.videoId]) is answered
     * as a miss without a request — there is nothing to search on.  Downloaded
     * tracks carry a videoId and full metadata, so they get the same canvas
     * lookup as streaming ones; network guards live in the caller
     * ([NowPlayingScreen], which checks [AppSettings.canvasOverCellular]).
     */
    suspend fun canvasFor(song: Song): CanvasArtwork? {
        // Only skip when there is no catalogue identity to search on.
        if (song.videoId.isBlank() && (song.localUri != null || song.localPath != null)) return null

        val title = song.title.cleaned()
        val artist = song.artist.cleaned()
        if (title.isBlank() || artist.isBlank()) return null

        // Keyed on the track alone. The album is deliberately not part of
        // this: it arrives after the player opens, and keying on it made the
        // late arrival look like a different question and run the whole chain
        // a second time. [reusable] decides when the earlier answer still
        // stands instead.
        val album = song.albumName
        val spotifyFirst = AppSettings.effectivePrioritizeSpotifyCanvas.value
        val spotifyDisabled = AppSettings.disableSpotifyCanvas.value
        val key = cacheKey("song|${song.videoId}", spotifyFirst, spotifyDisabled)

        val durationMs = durationMsOf(song)
        val spotify = suspend {
            if (AppSettings.disableSpotifyCanvas.value) null
            else SpotifyCanvas.search(title, artist, album, durationMs)
        }
        return resolve(key, album != null) {
            if (spotifyFirst) {
                firstHit(
                    spotify,
                    { AppleMusicCanvas.search(title, artist, album, durationMs) },
                    { YandexCanvas.search(title, artist, album, durationMs) },
                    { TidalCanvas.search(title, artist, album) },
                    { CommunityCanvas.search(title, artist, album) },
                ) { it.matches(title, artist, album, durationMs) }
            } else {
                firstHit(
                    { AppleMusicCanvas.search(title, artist, album, durationMs) },
                    { YandexCanvas.search(title, artist, album, durationMs) },
                    { TidalCanvas.search(title, artist, album) },
                    { CommunityCanvas.search(title, artist, album) },
                    spotify,
                ) { it.matches(title, artist, album, durationMs) }
            }
        }
    }

    /**
     * The animated covers the lyrics share can offer for [song], by source.
     *
     * Starts from the clip the player is already showing ([cached]) — that is
     * the one the listener has seen, and it was found with the album in hand,
     * which is what lets Apple's search land. Searching again here without it
     * was turning the player's own clip down. Whatever source the player's
     * clip didn't come from is then looked up on its own, Apple and Spotify
     * each, rather than first-hit-wins. A clip from Tidal or the community
     * index comes back under [CanvasSource.OTHER]. Each search is held to
     * [CanvasArtwork.matches].
     */
    /**
     * One source's clip for the lyrics share, with the reason when there
     * isn't one. The sheet asks each source independently and fills its
     * button in as answers land — no source waits on another (a hanging
     * Spotify lookup used to hold the Apple answer hostage).
     */
    suspend fun shareClipFor(song: Song, source: CanvasSource): CanvasLookup =
        withContext(Dispatchers.IO) {
            val playing = cached(song)
            if (playing?.source == source) return@withContext CanvasLookup.hit(playing)
            val title = song.title.cleaned()
            val artist = song.artist.cleaned()
            if (title.isBlank() || artist.isBlank()) {
                return@withContext CanvasLookup.miss(CanvasMissReason.NOT_FOUND)
            }
            val album = song.albumName ?: playing?.album
            val durationMs = durationMsOf(song)
            val lookup = runCatching {
                when (source) {
                    CanvasSource.APPLE ->
                        AppleMusicCanvas.searchWithReason(title, artist, album, durationMs)
                    CanvasSource.SPOTIFY ->
                        SpotifyCanvas.searchWithReason(title, artist, album, durationMs)
                    CanvasSource.YANDEX ->
                        YandexCanvas.searchWithReason(title, artist, album, durationMs)
                    CanvasSource.OTHER -> CanvasLookup.miss(CanvasMissReason.NOT_FOUND)
                }
            }.getOrElse { CanvasLookup.miss(CanvasMissReason.FAILED) }
            val art = lookup.artwork
            if (art != null && !art.matches(title, artist, album, durationMs)) {
                CanvasLookup.miss(CanvasMissReason.NOT_FOUND)
            } else {
                // Seed the player's cache with what the sheet found. The two
                // lookups used to be strangers: the sheet could show Apple
                // colourful while the player, holding a remembered miss,
                // stayed still on the same track. A clip proven here is a
                // clip the player should paint on its next look.
                if (art != null) {
                    val key = cacheKey(
                        base = "song|${song.videoId}",
                        spotifyFirst = AppSettings.effectivePrioritizeSpotifyCanvas.value,
                        spotifyDisabled = AppSettings.disableSpotifyCanvas.value,
                    )
                    synchronized(cache) { cache[key] = Entry(art, album != null) }
                    rememberDiskHit(key, art)
                }
                lookup
            }
        }

    /** All share clips at once; the sheet prefers [shareClipFor] per source. */
    suspend fun shareClipsFor(song: Song): Map<CanvasSource, CanvasArtwork> {
        val playing = cached(song)
        return buildMap {
            if (playing?.source == CanvasSource.OTHER) put(CanvasSource.OTHER, playing)
            for (source in listOf(CanvasSource.APPLE, CanvasSource.SPOTIFY, CanvasSource.YANDEX)) {
                shareClipFor(song, source).artwork?.let { put(source, it) }
            }
        }
    }

    /**
     * A canvas already worked out for [song], without going near the network.
     *
     * Lets a caller paint what it knows before it starts waiting on anything —
     * reopening the player on a track resolved a minute ago should not go
     * through the settling delay again to arrive back at the same clip.
     */
    fun cached(song: Song): CanvasArtwork? {
        val key = cacheKey(
            base = "song|${song.videoId}",
            spotifyFirst = AppSettings.effectivePrioritizeSpotifyCanvas.value,
            spotifyDisabled = AppSettings.disableSpotifyCanvas.value,
        )
        val art = synchronized(cache) { cache[key]?.artwork } ?: diskHit(key)
        return art
            ?.takeUnless { AppSettings.disableSpotifyCanvas.value && it.source == CanvasSource.SPOTIFY }
    }

    /**
     * The canvas for a release, for the album page's header artwork.
     *
     * A separate lookup rather than the first track's: the services hang
     * motion artwork off the album, so asking for it directly is both fewer
     * requests and a better match than picking a song and hoping it sits on
     * the right edition.
     */
    suspend fun canvasForAlbum(album: String, artist: String): CanvasArtwork? {
        val name = album.cleaned()
        val credit = artist.cleaned()
        if (name.isBlank() || credit.isBlank()) return null

        val spotifyFirst = AppSettings.effectivePrioritizeSpotifyCanvas.value
        val spotifyDisabled = AppSettings.disableSpotifyCanvas.value
        return resolve(cacheKey("album|$name|$credit", spotifyFirst, spotifyDisabled), withAlbum = true) {
            if (spotifyFirst) {
                firstHit(
                    { if (AppSettings.disableSpotifyCanvas.value) null else SpotifyCanvas.searchAlbum(name, credit) },
                    { AppleMusicCanvas.searchAlbum(name, credit) },
                    { TidalCanvas.searchAlbum(name, credit) },
                    { CommunityCanvas.searchAlbum(name, credit) },
                ) { it.matches(name, credit, name) }
            } else {
                firstHit(
                    { AppleMusicCanvas.searchAlbum(name, credit) },
                    { TidalCanvas.searchAlbum(name, credit) },
                    { CommunityCanvas.searchAlbum(name, credit) },
                    { if (AppSettings.disableSpotifyCanvas.value) null else SpotifyCanvas.searchAlbum(name, credit) },
                ) { it.matches(name, credit, name) }
            }
        }
    }

    /** Provider settings are part of the question, not just the search order. */
    private fun cacheKey(base: String, spotifyFirst: Boolean, spotifyDisabled: Boolean): String =
        "$base|spotifyFirst=$spotifyFirst|spotifyDisabled=$spotifyDisabled"

    private suspend fun resolve(
        key: String,
        withAlbum: Boolean,
        lookUp: suspend () -> CanvasArtwork?,
    ): CanvasArtwork? = lock.withLock {
        synchronized(cache) {
            cache[key]?.let {
                if (it.reusable(withAlbum) &&
                    !(AppSettings.disableSpotifyCanvas.value && it.artwork?.source == CanvasSource.SPOTIFY)
                ) return@withLock it.artwork
            }
        }
        // A hit from an earlier session paints instantly.
        diskHit(key)?.let { art ->
            if (!(AppSettings.disableSpotifyCanvas.value && art.source == CanvasSource.SPOTIFY)) {
                synchronized(cache) { cache[key] = Entry(art, withAlbum) }
                return@withLock art
            }
        }
        val found = withContext(Dispatchers.IO) { lookUp() }
        if (AppSettings.disableSpotifyCanvas.value && found?.source == CanvasSource.SPOTIFY) {
            return@withLock null
        }
        synchronized(cache) { cache[key] = Entry(found, withAlbum) }
        if (found != null) rememberDiskHit(key, found)
        found
    }

    /**
     * Whether this answer can stand in for a lookup that now knows [withAlbum].
     *
     * A hit is a hit — the album could only have confirmed it. A miss stands
     * too, unless it was reached blind and there is now an album name to try,
     * which is the one case worth spending a second round of requests on.
     */
    private fun Entry.reusable(withAlbum: Boolean): Boolean =
        artwork != null ||
            (System.currentTimeMillis() - atMs < MISS_TTL_MS && (this.withAlbum || !withAlbum))

    /**
     * The first source that answers with something that survives [accept].
     *
     * Sources are staggered (see [SOURCE_STAGGER_MS]): the preferred one
     * starts alone, each next joins after a head start, and the first
     * accepted hit wins whenever it lands — a slow right answer is never
     * discarded for being slow. One that throws is treated as one that
     * found nothing: none of these hosts are ours, and a missing canvas is
     * not worth surfacing as an error. Losers are cancelled; a blocking
     * request already on the wire may finish underneath, but its answer is
     * ignored.
     */
    private suspend fun firstHit(
        vararg sources: suspend () -> CanvasArtwork?,
        accept: (CanvasArtwork) -> Boolean,
    ): CanvasArtwork? = coroutineScope {
        val answers = Channel<CanvasArtwork?>(Channel.UNLIMITED)
        val jobs = sources.mapIndexed { index, source ->
            async(Dispatchers.IO) {
                if (index > 0) delay(index * SOURCE_STAGGER_MS)
                val found = runCatching { source() }
                    .onFailure { Log.d(TAG, "source failed: ${it.message}") }
                    .getOrNull()
                answers.trySend(found)
            }
        }
        var settled = 0
        val winner = withTimeoutOrNull(LOOKUP_TIMEOUT_MS) {
            var hit: CanvasArtwork? = null
            while (hit == null && settled < sources.size) {
                val found = answers.receive()
                settled++
                if (found == null) continue
                if (!accept(found)) {
                    Log.d(TAG, "rejected '${found.title}' by '${found.artist}'")
                    continue
                }
                hit = found
            }
            hit
        }
        if (winner == null && settled < sources.size) {
            Log.d(TAG, "canvas lookup timed out with ${sources.size - settled} source(s) still out")
        }
        jobs.forEach { it.cancel() }
        winner
    }

    /**
     * YouTube Music titles carry packaging the catalogue services never see —
     * "| Official Video", bracketed tags, "(Lyrical)". Searching with it finds
     * nothing and matching against it rejects everything, so it comes off
     * before either. Same treatment as the lyrics lookup gives it.
     */
    private fun String.cleaned(): String = replace(NOISE, " ")
        .substringBefore(" | ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .ifBlank { this }

    private val NOISE = Regex(
        """\((?:from|official|lyrical|video|audio)[^)]*\)|\[[^]]*]|""" +
            """\b(?:official (?:video|audio|music video)|lyrical|full song|4k video)\b""",
        RegexOption.IGNORE_CASE,
    )
}
