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

package com.music.bitchord.localmedia.tagging

import android.app.RecoverableSecurityException
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.music.bitchord.data.lyrics.EmbeddedLyrics
import com.mpatric.mp3agic.ID3v2
import com.mpatric.mp3agic.ID3v24Tag
import com.mpatric.mp3agic.Mp3File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * A tag edit to embed into a local MP3 file. A null field means "leave the
 * existing value untouched"; a non-null field (including an empty string)
 * replaces it. [lyrics] is written verbatim into the ID3 USLT frame, so
 * synced LRC text stays synced. [coverBytes] replaces the APIC album image
 * ([coverMime] defaults to image/jpeg when null).
 */
data class TagEdit(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val year: Int? = null,
    val track: Int? = null,
    val genre: String? = null,
    val lyrics: String? = null,
    val coverBytes: ByteArray? = null,
    val coverMime: String? = null,
)

/** Tags currently embedded in a local MP3 file (null field = absent). */
data class CurrentTags(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val year: Int? = null,
    val track: Int? = null,
    val genre: String? = null,
    val hasEmbeddedLyrics: Boolean = false,
    val hasCover: Boolean = false,
)

sealed interface TagWriteResult {
    data object Success : TagWriteResult

    /**
     * The file could not be written without user consent (scoped storage).
     * The UI should launch [intentSender] (e.g. via an
     * ActivityResultLauncher<IntentSenderRequest>) and, on RESULT_OK, retry
     * the same embed/undo call. The file was not changed.
     */
    data class NeedsWriteConsent(
        val intentSender: IntentSender,
    ) : TagWriteResult

    data class Failure(
        val reason: String,
    ) : TagWriteResult
}

data class BatchEmbedItem(
    val songId: String,
    val title: String,
    val lyrics: String,
)

data class BatchEmbedProgress(
    val done: Int,
    val total: Int,
    val success: Int,
    val failed: Int,
    val skipped: Int,
    val currentTitle: String? = null,
)

data class BatchEmbedReport(
    val success: Int,
    val failed: Int,
    val skipped: Int,
    /** (title, reason) pairs, capped at 50 entries; [failed] counts all. */
    val failures: List<Pair<String, String>>,
)

/**
 * Embeds tags/lyrics/cover art into local audio files, with a persistent
 * backup so the earliest pre-edit original can be restored with [undo].
 *
 * `songId` is the local song id: the content/document URI string of the
 * file. Supported formats, detected by file magic (never extension, so
 * mislabeled files still work): MP3 (mp3agic), FLAC, OGG Vorbis, Opus,
 * M4A/MP4 audio and WAV (manual strict writers in this package). Every
 * other format is refused untouched rather than risking corruption.
 *
 * Safety model (adapted from TapeDeck's TagWriter):
 *  - The original is copied to a cache temp file and edited there with
 *    mp3agic; the library file is replaced only after the edited copy
 *    re-parses and every changed field reads back as written.
 *  - Before the first successful write, the untouched original is kept in
 *    `filesDir/tag-backups/<sha256(songId)>/original.mp3` with a manifest.
 *    Later edits never overwrite it, so [undo] always restores the earliest
 *    original. A backup created by an attempt that changed nothing (e.g.
 *    consent still needed) is removed again.
 *  - The existing ID3v2 tag is edited in place — a 2.3 tag stays 2.3, a 2.4
 *    tag stays 2.4 — so mp3agic retains every frame it parsed, including
 *    fields this class does not know about (comment, composer, chapters,
 *    unknown/custom frames, existing cover). Only a file with no ID3v2 tag
 *    gets a fresh ID3v2.4 tag, seeded from its ID3v1 tag when present. An
 *    ID3v1 tag, when present, is left as-is.
 *  - After writing back through `openOutputStream(uri, "wt")`, the file is
 *    read back from the URI and verified again. Any failure after the file
 *    may have been truncated triggers an automatic restore from the backup,
 *    and the result message says honestly whether that restore succeeded.
 *
 * Write consent: on Android 11+ scoped storage, writing a MediaStore item
 * the app does not own throws [RecoverableSecurityException] from
 * `openOutputStream`; that is surfaced as [TagWriteResult.NeedsWriteConsent]
 * carrying the system's consent intent sender, and retrying after the user
 * grants it succeeds. (MediaStore.createWriteRequest on API 30+ is the
 * alternative pre-grant API; it is not used here because the exception
 * already carries a consent intent for exactly this URI.) SAF document URIs
 * with a persisted write grant write directly; without one they throw a
 * plain SecurityException, reported as [TagWriteResult.Failure].
 *
 * All file IO runs on [Dispatchers.IO]; writes are serialized with a mutex
 * so a batch and a single-song embed can never interleave on the same file.
 */
object TagEmbedder {
    private fun unsupportedMessage(info: FileInfo): String {
        val ext = info.displayName
            ?.substringAfterLast('.', missingDelimiterValue = "")
            ?.lowercase(Locale.ROOT)
            .orEmpty()
        val label = if (ext.isNotEmpty()) ".$ext files" else "this file format"
        return "Embedding isn't supported for $label yet — this file was not changed"
    }
    private const val BATCH_CONSENT_MESSAGE =
        "Needs write permission — embed this song individually to grant"
    private const val MAX_REPORTED_FAILURES = 50

    private val writeMutex = Mutex()

    /** Embeds [edit] into the MP3 at [songId]. See class docs for safety. */
    suspend fun embed(
        context: Context,
        songId: String,
        edit: TagEdit,
    ): TagWriteResult =
        withContext(Dispatchers.IO) {
            writeMutex.withLock { embedLocked(context.applicationContext, songId, edit) }
        }

    /**
     * Restores the backed-up earliest original over the file at [songId],
     * through the same consent-aware write path as [embed], and verifies the
     * restored bytes hash-match the backup. The backup is removed only after
     * a successful undo (so undo is one-shot; the next embed takes a fresh
     * backup of the restored file). On consent/failure the backup is kept.
     */
    suspend fun undo(
        context: Context,
        songId: String,
    ): TagWriteResult =
        withContext(Dispatchers.IO) {
            writeMutex.withLock { undoLocked(context.applicationContext, songId) }
        }

    /** True when a restorable backup (original + manifest) exists. */
    fun hasBackup(
        context: Context,
        songId: String,
    ): Boolean {
        val dir = backupDir(context.applicationContext, songId)
        val original = backupFileIn(dir)
        return original.isFile && original.length() > 0 && File(dir, MANIFEST_FILE_NAME).isFile
    }

    /** Backup file, honouring the pre-multi-format `original.mp3` name. */
    private fun backupFileIn(dir: File): File {
        val current = File(dir, BACKUP_FILE_NAME)
        if (current.isFile) return current
        val legacy = File(dir, LEGACY_BACKUP_FILE_NAME)
        return if (legacy.isFile) legacy else current
    }

    /** True when [songId] resolves to a writable format (by file magic). */
    suspend fun isSupported(
        context: Context,
        songId: String,
    ): Boolean =
        withContext(Dispatchers.IO) {
            val uri = parseUri(songId) ?: return@withContext false
            detectFormat(context.applicationContext, uri) != AudioFormat.UNSUPPORTED
        }

    /**
     * Reads the embedded tags of the file at [songId], or null when the
     * format is unsupported or the file cannot be read/parsed.
     */
    suspend fun readTags(
        context: Context,
        songId: String,
    ): CurrentTags? =
        withContext(Dispatchers.IO) {
            val appContext = context.applicationContext
            val uri = parseUri(songId) ?: return@withContext null
            val temp = tempFile(appContext, "read")
            try {
                if (!copyUriToFile(appContext, uri, temp)) return@withContext null
                val parsed = readParsedTags(temp) ?: return@withContext null
                CurrentTags(
                    title = parsed.title?.takeIf { it.isNotBlank() },
                    artist = parsed.artist?.takeIf { it.isNotBlank() },
                    album = parsed.album?.takeIf { it.isNotBlank() },
                    albumArtist = parsed.albumArtist?.takeIf { it.isNotBlank() },
                    year = parsed.year,
                    track = parsed.track,
                    genre = parsed.genre?.takeIf { it.isNotBlank() },
                    hasEmbeddedLyrics = !parsed.lyrics.isNullOrBlank(),
                    hasCover = parsed.coverBytes?.isNotEmpty() == true,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            } finally {
                temp.delete()
            }
        }

    /**
     * Embeds lyrics-only edits for [items], one by one. Blank or
     * `NOT_FOUND` lyrics are skipped. A song needing write consent counts as
     * failed (batch never pops per-file consent dialogs; embedding that song
     * individually grants it). [onProgress] fires after every item.
     * Cancellation is honoured between items and propagates as
     * [CancellationException] without a report.
     */
    suspend fun embedAllLyrics(
        context: Context,
        items: List<BatchEmbedItem>,
        onProgress: (BatchEmbedProgress) -> Unit,
    ): BatchEmbedReport {
        var success = 0
        var failed = 0
        var skipped = 0
        val failures = mutableListOf<Pair<String, String>>()

        fun recordFailure(
            title: String,
            reason: String,
        ) {
            failed++
            if (failures.size < MAX_REPORTED_FAILURES) failures += title to reason
        }

        items.forEachIndexed { index, item ->
            currentCoroutineContext().ensureActive()
            val lyrics = item.lyrics.trim()
            if (lyrics.isEmpty() || lyrics.equals("NOT_FOUND", ignoreCase = true)) {
                skipped++
            } else {
                when (val result = embed(context, item.songId, TagEdit(lyrics = item.lyrics))) {
                    is TagWriteResult.Success -> success++
                    is TagWriteResult.NeedsWriteConsent ->
                        recordFailure(item.title, BATCH_CONSENT_MESSAGE)
                    is TagWriteResult.Failure -> recordFailure(item.title, result.reason)
                }
            }
            onProgress(
                BatchEmbedProgress(
                    done = index + 1,
                    total = items.size,
                    success = success,
                    failed = failed,
                    skipped = skipped,
                    currentTitle = item.title,
                ),
            )
        }
        return BatchEmbedReport(
            success = success,
            failed = failed,
            skipped = skipped,
            failures = failures,
        )
    }

    // ---------------------------------------------------------------- embed

    private suspend fun embedLocked(
        context: Context,
        songId: String,
        edit: TagEdit,
    ): TagWriteResult {
        val uri = parseUri(songId)
            ?: return TagWriteResult.Failure("This song has no readable file location")
        val info = resolveFileInfo(context, uri)

        val originalCopy = tempFile(context, "orig")
        val editedCopy = tempFile(context, "edit")
        val verifyCopy = tempFile(context, "verify")
        var backupCreatedNow = false
        try {
            if (!copyUriToFile(context, uri, originalCopy) || originalCopy.length() == 0L) {
                return TagWriteResult.Failure("Could not read this file — it was not changed")
            }
            val format = detectFormat(originalCopy)
            if (format == AudioFormat.UNSUPPORTED) {
                return TagWriteResult.Failure(unsupportedMessage(info))
            }
            // Parse-check before touching anything: a file our reader
            // cannot understand is never rewritten.
            if (readParsedTags(originalCopy) == null) {
                return TagWriteResult.Failure(
                    "This ${format.label} file could not be parsed safely — " +
                        "it was not changed",
                )
            }

            // Persistent backup of the untouched original, first write only.
            try {
                backupCreatedNow = ensureBackup(context, songId, info.displayName, originalCopy)
            } catch (e: Exception) {
                return TagWriteResult.Failure(
                    "Could not create a backup, so the file was not changed (${e.message})",
                )
            }
            val backupFile = backupFileIn(backupDir(context, songId))

            try {
                if (editedCopy.exists()) editedCopy.delete()
                writeEditedCopy(format, originalCopy, editedCopy, edit)
                val reparsed = readParsedTags(editedCopy)
                if (reparsed == null || !verifyEdit(reparsed, edit) ||
                    !playbackReaderSeesLyrics(format, editedCopy, edit)
                ) {
                    discardBackupIfCreatedNow(context, songId, backupCreatedNow)
                    return TagWriteResult.Failure(
                        "The edited file failed verification — the original was not changed",
                    )
                }
            } catch (e: Exception) {
                discardBackupIfCreatedNow(context, songId, backupCreatedNow)
                return TagWriteResult.Failure(
                    "Could not prepare the edited file — the original was not changed (${e.message})",
                )
            }

            currentCoroutineContext().ensureActive()
            when (val outcome = writeFileToUri(context, uri, editedCopy)) {
                is WriteOutcome.Consent -> {
                    discardBackupIfCreatedNow(context, songId, backupCreatedNow)
                    return TagWriteResult.NeedsWriteConsent(outcome.intentSender)
                }
                is WriteOutcome.Error -> {
                    if (!outcome.mayHaveTruncated) {
                        discardBackupIfCreatedNow(context, songId, backupCreatedNow)
                        return TagWriteResult.Failure(outcome.reason)
                    }
                    val restore = restoreFromBackup(context, uri, backupFile, verifyCopy)
                    if (restore.restored) {
                        discardBackupIfCreatedNow(context, songId, backupCreatedNow)
                    }
                    return TagWriteResult.Failure("${outcome.reason}. ${restore.detail}")
                }
                is WriteOutcome.Ok -> Unit
            }

            // Read back from the URI and verify what actually landed.
            val landed =
                try {
                    copyUriToFile(context, uri, verifyCopy) &&
                        readParsedTags(verifyCopy)?.let { verifyEdit(it, edit) } == true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false
                }
            if (!landed) {
                val restore = restoreFromBackup(context, uri, backupFile, verifyCopy)
                if (restore.restored) {
                    discardBackupIfCreatedNow(context, songId, backupCreatedNow)
                }
                return TagWriteResult.Failure(
                    "The written file failed verification. ${restore.detail}",
                )
            }
            return TagWriteResult.Success
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            // Reading the file itself was denied; nothing was written.
            discardBackupIfCreatedNow(context, songId, backupCreatedNow)
            return TagWriteResult.Failure("Permission denied for this file — it was not changed")
        } catch (e: Exception) {
            discardBackupIfCreatedNow(context, songId, backupCreatedNow)
            return TagWriteResult.Failure(e.message ?: "Unknown write error — file was not changed")
        } finally {
            originalCopy.delete()
            editedCopy.delete()
            verifyCopy.delete()
        }
    }

    private fun applyEdit(
        mp3: Mp3File,
        edit: TagEdit,
    ) {
        val tag: ID3v2 =
            if (mp3.hasId3v2Tag()) {
                // Edit in place: same ID3 version, every parsed frame kept.
                mp3.id3v2Tag
            } else {
                ID3v24Tag().also { fresh ->
                    // Seed from ID3v1 so existing fields are not blanked.
                    if (mp3.hasId3v1Tag()) {
                        val v1 = mp3.id3v1Tag
                        v1.title?.let { fresh.title = it }
                        v1.artist?.let { fresh.artist = it }
                        v1.album?.let { fresh.album = it }
                        v1.year?.let { fresh.year = it }
                        v1.track?.let { fresh.track = it }
                        v1.comment?.let { fresh.comment = it }
                        if (v1.genre >= 0) fresh.genre = v1.genre
                    }
                    mp3.id3v2Tag = fresh
                }
            }
        edit.title?.let { tag.title = it }
        edit.artist?.let { tag.artist = it }
        edit.album?.let { tag.album = it }
        edit.albumArtist?.let { tag.albumArtist = it }
        edit.year?.let { tag.year = it.toString() }
        edit.track?.let { tag.track = it.toString() }
        edit.genre?.let { tag.setGenreDescription(it) }
        edit.lyrics?.let { tag.lyrics = it }
        val cover = edit.coverBytes
        if (cover != null && cover.isNotEmpty()) {
            tag.setAlbumImage(cover, edit.coverMime ?: "image/jpeg")
        }
    }

    /** Every non-null edit field must read back exactly as written. */
    private fun verifyEdit(
        tags: ParsedAudioTags,
        edit: TagEdit,
    ): Boolean {
        fun textMatches(actual: String?, expected: String): Boolean =
            if (expected.isEmpty()) actual.isNullOrEmpty() else actual == expected
        if (edit.title != null && !textMatches(tags.title, edit.title)) return false
        if (edit.artist != null && !textMatches(tags.artist, edit.artist)) return false
        if (edit.album != null && !textMatches(tags.album, edit.album)) return false
        if (edit.albumArtist != null && !textMatches(tags.albumArtist, edit.albumArtist)) {
            return false
        }
        if (edit.year != null && tags.year != edit.year) return false
        if (edit.track != null && tags.track != edit.track) return false
        if (edit.genre != null &&
            !(tags.genre ?: "").equals(edit.genre, ignoreCase = true)
        ) {
            return false
        }
        if (edit.lyrics != null && !textMatches(tags.lyrics, edit.lyrics)) return false
        val cover = edit.coverBytes
        if (cover != null) {
            if (cover.isEmpty()) {
                if (tags.coverBytes?.isNotEmpty() == true) return false
            } else {
                val landed = tags.coverBytes ?: return false
                if (!landed.contentEquals(cover)) return false
            }
        }
        return true
    }

    /**
     * The playback reader must see the embedded lyrics too, not only the
     * writer's own reader: the two disagreed on Ogg/Opus files whose comment
     * packet spans pages (cover art ahead of the lyrics), so embed reported
     * success while offline playback showed nothing. Scoped to FLAC and
     * Ogg/Opus, whose headers sit at the front where the playback reader
     * looks; an MP4 may keep `moov` past its read cap through no fault of
     * the embed.
     */
    private fun playbackReaderSeesLyrics(
        format: AudioFormat,
        editedCopy: File,
        edit: TagEdit,
    ): Boolean {
        val lyrics = edit.lyrics?.takeIf { it.isNotBlank() } ?: return true
        if (format != AudioFormat.FLAC && format != AudioFormat.OGG) return true
        val head = editedCopy.inputStream().use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (out.size() < 8 * 1024 * 1024) {
                val read = input.read(buffer, 0, minOf(buffer.size, 8 * 1024 * 1024 - out.size()))
                if (read <= 0) break
                out.write(buffer, 0, read)
            }
            out.toByteArray()
        }
        return EmbeddedLyrics.fromBytes(head)?.trim() == lyrics.trim()
    }

    // ------------------------------------------------------------- formats

    private enum class AudioFormat(val label: String) {
        MP3("MP3"),
        FLAC("FLAC"),
        OGG("OGG/Opus"),
        MP4("M4A"),
        WAV("WAV"),
        UNSUPPORTED("audio"),
    }

    /** Magic-byte format detection; extension/MIME are never trusted. */
    private fun detectFormat(file: File): AudioFormat {
        val head = ByteArray(16)
        val read = try {
            file.inputStream().use { it.read(head) }
        } catch (e: Exception) {
            return AudioFormat.UNSUPPORTED
        }
        if (read < 4) return AudioFormat.UNSUPPORTED
        fun ascii(offset: Int, text: String): Boolean =
            text.indices.all { head[offset + it] == text[it].code.toByte() }
        return when {
            ascii(0, "fLaC") -> AudioFormat.FLAC
            ascii(0, "OggS") -> AudioFormat.OGG
            ascii(0, "RIFF") && read >= 12 && ascii(8, "WAVE") -> AudioFormat.WAV
            read >= 8 && ascii(4, "ftyp") -> AudioFormat.MP4
            ascii(0, "ID3") -> AudioFormat.MP3
            // MPEG audio frame sync (11 bits) with sane layer bits.
            head[0] == 0xFF.toByte() &&
                (head[1].toInt() and 0xE0) == 0xE0 &&
                (head[1].toInt() and 0x06) != 0 -> AudioFormat.MP3
            else -> AudioFormat.UNSUPPORTED
        }
    }

    private fun detectFormat(context: Context, uri: Uri): AudioFormat =
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val temp = tempFile(context, "probe")
                try {
                    val buffer = ByteArray(16)
                    val read = input.read(buffer)
                    if (read <= 0) {
                        AudioFormat.UNSUPPORTED
                    } else {
                        temp.writeBytes(buffer.copyOf(read))
                        detectFormat(temp)
                    }
                } finally {
                    temp.delete()
                }
            } ?: AudioFormat.UNSUPPORTED
        } catch (e: Exception) {
            AudioFormat.UNSUPPORTED
        }

    private fun readParsedTags(file: File): ParsedAudioTags? =
        try {
            when (detectFormat(file)) {
                AudioFormat.MP3 -> readMp3Tags(file)
                AudioFormat.FLAC, AudioFormat.OGG -> FlacOggTagWriter.readTags(file)
                AudioFormat.MP4, AudioFormat.WAV -> Mp4WavTagWriter.readTags(file)
                AudioFormat.UNSUPPORTED -> null
            }
        } catch (e: Exception) {
            null
        }

    private fun readMp3Tags(file: File): ParsedAudioTags {
        val mp3 = Mp3File(file.absolutePath)
        val v2 = if (mp3.hasId3v2Tag()) mp3.id3v2Tag else null
        val v1 = if (mp3.hasId3v1Tag()) mp3.id3v1Tag else null
        return ParsedAudioTags(
            title = v2?.title ?: v1?.title,
            artist = v2?.artist ?: v1?.artist,
            album = v2?.album ?: v1?.album,
            albumArtist = v2?.albumArtist,
            year = parseYear(v2?.year ?: v1?.year),
            track = parseTrack(v2?.track ?: v1?.track),
            genre = v2?.genreDescription ?: v1?.genreDescription,
            lyrics = v2?.lyrics,
            coverBytes = v2?.albumImage,
        )
    }

    private fun writeEditedCopy(
        format: AudioFormat,
        input: File,
        output: File,
        edit: TagEdit,
    ) {
        when (format) {
            AudioFormat.MP3 -> {
                val mp3 = Mp3File(input.absolutePath)
                applyEdit(mp3, edit)
                mp3.save(output.absolutePath)
            }
            AudioFormat.FLAC, AudioFormat.OGG ->
                FlacOggTagWriter.writeTags(input, output, edit)
            AudioFormat.MP4, AudioFormat.WAV ->
                Mp4WavTagWriter.writeTags(input, output, edit)
            AudioFormat.UNSUPPORTED ->
                throw IOException("unsupported format")
        }
    }

    // ----------------------------------------------------------------- undo

    private fun undoLocked(
        context: Context,
        songId: String,
    ): TagWriteResult {
        val uri = parseUri(songId)
            ?: return TagWriteResult.Failure("This song has no readable file location")
        if (!hasBackup(context, songId)) {
            return TagWriteResult.Failure("No backup found for this song")
        }
        val dir = backupDir(context, songId)
        val backupFile = File(dir, BACKUP_FILE_NAME)
        val manifestSongId =
            runCatching {
                JSONObject(File(dir, MANIFEST_FILE_NAME).readText()).optString("songId")
            }.getOrNull()
        if (manifestSongId != songId) {
            return TagWriteResult.Failure("Backup does not match this song — it was kept")
        }
        if (backupFile.length() == 0L) {
            return TagWriteResult.Failure("The backup file is unreadable — it was kept")
        }

        val verifyCopy = tempFile(context, "undo-verify")
        try {
            when (val outcome = writeFileToUri(context, uri, backupFile)) {
                is WriteOutcome.Consent ->
                    return TagWriteResult.NeedsWriteConsent(outcome.intentSender)
                is WriteOutcome.Error -> {
                    if (outcome.mayHaveTruncated) {
                        // One retry: a half-restored file is worse than none.
                        val retry = writeFileToUri(context, uri, backupFile)
                        if (retry is WriteOutcome.Consent) {
                            return TagWriteResult.NeedsWriteConsent(retry.intentSender)
                        }
                        if (retry is WriteOutcome.Error) {
                            return TagWriteResult.Failure(
                                "${outcome.reason}. Restore did not complete; the backup was kept",
                            )
                        }
                    } else {
                        return TagWriteResult.Failure("${outcome.reason}. The backup was kept")
                    }
                }
                is WriteOutcome.Ok -> Unit
            }
            val restored =
                try {
                    copyUriToFile(context, uri, verifyCopy) &&
                        sha256(verifyCopy) == sha256(backupFile)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false
                }
            if (!restored) {
                return TagWriteResult.Failure(
                    "The restored file failed verification; the backup was kept",
                )
            }
            dir.deleteRecursively()
            return TagWriteResult.Success
        } finally {
            verifyCopy.delete()
        }
    }

    // --------------------------------------------------------------- backup

    private const val BACKUP_FILE_NAME = "original.bin"
    private const val LEGACY_BACKUP_FILE_NAME = "original.mp3"
    private const val MANIFEST_FILE_NAME = "manifest.json"

    private fun backupDir(
        context: Context,
        songId: String,
    ): File = File(File(context.filesDir, "tag-backups"), sha256(songId))

    /**
     * Stores [originalCopy] as the persistent backup unless one already
     * exists (the earliest original always wins). Returns true when this
     * call created the backup. Written via temp-file + rename so a crash
     * never leaves a partial `original.mp3`.
     */
    private fun ensureBackup(
        context: Context,
        songId: String,
        displayName: String?,
        originalCopy: File,
    ): Boolean {
        val dir = backupDir(context, songId)
        val backupFile = backupFileIn(dir)
        val manifestFile = File(dir, MANIFEST_FILE_NAME)
        if (backupFile.isFile && backupFile.length() > 0) {
            if (!manifestFile.isFile) {
                writeManifest(manifestFile, songId, displayName)
            }
            return false
        }
        dir.mkdirs()
        val temp = File(dir, "$BACKUP_FILE_NAME.tmp")
        originalCopy.inputStream().use { input ->
            temp.outputStream().use { output -> input.copyTo(output) }
        }
        if (temp.length() != originalCopy.length() || !temp.renameTo(backupFile)) {
            temp.delete()
            throw IOException("backup copy incomplete")
        }
        writeManifest(manifestFile, songId, displayName)
        return true
    }

    private fun writeManifest(
        manifestFile: File,
        songId: String,
        displayName: String?,
    ) {
        val json =
            JSONObject()
                .put("songId", songId)
                .put("displayName", displayName ?: JSONObject.NULL)
                .put("createdAt", System.currentTimeMillis())
        val temp = File(manifestFile.parentFile, "$MANIFEST_FILE_NAME.tmp")
        temp.writeText(json.toString())
        if (!temp.renameTo(manifestFile)) {
            temp.delete()
            throw IOException("backup manifest incomplete")
        }
    }

    /**
     * Removes a backup created by an attempt that provably changed nothing,
     * so [hasBackup]/undo only appear after a real edit. A pre-existing
     * backup is never discarded here.
     */
    private fun discardBackupIfCreatedNow(
        context: Context,
        songId: String,
        createdNow: Boolean,
    ) {
        if (createdNow) backupDir(context, songId).deleteRecursively()
    }

    private data class RestoreOutcome(
        val restored: Boolean,
        val detail: String,
    )

    /** Best-effort restore after a possibly-truncating failure. */
    private fun restoreFromBackup(
        context: Context,
        uri: Uri,
        backupFile: File,
        verifyCopy: File,
    ): RestoreOutcome =
        when (val outcome = writeFileToUri(context, uri, backupFile)) {
            is WriteOutcome.Ok -> {
                val ok =
                    try {
                        copyUriToFile(context, uri, verifyCopy) &&
                            sha256(verifyCopy) == sha256(backupFile)
                    } catch (e: Exception) {
                        false
                    }
                if (ok) {
                    RestoreOutcome(true, "The original file was restored from backup")
                } else {
                    RestoreOutcome(
                        false,
                        "Restore could not be verified; the backup was kept for undo",
                    )
                }
            }
            is WriteOutcome.Consent ->
                RestoreOutcome(
                    false,
                    "Restore needs write permission; the backup was kept — " +
                        "use undo to restore the original",
                )
            is WriteOutcome.Error ->
                RestoreOutcome(false, "Restore failed (${outcome.reason}); the backup was kept")
        }

    // ------------------------------------------------------------------- io

    private sealed interface WriteOutcome {
        data object Ok : WriteOutcome

        data class Consent(
            val intentSender: IntentSender,
        ) : WriteOutcome

        data class Error(
            val reason: String,
            val mayHaveTruncated: Boolean,
        ) : WriteOutcome
    }

    /**
     * Replaces the content at [uri] with [file] via `openOutputStream`
     * in "wt" (truncate) mode. A consent/security refusal happens before
     * truncation; an IO failure may not, and is flagged as such.
     */
    private fun writeFileToUri(
        context: Context,
        uri: Uri,
        file: File,
    ): WriteOutcome =
        try {
            val output = context.contentResolver.openOutputStream(uri, "wt")
                ?: return WriteOutcome.Error("Could not open this file for writing", false)
            output.use { stream ->
                file.inputStream().use { input -> input.copyTo(stream) }
                stream.flush()
            }
            WriteOutcome.Ok
        } catch (e: SecurityException) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                e is RecoverableSecurityException
            ) {
                WriteOutcome.Consent(e.userAction.actionIntent.intentSender)
            } else {
                WriteOutcome.Error(
                    "Write permission not granted for this file — it was not changed",
                    mayHaveTruncated = false,
                )
            }
        } catch (e: IOException) {
            WriteOutcome.Error(
                "Writing failed (${e.message})",
                mayHaveTruncated = true,
            )
        } catch (e: Exception) {
            WriteOutcome.Error(
                "Writing failed (${e.message})",
                mayHaveTruncated = true,
            )
        }

    private fun copyUriToFile(
        context: Context,
        uri: Uri,
        dest: File,
    ): Boolean {
        val input = context.contentResolver.openInputStream(uri) ?: return false
        input.use { stream ->
            dest.outputStream().use { output -> stream.copyTo(output) }
        }
        return true
    }

    private fun tempFile(
        context: Context,
        prefix: String,
    ): File {
        val dir = File(context.cacheDir, "tag-embedder").apply { mkdirs() }
        return File(dir, "$prefix-${UUID.randomUUID()}.bin")
    }

    // -------------------------------------------------------------- resolve

    private data class FileInfo(
        val displayName: String?,
        val mimeType: String?,
    )

    private fun parseUri(songId: String): Uri? =
        songId.takeIf { it.isNotBlank() }?.let { runCatching { Uri.parse(it) }.getOrNull() }

    private fun resolveFileInfo(
        context: Context,
        uri: Uri,
    ): FileInfo {
        val resolver = context.contentResolver
        val displayName =
            queryStringColumn(context, uri, OpenableColumns.DISPLAY_NAME)
                ?: uri.lastPathSegment
        val mimeType =
            runCatching { resolver.getType(uri) }.getOrNull()
                ?: queryStringColumn(context, uri, MediaStore.MediaColumns.MIME_TYPE)
        return FileInfo(displayName = displayName, mimeType = mimeType)
    }

    private fun queryStringColumn(
        context: Context,
        uri: Uri,
        column: String,
    ): String? =
        runCatching {
            context.contentResolver.query(uri, arrayOf(column), null, null, null)?.use { cursor ->
                val index = cursor.getColumnIndex(column)
                if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
            }
        }.getOrNull()

    private fun parseYear(raw: String?): Int? =
        raw?.trim()?.take(4)?.toIntOrNull()?.takeIf { it > 0 }

    private fun parseTrack(raw: String?): Int? =
        raw?.trim()?.substringBefore('/')?.trim()?.toIntOrNull()?.takeIf { it > 0 }

    private fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
