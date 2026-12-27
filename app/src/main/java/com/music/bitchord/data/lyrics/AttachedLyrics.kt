package com.music.bitchord.data.lyrics

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.platform.LocalContext
import com.music.bitchord.data.model.Song
import com.music.bitchord.download.Downloads
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Whether a song's copy on this device already carries its lyrics attached,
 * for the "Lyrics" pill on its row.
 *
 * The answer lives in the file's tags, so somebody has to open the file —
 * but a list cannot afford that per row on the main thread, or again on every
 * recomposition. So the check runs off-thread, only for rows actually on
 * screen, at most two files at a time, and the answer is remembered for the
 * rest of the process keyed by the file (and its modified time, where the
 * listing knows it). A row that scrolls past in a fling never starts its
 * check at all: the request waits a beat first and is cancelled with the
 * row's composition.
 *
 * Which copy counts: the local file itself for device and downloaded songs,
 * and the downloaded copy for a cached track — the cache holds a raw stream
 * with no tags in it, so a cached song with no download has nothing attached
 * and correctly gets no pill. A purely online row has no file to ask about
 * and is answered false without touching anything.
 */
object AttachedLyrics {

    /** Settled answers, by [keyOf]. Snapshot state: a row reads only its key. */
    private val answers = mutableStateMapOf<String, Boolean>()

    /** Keys a check is already running for, so rows sharing a file ask once. */
    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO.limitedParallelism(2),
    )

    @Composable
    fun has(song: Song): Boolean {
        val key = keyOf(song) ?: return false
        val context = LocalContext.current
        LaunchedEffect(key) {
            if (key in answers) return@LaunchedEffect
            // Let a fling scroll past without opening every file it crosses.
            delay(200)
            request(context.applicationContext, song, key)
        }
        return answers[key] == true
    }

    /**
     * Forget every settled answer, so visible rows ask again. Called after
     * lyrics are embedded into (or undone out of) a file: the pill has to
     * follow without an app restart, and the modified time in the key only
     * changes when the listing itself is re-read.
     */
    fun invalidate() {
        answers.clear()
    }

    /**
     * What identifies the copy to ask about, or null when there is no copy on
     * this device. Cheap by design — a map lookup at most, no filesystem —
     * because it runs in composition.
     */
    private fun keyOf(song: Song): String? {
        val local = song.localUri?.takeIf { it.isFileUri() }
            ?: song.videoId.takeIf { it.isFileUri() }
        if (local != null) return "uri|$local|${song.localDateModifiedSeconds ?: 0L}"
        // A cached (or online) row whose track also has a downloaded copy:
        // that copy is the one that can carry lyrics.
        if (song.videoId in Downloads.saved.value) return "dl|${song.videoId}"
        return null
    }

    private fun String.isFileUri(): Boolean =
        startsWith("content://") || startsWith("file://")

    private fun request(context: Context, song: Song, key: String) {
        if (key in answers || !inFlight.add(key)) return
        scope.launch {
            try {
                val uri = song.localUri?.takeIf { it.isFileUri() }
                    ?: song.videoId.takeIf { it.isFileUri() }
                    ?: Downloads.verifiedSavedUri(song.videoId)
                val attached = uri != null &&
                    EmbeddedLyrics.forUri(context, uri) != null
                if (answers.size > 2_000) answers.clear()
                answers[key] = attached
            } finally {
                inFlight.remove(key)
            }
        }
    }
}
