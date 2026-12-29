package com.music.bitchord.ui.player

import android.content.Intent
import android.widget.Toast
import android.graphics.Bitmap
import androidx.annotation.StringRes
import androidx.compose.ui.draw.blur
import com.music.bitchord.data.canvas.CanvasArtwork
import com.music.bitchord.data.canvas.CanvasMissReason
import com.music.bitchord.data.canvas.CanvasRepository
import com.music.bitchord.data.canvas.CanvasSource
import com.music.bitchord.ui.screens.SegmentedControl
import java.io.File
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.components.IosSwitch
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.music.bitchord.R
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import com.music.bitchord.ui.replay.ShareAction
import com.music.bitchord.ui.replay.cacheForSharing
import com.music.bitchord.ui.replay.saveToGallery
import com.music.bitchord.ui.replay.sendIntent
import dev.chrisbanes.haze.HazeState
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.platform.LocalConfiguration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The picked lines, drawn, with the two things you can do to the picture.
 *
 * Built on [PlayerDrawer] rather than on a `ModalBottomSheet` for the same reason
 * as every other sheet in this package: it is inside the player, which is itself
 * already a modal sheet, and nesting the two leaves the inner one with nothing
 * to be modal over. It also means this drawer gets the player's own frosted
 * material, the drag-to-dismiss gesture and the scrim fade for free.
 *
 * The render happens on a background dispatcher and the preview is a plain
 * `Image` of the result — no second layout pass, no offscreen Compose, and the
 * identical pixels that the Save and Share buttons then write to disk.
 */
@Composable
internal fun AndroidLyricsShareSheet(
    hazeState: HazeState,
    request: LyricsShareRequest,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()

    var image by remember(request) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(request) { mutableStateOf(false) }
    // The encode the reader picked last time, Recommended until they change it.
    val shareWidth by AppSettings.lyricsShareWidth.collectAsStateWithLifecycle()
    val shareFps by AppSettings.lyricsShareFps.collectAsStateWithLifecycle()
    val shareBitrate by AppSettings.lyricsShareBitrateMbps.collectAsStateWithLifecycle()
    val quality = ShareVideoQuality(shareWidth, shareFps, shareBitrate)
    var saved by remember(request) { mutableStateOf(false) }
    // The 9:16 story is what these are mostly made for, so it is where the
    // sheet opens; the card cut to its lines is one tap away.
    var story by remember(request) { mutableStateOf(true) }
    // Remembered across shares: someone who takes the mark off wants it off.
    val showLogo by AppSettings.lyricsCardLogo.collectAsStateWithLifecycle()

    // The song's animated covers, each offered as a background when it exists.
    // The player's own gradient is the default, and all there is until these
    // come back (or when neither does).
    // The player's own clip is in hand already, so it is offered from the
    // first frame; the other source fills in when its search comes back.
    var clips by remember(request) {
        mutableStateOf(
            CanvasRepository.cached(request.song)?.let { mapOf(it.source to it) }.orEmpty(),
        )
    }
    // Why each greyed source is grey, filled in as its own search lands.
    var clipReasons by remember(request) {
        mutableStateOf<Map<CanvasSource, CanvasMissReason>>(emptyMap())
    }
    var clipRetry by remember(request) { mutableStateOf(0) }
    // Each source answers on its own: a hanging Spotify lookup must not
    // hold the Apple/Yandex buttons hostage (Morphe-style sequential fill).
    LaunchedEffect(request, clipRetry) {
        for (source in listOf(CanvasSource.APPLE, CanvasSource.SPOTIFY, CanvasSource.YANDEX)) {
            if (source in clips && clipRetry == 0) continue
            launch {
                val lookup = runCatching {
                    CanvasRepository.shareClipFor(request.song, source)
                }.getOrNull()
                val art = lookup?.artwork
                if (art != null) {
                    clips = clips + (source to art)
                    clipReasons = clipReasons - source
                } else {
                    lookup?.missReason?.let { clipReasons = clipReasons + (source to it) }
                }
            }
        }
    }
    var background by remember(request) { mutableStateOf(ShareBackground.GRADIENT) }
    // Video — the song, the words sweeping with it, on the gradient or a
    // Canvas — or Image: the still card, every line lit white. Image has no
    // background choice; the clip only exists in motion.
    var asVideo by remember(request) { mutableStateOf(true) }
    val clip = background.source?.takeIf { asVideo }?.let(clips::get)?.let { found ->
        // A story is 9:16: the 3:4 rendition crops to it with less thrown away.
        if (story) found.copy(url = found.portraitUrl ?: found.url) else found
    }
    // Synced lines carry where they are sung: the share becomes a video of
    // that stretch of the song, each line lighting up as the vocal reaches it.
    val timeline = remember(request) { shareTimeline(request.lines) }
    // Nothing would move in a video with no vocal to follow and no clip.
    val videoPossible = timeline != null || clips.isNotEmpty()
    val isVideo = asVideo && (clip != null || timeline != null)
    // Saving runs from the tap until the file is in the gallery: the export,
    // then the copy. "Saved!" only once both are done.
    var saving by remember(request) { mutableStateOf(false) }

    // The card laid out once and drawable at any moment of the song: the
    // preview runs it on the song's own clock, so what is shared is what was
    // seen. [image] is the still card, for the frame's shape and for a PNG.
    var painter by remember(request) { mutableStateOf<LyricsCardPainter?>(null) }
    LaunchedEffect(request, story, showLogo, background, asVideo) {
        image = null
        painter = null
        failed = false
        saved = false
        runCatching {
            val paint = lyricsCardPainter(context, request, story, showLogo, transparent = clip != null)
            image = withContext(Dispatchers.Default) { paint.render(null) }
            painter = paint
        }.onFailure { failed = true }
    }

    // The video renders in the background: the sheet closes, playback and
    // browsing carry on, and a notification offers Share/Save when it is
    // ready. One render at a time.
    fun startBackgroundRender(saveWhenDone: Boolean) {
        val started = LyricsShareRenderService.start(
            context,
            LyricsShareRenderService.RenderJob(
                request = request,
                clip = clip,
                story = story,
                showLogo = showLogo,
                quality = quality,
                saveWhenDone = saveWhenDone,
            ),
        )
        Toast.makeText(
            context,
            if (started) R.string.lyrics_share_background_started
            else R.string.lyrics_share_background_busy,
            Toast.LENGTH_SHORT,
        ).show()
        if (started) onDismiss()
    }

    PlayerDrawer(
        hazeState = hazeState,
        title = stringResource(R.string.lyrics_share_title),
        onDismiss = onDismiss,
        modifier = modifier,
        titleGap = 2.dp,
        // Tall enough that Save and Share are on screen without a scroll.
        maxHeight = (LocalConfiguration.current.screenHeightDp * DRAWER_SCREEN_SHARE).dp,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.lyrics_share_description),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.7f),
                textAlign = TextAlign.Start,
                modifier = Modifier.fillMaxWidth().padding(start = 4.dp),
            )

            SegmentedControl(
                options = listOf(
                    stringResource(R.string.lyrics_share_video),
                    stringResource(R.string.lyrics_share_image),
                ),
                selectedIndex = if (asVideo && videoPossible) 0 else 1,
                onSelect = {
                    haptics.play(Haptic.Tap)
                    asVideo = it == 0
                },
                disabled = if (videoPossible) emptySet() else setOf(0),
            )

            if (asVideo && videoPossible) {
                // Apple and Spotify are always shown, greyed out when the song
                // has none; the other providers' clip only when there is one.
                val choices = ShareBackground.entries.filter {
                    it != ShareBackground.OTHER || CanvasSource.OTHER in clips
                }
                SegmentedControl(
                    options = choices.map { stringResource(it.label) },
                    selectedIndex = choices.indexOf(background).coerceAtLeast(0),
                    onSelect = { background = choices[it] },
                    disabled = choices.withIndex()
                        .filter { (_, choice) -> choice.source != null && choice.source !in clips }
                        .mapTo(HashSet()) { it.index },
                )
                // Why the greyed sources are grey, with a retry for the
                // failures a retry can actually fix.
                val greyReasons = choices.mapNotNull { choice ->
                    val source = choice.source ?: return@mapNotNull null
                    if (source in clips) null
                    else clipReasons[source]?.let { choice to it }
                }
                AnimatedVisibility(
                    visible = greyReasons.isNotEmpty(),
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically(),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(start = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        for ((choice, reason) in greyReasons) {
                            Text(
                                text = stringResource(
                                    when (reason) {
                                        CanvasMissReason.NOT_CONNECTED ->
                                            R.string.canvas_reason_not_connected
                                        CanvasMissReason.TOKEN_REJECTED ->
                                            R.string.canvas_reason_token_rejected
                                        CanvasMissReason.DISABLED ->
                                            R.string.canvas_reason_disabled
                                        CanvasMissReason.NOT_FOUND ->
                                            R.string.canvas_reason_not_found
                                        CanvasMissReason.FAILED ->
                                            R.string.canvas_reason_failed
                                        CanvasMissReason.REGION_BLOCKED ->
                                            R.string.canvas_reason_region_blocked
                                    },
                                    stringResource(choice.label),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.6f),
                            )
                        }
                        if (greyReasons.any { it.second == CanvasMissReason.FAILED }) {
                            ShareAction(
                                label = stringResource(R.string.canvas_retry),
                                icon = Icons.Rounded.Download,
                                accent = false,
                                enabled = true,
                                plainFill = PlainFill,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    haptics.play(Haptic.Tap)
                                    clipReasons = emptyMap()
                                    clipRetry++
                                },
                            )
                        }
                    }
                }
            }

            val bitmap = image
            // The card is only as tall as its lines, so the frame follows it:
            // a strip comes out wide, a full verse narrow. Sized off the
            // screen's height so the whole drawer, actions and all, fits.
            val ratio = bitmap?.let { it.width.toFloat() / it.height } ?: (9f / 16f)
            val previewH = (LocalConfiguration.current.screenHeightDp * PREVIEW_SCREEN_SHARE).dp
            val preview = Modifier
                .fillMaxWidth(0.92f)
                .wrapContentWidth()
                .height(previewH)
                .aspectRatio(ratio, matchHeightConstraintsFirst = true)
                .clip(RoundedCornerShape(18.dp))
            if (bitmap == null) {
                Box(
                    modifier = preview
                        .background(Color.White.copy(alpha = 0.06f)),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(26.dp),
                        strokeWidth = 2.5.dp,
                        color = Color.White.copy(alpha = 0.75f),
                    )
                }
            } else if (clip != null) {
                // The clip live under the card, blurred and dimmed the way the
                // export draws it.
                Box(modifier = preview, contentAlignment = Alignment.Center) {
                    CanvasArtworkPlayer(
                        canvas = clip,
                        isPlaying = true,
                        modifier = Modifier.matchParentSize().blur(PREVIEW_BLUR),
                    )
                    // As dark as the export's: about the player's own backdrop.
                    Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = CLIP_SCRIM)))
                    CardPreview(painter, bitmap, timeline.takeIf { isVideo }, Modifier.matchParentSize())
                }
            } else {
                Box(modifier = preview, contentAlignment = Alignment.Center) {
                    CardPreview(painter, bitmap, timeline.takeIf { isVideo }, Modifier.matchParentSize())
                }
            }

            // Opens as a story; this switches between the two shapes.
            ShareAction(
                label = stringResource(if (story) R.string.lyrics_share_story_revert else R.string.lyrics_share_story),
                icon = if (story) Icons.Rounded.Image else ImageVector.vectorResource(R.drawable.ic_instagram),
                accent = false,
                enabled = image != null,
                plainFill = PlainFill,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    haptics.play(Haptic.Tap)
                    story = !story
                },
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(PlainFill)
                    .toggleable(
                        value = showLogo,
                        role = Role.Switch,
                        onValueChange = {
                            haptics.play(Haptic.Tap)
                            AppSettings.setLyricsCardLogo(it)
                        },
                    )
                    .padding(start = 18.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.lyrics_share_show_logo),
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color.White,
                    modifier = Modifier.weight(1f),
                )
                // The row is the toggle; the switch only shows its state.
                IosSwitch(checked = showLogo, onCheckedChange = null)
            }

            AnimatedVisibility(
                visible = isVideo,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.lyrics_share_quality),
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White,
                        modifier = Modifier.fillMaxWidth().padding(start = 4.dp),
                    )
                    ShareAction(
                        label = stringResource(R.string.lyrics_share_recommended),
                        icon = Icons.Rounded.Download,
                        accent = quality == ShareVideoQuality.RECOMMENDED,
                        enabled = true,
                        plainFill = PlainFill,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            haptics.play(Haptic.Tap)
                            val r = ShareVideoQuality.RECOMMENDED
                            AppSettings.setLyricsShareQuality(r.width, r.fps, r.bitrateMbps)
                        },
                    )
                    Text(
                        text = stringResource(R.string.lyrics_share_recommended_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.6f),
                        modifier = Modifier.fillMaxWidth().padding(start = 4.dp),
                    )
                    QualityRow(
                        label = stringResource(R.string.lyrics_share_resolution),
                        options = listOf("720p", "1080p"),
                        selected = if (quality.width >= 1080) 1 else 0,
                    ) { AppSettings.setLyricsShareQuality(if (it == 1) 1080 else 720, quality.fps, quality.bitrateMbps) }
                    QualityRow(
                        label = stringResource(R.string.lyrics_share_fps),
                        options = listOf("30 fps", "60 fps"),
                        selected = if (quality.fps >= 60) 1 else 0,
                    ) { AppSettings.setLyricsShareQuality(quality.width, if (it == 1) 60 else 30, quality.bitrateMbps) }
                    QualityRow(
                        label = stringResource(R.string.lyrics_share_bitrate),
                        options = listOf("2 Mbps", "3 Mbps", "4 Mbps", "10 Mbps"),
                        selected = listOf(2, 3, 4, 10).indexOf(quality.bitrateMbps).coerceAtLeast(0),
                    ) { AppSettings.setLyricsShareQuality(quality.width, quality.fps, listOf(2, 3, 4, 10)[it]) }
                    val durationMs = timeline?.durationMs ?: 10_000L
                    Text(
                        text = stringResource(
                            R.string.lyrics_share_estimate,
                            formatBytes(quality.estimatedBytes(durationMs)),
                            formatDuration(durationMs),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.6f),
                        modifier = Modifier.fillMaxWidth().padding(start = 4.dp),
                    )
                    if (shareTimelineTruncated(request.lines)) {
                        Text(
                            text = stringResource(R.string.lyrics_share_truncated),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.fillMaxWidth().padding(start = 4.dp),
                        )
                    }
                }
            }

            if (failed) {
                Text(
                    text = stringResource(R.string.couldnt_draw_picture),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                )
            }


            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ShareAction(
                    label = stringResource(R.string.save),
                    icon = Icons.Rounded.Download,
                    accent = false,
                    enabled = image != null && !saving,
                    plainFill = PlainFill,
                    modifier = Modifier.weight(1f),
                    saved = saved,
                    savedLabel = stringResource(R.string.saved_bang),
                    busy = saving,
                    busyLabel = stringResource(R.string.lyrics_share_saving),
                    onClick = {
                        val drawn = image
                        if (drawn != null) {
                            haptics.play(Haptic.Tap)
                            if (isVideo) {
                                startBackgroundRender(saveWhenDone = true)
                            } else {
                                saved = false
                                saving = true
                                scope.launch {
                                    val done = try {
                                        saveToGallery(context, drawn, request.song.title, LYRICS_FILE_PREFIX)
                                    } finally {
                                        saving = false
                                    }
                                    if (!done) failed = true
                                    saved = done
                                }
                            }
                        }
                    },
                )
                ShareAction(
                    label = stringResource(R.string.share),
                    icon = Icons.Rounded.IosShare,
                    accent = true,
                    enabled = image != null && !saving,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        val drawn = image
                        if (drawn != null) {
                            haptics.play(Haptic.Tap)
                            if (isVideo) {
                                startBackgroundRender(saveWhenDone = false)
                            } else {
                                scope.launch {
                                    val send = cacheForSharing(context, drawn, LYRICS_FILE_NAME)?.let(::sendIntent)
                                    if (send == null) {
                                        failed = true
                                        saved = false
                                    } else {
                                        context.startActivity(
                                            Intent.createChooser(send, context.getString(R.string.share_your_lyrics)),
                                        )
                                    }
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}

/**
 * Two names, deliberately not the Replay's.
 *
 * The cache name so a replay share and a lyrics share cannot overwrite each
 * other while the receiving app is still reading the first, and the gallery
 * prefix so a saved card in the pictures folder says which feature produced it.
 */
private const val LYRICS_FILE_NAME = "lyrics.png"

/**
 * What the card sits on: the player's gradient, or one of the song's animated
 * covers — which turns Save and Share into a video.
 */
private enum class ShareBackground(@param:StringRes val label: Int, val source: CanvasSource?) {
    GRADIENT(R.string.lyrics_share_gradient, null),
    APPLE(R.string.lyrics_share_apple_canvas, CanvasSource.APPLE),
    SPOTIFY(R.string.lyrics_share_spotify_canvas, CanvasSource.SPOTIFY),
    YANDEX(R.string.lyrics_share_yandex_canvas, CanvasSource.YANDEX),

    /** The player's clip when it came from Tidal or the community index: offered only then. */
    OTHER(R.string.lyrics_share_canvas, CanvasSource.OTHER),
}

/**
 * The card as the video will play it: [painter] drawn every frame at the
 * moment of the song the loop has reached — the syllable sweep, the lifts and
 * the held words, as in the player. The still [card] when there's no vocal to
 * follow, or until the painter is ready.
 */
@Composable
private fun CardPreview(
    painter: LyricsCardPainter?,
    card: Bitmap,
    timeline: ShareTimeline?,
    modifier: Modifier,
) {
    val description = stringResource(R.string.your_lyrics_card)
    if (painter == null || timeline == null) {
        Image(bitmap = card.asImageBitmap(), contentDescription = description, modifier = modifier)
        return
    }
    var elapsedNanos by remember(painter, timeline) { mutableLongStateOf(0L) }
    LaunchedEffect(painter, timeline) {
        val start = withFrameNanos { it }
        val lengthNanos = ((timeline.durationMs + PREVIEW_REST_MS).coerceAtLeast(1L)) * 1_000_000L
        while (true) withFrameNanos { elapsedNanos = (it - start) % lengthNanos }
    }
    val previewBitmap = remember(painter) {
        Bitmap.createBitmap(painter.width, painter.height, Bitmap.Config.ARGB_8888)
    }
    Canvas(modifier.semantics { contentDescription = description }) {
        val elapsedUs = elapsedNanos / 1000L
        val at = timeline.trackMsAt(elapsedUs)
        painter.render(at, previewBitmap)
        drawImage(
            image = previewBitmap.asImageBitmap(),
            dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
            filterQuality = FilterQuality.Low,
        )
    }
}

/** How much of the screen the drawer may take: enough for every control. */
private const val DRAWER_SCREEN_SHARE = 0.92f

/** The preview's height, as a share of the screen's. */
private const val PREVIEW_SCREEN_SHARE = 0.3f

/** A beat on the finished verse before the preview loops back to the start. */
private const val PREVIEW_REST_MS = 1_200L

/** The black over the Canvas clip in the preview: the export's 60% dim. */
private const val CLIP_SCRIM = 0.4f

/** About the blur the export draws, at the preview's size. */
private val PREVIEW_BLUR = 10.dp

/** One fill for the sheet's plain controls: the story button, Save and the logo row. */
private val PlainFill = Color.White.copy(alpha = 0.10f)
private const val LYRICS_FILE_PREFIX = "bitchord-lyrics"

/** One labelled quality choice: resolution, frame rate, or bitrate. */
@Composable
private fun QualityRow(
    label: String,
    options: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = Color.White.copy(alpha = 0.75f),
            modifier = Modifier.padding(start = 4.dp),
        )
        SegmentedControl(options = options, selectedIndex = selected, onSelect = onSelect)
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1_000_000_000L -> "%.1f GB".format(bytes / 1e9)
    bytes >= 1_000_000L -> "%.0f MB".format(bytes / 1e6)
    else -> "%.0f KB".format(bytes / 1e3)
}

private fun formatDuration(durationMs: Long): String {
    val seconds = (durationMs / 1000).coerceAtLeast(1)
    return if (seconds >= 60) "${seconds / 60}m ${seconds % 60}s" else "${seconds}s"
}
