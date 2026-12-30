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

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Base64

/**
 * Pure-JVM tag reader/writer for native FLAC and Ogg Vorbis / Ogg Opus.
 *
 * No Android or third-party dependencies: Kotlin stdlib plus `java.io` and
 * `java.util.Base64` (Android API 26+, matching minSdk 26).
 *
 * Safety model: parsing is strict and bounds-checked everywhere. Anything
 * unexpected — bad magic, truncated or oversized metadata, a header-page CRC
 * mismatch, a chained/multiplexed Ogg stream, FLAC-in-Ogg, an unknown codec —
 * throws instead of guessing, because a wrong guess here corrupts the user's
 * only copy of a song. Callers are expected to write to a temp file, verify
 * with [readTags], and only then replace the original (the same model
 * [TagEmbedder] uses for MP3).
 *
 * Edit semantics follow [TagEdit]: a null field is left untouched, an empty
 * string clears the field, and for the numeric fields (which cannot be an
 * empty string) a value <= 0 clears. An empty [TagEdit.coverBytes] removes
 * all pictures; a null one leaves pictures untouched.
 *
 * Field mapping (Vorbis comments): TITLE, ARTIST, ALBUM, ALBUMARTIST (the
 * "ALBUM ARTIST" variant is also removed when setting), DATE (year),
 * TRACKNUMBER, GENRE, LYRICS (UNSYNCEDLYRICS/SYNCEDLYRICS are also removed
 * when setting). Comments that are not being edited — including duplicates
 * and unknown keys — are preserved byte-for-byte, as is the vendor string.
 *
 * FLAC: STREAMINFO and unknown metadata blocks are preserved byte-for-byte,
 * the VORBIS_COMMENT block is rebuilt, PICTURE blocks are replaced only when
 * a cover edit is requested, one original PADDING block is kept (moved last),
 * last-metadata-block flags are fixed, and the audio frames after the
 * metadata are streamed through byte-for-byte.
 *
 * Ogg: the id header packet is re-paged alone on the first page (BOS,
 * granule 0), the rebuilt comment packet (cover as METADATA_BLOCK_PICTURE)
 * and the Vorbis setup packet follow (granule 0, or -1 on pages where a
 * spanning packet does not terminate), and every remaining
 * audio page is copied with its granule position unchanged; only the page
 * sequence number (and therefore the CRC) is patched, and only when the
 * header page count changed. Header packets spanning pages, and audio data
 * sharing the page on which the headers end, are handled.
 */
object FlacOggTagWriter {
    /** Metadata (FLAC blocks / Ogg header packets) larger than this is refused. */
    private const val MAX_METADATA_BYTES = 64 * 1024 * 1024

    private val FLAC_MAGIC = byteArrayOf('f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte())
    private val OGG_MAGIC = byteArrayOf('O'.code.toByte(), 'g'.code.toByte(), 'g'.code.toByte(), 'S'.code.toByte())
    private val VORBIS_ID_PREFIX = byteArrayOf(0x01, 'v'.code.toByte(), 'o'.code.toByte(), 'r'.code.toByte(), 'b'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte())
    private val VORBIS_COMMENT_PREFIX = byteArrayOf(0x03, 'v'.code.toByte(), 'o'.code.toByte(), 'r'.code.toByte(), 'b'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte())
    private val VORBIS_SETUP_PREFIX = byteArrayOf(0x05, 'v'.code.toByte(), 'o'.code.toByte(), 'r'.code.toByte(), 'b'.code.toByte(), 'i'.code.toByte(), 's'.code.toByte())
    private val OPUS_ID_PREFIX = "OpusHead".toByteArray(Charsets.US_ASCII)
    private val OPUS_COMMENT_PREFIX = "OpusTags".toByteArray(Charsets.US_ASCII)
    private val OGG_FLAC_PREFIX = byteArrayOf(0x7F, 'F'.code.toByte(), 'L'.code.toByte(), 'A'.code.toByte(), 'C'.code.toByte())

    /**
     * Reads the embedded tags, or returns null when [file] is not native FLAC
     * or Ogg Vorbis/Opus, or cannot be parsed strictly. Empty values are
     * reported as null (absent). Year is the first four digits of DATE, track
     * is the integer before any '/' in TRACKNUMBER.
     */
    fun readTags(file: File): ParsedAudioTags? =
        try {
            if (!file.isFile) {
                null
            } else {
                RandomAccessFile(file, "r").use { raf ->
                    if (raf.length() < 4) {
                        null
                    } else {
                        val magic = ByteArray(4)
                        raf.readFully(magic)
                        when {
                            magic.contentEquals(FLAC_MAGIC) -> readFlacTags(raf)
                            magic.contentEquals(OGG_MAGIC) -> readOggTags(raf)
                            else -> null
                        }
                    }
                }
            }
        } catch (e: Exception) {
            null
        }

    /**
     * Writes [input] to [output] with [edit] applied. [input] and [output]
     * must be different files. Throws [IOException] or
     * [IllegalArgumentException] on any doubt; [output] may be partially
     * written when this throws and must be discarded by the caller.
     */
    fun writeTags(
        input: File,
        output: File,
        edit: TagEdit,
    ) {
        if (!input.isFile) throw IOException("Input file does not exist: ${input.path}")
        if (input.canonicalFile == output.canonicalFile) {
            throw IllegalArgumentException("Input and output must be different files")
        }
        validateEdit(edit)
        RandomAccessFile(input, "r").use { raf ->
            if (raf.length() < 4) {
                throw IllegalArgumentException("Unsupported format: file too small to identify")
            }
            val magic = ByteArray(4)
            raf.readFully(magic)
            when {
                magic.contentEquals(FLAC_MAGIC) -> writeFlac(raf, output, edit)
                magic.contentEquals(OGG_MAGIC) -> writeOgg(raf, output, edit)
                else -> throw IllegalArgumentException("Unsupported format: not FLAC or Ogg Vorbis/Opus")
            }
        }
    }

    // ------------------------------------------------------------ edit model

    private fun validateEdit(edit: TagEdit) {
        for (value in listOf(edit.title, edit.artist, edit.album, edit.albumArtist, edit.genre, edit.lyrics)) {
            if (value != null) {
                if (value.indexOf('\u0000') >= 0) {
                    throw IllegalArgumentException("Tag value contains a NUL character")
                }
                utf8Strict(value) // throws on unpaired surrogates
            }
        }
        val cover = edit.coverBytes
        if (cover != null && cover.size > MAX_METADATA_BYTES) {
            throw IllegalArgumentException("Cover image is too large (${cover.size} bytes)")
        }
        val mime = edit.coverMime
        if (mime != null && mime.isNotEmpty()) {
            if (mime == "-->" || mime.any { it.code < 0x21 || it.code > 0x7E }) {
                throw IllegalArgumentException("Invalid cover MIME type: $mime")
            }
        }
    }

    private fun coverMime(edit: TagEdit): String =
        edit.coverMime?.takeIf { it.isNotEmpty() } ?: "image/jpeg"

    /**
     * Applies [edit] to raw Vorbis comment [entries] (`KEY=value` byte
     * strings). Untouched entries keep their exact bytes and order; edited
     * keys are removed (all occurrences, case-insensitive) and the new value,
     * when non-empty, is appended. [includeCoverEntry] is true for Ogg, where
     * the cover lives in a METADATA_BLOCK_PICTURE comment; for FLAC the cover
     * is a PICTURE block, but stale picture comments are still removed when a
     * cover edit is requested so no reader can pick up the old image.
     */
    private fun applyCommentEdits(
        entries: List<ByteArray>,
        edit: TagEdit,
        includeCoverEntry: Boolean,
    ): List<ByteArray> {
        val removeKeys = HashSet<String>()
        val additions = ArrayList<ByteArray>()

        fun field(
            value: String?,
            keys: List<String>,
            canonicalKey: String,
        ) {
            if (value == null) return
            removeKeys.addAll(keys)
            if (value.isNotEmpty()) additions.add(commentEntry(canonicalKey, value))
        }

        field(edit.title, listOf("TITLE"), "TITLE")
        field(edit.artist, listOf("ARTIST"), "ARTIST")
        field(edit.album, listOf("ALBUM"), "ALBUM")
        field(edit.albumArtist, listOf("ALBUMARTIST", "ALBUM ARTIST"), "ALBUMARTIST")
        if (edit.year != null) {
            removeKeys.add("DATE")
            if (edit.year > 0) {
                additions.add(commentEntry("DATE", edit.year.toString().padStart(4, '0')))
            }
        }
        if (edit.track != null) {
            removeKeys.add("TRACKNUMBER")
            if (edit.track > 0) additions.add(commentEntry("TRACKNUMBER", edit.track.toString()))
        }
        field(edit.genre, listOf("GENRE"), "GENRE")
        // BITCHORD_LYRICS goes too: the playback reader prefers that
        // word-timed field, so leaving it would keep showing the old lyrics
        // after a fresh embed reported success.
        field(
            edit.lyrics,
            listOf("LYRICS", "UNSYNCEDLYRICS", "SYNCEDLYRICS", "BITCHORD_LYRICS"),
            "LYRICS",
        )
        val cover = edit.coverBytes
        if (cover != null) {
            removeKeys.add("METADATA_BLOCK_PICTURE")
            removeKeys.add("COVERART")
            if (includeCoverEntry && cover.isNotEmpty()) {
                val pictureBlock = buildPictureBlock(cover, coverMime(edit))
                val encoded = Base64.getEncoder().encodeToString(pictureBlock)
                additions.add(commentEntry("METADATA_BLOCK_PICTURE", encoded))
            }
        }

        val result = ArrayList<ByteArray>(entries.size + additions.size)
        for (entry in entries) {
            if (commentKey(entry) !in removeKeys) result.add(entry)
        }
        result.addAll(additions)
        return result
    }

    private fun commentEntry(
        key: String,
        value: String,
    ): ByteArray {
        val keyBytes = key.toByteArray(Charsets.US_ASCII)
        val valueBytes = utf8Strict(value)
        val entry = ByteArray(keyBytes.size + 1 + valueBytes.size)
        keyBytes.copyInto(entry, 0)
        entry[keyBytes.size] = '='.code.toByte()
        valueBytes.copyInto(entry, keyBytes.size + 1)
        return entry
    }

    /** Uppercase ASCII key of a raw comment entry; the entry must contain '='. */
    private fun commentKey(entry: ByteArray): String {
        val equals = entry.indexOf('='.code.toByte())
        if (equals <= 0) throw IllegalArgumentException("Malformed Vorbis comment entry (no key)")
        val builder = StringBuilder(equals)
        for (i in 0 until equals) {
            val b = entry[i].toInt() and 0xFF
            if (b < 0x20 || b > 0x7E) {
                throw IllegalArgumentException("Malformed Vorbis comment key")
            }
            builder.append(if (b in 'a'.code..'z'.code) (b - 32).toChar() else b.toChar())
        }
        return builder.toString()
    }

    private fun commentValue(entry: ByteArray): String {
        val equals = entry.indexOf('='.code.toByte())
        if (equals < 0) throw IllegalArgumentException("Malformed Vorbis comment entry (no '=')")
        return utf8DecodeStrict(entry, equals + 1, entry.size - equals - 1)
    }

    // ------------------------------------------------------- Vorbis comments

    private class VorbisComment(
        val vendor: ByteArray,
        val entries: List<ByteArray>,
    )

    /**
     * Parses a Vorbis comment structure (vendor + entries) starting at
     * [offset] in [bytes]. Returns the comment and the offset just past it,
     * so callers can check for a framing byte / exact end.
     */
    private fun parseVorbisComment(
        bytes: ByteArray,
        offset: Int,
    ): Pair<VorbisComment, Int> {
        val cursor = Cursor(bytes, offset)
        val vendor = cursor.bytes(cursor.lengthField("vendor"))
        val count = cursor.leU32()
        if (count > (MAX_METADATA_BYTES / 5).toLong()) {
            throw IllegalArgumentException("Vorbis comment count is implausible: $count")
        }
        val entries = ArrayList<ByteArray>(minOf(count, 1024L).toInt())
        var i = 0L
        while (i < count) {
            val entry = cursor.bytes(cursor.lengthField("comment entry"))
            commentKey(entry) // validates key shape and '=' presence
            entries.add(entry)
            i++
        }
        return VorbisComment(vendor, entries) to cursor.pos
    }

    private fun buildVorbisComment(comment: VorbisComment): ByteArray {
        val out = ByteArrayOutputStream()
        writeLeU32(out, comment.vendor.size)
        out.write(comment.vendor, 0, comment.vendor.size)
        writeLeU32(out, comment.entries.size)
        for (entry in comment.entries) {
            writeLeU32(out, entry.size)
            out.write(entry, 0, entry.size)
        }
        val bytes = out.toByteArray()
        if (bytes.size > MAX_METADATA_BYTES) {
            throw IllegalArgumentException("Vorbis comment is too large (${bytes.size} bytes)")
        }
        return bytes
    }

    // ------------------------------------------------------------- pictures

    private class Picture(
        val type: Int,
        val data: ByteArray,
    )

    /** Builds a FLAC PICTURE block body (also the METADATA_BLOCK_PICTURE payload). */
    private fun buildPictureBlock(
        coverBytes: ByteArray,
        mime: String,
    ): ByteArray {
        val mimeBytes = mime.toByteArray(Charsets.US_ASCII)
        val out = ByteArrayOutputStream()
        writeBeU32(out, 3) // front cover
        writeBeU32(out, mimeBytes.size)
        out.write(mimeBytes, 0, mimeBytes.size)
        writeBeU32(out, 0) // description length
        writeBeU32(out, 0) // width (0 = unspecified, allowed)
        writeBeU32(out, 0) // height
        writeBeU32(out, 0) // colour depth
        writeBeU32(out, 0) // indexed colours
        writeBeU32(out, coverBytes.size)
        out.write(coverBytes, 0, coverBytes.size)
        return out.toByteArray()
    }

    /** Strictly parses a PICTURE block body; the data must fill it exactly. */
    private fun parsePictureBlock(bytes: ByteArray): Picture {
        val cursor = Cursor(bytes, 0)
        val type = cursor.beU32()
        if (type > Int.MAX_VALUE) throw IllegalArgumentException("Invalid picture type: $type")
        val mime = cursor.bytes(cursor.lengthFieldBe("picture MIME"))
        for (b in mime) {
            val v = b.toInt() and 0xFF
            if (v < 0x20 || v > 0x7E) throw IllegalArgumentException("Invalid picture MIME type")
        }
        cursor.skip(cursor.lengthFieldBe("picture description"))
        cursor.skip(16) // width, height, depth, colours
        val data = cursor.bytes(cursor.lengthFieldBe("picture data"))
        if (cursor.remaining() != 0) {
            throw IllegalArgumentException("Trailing bytes in PICTURE block")
        }
        // A "-->" MIME means the data is a URL, not image bytes.
        if (mime.contentEquals(byteArrayOf('-'.code.toByte(), '-'.code.toByte(), '>'.code.toByte()))) {
            throw IllegalArgumentException("PICTURE block is a URL, not embedded image data")
        }
        return Picture(type.toInt(), data)
    }

    /** Front cover if present, otherwise the first usable picture. */
    private fun pickCover(pictures: List<Picture>): ByteArray? {
        val usable = pictures.filter { it.data.isNotEmpty() }
        return (usable.firstOrNull { it.type == 3 } ?: usable.firstOrNull())?.data
    }

    /** Cover from METADATA_BLOCK_PICTURE / legacy COVERART comments, if any. */
    private fun coverFromEntries(entries: List<ByteArray>): ByteArray? {
        val pictures = ArrayList<Picture>()
        for (entry in entries) {
            if (commentKey(entry) == "METADATA_BLOCK_PICTURE") {
                val decoded = decodeBase64Lenient(commentValue(entry)) ?: continue
                val picture = try {
                    parsePictureBlock(decoded)
                } catch (e: IllegalArgumentException) {
                    continue
                }
                pictures.add(picture)
            }
        }
        pickCover(pictures)?.let { return it }
        for (entry in entries) {
            if (commentKey(entry) == "COVERART") {
                val decoded = decodeBase64Lenient(commentValue(entry)) ?: continue
                if (decoded.isNotEmpty()) return decoded
            }
        }
        return null
    }

    /** Base64 as found in the wild: whitespace from line wrapping is ignored. */
    private fun decodeBase64Lenient(value: String): ByteArray? {
        val compact = value.filter { it != ' ' && it != '\n' && it != '\r' && it != '\t' }
        if (compact.isEmpty() || compact.length > (MAX_METADATA_BYTES * 4L / 3 + 4)) return null
        return try {
            Base64.getDecoder().decode(compact)
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    // -------------------------------------------------------- tag extraction

    private fun extractTags(
        entries: List<ByteArray>,
        coverBytes: ByteArray?,
    ): ParsedAudioTags {
        fun firstValue(vararg keys: String): String? {
            for (key in keys) {
                for (entry in entries) {
                    if (commentKey(entry) == key) {
                        return commentValue(entry).takeIf { it.isNotEmpty() }
                    }
                }
            }
            return null
        }

        val date = firstValue("DATE")?.trim()
        val year = date
            ?.takeIf { it.length >= 4 && it.substring(0, 4).all { c -> c in '0'..'9' } }
            ?.substring(0, 4)?.toIntOrNull()?.takeIf { it > 0 }
        val track = firstValue("TRACKNUMBER")
            ?.trim()?.substringBefore('/')?.trim()?.toIntOrNull()?.takeIf { it > 0 }
        return ParsedAudioTags(
            title = firstValue("TITLE"),
            artist = firstValue("ARTIST"),
            album = firstValue("ALBUM"),
            albumArtist = firstValue("ALBUMARTIST", "ALBUM ARTIST"),
            year = year,
            track = track,
            genre = firstValue("GENRE"),
            lyrics = firstValue("LYRICS", "UNSYNCEDLYRICS", "SYNCEDLYRICS"),
            coverBytes = coverBytes?.takeIf { it.isNotEmpty() },
        )
    }

    // ------------------------------------------------------------------ FLAC

    private class FlacBlock(
        val type: Int,
        val data: ByteArray,
    )

    private class FlacFile(
        val blocks: List<FlacBlock>,
        val audioOffset: Long,
    )

    private fun parseFlac(raf: RandomAccessFile): FlacFile {
        raf.seek(4) // past "fLaC"
        val blocks = ArrayList<FlacBlock>()
        var metadataBytes = 4L
        while (true) {
            if (blocks.size > 100_000) {
                throw IllegalArgumentException("Implausible number of FLAC metadata blocks")
            }
            val header = ByteArray(4)
            readFullyExact(raf, header, "FLAC metadata block header")
            val isLast = header[0].toInt() and 0x80 != 0
            val type = header[0].toInt() and 0x7F
            if (type == 127) throw IllegalArgumentException("Invalid FLAC metadata block type 127")
            val length = ((header[1].toInt() and 0xFF) shl 16) or
                ((header[2].toInt() and 0xFF) shl 8) or (header[3].toInt() and 0xFF)
            metadataBytes += 4L + length
            if (metadataBytes > MAX_METADATA_BYTES) {
                throw IllegalArgumentException("FLAC metadata exceeds $MAX_METADATA_BYTES bytes")
            }
            if (blocks.isEmpty() && (type != 0 || length != 34)) {
                throw IllegalArgumentException("First FLAC metadata block is not STREAMINFO")
            }
            if (blocks.isNotEmpty() && type == 0) {
                throw IllegalArgumentException("Duplicate FLAC STREAMINFO block")
            }
            val data = ByteArray(length)
            readFullyExact(raf, data, "FLAC metadata block")
            blocks.add(FlacBlock(type, data))
            if (isLast) break
        }
        return FlacFile(blocks, raf.filePointer)
    }

    private fun flacComment(blocks: List<FlacBlock>): VorbisComment? {
        val commentBlocks = blocks.filter { it.type == 4 }
        if (commentBlocks.size > 1) {
            throw IllegalArgumentException("Multiple FLAC VORBIS_COMMENT blocks")
        }
        val block = commentBlocks.firstOrNull() ?: return null
        val (comment, end) = parseVorbisComment(block.data, 0)
        if (end != block.data.size) {
            throw IllegalArgumentException("Trailing bytes in FLAC VORBIS_COMMENT block")
        }
        return comment
    }

    private fun readFlacTags(raf: RandomAccessFile): ParsedAudioTags {
        val flac = parseFlac(raf)
        val entries = flacComment(flac.blocks)?.entries ?: emptyList()
        val pictures = ArrayList<Picture>()
        for (block in flac.blocks) {
            if (block.type == 6) {
                try {
                    pictures.add(parsePictureBlock(block.data))
                } catch (e: IllegalArgumentException) {
                    // A malformed picture does not make the other tags unreadable.
                }
            }
        }
        val cover = pickCover(pictures) ?: coverFromEntries(entries)
        return extractTags(entries, cover)
    }

    private fun writeFlac(
        raf: RandomAccessFile,
        output: File,
        edit: TagEdit,
    ) {
        val flac = parseFlac(raf)
        // The audio frames must exist and start with a frame sync code
        // (14 bits: 0x3FFE, the low bit distinguishes fixed/variable blocksize).
        if (raf.length() - flac.audioOffset < 2) {
            throw IllegalArgumentException("FLAC file has no audio frames")
        }
        raf.seek(flac.audioOffset)
        val sync = ByteArray(2)
        readFullyExact(raf, sync, "FLAC audio frame")
        if (sync[0] != 0xFF.toByte() || (sync[1].toInt() and 0xFE) != 0xF8) {
            throw IllegalArgumentException("FLAC audio does not start with a frame sync code")
        }

        val existingComment = flacComment(flac.blocks)
        val newEntries = applyCommentEdits(
            existingComment?.entries ?: emptyList(),
            edit,
            includeCoverEntry = false,
        )
        // Keep an existing comment block even if it becomes empty (vendor is
        // preserved); only invent one when there is something to store.
        val newCommentBlock = if (existingComment != null || newEntries.isNotEmpty()) {
            val vendor = existingComment?.vendor ?: "ArchiveTune".toByteArray(Charsets.US_ASCII)
            FlacBlock(4, buildVorbisComment(VorbisComment(vendor, newEntries)))
        } else {
            null
        }
        val cover = edit.coverBytes
        val newPictureBlock = if (cover != null && cover.isNotEmpty()) {
            FlacBlock(6, buildPictureBlock(cover, coverMime(edit)))
        } else {
            null
        }

        // Rebuild the block list: STREAMINFO first, original order otherwise,
        // VORBIS_COMMENT replaced in place, pictures replaced/removed only on
        // a cover edit, one original PADDING block kept and moved last.
        // A null entry marks where the first removed picture used to sit.
        val outBlocks = ArrayList<FlacBlock?>()
        outBlocks.add(flac.blocks[0])
        var padding: FlacBlock? = null
        var commentPlaced = false
        var picturePlaceholderPlaced = false
        for (block in flac.blocks.drop(1)) {
            when {
                block.type == 1 -> if (padding == null) padding = block
                block.type == 4 -> {
                    outBlocks.add(newCommentBlock)
                    commentPlaced = true
                }
                block.type == 6 && cover != null -> {
                    if (!picturePlaceholderPlaced) {
                        outBlocks.add(null)
                        picturePlaceholderPlaced = true
                    }
                }
                else -> outBlocks.add(block)
            }
        }
        if (!commentPlaced && newCommentBlock != null) {
            outBlocks.add(1, newCommentBlock)
            commentPlaced = true
        }
        if (newPictureBlock != null) {
            val placeholder = outBlocks.indexOf(null)
            if (placeholder >= 0) {
                outBlocks[placeholder] = newPictureBlock
            } else {
                val commentIndex = outBlocks.indexOfFirst { it?.type == 4 }
                outBlocks.add(if (commentIndex >= 0) commentIndex + 1 else 1, newPictureBlock)
            }
        }
        val finalBlocks = outBlocks.filterNotNull().toMutableList()
        if (padding != null) finalBlocks.add(padding)
        for (block in finalBlocks) {
            if (block.data.size > 0xFF_FFFF) {
                throw IllegalArgumentException(
                    "FLAC metadata block type ${block.type} is too large (${block.data.size} bytes)",
                )
            }
        }

        BufferedOutputStream(FileOutputStream(output)).use { out ->
            out.write(FLAC_MAGIC, 0, FLAC_MAGIC.size)
            for ((index, block) in finalBlocks.withIndex()) {
                val lastFlag = if (index == finalBlocks.size - 1) 0x80 else 0
                out.write(lastFlag or block.type)
                out.write((block.data.size ushr 16) and 0xFF)
                out.write((block.data.size ushr 8) and 0xFF)
                out.write(block.data.size and 0xFF)
                out.write(block.data, 0, block.data.size)
            }
            copyRange(raf, flac.audioOffset, raf.length() - flac.audioOffset, out)
        }
    }

    // ------------------------------------------------------------------- Ogg

    private enum class OggCodec { VORBIS, OPUS }

    private class OggPageHeader(
        val flags: Int,
        val granule: Long,
        val serial: Int,
        val sequence: Long,
        val crc: Int,
        val segmentSizes: ByteArray,
        val dataLength: Int,
        val pageStart: Long,
    ) {
        val totalLength: Long get() = 27L + segmentSizes.size + dataLength
        val isContinued: Boolean get() = flags and 0x01 != 0
        val isBos: Boolean get() = flags and 0x02 != 0
        val isEos: Boolean get() = flags and 0x04 != 0
    }

    private class OggHeaders(
        val codec: OggCodec,
        val serial: Int,
        val idPacket: ByteArray,
        val comment: VorbisComment,
        val setupPacket: ByteArray?,
        /** Pages the original header packets occupied. */
        val originalHeaderPages: Int,
        /** Segments after the header packets on their final page (audio). */
        val leftoverSegments: List<ByteArray>,
        val leftoverGranule: Long,
        val leftoverEos: Boolean,
        /** File offset of the first page after the header pages. */
        val audioStartOffset: Long,
        /** Whether the final header page ended mid-packet. */
        val endedMidPacket: Boolean,
    )

    /**
     * Reads and validates one page header plus segment table at the current
     * position, leaving the file positioned at the page data. Bounds are
     * checked against the file length; the CRC is not verified here (callers
     * that read the data verify it).
     */
    private fun readOggPageHeader(raf: RandomAccessFile): OggPageHeader {
        val pageStart = raf.filePointer
        if (raf.length() - pageStart < 27) {
            throw IllegalArgumentException("Truncated Ogg page header")
        }
        val header = ByteArray(27)
        readFullyExact(raf, header, "Ogg page header")
        if (!header.copyOfRange(0, 4).contentEquals(OGG_MAGIC)) {
            throw IllegalArgumentException("Missing OggS page magic (trailing garbage or chained stream?)")
        }
        if (header[4].toInt() != 0) {
            throw IllegalArgumentException("Unsupported Ogg page version ${header[4]}")
        }
        val flags = header[5].toInt() and 0xFF
        if (flags and 0xF8 != 0) {
            throw IllegalArgumentException("Invalid Ogg page flags $flags")
        }
        val granule = leI64(header, 6)
        val serial = leI32(header, 14)
        val sequence = leI32(header, 18).toLong() and 0xFFFF_FFFFL
        val crc = leI32(header, 22)
        val segmentCount = header[26].toInt() and 0xFF
        if (raf.length() - raf.filePointer < segmentCount) {
            throw IllegalArgumentException("Truncated Ogg segment table")
        }
        val segmentSizes = ByteArray(segmentCount)
        readFullyExact(raf, segmentSizes, "Ogg segment table")
        var dataLength = 0
        for (size in segmentSizes) dataLength += size.toInt() and 0xFF
        if (raf.length() - raf.filePointer < dataLength) {
            throw IllegalArgumentException("Truncated Ogg page data")
        }
        return OggPageHeader(flags, granule, serial, sequence, crc, segmentSizes, dataLength, pageStart)
    }

    /** Verifies a page CRC; [headerBytes] is the 27-byte header, CRC field ignored. */
    private fun verifyOggCrc(
        page: OggPageHeader,
        data: ByteArray,
    ) {
        val header = ByteArray(27)
        OGG_MAGIC.copyInto(header, 0)
        header[5] = page.flags.toByte()
        putLeI64(header, 6, page.granule)
        putLeI32(header, 14, page.serial)
        putLeI32(header, 18, page.sequence.toInt())
        // CRC field (bytes 22..25) stays zero for the computation.
        header[26] = page.segmentSizes.size.toByte()
        var crc = oggCrcUpdate(0, header, 0, header.size)
        crc = oggCrcUpdate(crc, page.segmentSizes, 0, page.segmentSizes.size)
        crc = oggCrcUpdate(crc, data, 0, data.size)
        if (crc != page.crc) {
            throw IllegalArgumentException("Ogg page CRC mismatch at sequence ${page.sequence}")
        }
    }

    private fun detectOggCodec(idPacket: ByteArray): OggCodec =
        when {
            idPacket.startsWith(VORBIS_ID_PREFIX) -> {
                if (idPacket.size != 30) {
                    throw IllegalArgumentException("Invalid Vorbis id header length ${idPacket.size}")
                }
                val cursor = Cursor(idPacket, VORBIS_ID_PREFIX.size)
                if (cursor.leU32() != 0L) throw IllegalArgumentException("Invalid Vorbis version")
                if (cursor.u8() == 0) throw IllegalArgumentException("Vorbis stream has no channels")
                if (cursor.leU32() == 0L) throw IllegalArgumentException("Vorbis stream has no sample rate")
                cursor.skip(12) // bitrates
                cursor.skip(1) // block sizes
                if (cursor.u8() and 1 == 0) throw IllegalArgumentException("Vorbis id header framing bit not set")
                OggCodec.VORBIS
            }
            idPacket.startsWith(OPUS_ID_PREFIX) -> {
                if (idPacket.size < 19) {
                    throw IllegalArgumentException("Invalid OpusHead length ${idPacket.size}")
                }
                val version = idPacket[8].toInt() and 0xFF
                if (version == 0 || version and 0xF0 != 0) {
                    throw IllegalArgumentException("Unsupported OpusHead version $version")
                }
                val channels = idPacket[9].toInt() and 0xFF
                if (channels == 0) throw IllegalArgumentException("Opus stream has no channels")
                val mappingFamily = idPacket[18].toInt() and 0xFF
                val expectedLength = if (mappingFamily == 0) 19 else 21 + channels
                if (idPacket.size != expectedLength) {
                    throw IllegalArgumentException("Invalid OpusHead length ${idPacket.size}")
                }
                OggCodec.OPUS
            }
            idPacket.startsWith(OGG_FLAC_PREFIX) ->
                throw IllegalArgumentException("FLAC-in-Ogg is not supported")
            else -> throw IllegalArgumentException("Unsupported Ogg codec")
        }

    /**
     * Parses the header packets (id, comment, and Vorbis setup), verifying
     * header-page CRCs, stream serial, page sequence and continued-packet
     * flags. Audio segments sharing the final header page are returned as
     * leftover segments so the caller can re-page them losslessly.
     */
    private fun parseOggHeaders(raf: RandomAccessFile): OggHeaders {
        raf.seek(0)
        var serial: Int? = null
        var expectedSequence = 0L
        var previousEndedMidPacket = false
        var pageIndex = 0
        var codec: OggCodec? = null
        var neededPackets = -1
        val packets = ArrayList<ByteArray>()
        val currentPacket = ByteArrayOutputStream()
        val leftoverSegments = ArrayList<ByteArray>()
        var headerBytes = 0L

        while (true) {
            if (raf.filePointer >= raf.length()) {
                throw IllegalArgumentException("Ogg stream ends before its header packets complete")
            }
            val page = readOggPageHeader(raf)
            val data = ByteArray(page.dataLength)
            readFullyExact(raf, data, "Ogg page data")
            verifyOggCrc(page, data)

            if (serial == null) {
                serial = page.serial
            } else if (page.serial != serial) {
                throw IllegalArgumentException("Multiple Ogg logical streams are not supported")
            }
            if (page.sequence != expectedSequence) {
                throw IllegalArgumentException(
                    "Ogg page sequence gap: expected $expectedSequence, found ${page.sequence}",
                )
            }
            if (pageIndex == 0 && !page.isBos) {
                throw IllegalArgumentException("First Ogg page is not marked BOS")
            }
            if (pageIndex > 0 && page.isBos) {
                throw IllegalArgumentException("Chained Ogg streams are not supported")
            }
            if (page.isContinued != previousEndedMidPacket) {
                throw IllegalArgumentException("Ogg continued-packet flag does not match previous page")
            }
            headerBytes += page.totalLength
            if (headerBytes > MAX_METADATA_BYTES + 1024 * 1024) {
                throw IllegalArgumentException("Ogg header packets exceed $MAX_METADATA_BYTES bytes")
            }

            var offset = 0
            for (sizeByte in page.segmentSizes) {
                val size = sizeByte.toInt() and 0xFF
                val segment = data.copyOfRange(offset, offset + size)
                offset += size
                if (packets.size == neededPackets) {
                    // Headers already ended on this page: this is audio data.
                    leftoverSegments.add(segment)
                    continue
                }
                currentPacket.write(segment, 0, segment.size)
                if (currentPacket.size() > MAX_METADATA_BYTES) {
                    throw IllegalArgumentException("Ogg header packet exceeds $MAX_METADATA_BYTES bytes")
                }
                if (size < 255) {
                    val packet = currentPacket.toByteArray()
                    currentPacket.reset()
                    packets.add(packet)
                    if (packets.size == 1) {
                        codec = detectOggCodec(packet)
                        neededPackets = if (codec == OggCodec.VORBIS) 3 else 2
                    }
                }
            }
            previousEndedMidPacket = if (page.segmentSizes.isNotEmpty()) {
                (page.segmentSizes[page.segmentSizes.size - 1].toInt() and 0xFF) == 255
            } else {
                previousEndedMidPacket
            }
            pageIndex++
            expectedSequence++

            if (packets.size == neededPackets) {
                val resolvedCodec = codec
                    ?: throw IllegalArgumentException("Ogg codec was not identified")
                val comment = parseOggCommentPacket(resolvedCodec, packets[1])
                val setupPacket = if (resolvedCodec == OggCodec.VORBIS) {
                    val setup = packets[2]
                    // Only the prefix is checked: the setup header's framing
                    // is a single trailing bit, not a whole byte, and the
                    // packet is preserved byte-for-byte either way.
                    if (!setup.startsWith(VORBIS_SETUP_PREFIX) || setup.size <= VORBIS_SETUP_PREFIX.size) {
                        throw IllegalArgumentException("Invalid Vorbis setup header packet")
                    }
                    setup
                } else {
                    null
                }
                return OggHeaders(
                    codec = resolvedCodec,
                    serial = serial,
                    idPacket = packets[0],
                    comment = comment,
                    setupPacket = setupPacket,
                    originalHeaderPages = pageIndex,
                    leftoverSegments = leftoverSegments,
                    leftoverGranule = page.granule,
                    leftoverEos = page.isEos,
                    audioStartOffset = raf.filePointer,
                    endedMidPacket = previousEndedMidPacket,
                )
            }
            if (page.isEos) {
                throw IllegalArgumentException("Ogg stream ends before its header packets complete")
            }
        }
    }

    private fun parseOggCommentPacket(
        codec: OggCodec,
        packet: ByteArray,
    ): VorbisComment {
        val prefix = if (codec == OggCodec.VORBIS) VORBIS_COMMENT_PREFIX else OPUS_COMMENT_PREFIX
        if (!packet.startsWith(prefix)) {
            throw IllegalArgumentException("Second Ogg header packet is not a comment header")
        }
        val (comment, end) = parseVorbisComment(packet, prefix.size)
        if (codec == OggCodec.VORBIS) {
            // Exactly one framing byte, with its low bit set.
            if (end != packet.size - 1 || (packet[end].toInt() and 1) == 0) {
                throw IllegalArgumentException("Invalid Vorbis comment header framing")
            }
        } else if (end != packet.size) {
            throw IllegalArgumentException("Trailing bytes in OpusTags packet")
        }
        return comment
    }

    private fun buildOggCommentPacket(
        codec: OggCodec,
        comment: VorbisComment,
    ): ByteArray {
        val prefix = if (codec == OggCodec.VORBIS) VORBIS_COMMENT_PREFIX else OPUS_COMMENT_PREFIX
        val body = buildVorbisComment(comment)
        val packet = ByteArray(prefix.size + body.size + if (codec == OggCodec.VORBIS) 1 else 0)
        prefix.copyInto(packet, 0)
        body.copyInto(packet, prefix.size)
        if (codec == OggCodec.VORBIS) packet[packet.size - 1] = 1 // framing bit
        return packet
    }

    private fun readOggTags(raf: RandomAccessFile): ParsedAudioTags {
        val headers = parseOggHeaders(raf)
        val cover = coverFromEntries(headers.comment.entries)
        return extractTags(headers.comment.entries, cover)
    }

    /** One page ready to write: laced segments plus header fields. */
    private class OggPageOut(
        val segments: List<ByteArray>,
        val granule: Long,
        val continued: Boolean,
        val bos: Boolean,
        val eos: Boolean,
    )

    /**
     * Laces [packets] into pages of at most 255 segments each. Header packets
     * have granule position 0; a page on which no packet terminates (a packet
     * spanning pages) gets granule -1, as the Ogg spec requires.
     */
    private fun paginatePackets(packets: List<ByteArray>): List<OggPageOut> {
        val pages = ArrayList<OggPageOut>()
        var segments = ArrayList<ByteArray>()
        var pageContinued = false
        var midPacket = false
        var packetCompletedOnPage = false

        fun flush() {
            if (segments.isNotEmpty()) {
                val granule = if (packetCompletedOnPage) 0L else -1L
                pages.add(OggPageOut(segments, granule, pageContinued, bos = false, eos = false))
                segments = ArrayList()
                packetCompletedOnPage = false
            }
        }

        for (packet in packets) {
            var offset = 0
            var remaining = packet.size
            while (true) {
                if (segments.size == 255) {
                    flush()
                    pageContinued = midPacket
                }
                val size = minOf(255, remaining)
                segments.add(packet.copyOfRange(offset, offset + size))
                offset += size
                remaining -= size
                if (size < 255) {
                    midPacket = false
                    packetCompletedOnPage = true
                    break
                }
                midPacket = true
                // remaining == 0 here still needs a terminating 0 segment,
                // which the next loop iteration adds.
            }
        }
        flush()
        return pages
    }

    /**
     * Re-pages leftover audio [segments] from the final original header page,
     * preserving packet boundaries. Only the last page carries the original
     * page's granule position (and EOS flag); earlier pages complete no
     * packet that the original page did not, so they get granule -1. When no
     * audio packet completes in the leftover at all, the original granule
     * belonged to the header packets, so the last page also gets -1.
     */
    private fun paginateLeftover(
        segments: List<ByteArray>,
        originalGranule: Long,
        originalEos: Boolean,
    ): List<OggPageOut> {
        if (segments.isEmpty()) return emptyList()
        val anyPacketCompletes = segments.any { it.size < 255 }
        val pages = ArrayList<OggPageOut>()
        var index = 0
        var continued = false
        while (index < segments.size) {
            val end = minOf(index + 255, segments.size)
            val pageSegments = segments.subList(index, end)
            val isLast = end == segments.size
            pages.add(
                OggPageOut(
                    segments = pageSegments,
                    granule = if (isLast && anyPacketCompletes) originalGranule else -1L,
                    continued = continued,
                    bos = false,
                    eos = isLast && originalEos,
                ),
            )
            continued = pageSegments[pageSegments.size - 1].size == 255
            index = end
        }
        return pages
    }

    private fun writeOggPage(
        out: OutputStream,
        page: OggPageOut,
        serial: Int,
        sequence: Long,
    ) {
        // Zero segments is allowed: it preserves an original empty page
        // (e.g. a bare EOS marker) exactly instead of inventing a packet.
        require(page.segments.size in 0..255) { "Ogg page segment count out of range" }
        val header = ByteArray(27)
        OGG_MAGIC.copyInto(header, 0)
        var flags = 0
        if (page.continued) flags = flags or 0x01
        if (page.bos) flags = flags or 0x02
        if (page.eos) flags = flags or 0x04
        header[5] = flags.toByte()
        putLeI64(header, 6, page.granule)
        putLeI32(header, 14, serial)
        putLeI32(header, 18, sequence.toInt())
        header[26] = page.segments.size.toByte()
        val segmentSizes = ByteArray(page.segments.size) { page.segments[it].size.toByte() }
        var crc = oggCrcUpdate(0, header, 0, header.size)
        crc = oggCrcUpdate(crc, segmentSizes, 0, segmentSizes.size)
        for (segment in page.segments) {
            crc = oggCrcUpdate(crc, segment, 0, segment.size)
        }
        putLeI32(header, 22, crc)
        out.write(header, 0, header.size)
        out.write(segmentSizes, 0, segmentSizes.size)
        for (segment in page.segments) {
            out.write(segment, 0, segment.size)
        }
    }

    private fun writeOgg(
        raf: RandomAccessFile,
        output: File,
        edit: TagEdit,
    ) {
        val headers = parseOggHeaders(raf)
        val newEntries = applyCommentEdits(headers.comment.entries, edit, includeCoverEntry = true)
        val newCommentPacket = buildOggCommentPacket(
            headers.codec,
            VorbisComment(headers.comment.vendor, newEntries),
        )

        // Id header alone on the first page; comment (+ setup) after it.
        val idPages = paginatePackets(listOf(headers.idPacket))
        if (idPages.size != 1) throw IllegalArgumentException("Ogg id header does not fit on one page")
        val idPage = OggPageOut(idPages[0].segments, 0L, continued = false, bos = true, eos = false)
        val commentPages = paginatePackets(
            if (headers.setupPacket != null) {
                listOf(newCommentPacket, headers.setupPacket)
            } else {
                listOf(newCommentPacket)
            },
        )
        val leftoverPages = paginateLeftover(
            headers.leftoverSegments,
            headers.leftoverGranule,
            headers.leftoverEos,
        )
        if (headers.leftoverEos && headers.leftoverSegments.isEmpty()) {
            // EOS was on the header page itself with no audio after the
            // headers: there is no audio in this stream.
            throw IllegalArgumentException("Ogg stream contains no audio packets")
        }
        val newHeaderPageCount = 1 + commentPages.size + leftoverPages.size
        val sequenceDelta = newHeaderPageCount - headers.originalHeaderPages

        BufferedOutputStream(FileOutputStream(output)).use { out ->
            var sequence = 0L
            writeOggPage(out, idPage, headers.serial, sequence++)
            for (page in commentPages) writeOggPage(out, page, headers.serial, sequence++)
            for (page in leftoverPages) writeOggPage(out, page, headers.serial, sequence++)

            // Copy every remaining audio page, validating structure as we go.
            // Granule positions are never touched; the sequence number (and
            // CRC) is patched only when the header page count changed.
            var audioBytes = headers.leftoverSegments.sumOf { it.size.toLong() }
            var expectedSequence = headers.originalHeaderPages.toLong()
            var previousEndedMidPacket = headers.endedMidPacket
            var eosSeen = headers.leftoverEos && headers.leftoverSegments.isNotEmpty()
            raf.seek(headers.audioStartOffset)
            while (raf.filePointer < raf.length()) {
                if (eosSeen) {
                    throw IllegalArgumentException("Chained Ogg streams are not supported")
                }
                val page = readOggPageHeader(raf)
                if (page.serial != headers.serial) {
                    throw IllegalArgumentException("Multiple Ogg logical streams are not supported")
                }
                if (page.isBos) {
                    throw IllegalArgumentException("Chained Ogg streams are not supported")
                }
                if (page.sequence != expectedSequence) {
                    throw IllegalArgumentException(
                        "Ogg page sequence gap: expected $expectedSequence, found ${page.sequence}",
                    )
                }
                if (page.isContinued != previousEndedMidPacket) {
                    throw IllegalArgumentException("Ogg continued-packet flag does not match previous page")
                }
                if (sequenceDelta == 0) {
                    // Byte-for-byte copy of the whole page.
                    copyRange(raf, page.pageStart, page.totalLength, out)
                } else {
                    val newSequence = page.sequence + sequenceDelta
                    if (newSequence < 0 || newSequence > 0xFFFF_FFFFL) {
                        throw IllegalArgumentException("Ogg page sequence number out of range")
                    }
                    val data = ByteArray(page.dataLength)
                    readFullyExact(raf, data, "Ogg page data")
                    val segments = ArrayList<ByteArray>(page.segmentSizes.size)
                    var offset = 0
                    for (sizeByte in page.segmentSizes) {
                        val size = sizeByte.toInt() and 0xFF
                        segments.add(data.copyOfRange(offset, offset + size))
                        offset += size
                    }
                    writeOggPage(
                        out,
                        OggPageOut(segments, page.granule, page.isContinued, bos = false, eos = page.isEos),
                        page.serial,
                        newSequence,
                    )
                }
                audioBytes += page.dataLength
                previousEndedMidPacket = if (page.segmentSizes.isNotEmpty()) {
                    (page.segmentSizes[page.segmentSizes.size - 1].toInt() and 0xFF) == 255
                } else {
                    previousEndedMidPacket
                }
                expectedSequence++
                if (page.isEos) eosSeen = true
            }
            if (audioBytes == 0L) {
                throw IllegalArgumentException("Ogg stream contains no audio packets")
            }
        }
    }

    // --------------------------------------------------------------- helpers

    /** Bounds-checked cursor over a byte array; every overrun throws. */
    private class Cursor(
        private val bytes: ByteArray,
        var pos: Int,
    ) {
        fun remaining(): Int = bytes.size - pos

        fun u8(): Int {
            if (remaining() < 1) throw IllegalArgumentException("Unexpected end of data")
            return bytes[pos++].toInt() and 0xFF
        }

        fun skip(count: Int) {
            if (count < 0 || remaining() < count) {
                throw IllegalArgumentException("Unexpected end of data")
            }
            pos += count
        }

        fun bytes(count: Int): ByteArray {
            if (count < 0 || remaining() < count) {
                throw IllegalArgumentException("Unexpected end of data")
            }
            val result = bytes.copyOfRange(pos, pos + count)
            pos += count
            return result
        }

        fun leU32(): Long {
            if (remaining() < 4) throw IllegalArgumentException("Unexpected end of data")
            var value = 0L
            for (i in 0 until 4) {
                value = value or ((bytes[pos + i].toLong() and 0xFF) shl (8 * i))
            }
            pos += 4
            return value
        }

        fun beU32(): Long {
            if (remaining() < 4) throw IllegalArgumentException("Unexpected end of data")
            var value = 0L
            for (i in 0 until 4) {
                value = (value shl 8) or (bytes[pos + i].toLong() and 0xFF)
            }
            pos += 4
            return value
        }

        /** A little-endian length field, validated against what remains. */
        fun lengthField(what: String): Int {
            val length = leU32()
            if (length > remaining()) {
                throw IllegalArgumentException("$what length $length exceeds remaining ${remaining()} bytes")
            }
            return length.toInt()
        }

        /** A big-endian length field (PICTURE blocks), validated likewise. */
        fun lengthFieldBe(what: String): Int {
            val length = beU32()
            if (length > remaining()) {
                throw IllegalArgumentException("$what length $length exceeds remaining ${remaining()} bytes")
            }
            return length.toInt()
        }
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean {
        if (size < prefix.size) return false
        for (i in prefix.indices) if (this[i] != prefix[i]) return false
        return true
    }

    private fun readFullyExact(
        raf: RandomAccessFile,
        buffer: ByteArray,
        what: String,
    ) {
        try {
            raf.readFully(buffer)
        } catch (e: EOFException) {
            throw IllegalArgumentException("Truncated file while reading $what")
        }
    }

    /** Streams [length] bytes from [raf] at [offset] to [out]. */
    private fun copyRange(
        raf: RandomAccessFile,
        offset: Long,
        length: Long,
        out: OutputStream,
    ) {
        raf.seek(offset)
        val buffer = ByteArray(64 * 1024)
        var remaining = length
        while (remaining > 0) {
            val read = raf.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
            if (read < 0) throw IOException("Unexpected end of file while copying audio")
            out.write(buffer, 0, read)
            remaining -= read
        }
    }

    private fun utf8Strict(value: String): ByteArray =
        try {
            val encoded = Charsets.UTF_8.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .encode(CharBuffer.wrap(value))
            ByteArray(encoded.remaining()).also { encoded.get(it) }
        } catch (e: CharacterCodingException) {
            throw IllegalArgumentException("Tag value is not valid Unicode text")
        }

    private fun utf8DecodeStrict(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): String =
        try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, offset, length))
                .toString()
        } catch (e: CharacterCodingException) {
            throw IllegalArgumentException("Tag value is not valid UTF-8")
        }

    private fun writeLeU32(
        out: ByteArrayOutputStream,
        value: Int,
    ) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }

    private fun writeBeU32(
        out: ByteArrayOutputStream,
        value: Int,
    ) {
        out.write((value ushr 24) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun leI32(
        bytes: ByteArray,
        offset: Int,
    ): Int {
        var value = 0
        for (i in 0 until 4) {
            value = value or ((bytes[offset + i].toInt() and 0xFF) shl (8 * i))
        }
        return value
    }

    private fun leI64(
        bytes: ByteArray,
        offset: Int,
    ): Long {
        var value = 0L
        for (i in 0 until 8) {
            value = value or ((bytes[offset + i].toLong() and 0xFF) shl (8 * i))
        }
        return value
    }

    private fun putLeI32(
        bytes: ByteArray,
        offset: Int,
        value: Int,
    ) {
        for (i in 0 until 4) bytes[offset + i] = (value ushr (8 * i)).toByte()
    }

    private fun putLeI64(
        bytes: ByteArray,
        offset: Int,
        value: Long,
    ) {
        for (i in 0 until 8) bytes[offset + i] = (value ushr (8 * i)).toByte()
    }

    // Ogg CRC-32: polynomial 0x04c11db7, initial value 0, no reflection,
    // no final XOR (unlike the IEEE CRC used by zip/PNG).
    private val oggCrcTable = IntArray(256) { index ->
        var register = index shl 24
        repeat(8) {
            register = if (register < 0) {
                (register shl 1) xor 0x04c11db7
            } else {
                register shl 1
            }
        }
        register
    }

    private fun oggCrcUpdate(
        crc: Int,
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        var result = crc
        for (i in offset until offset + length) {
            val index = ((result ushr 24) xor (bytes[i].toInt() and 0xFF)) and 0xFF
            result = (result shl 8) xor oggCrcTable[index]
        }
        return result
    }
}
