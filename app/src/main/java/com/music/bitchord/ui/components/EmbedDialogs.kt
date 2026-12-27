/*
 * BitChord fork (Zorin16/BitChord) by Zayn Stark.
 * GPL-3.0 License.
 *
 * Lyrics/poster search-pick-embed for local files, ArchiveTune-style:
 * nothing in the song file changes until the user picks a result and
 * confirms; TagEmbedder keeps a backup so the embed can be undone.
 */

package com.music.bitchord.ui.components

import android.app.Activity
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import com.music.bitchord.R
import com.music.bitchord.data.lyrics.AttachedLyrics
import com.music.bitchord.data.lyrics.LyricsRepository
import com.music.bitchord.data.lyrics.LyricsSource
import com.music.bitchord.data.lyrics.toLrc
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.localmedia.poster.PosterCandidate
import com.music.bitchord.localmedia.poster.PosterSearch
import com.music.bitchord.localmedia.tagging.TagEdit
import com.music.bitchord.localmedia.tagging.TagEmbedder
import com.music.bitchord.localmedia.tagging.TagWriteResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URL

/** The file a local song's tags live in, or null when it is not a device file. */
fun Song.localFileUri(): String? =
    localUri?.takeIf { it.startsWith("content://") || it.startsWith("file://") }
        ?: videoId.takeIf { it.startsWith("content://") || it.startsWith("file://") }

/**
 * Shared embed runner: handles the scoped-storage consent round trip and
 * reports the outcome. [action] is embed or undo; on consent it is retried
 * once after the user grants write access.
 */
@Composable
private fun rememberEmbedRunner(
    onSuccess: () -> Unit,
    onFinished: () -> Unit = {},
    pauseForWrite: () -> () -> Unit = { {} },
): (suspend () -> TagWriteResult) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<(suspend () -> TagWriteResult)?>(null) }

    // Searching and previewing never stop the song. Playback is paused
    // only for the file write itself (embed/undo of the playing file),
    // and resumed straight after — including after the consent retry.
    suspend fun runWrite(action: suspend () -> TagWriteResult): TagWriteResult {
        val resume = pauseForWrite()
        return try {
            action()
        } finally {
            resume()
        }
    }

    val consentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val retry = pending
        pending = null
        if (result.resultCode == Activity.RESULT_OK && retry != null) {
            scope.launch {
                report(context, runWrite(retry), onSuccess)
                onFinished()
            }
        } else {
            onFinished()
        }
    }
    return { action ->
        scope.launch {
            when (val result = runWrite(action)) {
                is TagWriteResult.NeedsWriteConsent -> {
                    pending = action
                    consentLauncher.launch(
                        IntentSenderRequest.Builder(result.intentSender).build(),
                    )
                }
                else -> {
                    report(context, result, onSuccess)
                    onFinished()
                }
            }
        }
    }
}

private fun report(
    context: android.content.Context,
    result: TagWriteResult,
    onSuccess: () -> Unit,
) {
    when (result) {
        is TagWriteResult.Success -> onSuccess()
        is TagWriteResult.Failure -> Toast.makeText(
            context,
            context.getString(R.string.embed_failed, result.reason),
            Toast.LENGTH_LONG,
        ).show()
        is TagWriteResult.NeedsWriteConsent -> Unit
    }
}

@Composable
private fun EmbedDialogShell(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    // Animated in and out like the app's other dialogs (180ms fade with
    // a slight rise/scale), instead of appearing and vanishing outright.
    var visible by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { visible = true }
    LaunchedEffect(leaving) {
        if (leaving) {
            visible = false
            kotlinx.coroutines.delay(180)
            onDismiss()
        }
    }
    Dialog(
        onDismissRequest = { leaving = true },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(180)) +
                slideInVertically(tween(180)) { it / 24 } +
                scaleIn(tween(180), initialScale = 0.98f),
            exit = fadeOut(tween(180)),
        ) {
            // A proper opaque surface, like every other dialog in the
            // app: text over bright album art was unreadable when this
            // floated transparent over the player.
            Surface(
                color = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.fillMaxSize(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .animateContentSize(tween(180))
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .padding(16.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        TextButton(onClick = { leaving = true }) {
                            Text(stringResource(R.string.cancel))
                        }
                    }
                    Text(
                        text = stringResource(R.string.embed_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    content()
                }
            }
        }
    }
}

/** Search lyrics from the enabled sources, preview one, embed exactly it. */
@Composable
fun LyricsEmbedDialog(
    song: Song,
    onDismiss: () -> Unit,
    onEmbedded: () -> Unit,
    pauseForWrite: () -> () -> Unit = { {} },
) {
    val context = LocalContext.current
    val uri = song.localFileUri()
    var loading by remember { mutableStateOf(true) }
    var results by remember { mutableStateOf<List<LyricsRepository.Result>>(emptyList()) }
    var selected by remember { mutableStateOf<LyricsRepository.Result?>(null) }
    var embedding by remember { mutableStateOf(false) }
    var embedded by remember { mutableStateOf(false) }

    LaunchedEffect(song.videoId) {
        loading = true
        // Every enabled non-YouTube source asked on its own, so the user
        // sees each source's answer and picks — not just the race winner.
        val enabled = AppSettings.lyricsSources.value
            .filter { it in LyricsSource.offered }
            .filter { it != LyricsSource.YOUTUBE_TRANSCRIPT && it != LyricsSource.YOUTUBE_MUSIC }
        val order = AppSettings.lyricsSourceOrder.value
        val sequence = (order + LyricsSource.offered).distinct().filter { it in enabled }
        results = withTimeoutOrNull(45_000L) {
            coroutineScope {
                sequence.map { source ->
                    async(Dispatchers.IO) {
                        runCatching {
                            LyricsRepository.lyrics(
                                videoId = song.videoId,
                                title = song.title,
                                artist = song.artist,
                                durationMs = song.durationMillis(),
                                album = song.albumName,
                                sources = setOf(source),
                                order = listOf(source),
                            )
                        }.getOrNull()
                    }
                }.awaitAll().filterNotNull()
                    .filter { result -> result.lines.any { it.text.isNotBlank() } }
            }
        }.orEmpty()
        loading = false
    }

    val runEmbed = rememberEmbedRunner(
        onSuccess = {
            embedded = true
            // The row's Lyrics pill follows the file without a restart.
            AttachedLyrics.invalidate()
            Toast.makeText(context, R.string.lyrics_embedded, Toast.LENGTH_SHORT).show()
            onEmbedded()
        },
        onFinished = { embedding = false },
        pauseForWrite = pauseForWrite,
    )
    val runUndo = rememberEmbedRunner(
        onSuccess = {
            embedded = false
            AttachedLyrics.invalidate()
            Toast.makeText(context, R.string.embed_undone, Toast.LENGTH_SHORT).show()
            onEmbedded()
        },
        pauseForWrite = pauseForWrite,
    )

    EmbedDialogShell(
        title = stringResource(R.string.find_lyrics_embed),
        onDismiss = onDismiss,
    ) {
        Text(
            text = "${song.title} — ${song.artist}",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(8.dp))
        when {
            uri == null -> Text(stringResource(R.string.no_lyrics_found))
            loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp))
                Spacer(Modifier.size(12.dp))
                Text(stringResource(R.string.searching_lyrics))
            }
            selected == null -> {
                if (results.isEmpty()) {
                    Text(stringResource(R.string.no_lyrics_found))
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(results, key = { it.source.name }) { result ->
                            val badge = when {
                                result.lines.any { it.isWordSynced } ->
                                    stringResource(R.string.word_synced)
                                result.lines.any { it.timeMs > 0 } ->
                                    stringResource(R.string.time_synced)
                                else -> stringResource(R.string.plain_lyrics)
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .animateItem(fadeInSpec = tween(180), fadeOutSpec = tween(180))
                                    .clip(MaterialTheme.shapes.medium)
                                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                    .clickable { selected = result }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = result.source.label,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Spacer(Modifier.size(8.dp))
                                    Text(
                                        text = badge,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier
                                            .clip(MaterialTheme.shapes.small)
                                            .background(MaterialTheme.colorScheme.secondaryContainer)
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = result.lines
                                        .filter { it.text.isNotBlank() }
                                        .take(3)
                                        .joinToString("\n") { it.text },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
            else -> {
                val result = selected!!
                AnimatedVisibility(
                    visible = true,
                    enter = fadeIn(tween(180)) +
                        slideInVertically(tween(180)) { it / 24 },
                ) {
                Column {
                Text(
                    text = result.source.label,
                    style = MaterialTheme.typography.titleSmall,
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = result.lines.joinToString("\n") { it.text },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Row {
                    TextButton(onClick = { selected = null }) {
                        Text(stringResource(R.string.cancel))
                    }
                    Spacer(Modifier.weight(1f))
                    if (embedded) {
                        TextButton(onClick = { runUndo { TagEmbedder.undo(context, uri) } }) {
                            Text(stringResource(R.string.undo_embed))
                        }
                    }
                    TextButton(
                        enabled = !embedding,
                        onClick = {
                            embedding = true
                            // Exactly the displayed result, as line-synced LRC
                            // (plain text when the source had no timings).
                            val lrc = result.lines.toLrc()
                            runEmbed {
                                TagEmbedder.embed(context, uri, TagEdit(lyrics = lrc))
                            }
                        },
                    ) {
                        Text(
                            stringResource(
                                if (embedding) R.string.embedding else R.string.embed_lyrics,
                            ),
                        )
                    }
                }
                }
                }
            }
        }
    }
}

/** Search posters online, preview candidates, embed only the picked one. */
@Composable
fun PosterEmbedDialog(
    song: Song,
    onDismiss: () -> Unit,
    onEmbedded: () -> Unit,
    pauseForWrite: () -> () -> Unit = { {} },
) {
    val context = LocalContext.current
    val uri = song.localFileUri()
    var query by remember(song.videoId) {
        mutableStateOf(listOf(song.title, song.artist).filter { it.isNotBlank() }.joinToString(" "))
    }
    var searchTick by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var candidates by remember { mutableStateOf<List<PosterCandidate>>(emptyList()) }
    var failedSources by remember { mutableStateOf<List<String>>(emptyList()) }
    var selected by remember { mutableStateOf<PosterCandidate?>(null) }
    var embedding by remember { mutableStateOf(false) }
    var embedded by remember { mutableStateOf(false) }

    LaunchedEffect(searchTick) {
        loading = true
        selected = null
        val outcome = PosterSearch.search(query)
        candidates = outcome.candidates
        failedSources = outcome.failedSources
        loading = false
    }

    val runEmbed = rememberEmbedRunner(
        onSuccess = {
            embedded = true
            Toast.makeText(context, R.string.poster_embedded, Toast.LENGTH_SHORT).show()
            onEmbedded()
        },
        onFinished = { embedding = false },
        pauseForWrite = pauseForWrite,
    )
    val runUndo = rememberEmbedRunner(
        onSuccess = {
            embedded = false
            Toast.makeText(context, R.string.embed_undone, Toast.LENGTH_SHORT).show()
            onEmbedded()
        },
        pauseForWrite = pauseForWrite,
    )
    val scope = rememberCoroutineScope()

    EmbedDialogShell(
        title = stringResource(R.string.find_poster_embed),
        onDismiss = onDismiss,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { searchTick++ }) {
                Text(stringResource(R.string.search))
            }
        }
        Spacer(Modifier.height(8.dp))
        when {
            uri == null -> Text(stringResource(R.string.no_posters_found))
            loading -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(20.dp))
                Spacer(Modifier.size(12.dp))
                Text(stringResource(R.string.searching_posters))
            }
            selected == null -> {
                if (candidates.isEmpty()) {
                    Text(stringResource(R.string.no_posters_found))
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        items(candidates, key = { it.fullUrl }) { candidate ->
                            Column(
                                modifier = Modifier
                                    .animateItem(fadeInSpec = tween(180), fadeOutSpec = tween(180))
                                    .clickable { selected = candidate },
                            ) {
                                AsyncImage(
                                    model = candidate.thumbnailUrl,
                                    contentDescription = candidate.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(1f)
                                        .clip(MaterialTheme.shapes.medium),
                                )
                                Text(
                                    text = candidate.source,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
                if (failedSources.isNotEmpty()) {
                    Text(
                        text = stringResource(
                            R.string.some_sources_unavailable,
                            failedSources.joinToString(", "),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            else -> {
                val candidate = selected!!
                AnimatedContent(
                    targetState = candidate.fullUrl,
                    transitionSpec = {
                        fadeIn(tween(180)) togetherWith fadeOut(tween(180))
                    },
                    label = "posterPreview",
                ) { url ->
                AsyncImage(
                    model = url,
                    contentDescription = candidate.title,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .clip(MaterialTheme.shapes.large),
                )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = listOf(candidate.title, candidate.artist, candidate.source)
                        .filter { it.isNotBlank() }
                        .joinToString(" — "),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.weight(1f))
                Row {
                    TextButton(onClick = { selected = null }) {
                        Text(stringResource(R.string.cancel))
                    }
                    Spacer(Modifier.weight(1f))
                    if (embedded) {
                        TextButton(onClick = { runUndo { TagEmbedder.undo(context, uri) } }) {
                            Text(stringResource(R.string.undo_embed))
                        }
                    }
                    TextButton(
                        enabled = !embedding,
                        onClick = {
                            embedding = true
                            scope.launch {
                                val bytes = withContext(Dispatchers.IO) {
                                    runCatching {
                                        URL(candidate.fullUrl).openStream().use { it.readBytes() }
                                    }.getOrNull()
                                }
                                if (bytes == null || bytes.isEmpty()) {
                                    embedding = false
                                    Toast.makeText(
                                        context,
                                        context.getString(
                                            R.string.embed_failed,
                                            "poster download failed",
                                        ),
                                        Toast.LENGTH_LONG,
                                    ).show()
                                } else {
                                    val mime = when {
                                        bytes.size > 8 &&
                                            bytes[0] == 0x89.toByte() &&
                                            bytes[1] == 'P'.code.toByte() -> "image/png"
                                        else -> "image/jpeg"
                                    }
                                    runEmbed {
                                        TagEmbedder.embed(
                                            context,
                                            uri,
                                            TagEdit(coverBytes = bytes, coverMime = mime),
                                        )
                                    }
                                }
                            }
                        },
                    ) {
                        Text(
                            stringResource(
                                if (embedding) R.string.embedding else R.string.embed_poster,
                            ),
                        )
                    }
                }
            }
        }
    }
}
