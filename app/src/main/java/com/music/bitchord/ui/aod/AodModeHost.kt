package com.music.bitchord.ui.aod

import android.app.Activity
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import com.music.bitchord.data.lyrics.EmbeddedLyrics
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.model.PLAYER_ART_PX
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.playback.rememberMediaController
import com.music.bitchord.playback.rememberPlayerState
import com.music.bitchord.ui.components.rememberRemoteArtworkUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * AOD mode over the whole app: ArchiveTune's [AodPlayerScreen] fed from
 * BitChord's own playback state, exactly as the lock screen player is —
 * a [rememberMediaController] of its own and [rememberPlayerState] over it.
 * Nothing here touches the lock screen player; the two are separate
 * surfaces that happen to read the same session.
 *
 * While it is up the screen is kept on and the system bars are hidden
 * (a swipe brings them back transiently), as ArchiveTune does; both are
 * handed back on the way out. Showing over the keyguard, turning the
 * screen on and starting by itself are deliberately not here yet.
 */
@Composable
fun AodModeHost(onExit: () -> Unit) {
    val context = LocalContext.current
    val controller = rememberMediaController()
    val player = rememberPlayerState(controller)
    val song = player.song

    DisposableEffect(context) {
        val window = (context as? Activity)?.window
        val insets = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        insets?.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insets?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            insets?.show(WindowInsetsCompat.Type.systemBars())
            insets?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
        }
    }

    if (song == null) {
        // The queue emptied under us (or AOD was somehow opened with nothing
        // playing): the clock alone, tap or back to leave.
        val showClock by AppSettings.aodShowClock.collectAsStateWithLifecycle()
        val clockStyle by AppSettings.aodClockStyle.collectAsStateWithLifecycle()
        val showBattery by AppSettings.aodShowBattery.collectAsStateWithLifecycle()
        BackHandler { onExit() }
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onExit,
                ),
            contentAlignment = Alignment.Center,
        ) {
            AodClockWidget(
                showClock = showClock,
                clockStyle = clockStyle,
                showBattery = showBattery,
                accentColor = Color.White,
            )
        }
        return
    }

    val artworkUrl = rememberRemoteArtworkUrl(song).artworkAt(PLAYER_ART_PX)
    val thumbnailCornerRadius by AppSettings.aodThumbnailCornerRadius.collectAsStateWithLifecycle()
    val lyrics = rememberAodLyrics(song, player.durationMs)
    // While the slider is being dragged it, not the playhead, is where the
    // screen says the song is; the seek itself lands when the drag ends.
    var sliderPosition by remember(song.videoId) { mutableStateOf<Long?>(null) }

    AodPlayerScreen(
        song = song,
        artworkUrl = artworkUrl,
        isPlaying = player.isPlaying,
        position = player.position.positionMs,
        duration = player.durationMs,
        sliderPosition = sliderPosition,
        canSkipPrevious = player.hasPrevious,
        canSkipNext = player.hasNext,
        // ArchiveTune reads its general thumbnail corner radius here;
        // BitChord's is the AOD's own, set on its customisation screen.
        thumbnailCornerRadius = thumbnailCornerRadius,
        onPlayPause = {
            controller?.let {
                if (it.isPlaying) {
                    it.pause()
                } else {
                    if (it.playbackState == Player.STATE_ENDED) it.seekTo(0L)
                    if (it.playbackState == Player.STATE_IDLE) it.prepare()
                    it.play()
                }
            }
        },
        // At the head of the queue it still restarts the track, as the lock
        // screen player's previous does.
        onSkipPrevious = { controller?.seekToPrevious() },
        onSkipNext = { controller?.seekToNextMediaItem() },
        onSeek = { sliderPosition = it },
        onSeekFinished = {
            sliderPosition?.let { controller?.seekTo(it) }
            sliderPosition = null
        },
        onExit = onExit,
        lyrics = lyrics,
    )
}

/**
 * The playing track's lyrics for the ticker, found the way the lock screen
 * player finds them: the file's own when it is on the device and they are
 * synced, otherwise the lookup the playback service already ran for this
 * track — waited on rather than asked again — or, failing that, a fresh
 * one over the listener's sources.
 */
@Composable
private fun rememberAodLyrics(song: Song, durationMs: Long): List<LyricLine>? {
    val context = LocalContext.current
    var lines by remember(song.videoId) { mutableStateOf<List<LyricLine>?>(null) }
    LaunchedEffect(song.videoId, durationMs > 0L) {
        if (!AppSettings.syncedLyrics.value || AppSettings.lyricsSources.value.isEmpty()) {
            lines = null
            return@LaunchedEffect
        }
        val embedded = withContext(Dispatchers.IO) {
            song.localUri?.let { EmbeddedLyrics.forUri(context, it) }
        }
        if (embedded != null && EmbeddedLyrics.isSynced(embedded)) {
            lines = embedded
            return@LaunchedEffect
        }
        if (embedded != null) lines = embedded
        // The length is what a database match is made on; it lands a beat
        // after the track, and this runs again when it does.
        if (durationMs <= 0L) return@LaunchedEffect
        val found = withContext(Dispatchers.IO) {
            LyricsRepository.recent(song.videoId)?.let { pending ->
                runCatching { pending.await() }.getOrNull()
            } ?: runCatching {
                LyricsRepository.lyrics(
                    videoId = song.videoId,
                    title = song.title,
                    artist = song.artist,
                    durationMs = durationMs,
                    album = song.albumName,
                    sources = AppSettings.lyricsSources.value,
                    order = AppSettings.lyricsSourceOrder.value,
                    prioritizeSyllableSync = AppSettings.prioritizeSyllableSync.value,
                )
            }.getOrNull()
        }
        lines = found?.lines?.takeIf { embedded == null || EmbeddedLyrics.isSynced(it) }
            ?: embedded ?: found?.lines
    }
    return lines
}
