package com.music.bitchord.localmedia.tagging

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile

/**
 * Pure-JVM tag writer/reader for M4A/MP4-audio and WAV files.
 *
 * MP4: edits `moov > udta > meta > ilst`, preserving every other box (and
 * unknown ilst items) byte-for-byte, streaming large boxes such as `mdat`.
 * When `moov` precedes the media data and its size changes, every `stco` /
 * `co64` chunk offset that pointed past `moov` is shifted by the same delta
 * (offsets pointing before `moov` are left alone, which also handles a
 * `moov` that sits after `mdat`).
 *
 * WAV: replaces/inserts an `id3 ` chunk holding a manually built ID3v2.4
 * tag (existing frames that are not edited are preserved; an unparseable
 * existing tag is an error, never silently dropped) and, when a `LIST INFO`
 * chunk already exists, mirrors the edited fields into it (`INAM`/`IART`/
 * `IPRD`/`ICRD`/`IGNR`, plus `IPRT`/`ITRK` track when already present).
 * Every other chunk (including `data`) is copied byte-for-byte.
 *
 * Edit semantics follow [TagEdit]: a null field is left untouched, an empty
 * string clears the field, `year == 0` / `track == 0` clear those fields,
 * and an empty [TagEdit.coverBytes] removes the cover.
 *
 * Strictness: any structural inconsistency (bad box/chunk bounds, duplicate
 * `moov`/`udta`/`meta`/`ilst`, fragmented MP4 `moof`, RF64/RIFX WAV,
 * placeholder 0xFFFFFFFF sizes, chunk offsets into `moov`, stco overflow,
 * ...) throws [IOException] or [IllegalArgumentException] instead of
 * guessing. On a throw the output file may be partially written; the caller
 * discards it. Validation and new-metadata construction happen before the
 * output is opened, so most failures leave a pre-existing output untouched.
 */
object Mp4WavTagWriter {

    private const val MAX_MOOV_BYTES = 128L * 1024 * 1024
    private const val MAX_ID3_BYTES = 128L * 1024 * 1024
    private const val MAX_LIST_BYTES = 64L * 1024 * 1024
    private const val MAX_TEXT_BYTES = 16 * 1024 * 1024
    private const val MAX_COVER_BYTES = 64 * 1024 * 1024
    private const val COPY_BUFFER = 64 * 1024

    // ------------------------------------------------------------ public API

    /** Parsed tags, or null when [file] is not MP4/WAV or is unparseable. */
    fun readTags(file: File): ParsedAudioTags? {
        return try {
            if (!file.isFile || file.length() < 12) return null
            RandomAccessFile(file, "r").use { raf ->
                when (detect(raf)) {
                    Format.MP4 -> readMp4(raf)
                    Format.WAV -> readWav(raf)
                    else -> null
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Writes [input] with [edit] applied to [output]. Throws [IOException] /
     * [IllegalArgumentException] on any doubt; [output] may be partially
     * written on a throw (the caller discards it).
     */
    fun writeTags(input: File, output: File, edit: TagEdit) {
        validateEdit(edit)
        if (!input.isFile) throw IOException("Input file does not exist: $input")
        if (input.canonicalFile == output.canonicalFile) {
            throw IllegalArgumentException("Input and output must be different files")
        }
        if (output.isDirectory) throw IOException("Output is a directory: $output")
        val parent = output.absoluteFile.parentFile
        if (parent != null && !parent.isDirectory) {
            throw IOException("Output directory does not exist: $parent")
        }
        RandomAccessFile(input, "r").use { raf ->
            if (raf.length() < 12) throw IllegalArgumentException("File too small to be MP4 or WAV")
            when (detect(raf)) {
                Format.MP4 -> writeMp4(raf, output, edit)
                Format.WAV -> writeWav(raf, output, edit)
                Format.RF64 -> throw IOException("RF64 WAV is not supported")
                Format.RIFX -> throw IOException("RIFX (big-endian) WAV is not supported")
                Format.UNKNOWN -> throw IllegalArgumentException(
                    "Unsupported file format (not MP4/M4A or WAV)",
                )
            }
        }
    }

    // ------------------------------------------------------------- detection

    private enum class Format { MP4, WAV, RF64, RIFX, UNKNOWN }

    private fun detect(raf: RandomAccessFile): Format {
        if (raf.length() < 12) return Format.UNKNOWN
        val head = readAt(raf, 0, 12)
        if (head.matchesAscii(4, "ftyp")) return Format.MP4
        if (head.matchesAscii(8, "WAVE")) {
            if (head.matchesAscii(0, "RIFF")) return Format.WAV
            if (head.matchesAscii(0, "RF64")) return Format.RF64
            if (head.matchesAscii(0, "RIFX")) return Format.RIFX
        }
        return Format.UNKNOWN
    }

    private fun validateEdit(edit: TagEdit) {
        val texts = listOf(
            "title" to edit.title, "artist" to edit.artist, "album" to edit.album,
            "albumArtist" to edit.albumArtist, "genre" to edit.genre, "lyrics" to edit.lyrics,
        )
        for ((name, value) in texts) {
            if (value == null) continue
            if (value.indexOf('\u0000') >= 0) {
                throw IllegalArgumentException("$name contains a NUL character")
            }
            if (value.toByteArray(Charsets.UTF_8).size > MAX_TEXT_BYTES) {
                throw IllegalArgumentException("$name is too large")
            }
        }
        val year = edit.year
        if (year != null && year !in 0..9999) {
            throw IllegalArgumentException("Year out of range (0 clears, 1..9999 sets): $year")
        }
        val track = edit.track
        if (track != null && track !in 0..65535) {
            throw IllegalArgumentException("Track out of range (0 clears, 1..65535 sets): $track")
        }
        val cover = edit.coverBytes
        if (cover != null && cover.size > MAX_COVER_BYTES) {
            throw IllegalArgumentException("Cover image is too large")
        }
        val mime = edit.coverMime?.trim()
        if (!mime.isNullOrEmpty()) {
            if (mime.any { it.code < 0x21 || it.code > 0x7E } || '/' !in mime) {
                throw IllegalArgumentException("Invalid cover MIME type: $mime")
            }
        }
    }

    private fun isNoOp(edit: TagEdit): Boolean =
        edit.title == null && edit.artist == null && edit.album == null &&
            edit.albumArtist == null && edit.year == null && edit.track == null &&
            edit.genre == null && edit.lyrics == null && edit.coverBytes == null

    // ================================================================= MP4

    private class TopBox(
        val type: ByteArray,
        val offset: Long,
        val size: Long,
        val headerSize: Int,
    ) {
        val end: Long get() = offset + size
        fun typeIs(s: String): Boolean = type.contentEquals(ascii(s))
    }

    private class MemBox(
        val type: ByteArray,
        val start: Int,
        val size: Int,
        val headerSize: Int,
    ) {
        val payloadStart: Int get() = start + headerSize
        val end: Int get() = start + size
        fun typeIs(s: String): Boolean = type.contentEquals(ascii(s))
        fun typeIsBytes(b: ByteArray): Boolean = type.contentEquals(b)
    }

    private val TYPE_NAM = byteArrayOf(0xA9.toByte(), 'n'.code.toByte(), 'a'.code.toByte(), 'm'.code.toByte())
    private val TYPE_ART = byteArrayOf(0xA9.toByte(), 'A'.code.toByte(), 'R'.code.toByte(), 'T'.code.toByte())
    private val TYPE_ALB = byteArrayOf(0xA9.toByte(), 'a'.code.toByte(), 'l'.code.toByte(), 'b'.code.toByte())
    private val TYPE_DAY = byteArrayOf(0xA9.toByte(), 'd'.code.toByte(), 'a'.code.toByte(), 'y'.code.toByte())
    private val TYPE_GEN = byteArrayOf(0xA9.toByte(), 'g'.code.toByte(), 'e'.code.toByte(), 'n'.code.toByte())
    private val TYPE_LYR = byteArrayOf(0xA9.toByte(), 'l'.code.toByte(), 'y'.code.toByte(), 'r'.code.toByte())

    /** Parses and strictly validates the top-level box list. */
    private fun parseTopBoxes(raf: RandomAccessFile): List<TopBox> {
        val fileLen = raf.length()
        val boxes = ArrayList<TopBox>()
        var offset = 0L
        while (offset < fileLen) {
            if (fileLen - offset < 8) {
                throw IOException("Truncated MP4: ${fileLen - offset} trailing byte(s) at $offset")
            }
            val head = readAt(raf, offset, 8)
            val size32 = u32be(head, 0)
            val type = head.copyOfRange(4, 8)
            val headerSize: Int
            val size: Long
            when {
                size32 == 1L -> {
                    if (fileLen - offset < 16) throw IOException("Truncated MP4 largesize box at $offset")
                    size = u64be(readAt(raf, offset + 8, 8), 0)
                    headerSize = 16
                    if (size < 16) throw IOException("Invalid MP4 largesize $size at $offset")
                }
                size32 == 0L -> {
                    if (!type.contentEquals(ascii("mdat"))) {
                        throw IOException("MP4 size-0 box is only allowed for mdat (at $offset)")
                    }
                    size = fileLen - offset
                    headerSize = 8
                }
                else -> {
                    size = size32
                    headerSize = 8
                    if (size < 8) throw IOException("Invalid MP4 box size $size at $offset")
                }
            }
            if (size > fileLen - offset) {
                throw IOException("MP4 box at $offset extends past end of file")
            }
            if (type.contentEquals(ascii("uuid")) && size < headerSize + 16) {
                throw IOException("Truncated MP4 uuid box at $offset")
            }
            boxes += TopBox(type, offset, size, headerSize)
            offset += size
        }
        if (boxes.isEmpty() || !boxes[0].typeIs("ftyp")) {
            throw IOException("MP4 file does not start with an ftyp box")
        }
        val ftyp = boxes[0]
        val ftypPayload = ftyp.size - ftyp.headerSize
        if (ftypPayload < 8 || ftypPayload % 4L != 0L) {
            throw IOException("Malformed MP4 ftyp box")
        }
        val majorBrand = readAt(raf, ftyp.offset + ftyp.headerSize, 4)
        if (majorBrand.contentEquals(ascii("qt  "))) {
            throw IOException("QuickTime (.mov) files are not supported")
        }
        var moovCount = 0
        var mdatCount = 0
        for (box in boxes) {
            when {
                box.typeIs("moov") -> moovCount++
                box.typeIs("mdat") -> mdatCount++
                box.typeIs("moof") || box.typeIs("mfra") || box.typeIs("sidx") ->
                    throw IOException("Fragmented MP4 is not supported")
                box.typeIs("meta") ->
                    throw IOException("MP4 with a top-level meta box is not supported")
            }
        }
        if (moovCount != 1) throw IOException("MP4 must contain exactly one moov box (found $moovCount)")
        if (mdatCount == 0) throw IOException("MP4 contains no mdat box")
        return boxes
    }

    private fun loadMoov(raf: RandomAccessFile, boxes: List<TopBox>): Pair<TopBox, ByteArray> {
        val moov = boxes.first { it.typeIs("moov") }
        if (moov.size > MAX_MOOV_BYTES) {
            throw IOException("MP4 moov box is too large (${moov.size} bytes)")
        }
        val bytes = readAt(raf, moov.offset, moov.size.toInt())
        // Children must tile the moov payload exactly.
        parseMemBoxes(bytes, moov.headerSize, bytes.size, "moov")
        return moov to bytes
    }

    /** Strictly parses boxes tiling `bytes[start, end)`. */
    private fun parseMemBoxes(bytes: ByteArray, start: Int, end: Int, what: String): List<MemBox> {
        val boxes = ArrayList<MemBox>()
        var pos = start
        while (pos < end) {
            if (end - pos < 8) throw IOException("Truncated box inside $what")
            val size32 = u32be(bytes, pos)
            val type = bytes.copyOfRange(pos + 4, pos + 8)
            val headerSize: Int
            val size: Long
            when {
                size32 == 1L -> {
                    if (end - pos < 16) throw IOException("Truncated largesize box inside $what")
                    size = u64be(bytes, pos + 8)
                    headerSize = 16
                    if (size < 16) throw IOException("Invalid largesize inside $what")
                }
                size32 == 0L -> throw IOException("Size-0 box inside $what is not allowed")
                else -> {
                    size = size32
                    headerSize = 8
                    if (size < 8) throw IOException("Invalid box size inside $what")
                }
            }
            if (size > (end - pos).toLong()) {
                throw IOException("Box inside $what extends past its parent")
            }
            if (type.contentEquals(ascii("uuid")) && size < headerSize + 16) {
                throw IOException("Truncated uuid box inside $what")
            }
            boxes += MemBox(type, pos, size.toInt(), headerSize)
            pos += size.toInt()
        }
        return boxes
    }

    private fun writeMp4(raf: RandomAccessFile, output: File, edit: TagEdit) {
        val boxes = parseTopBoxes(raf)
        val (moov, moovBytes) = loadMoov(raf, boxes)
        if (isNoOp(edit)) {
            copyWholeFile(raf, output)
            return
        }
        val moovChildren = parseMemBoxes(moovBytes, moov.headerSize, moovBytes.size, "moov")
        if (moovChildren.none { it.typeIs("trak") }) {
            throw IOException("MP4 moov contains no trak box")
        }
        if (moovChildren.any { it.typeIs("mvex") }) {
            throw IOException("Fragmented MP4 is not supported")
        }
        val udtaBoxes = moovChildren.filter { it.typeIs("udta") }
        if (udtaBoxes.size > 1) throw IOException("MP4 moov contains multiple udta boxes")

        val newUdta: ByteArray = if (udtaBoxes.isEmpty()) {
            makeBox(ascii("udta"), makeMetaBox(null, null, edit))
        } else {
            buildUdta(moovBytes, udtaBoxes[0], edit)
        }

        // Rebuild moov children, keeping every non-udta child byte-for-byte.
        val childBytes = ArrayList<ByteArray>()
        var udtaPlaced = false
        for (child in moovChildren) {
            if (child.typeIs("udta")) {
                childBytes += newUdta
                udtaPlaced = true
            } else {
                childBytes += moovBytes.copyOfRange(child.start, child.end)
            }
        }
        if (!udtaPlaced) childBytes += newUdta

        val payloadSize = childBytes.sumOf { it.size.toLong() }
        val newHeaderSize = if (payloadSize + 8 > 0xFFFFFFFFL) 16 else 8
        val newMoovSize = payloadSize + newHeaderSize
        val delta = newMoovSize - moov.size

        // Shift chunk offsets that pointed past the old moov. Everything
        // after moov moves by delta; everything before it stays put.
        for ((index, child) in moovChildren.withIndex()) {
            // Only container children (trak etc.) can hold stco/co64 below
            // them; leaf boxes such as mvhd have non-box payloads. The udta
            // we rebuilt holds no chunk offsets either.
            val typeStr = String(child.type, Charsets.ISO_8859_1)
            if (typeStr !in MP4_CONTAINERS) continue
            adjustChunkOffsets(
                childBytes[index], child.headerSize, childBytes[index].size,
                depth = 0, delta = delta,
                moovStart = moov.offset, moovEnd = moov.end, fileLen = raf.length(),
            )
        }

        val newMoov = ByteArrayOutputStream()
        writeBoxHeader(newMoov, ascii("moov"), newMoovSize)
        for (child in childBytes) newMoov.write(child)
        val newMoovBytes = newMoov.toByteArray()
        check(newMoovBytes.size.toLong() == newMoovSize) { "moov rebuild size mismatch" }

        BufferedOutputStream(FileOutputStream(output)).use { out ->
            for (box in boxes) {
                if (box.typeIs("moov")) {
                    out.write(newMoovBytes)
                } else {
                    copyRange(raf, box.offset, box.size, out)
                }
            }
        }
    }

    /** Rebuilds an existing udta with the edited meta inside it. */
    private fun buildUdta(moovBytes: ByteArray, udta: MemBox, edit: TagEdit): ByteArray {
        val children = parseMemBoxes(moovBytes, udta.payloadStart, udta.end, "udta")
        val metaBoxes = children.filter { it.typeIs("meta") }
        if (metaBoxes.size > 1) throw IOException("MP4 udta contains multiple meta boxes")
        val out = ByteArrayOutputStream()
        var metaPlaced = false
        for (child in children) {
            if (child.typeIs("meta")) {
                out.write(makeMetaBox(moovBytes, child, edit))
                metaPlaced = true
            } else {
                out.write(moovBytes, child.start, child.size)
            }
        }
        if (!metaPlaced) out.write(makeMetaBox(null, null, edit))
        return makeBox(ascii("udta"), out.toByteArray())
    }

    /**
     * Builds a meta box. When [existing] is null a fresh meta (version/flags
     * + hdlr 'mdir' + ilst) is created; otherwise the existing version/flags
     * and non-ilst children are preserved and ilst is replaced or appended
     * (adding an hdlr first when ilst has to be created and none exists).
     */
    private fun makeMetaBox(container: ByteArray?, existing: MemBox?, edit: TagEdit): ByteArray {
        if (existing == null || container == null) {
            val payload = ByteArrayOutputStream()
            payload.write(ByteArray(4)) // version/flags
            payload.write(makeHdlrBox())
            payload.write(makeIlstBox(emptyList(), edit))
            return makeBox(ascii("meta"), payload.toByteArray())
        }
        if (existing.end - existing.payloadStart < 4) {
            throw IOException("MP4 meta box is missing its version/flags")
        }
        val children = parseMemBoxes(container, existing.payloadStart + 4, existing.end, "meta")
        val ilstBoxes = children.filter { it.typeIs("ilst") }
        if (ilstBoxes.size > 1) throw IOException("MP4 meta contains multiple ilst boxes")
        val hasHdlr = children.any { it.typeIs("hdlr") }

        val payload = ByteArrayOutputStream()
        payload.write(container, existing.payloadStart, 4) // version/flags verbatim
        var ilstPlaced = false
        if (ilstBoxes.isEmpty() && !hasHdlr) payload.write(makeHdlrBox())
        for (child in children) {
            if (child.typeIs("ilst")) {
                val items = parseMemBoxes(container, child.payloadStart, child.end, "ilst")
                    .map { container.copyOfRange(it.start, it.end) to it.type }
                payload.write(makeIlstBox(items, edit))
                ilstPlaced = true
            } else {
                payload.write(container, child.start, child.size)
            }
        }
        if (!ilstPlaced) payload.write(makeIlstBox(emptyList(), edit))
        return makeBox(ascii("meta"), payload.toByteArray())
    }

    private fun makeHdlrBox(): ByteArray {
        val payload = ByteArrayOutputStream()
        payload.write(ByteArray(4)) // version/flags
        payload.write(ByteArray(4)) // pre_defined
        payload.write(ascii("mdir")) // handler_type
        payload.write(ByteArray(12)) // reserved
        payload.write(0) // empty name, NUL terminated
        return makeBox(ascii("hdlr"), payload.toByteArray())
    }

    /**
     * Applies [edit] to ilst [items] (raw box bytes + type). Unknown items
     * and untouched known items are preserved byte-for-byte; an edited field
     * replaces all existing items of its type at the first one's position.
     */
    private fun makeIlstBox(items: List<Pair<ByteArray, ByteArray>>, edit: TagEdit): ByteArray {
        val work = items.map { it.first to it.second }.toMutableList()

        fun apply(type: ByteArray, newItem: ByteArray?, alsoRemove: ByteArray? = null) {
            var insertAt = -1
            val iterator = work.listIterator()
            var index = 0
            while (iterator.hasNext()) {
                val item = iterator.next()
                if (item.second.contentEquals(type) ||
                    (alsoRemove != null && item.second.contentEquals(alsoRemove))
                ) {
                    if (insertAt < 0) insertAt = index
                    iterator.remove()
                } else {
                    index++
                }
            }
            if (newItem != null) {
                val at = if (insertAt < 0) work.size else minOf(insertAt, work.size)
                work.add(at, newItem to type)
            }
        }

        fun textItem(type: ByteArray, value: String): ByteArray =
            makeBox(type, makeDataAtom(1, value.toByteArray(Charsets.UTF_8)))

        edit.title?.let { apply(TYPE_NAM, if (it.isEmpty()) null else textItem(TYPE_NAM, it)) }
        edit.artist?.let { apply(TYPE_ART, if (it.isEmpty()) null else textItem(TYPE_ART, it)) }
        edit.album?.let { apply(TYPE_ALB, if (it.isEmpty()) null else textItem(TYPE_ALB, it)) }
        edit.albumArtist?.let {
            apply(ascii("aART"), if (it.isEmpty()) null else textItem(ascii("aART"), it))
        }
        edit.year?.let { year ->
            apply(
                TYPE_DAY,
                if (year == 0) null else textItem(TYPE_DAY, year.toString().padStart(4, '0')),
            )
        }
        edit.track?.let { track ->
            if (track == 0) {
                apply(ascii("trkn"), null)
            } else {
                val total = existingTrackTotal(work)
                val payload = ByteArray(8)
                putU16be(payload, 2, track)
                putU16be(payload, 4, total)
                apply(ascii("trkn"), makeBox(ascii("trkn"), makeDataAtom(0, payload)))
            }
        }
        edit.genre?.let {
            // Setting (or clearing) genre text also drops the numeric gnre.
            apply(TYPE_GEN, if (it.isEmpty()) null else textItem(TYPE_GEN, it), ascii("gnre"))
        }
        edit.lyrics?.let {
            // Drop this app's word-timed freeform item as well: the playback
            // reader prefers it over ©lyr, so leaving it would keep showing
            // the old lyrics after a fresh embed reported success. Other
            // freeform items are untouched.
            val wordField = "BITCHORD_LYRICS".toByteArray(Charsets.UTF_8)
            work.removeAll { (raw, type) ->
                type.contentEquals(ascii("----")) &&
                    raw.indices.any { at ->
                        at + wordField.size <= raw.size &&
                            wordField.indices.all { raw[at + it] == wordField[it] }
                    }
            }
            apply(TYPE_LYR, if (it.isEmpty()) null else textItem(TYPE_LYR, it))
        }
        edit.coverBytes?.let { cover ->
            if (cover.isEmpty()) {
                apply(ascii("covr"), null)
            } else {
                val typeFlag = mp4CoverTypeFlag(cover, edit.coverMime)
                apply(ascii("covr"), makeBox(ascii("covr"), makeDataAtom(typeFlag, cover)))
            }
        }

        val payload = ByteArrayOutputStream()
        for ((raw, _) in work) payload.write(raw)
        return makeBox(ascii("ilst"), payload.toByteArray())
    }

    /** Total-tracks from an existing trkn item (0 when absent). */
    private fun existingTrackTotal(items: List<Pair<ByteArray, ByteArray>>): Int {
        val trkn = items.firstOrNull { it.second.contentEquals(ascii("trkn")) } ?: return 0
        val raw = trkn.first
        val headerSize = if (u32be(raw, 0) == 1L) 16 else 8
        val children = parseMemBoxes(raw, headerSize, raw.size, "trkn")
        val data = children.firstOrNull { it.typeIs("data") }
            ?: throw IOException("Existing trkn item has no data atom")
        val payloadStart = data.payloadStart
        val payloadLen = data.end - payloadStart
        // data payload: type flags (4) + locale (4) + reserved/track/total/reserved.
        if (payloadLen < 8 + 4) throw IOException("Existing trkn data atom is malformed")
        if (payloadLen < 8 + 6) return 0
        return u16be(raw, payloadStart + 8 + 4)
    }

    private fun makeDataAtom(typeFlag: Int, value: ByteArray): ByteArray {
        val payload = ByteArrayOutputStream()
        val head = ByteArray(8)
        putU32be(head, 0, typeFlag.toLong())
        // locale stays 0
        payload.write(head)
        payload.write(value)
        return makeBox(ascii("data"), payload.toByteArray())
    }

    private fun mp4CoverTypeFlag(cover: ByteArray, coverMime: String?): Int {
        when (sniffImageMime(cover)) {
            "image/jpeg" -> return 13
            "image/png" -> return 14
            null -> Unit
            else -> throw IllegalArgumentException(
                "MP4 cover art must be JPEG or PNG",
            )
        }
        return when (coverMime?.trim()?.lowercase()) {
            "image/jpeg", "image/jpg" -> 13
            "image/png" -> 14
            null, "" -> throw IllegalArgumentException(
                "Cannot determine cover image type (not JPEG/PNG, no MIME type given)",
            )
            else -> throw IllegalArgumentException("MP4 cover art must be JPEG or PNG")
        }
    }

    private val MP4_CONTAINERS = setOf("trak", "mdia", "minf", "stbl", "edts", "dinf", "tref")

    /**
     * Validates every stco/co64 under `bytes[start, end)` and shifts entries
     * that pointed past the old moov by [delta]. Only known container boxes
     * are recursed into, so opaque payloads (cover art, lyrics, sample
     * entries) are never mistaken for boxes.
     */
    private fun adjustChunkOffsets(
        bytes: ByteArray,
        start: Int,
        end: Int,
        depth: Int,
        delta: Long,
        moovStart: Long,
        moovEnd: Long,
        fileLen: Long,
    ) {
        if (depth > 16) throw IOException("MP4 box nesting is too deep")
        for (box in parseMemBoxes(bytes, start, end, "moov")) {
            when {
                box.typeIs("stco") -> adjustStco(bytes, box, delta, moovStart, moovEnd, fileLen)
                box.typeIs("co64") -> adjustCo64(bytes, box, delta, moovStart, moovEnd, fileLen)
                box.typeIs("mvex") || box.typeIs("moof") ->
                    throw IOException("Fragmented MP4 is not supported")
                else -> {
                    val typeStr = String(box.type, Charsets.ISO_8859_1)
                    if (typeStr in MP4_CONTAINERS) {
                        adjustChunkOffsets(
                            bytes, box.payloadStart, box.end,
                            depth + 1, delta, moovStart, moovEnd, fileLen,
                        )
                    }
                }
            }
        }
    }

    private fun shiftedOffset(
        offset: Long,
        delta: Long,
        moovStart: Long,
        moovEnd: Long,
        fileLen: Long,
    ): Long {
        if (offset < 0 || offset >= fileLen) {
            throw IOException("MP4 chunk offset $offset is outside the file")
        }
        if (offset in moovStart until moovEnd) {
            throw IOException("MP4 chunk offset $offset points inside moov")
        }
        return if (offset >= moovEnd) offset + delta else offset
    }

    private fun adjustStco(
        bytes: ByteArray,
        box: MemBox,
        delta: Long,
        moovStart: Long,
        moovEnd: Long,
        fileLen: Long,
    ) {
        val payloadLen = box.end - box.payloadStart
        if (payloadLen < 8) throw IOException("Malformed stco box")
        val count = u32be(bytes, box.payloadStart + 4)
        if (8L + count * 4L != payloadLen.toLong()) {
            throw IOException("stco entry count does not match box size")
        }
        var pos = box.payloadStart + 8
        repeat(count.toInt()) {
            val offset = u32be(bytes, pos)
            val shifted = shiftedOffset(offset, delta, moovStart, moovEnd, fileLen)
            if (shifted < 0 || shifted > 0xFFFFFFFFL) {
                throw IOException("stco chunk offset overflows 32 bits after moov resize")
            }
            putU32be(bytes, pos, shifted)
            pos += 4
        }
    }

    private fun adjustCo64(
        bytes: ByteArray,
        box: MemBox,
        delta: Long,
        moovStart: Long,
        moovEnd: Long,
        fileLen: Long,
    ) {
        val payloadLen = box.end - box.payloadStart
        if (payloadLen < 8) throw IOException("Malformed co64 box")
        val count = u32be(bytes, box.payloadStart + 4)
        if (8L + count * 8L != payloadLen.toLong()) {
            throw IOException("co64 entry count does not match box size")
        }
        var pos = box.payloadStart + 8
        repeat(count.toInt()) {
            val offset = u64be(bytes, pos)
            val shifted = shiftedOffset(offset, delta, moovStart, moovEnd, fileLen)
            if (shifted < 0) throw IOException("co64 chunk offset overflows after moov resize")
            putU64be(bytes, pos, shifted)
            pos += 8
        }
    }

    private fun readMp4(raf: RandomAccessFile): ParsedAudioTags {
        val boxes = parseTopBoxes(raf)
        val (moov, moovBytes) = loadMoov(raf, boxes)
        val ilst = findIlst(moovBytes, moov) ?: return ParsedAudioTags()
        val items = parseMemBoxes(moovBytes, ilst.payloadStart, ilst.end, "ilst")

        fun dataPayload(type: ByteArray): Pair<Int, ByteArray>? {
            val item = items.firstOrNull { it.typeIsBytes(type) } ?: return null
            val children = try {
                parseMemBoxes(moovBytes, item.payloadStart, item.end, "ilst item")
            } catch (e: IOException) {
                return null
            }
            val data = children.firstOrNull { it.typeIs("data") } ?: return null
            if (data.end - data.payloadStart < 8) return null
            val typeFlag = u32be(moovBytes, data.payloadStart).toInt()
            val value = moovBytes.copyOfRange(data.payloadStart + 8, data.end)
            return typeFlag to value
        }

        fun text(type: ByteArray): String? {
            val (typeFlag, value) = dataPayload(type) ?: return null
            val decoded = when (typeFlag) {
                1, 0 -> String(value, Charsets.UTF_8)
                2 -> decodeUtf16(value)
                else -> return null
            }
            return decoded.trimEnd('\u0000').ifEmpty { null }
        }

        var genre = text(TYPE_GEN)
        if (genre == null) {
            val gnre = dataPayload(ascii("gnre"))?.second
            if (gnre != null && gnre.size >= 2) {
                // gnre stores the ID3v1 genre index + 1.
                genre = genreName(u16be(gnre, 0) - 1)
            }
        }
        val trkn = dataPayload(ascii("trkn"))?.second
        val track = if (trkn != null && trkn.size >= 4) {
            u16be(trkn, 2).takeIf { it > 0 }
        } else {
            null
        }
        val cover = dataPayload(ascii("covr"))?.second?.takeIf { it.isNotEmpty() }
        return ParsedAudioTags(
            title = text(TYPE_NAM),
            artist = text(TYPE_ART),
            album = text(TYPE_ALB),
            albumArtist = text(ascii("aART")),
            year = parseYear(text(TYPE_DAY)),
            track = track,
            genre = genre,
            lyrics = text(TYPE_LYR),
            coverBytes = cover,
        )
    }

    /** moov>udta>meta>ilst, with moov>meta>ilst and moov>udta>ilst fallbacks for reading. */
    private fun findIlst(moovBytes: ByteArray, moov: TopBox): MemBox? {
        val children = parseMemBoxes(moovBytes, moov.headerSize, moovBytes.size, "moov")
        fun ilstInMeta(meta: MemBox): MemBox? {
            if (meta.end - meta.payloadStart < 4) return null
            return parseMemBoxes(moovBytes, meta.payloadStart + 4, meta.end, "meta")
                .firstOrNull { it.typeIs("ilst") }
        }
        val udta = children.firstOrNull { it.typeIs("udta") }
        if (udta != null) {
            val udtaChildren = parseMemBoxes(moovBytes, udta.payloadStart, udta.end, "udta")
            udtaChildren.firstOrNull { it.typeIs("meta") }?.let { meta ->
                ilstInMeta(meta)?.let { return it }
            }
            udtaChildren.firstOrNull { it.typeIs("ilst") }?.let { return it }
        }
        children.firstOrNull { it.typeIs("meta") }?.let { meta ->
            ilstInMeta(meta)?.let { return it }
        }
        return null
    }

    // ================================================================= WAV

    private class WavChunk(
        val id: String,
        val offset: Long, // header start
        val size: Long, // payload size
        val padMissing: Boolean,
    ) {
        val payloadOffset: Long get() = offset + 8
        val totalSize: Long get() = 8 + size + (size % 2)
        val rawSize: Long get() = 8 + size + if (padMissing) 0 else size % 2
        val isId3: Boolean get() = id.equals("id3 ", ignoreCase = true)
    }

    private class WavLayout(
        val chunks: List<WavChunk>,
        val riffEnd: Long,
        val fileLen: Long,
    )

    private fun parseWav(raf: RandomAccessFile, requireAudio: Boolean): WavLayout {
        val fileLen = raf.length()
        val head = readAt(raf, 0, 12)
        val riffSize = u32le(head, 4)
        if (riffSize == 0xFFFFFFFFL) {
            throw IOException("WAV with placeholder RIFF size is not supported")
        }
        val riffEnd = 8 + riffSize
        if (riffEnd < 12 || riffEnd > fileLen) {
            throw IOException("WAV RIFF size does not match file length")
        }
        val chunks = ArrayList<WavChunk>()
        var pos = 12L
        while (pos < riffEnd) {
            if (riffEnd - pos < 8) throw IOException("Truncated WAV chunk header at $pos")
            val chunkHead = readAt(raf, pos, 8)
            val id = String(chunkHead, 0, 4, Charsets.ISO_8859_1)
            val size = u32le(chunkHead, 4)
            if (size == 0xFFFFFFFFL) {
                throw IOException("WAV chunk '$id' has a placeholder size; not supported")
            }
            val payloadEnd = pos + 8 + size
            if (payloadEnd > riffEnd) {
                throw IOException("WAV chunk '$id' extends past the RIFF chunk")
            }
            var padMissing = false
            if (size % 2L == 1L && payloadEnd == riffEnd) {
                padMissing = true // tolerate a missing pad on the final chunk
            } else if (payloadEnd + (size % 2L) > riffEnd) {
                throw IOException("WAV chunk '$id' is missing its pad byte")
            }
            chunks += WavChunk(id, pos, size, padMissing)
            pos = payloadEnd + if (padMissing) 0 else size % 2L
        }
        if (requireAudio) {
            val fmt = chunks.filter { it.id == "fmt " }
            val data = chunks.filter { it.id == "data" }
            if (fmt.size != 1) throw IOException("WAV must contain exactly one fmt chunk (found ${fmt.size})")
            if (fmt[0].size < 16) throw IOException("WAV fmt chunk is too small")
            if (data.size != 1) throw IOException("WAV must contain exactly one data chunk (found ${data.size})")
            if (data[0].size == 0L) throw IOException("WAV data chunk is empty")
            if (chunks.count { it.isId3 } > 1) throw IOException("WAV contains multiple id3 chunks")
            if (listInfoChunks(raf, chunks).size > 1) {
                throw IOException("WAV contains multiple LIST INFO chunks")
            }
        }
        return WavLayout(chunks, riffEnd, fileLen)
    }

    private fun listInfoChunks(raf: RandomAccessFile, chunks: List<WavChunk>): List<WavChunk> =
        chunks.filter { chunk ->
            chunk.id == "LIST" && chunk.size >= 4 &&
                readAt(raf, chunk.payloadOffset, 4).contentEquals(ascii("INFO"))
        }

    private fun loadChunkPayload(raf: RandomAccessFile, chunk: WavChunk, cap: Long, what: String): ByteArray {
        if (chunk.size > cap) throw IOException("WAV $what chunk is too large (${chunk.size} bytes)")
        return readAt(raf, chunk.payloadOffset, chunk.size.toInt())
    }

    private fun writeWav(raf: RandomAccessFile, output: File, edit: TagEdit) {
        val layout = parseWav(raf, requireAudio = true)
        if (isNoOp(edit)) {
            copyWholeFile(raf, output)
            return
        }
        val chunks = layout.chunks
        val id3Chunk = chunks.firstOrNull { it.isId3 }
        val existingFrames = if (id3Chunk == null) {
            emptyList()
        } else {
            parseId3(loadChunkPayload(raf, id3Chunk, MAX_ID3_BYTES, "id3"))
        }
        val newId3 = buildId3(existingFrames, edit)

        val touchesInfo = edit.title != null || edit.artist != null || edit.album != null ||
            edit.year != null || edit.genre != null || edit.track != null
        val infoChunk = listInfoChunks(raf, chunks).firstOrNull()
        val newListPayload: ByteArray? = if (infoChunk != null && touchesInfo) {
            val payload = loadChunkPayload(raf, infoChunk, MAX_LIST_BYTES, "LIST")
            buildListInfo(payload, edit)
        } else {
            null
        }

        // Plan output chunks: (source chunk to copy raw) or (new id + payload).
        class Planned(val source: WavChunk?, val newId: String?, val newPayload: ByteArray?) {
            val totalSize: Long
                get() = if (source != null) {
                    source.totalSize
                } else {
                    8L + newPayload!!.size + (newPayload.size % 2)
                }
        }
        val planned = ArrayList<Planned>()
        var id3Placed = false
        for (chunk in chunks) {
            when {
                chunk.isId3 -> {
                    planned += Planned(null, "id3 ", newId3)
                    id3Placed = true
                }
                chunk === infoChunk && newListPayload != null ->
                    planned += Planned(null, "LIST", newListPayload)
                else -> {
                    if (!id3Placed && chunk.id == "data") {
                        planned += Planned(null, "id3 ", newId3)
                        id3Placed = true
                    }
                    planned += Planned(chunk, null, null)
                }
            }
        }
        check(id3Placed) { "id3 chunk was not placed" }

        val newRiffSize = 4L + planned.sumOf { it.totalSize }
        if (newRiffSize > 0xFFFFFFFFL) {
            throw IOException("Resulting WAV would exceed the 4 GiB RIFF limit")
        }

        BufferedOutputStream(FileOutputStream(output)).use { out ->
            out.write(ascii("RIFF"))
            out.write(u32leBytes(newRiffSize))
            out.write(ascii("WAVE"))
            for (plan in planned) {
                val source = plan.source
                if (source != null) {
                    copyRange(raf, source.offset, source.rawSize, out)
                    if (source.padMissing) out.write(0)
                } else {
                    val payload = plan.newPayload!!
                    out.write(ascii(plan.newId!!))
                    out.write(u32leBytes(payload.size.toLong()))
                    out.write(payload)
                    if (payload.size % 2 == 1) out.write(0)
                }
            }
            // Preserve any trailing bytes after the RIFF chunk verbatim.
            if (layout.fileLen > layout.riffEnd) {
                copyRange(raf, layout.riffEnd, layout.fileLen - layout.riffEnd, out)
            }
        }
    }

    private fun readWav(raf: RandomAccessFile): ParsedAudioTags {
        val layout = parseWav(raf, requireAudio = true)
        val chunks = layout.chunks

        var id3Tags: ParsedAudioTags? = null
        val id3Chunk = chunks.firstOrNull { it.isId3 }
        if (id3Chunk != null) {
            id3Tags = try {
                val frames = parseId3(loadChunkPayload(raf, id3Chunk, MAX_ID3_BYTES, "id3"))
                tagsFromId3Frames(frames)
            } catch (e: Exception) {
                null // fall through to LIST INFO salvage
            }
        }
        var info: Map<String, String> = emptyMap()
        val infoChunk = listInfoChunks(raf, chunks).firstOrNull()
        if (infoChunk != null) {
            info = try {
                val payload = loadChunkPayload(raf, infoChunk, MAX_LIST_BYTES, "LIST")
                parseListInfo(payload).associate { sub ->
                    sub.id to decodeInfoValue(sub.payload)
                }
            } catch (e: Exception) {
                emptyMap()
            }
        }
        fun infoText(id: String): String? = info[id]?.ifEmpty { null }
        val base = id3Tags ?: ParsedAudioTags()
        return ParsedAudioTags(
            title = base.title ?: infoText("INAM"),
            artist = base.artist ?: infoText("IART"),
            album = base.album ?: infoText("IPRD"),
            albumArtist = base.albumArtist,
            year = base.year ?: parseYear(infoText("ICRD")),
            track = base.track,
            genre = base.genre ?: infoText("IGNR"),
            lyrics = base.lyrics,
            coverBytes = base.coverBytes,
        )
    }

    // ---------------------------------------------------------- LIST INFO

    private class InfoSub(val id: String, val payload: ByteArray, val raw: ByteArray)

    /** Strictly parses a LIST INFO payload (starting with "INFO"). */
    private fun parseListInfo(payload: ByteArray): List<InfoSub> {
        if (payload.size < 4 || !payload.matchesAscii(0, "INFO")) {
            throw IOException("LIST chunk is not INFO")
        }
        val subs = ArrayList<InfoSub>()
        var pos = 4
        while (pos < payload.size) {
            if (payload.size - pos < 8) throw IOException("Truncated LIST INFO subchunk")
            val id = String(payload, pos, 4, Charsets.ISO_8859_1)
            val size = u32le(payload, pos + 4)
            val payloadEnd = pos + 8L + size
            if (payloadEnd > payload.size) {
                throw IOException("LIST INFO subchunk '$id' extends past the LIST chunk")
            }
            val end = payloadEnd.toInt()
            val pad = (size % 2L).toInt()
            if (end + pad > payload.size && end != payload.size) {
                throw IOException("LIST INFO subchunk '$id' is missing its pad byte")
            }
            subs += InfoSub(
                id = id,
                payload = payload.copyOfRange(pos + 8, end),
                raw = payload.copyOfRange(pos, end),
            )
            pos = end + if (end == payload.size) 0 else pad
        }
        return subs
    }

    private fun buildListInfo(existingPayload: ByteArray, edit: TagEdit): ByteArray {
        val work = parseListInfo(existingPayload).toMutableList()
        fun apply(id: String, value: String?) {
            // value == null here means "clear" (callers only invoke for edited fields)
            var insertAt = -1
            val iterator = work.listIterator()
            var index = 0
            while (iterator.hasNext()) {
                if (iterator.next().id == id) {
                    if (insertAt < 0) insertAt = index
                    iterator.remove()
                } else {
                    index++
                }
            }
            if (value != null) {
                val payload = value.toByteArray(Charsets.UTF_8) + byteArrayOf(0)
                val raw = ByteArrayOutputStream()
                raw.write(ascii(id))
                raw.write(u32leBytes(payload.size.toLong()))
                raw.write(payload)
                val sub = InfoSub(id, payload, raw.toByteArray())
                work.add(if (insertAt < 0) work.size else minOf(insertAt, work.size), sub)
            }
        }
        edit.title?.let { apply("INAM", it.ifEmpty { null }) }
        edit.artist?.let { apply("IART", it.ifEmpty { null }) }
        edit.album?.let { apply("IPRD", it.ifEmpty { null }) }
        edit.year?.let { apply("ICRD", if (it == 0) null else it.toString().padStart(4, '0')) }
        edit.genre?.let { apply("IGNR", it.ifEmpty { null }) }
        edit.track?.let { track ->
            // Some writers also store the track in LIST INFO (ffmpeg uses
            // IPRT, others ITRK). Update those subchunks when present so
            // they cannot go stale, but do not invent them where the file
            // never had one.
            for (id in listOf("IPRT", "ITRK")) {
                val existing = work.firstOrNull { it.id == id } ?: continue
                if (track == 0) {
                    apply(id, null)
                } else {
                    val total = decodeInfoValue(existing.payload)
                        .substringAfter('/', "").trim().toIntOrNull()?.takeIf { it > 0 }
                    apply(id, if (total != null) "$track/$total" else track.toString())
                }
            }
        }

        val out = ByteArrayOutputStream()
        out.write(ascii("INFO"))
        for (sub in work) {
            out.write(sub.raw)
            if (sub.payload.size % 2 == 1) out.write(0)
        }
        return out.toByteArray()
    }

    private fun decodeInfoValue(payload: ByteArray): String {
        var end = payload.size
        while (end > 0 && payload[end - 1] == 0.toByte()) end--
        return String(payload, 0, end, Charsets.UTF_8).trim()
    }

    // --------------------------------------------------------------- ID3v2

    private class Id3Frame(val id: String, val payload: ByteArray, val flags: Int)

    /**
     * Parses an ID3v2.2/2.3/2.4 tag into frames normalized for re-emission
     * as v2.4 (2.2 ids mapped, TYER -> TDRC, PIC -> APIC, 2.3 flags
     * converted). Anything that cannot be preserved faithfully throws.
     * An empty or all-zero chunk payload means "no tag".
     */
    private fun parseId3(bytes: ByteArray): List<Id3Frame> {
        if (bytes.isEmpty() || bytes.all { it == 0.toByte() }) return emptyList()
        if (bytes.size < 10 || !bytes.matchesAscii(0, "ID3")) {
            throw IOException("Existing id3 chunk does not contain an ID3v2 tag")
        }
        val major = bytes[3].toInt() and 0xFF
        val flags = bytes[5].toInt() and 0xFF
        if (major !in 2..4) throw IOException("Unsupported ID3v2 version: 2.$major")
        if (flags != 0) {
            throw IOException("ID3v2 tag with header flags 0x${flags.toString(16)} is not supported")
        }
        val tagSize = synchsafe(bytes, 6)
            ?: throw IOException("ID3v2 tag size is not synchsafe")
        val tagEnd = 10L + tagSize
        if (tagEnd > bytes.size) throw IOException("ID3v2 tag extends past its chunk")
        for (i in tagEnd.toInt() until bytes.size) {
            if (bytes[i] != 0.toByte()) {
                throw IOException("Unexpected non-zero data after ID3v2 tag in id3 chunk")
            }
        }
        val frames = ArrayList<Id3Frame>()
        var pos = 10
        val end = tagEnd.toInt()
        while (pos < end) {
            if (bytes[pos] == 0.toByte()) {
                // Padding: the rest must be zero too.
                for (i in pos until end) {
                    if (bytes[i] != 0.toByte()) throw IOException("Corrupt ID3v2 padding")
                }
                break
            }
            if (major == 2) {
                if (end - pos < 6) throw IOException("Truncated ID3v2.2 frame header")
                val rawId = String(bytes, pos, 3, Charsets.ISO_8859_1)
                if (!rawId.all { it in 'A'..'Z' || it in '0'..'9' }) {
                    throw IOException("Invalid ID3v2.2 frame id: $rawId")
                }
                val size = ((bytes[pos + 3].toInt() and 0xFF) shl 16) or
                    ((bytes[pos + 4].toInt() and 0xFF) shl 8) or
                    (bytes[pos + 5].toInt() and 0xFF)
                if (size > end - pos - 6) throw IOException("ID3v2.2 frame $rawId extends past the tag")
                val payload = bytes.copyOfRange(pos + 6, pos + 6 + size)
                val mapped = ID3V22_MAP[rawId]
                    ?: throw IOException("ID3v2.2 frame $rawId cannot be preserved in ID3v2.4")
                val finalPayload = if (rawId == "PIC") convertPicToApic(payload) else payload
                frames += Id3Frame(mapped, finalPayload, 0)
                pos += 6 + size
            } else {
                if (end - pos < 10) throw IOException("Truncated ID3v2 frame header")
                val id = String(bytes, pos, 4, Charsets.ISO_8859_1)
                if (!id.all { it in 'A'..'Z' || it in '0'..'9' }) {
                    throw IOException("Invalid ID3v2 frame id: $id")
                }
                val size: Long = if (major == 4) {
                    synchsafe(bytes, pos + 4)?.toLong()
                        ?: throw IOException("ID3v2.4 frame $id size is not synchsafe")
                } else {
                    u32be(bytes, pos + 4)
                }
                if (size > (end - pos - 10).toLong()) {
                    throw IOException("ID3v2 frame $id extends past the tag")
                }
                val frameFlags = ((bytes[pos + 8].toInt() and 0xFF) shl 8) or
                    (bytes[pos + 9].toInt() and 0xFF)
                val payload = bytes.copyOfRange(pos + 10, pos + 10 + size.toInt())
                val normalizedFlags: Int
                var normalizedId = id
                if (major == 3) {
                    val second = frameFlags and 0xFF
                    if (second and 0xE0 != 0) {
                        throw IOException(
                            "ID3v2.3 frame $id uses compression/encryption/grouping; not supported",
                        )
                    }
                    if (second and 0x1F != 0) {
                        throw IOException("ID3v2.3 frame $id has unknown flags")
                    }
                    // Status flags shift by one bit between 2.3 and 2.4.
                    normalizedFlags = ((frameFlags shr 8) and 0xE0) shl 7
                    if (id == "TYER") normalizedId = "TDRC"
                } else {
                    // v2.4 frames are preserved verbatim, flags included.
                    normalizedFlags = frameFlags
                }
                frames += Id3Frame(normalizedId, payload, normalizedFlags)
                pos += 10 + size.toInt()
            }
        }
        return frames
    }

    private val ID3V22_MAP = mapOf(
        "TT2" to "TIT2", "TP1" to "TPE1", "TAL" to "TALB", "TP2" to "TPE2",
        "TYE" to "TDRC", "TRK" to "TRCK", "TCO" to "TCON", "ULT" to "USLT",
        "PIC" to "APIC", "COM" to "COMM", "TPA" to "TPOS", "TCM" to "TCOM",
        "TCR" to "TCOP", "TEN" to "TENC", "TFT" to "TFLT", "TKE" to "TKEY",
        "TLA" to "TLAN", "TLE" to "TLEN", "TMT" to "TMED", "TOA" to "TOPE",
        "TOF" to "TOFN", "TOL" to "TOLY", "TOT" to "TOAL", "TXX" to "TXXX",
        "UFI" to "UFID", "WXX" to "WXXX", "MCI" to "MCDI",
        "ETC" to "ETCO", "MLL" to "MLLT", "STC" to "SYTC", "SLT" to "SYLT",
        "GEO" to "GEOB", "CNT" to "PCNT", "POP" to "POPM",
        "WAF" to "WOAF", "WAR" to "WOAR", "WAS" to "WOAS", "WCM" to "WCOM",
        "WCP" to "WCOP", "WPB" to "WPUB", "CRA" to "AENC",
        "BUF" to "RBUF", "REV" to "RVRB", "TIM" to "TIME",
        "TOR" to "TDOR", "TDA" to "TDAT", "TRD" to "TRDA", "TSI" to "TSIZ",
        "TBP" to "TBPM", "TCP" to "TCMP", "TDY" to "TDLY", "TSS" to "TSSE",
        "TXT" to "TEXT", "TP3" to "TPE3", "TP4" to "TPE4",
    )

    /** Converts an ID3v2.2 PIC payload to an APIC payload. */
    private fun convertPicToApic(payload: ByteArray): ByteArray {
        if (payload.size < 5) throw IOException("Malformed ID3v2.2 PIC frame")
        val encoding = payload[0].toInt() and 0xFF
        val format = String(payload, 1, 3, Charsets.ISO_8859_1)
        val mime = when (format.uppercase()) {
            "JPG" -> "image/jpeg"
            "PNG" -> "image/png"
            "GIF" -> "image/gif"
            "BMP" -> "image/bmp"
            "-->" -> "-->"
            else -> throw IOException("ID3v2.2 PIC format $format cannot be preserved")
        }
        val pictureType = payload[4]
        val descEnd = terminatedStringEnd(payload, 5, encoding)
            ?: throw IOException("Malformed ID3v2.2 PIC description")
        val out = ByteArrayOutputStream()
        out.write(encoding)
        out.write(ascii(mime))
        out.write(0)
        out.write(pictureType.toInt())
        out.write(payload, 5, descEnd - 5) // description including terminator
        out.write(payload, descEnd, payload.size - descEnd)
        return out.toByteArray()
    }

    /** Builds a complete ID3v2.4 tag from preserved [existing] frames + [edit]. */
    private fun buildId3(existing: List<Id3Frame>, edit: TagEdit): ByteArray {
        val work = existing.toMutableList()
        fun apply(ids: Set<String>, newFrame: Id3Frame?) {
            var insertAt = -1
            val iterator = work.listIterator()
            var index = 0
            while (iterator.hasNext()) {
                if (iterator.next().id in ids) {
                    if (insertAt < 0) insertAt = index
                    iterator.remove()
                } else {
                    index++
                }
            }
            if (newFrame != null) {
                work.add(if (insertAt < 0) work.size else minOf(insertAt, work.size), newFrame)
            }
        }
        fun textFrame(id: String, value: String): Id3Frame =
            Id3Frame(id, byteArrayOf(3) + value.toByteArray(Charsets.UTF_8), 0)

        edit.title?.let { apply(setOf("TIT2"), if (it.isEmpty()) null else textFrame("TIT2", it)) }
        edit.artist?.let { apply(setOf("TPE1"), if (it.isEmpty()) null else textFrame("TPE1", it)) }
        edit.album?.let { apply(setOf("TALB"), if (it.isEmpty()) null else textFrame("TALB", it)) }
        edit.albumArtist?.let {
            apply(setOf("TPE2"), if (it.isEmpty()) null else textFrame("TPE2", it))
        }
        edit.year?.let { year ->
            apply(
                setOf("TDRC", "TYER", "TDAT"),
                if (year == 0) null else textFrame("TDRC", year.toString().padStart(4, '0')),
            )
        }
        edit.track?.let { track ->
            if (track == 0) {
                apply(setOf("TRCK"), null)
            } else {
                val total = existingId3TrackTotal(work)
                val text = if (total != null) "$track/$total" else track.toString()
                apply(setOf("TRCK"), textFrame("TRCK", text))
            }
        }
        edit.genre?.let { apply(setOf("TCON"), if (it.isEmpty()) null else textFrame("TCON", it)) }
        edit.lyrics?.let { lyrics ->
            if (lyrics.isEmpty()) {
                apply(setOf("USLT"), null)
            } else {
                val payload = ByteArrayOutputStream()
                payload.write(3) // UTF-8
                payload.write(ascii("eng"))
                payload.write(0) // empty description terminator
                payload.write(lyrics.toByteArray(Charsets.UTF_8))
                apply(setOf("USLT"), Id3Frame("USLT", payload.toByteArray(), 0))
            }
        }
        edit.coverBytes?.let { cover ->
            if (cover.isEmpty()) {
                apply(setOf("APIC"), null)
            } else {
                val mime = sniffImageMime(cover)
                    ?: edit.coverMime?.trim()?.takeIf { it.isNotEmpty() }
                    ?: throw IllegalArgumentException(
                        "Cannot determine cover image type (unknown format, no MIME type given)",
                    )
                val payload = ByteArrayOutputStream()
                payload.write(3) // UTF-8
                payload.write(ascii(mime))
                payload.write(0)
                payload.write(3) // front cover
                payload.write(0) // empty description terminator
                payload.write(cover)
                apply(setOf("APIC"), Id3Frame("APIC", payload.toByteArray(), 0))
            }
        }

        val body = ByteArrayOutputStream()
        for (frame in work) {
            if (frame.payload.size >= 0x10000000) {
                throw IOException("ID3v2 frame ${frame.id} is too large")
            }
            body.write(ascii(frame.id))
            body.write(synchsafeBytes(frame.payload.size))
            body.write((frame.flags shr 8) and 0xFF)
            body.write(frame.flags and 0xFF)
            body.write(frame.payload)
        }
        val bodyBytes = body.toByteArray()
        if (bodyBytes.size >= 0x10000000) throw IOException("ID3v2 tag is too large")
        val out = ByteArrayOutputStream()
        out.write(ascii("ID3"))
        out.write(4) // version 2.4
        out.write(0)
        out.write(0) // flags
        out.write(synchsafeBytes(bodyBytes.size))
        out.write(bodyBytes)
        return out.toByteArray()
    }

    private fun existingId3TrackTotal(frames: List<Id3Frame>): Int? {
        val trck = frames.firstOrNull { it.id == "TRCK" } ?: return null
        val text = decodeId3Text(trck.payload) ?: return null
        val total = text.substringAfter('/', "").trim().toIntOrNull() ?: return null
        return total.takeIf { it > 0 }
    }

    private fun tagsFromId3Frames(frames: List<Id3Frame>): ParsedAudioTags {
        fun text(id: String): String? {
            val frame = frames.firstOrNull { it.id == id } ?: return null
            val decoded = decodeId3Text(frame.payload) ?: return null
            val joined = decoded.split('\u0000').map { it.trim() }
                .filter { it.isNotEmpty() }.joinToString(", ")
            return joined.ifEmpty { null }
        }
        var genre = text("TCON")
        if (genre != null) {
            val numeric = Regex("""^\((\d+)\)$""").matchEntire(genre.trim())
            if (numeric != null) genre = genreName(numeric.groupValues[1].toIntOrNull() ?: -1) ?: genre
        }
        val trackText = text("TRCK")
        val track = trackText?.substringBefore('/')?.trim()?.toIntOrNull()?.takeIf { it > 0 }
        return ParsedAudioTags(
            title = text("TIT2"),
            artist = text("TPE1"),
            album = text("TALB"),
            albumArtist = text("TPE2"),
            year = parseYear(text("TDRC") ?: text("TYER")),
            track = track,
            genre = genre,
            lyrics = lyricsFromFrames(frames),
            coverBytes = coverFromFrames(frames),
        )
    }

    private fun lyricsFromFrames(frames: List<Id3Frame>): String? {
        val candidates = frames.filter { it.id == "USLT" }
        if (candidates.isEmpty()) return null
        val ordered = candidates.sortedByDescending { frame ->
            val p = frame.payload
            p.size >= 4 && String(p, 1, 3, Charsets.ISO_8859_1) == "eng"
        }
        for (frame in ordered) {
            val p = frame.payload
            if (p.size < 4) continue
            val encoding = p[0].toInt() and 0xFF
            val descEnd = terminatedStringEnd(p, 4, encoding) ?: continue
            val text = decodeEncoded(p, descEnd, p.size - descEnd, encoding) ?: continue
            val trimmed = text.trimEnd('\u0000')
            if (trimmed.isNotEmpty()) return trimmed
        }
        return null
    }

    private fun coverFromFrames(frames: List<Id3Frame>): ByteArray? {
        val candidates = frames.filter { it.id == "APIC" }
        if (candidates.isEmpty()) return null
        var fallback: ByteArray? = null
        for (frame in candidates) {
            val p = frame.payload
            if (p.size < 4) continue
            val encoding = p[0].toInt() and 0xFF
            val mimeEnd = indexOfZero(p, 1)
            if (mimeEnd < 0 || mimeEnd + 1 >= p.size) continue
            val pictureType = p[mimeEnd + 1].toInt() and 0xFF
            val descEnd = terminatedStringEnd(p, mimeEnd + 2, encoding) ?: continue
            if (descEnd >= p.size) continue
            val image = p.copyOfRange(descEnd, p.size)
            if (pictureType == 3) return image
            if (fallback == null) fallback = image
        }
        return fallback
    }

    // ------------------------------------------------------------ text utils

    private fun decodeId3Text(payload: ByteArray): String? {
        if (payload.isEmpty()) return null
        val encoding = payload[0].toInt() and 0xFF
        return decodeEncoded(payload, 1, payload.size - 1, encoding)
    }

    private fun decodeEncoded(bytes: ByteArray, offset: Int, length: Int, encoding: Int): String? {
        if (offset < 0 || length < 0 || offset + length > bytes.size) return null
        return when (encoding) {
            0 -> String(bytes, offset, length, Charsets.ISO_8859_1)
            1 -> decodeUtf16(bytes.copyOfRange(offset, offset + length))
            2 -> String(bytes, offset, length, Charsets.UTF_16BE)
            3 -> String(bytes, offset, length, Charsets.UTF_8)
            else -> null
        }
    }

    private fun decodeUtf16(bytes: ByteArray): String {
        if (bytes.size >= 2) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 0xFE && b1 == 0xFF) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            if (b0 == 0xFF && b1 == 0xFE) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        }
        return String(bytes, Charsets.UTF_16BE)
    }

    /** Index just past the terminator of the encoded string at [start], or null. */
    private fun terminatedStringEnd(bytes: ByteArray, start: Int, encoding: Int): Int? {
        if (start < 0 || start > bytes.size) return null
        return when (encoding) {
            0, 3 -> {
                val idx = indexOfZero(bytes, start)
                if (idx < 0) null else idx + 1
            }
            1, 2 -> {
                var i = start
                while (i + 1 < bytes.size) {
                    if (bytes[i] == 0.toByte() && bytes[i + 1] == 0.toByte()) return i + 2
                    i += 2
                }
                null
            }
            else -> null
        }
    }

    private fun indexOfZero(bytes: ByteArray, start: Int): Int {
        for (i in start until bytes.size) if (bytes[i] == 0.toByte()) return i
        return -1
    }

    private fun parseYear(raw: String?): Int? {
        if (raw == null) return null
        val match = Regex("""^\s*(\d{4})""").find(raw) ?: return null
        return match.groupValues[1].toIntOrNull()?.takeIf { it > 0 }
    }

    private fun sniffImageMime(bytes: ByteArray): String? {
        fun startsWith(vararg prefix: Int): Boolean {
            if (bytes.size < prefix.size) return false
            for (i in prefix.indices) {
                if ((bytes[i].toInt() and 0xFF) != prefix[i]) return false
            }
            return true
        }
        return when {
            startsWith(0xFF, 0xD8, 0xFF) -> "image/jpeg"
            startsWith(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> "image/png"
            startsWith(0x47, 0x49, 0x46, 0x38) -> "image/gif"
            bytes.size >= 12 && bytes.matchesAscii(0, "RIFF") && bytes.matchesAscii(8, "WEBP") ->
                "image/webp"
            startsWith(0x42, 0x4D) -> "image/bmp"
            else -> null
        }
    }

    private val GENRE_NAMES: List<String> = (
        "Blues|Classic Rock|Country|Dance|Disco|Funk|Grunge|Hip-Hop|Jazz|Metal|New Age|Oldies|" +
            "Other|Pop|R&B|Rap|Reggae|Rock|Techno|Industrial|Alternative|Ska|Death Metal|Pranks|" +
            "Soundtrack|Euro-Techno|Ambient|Trip-Hop|Vocal|Jazz+Funk|Fusion|Trance|Classical|" +
            "Instrumental|Acid|House|Game|Sound Clip|Gospel|Noise|AlternRock|Bass|Soul|Punk|Space|" +
            "Meditative|Instrumental Pop|Instrumental Rock|Ethnic|Gothic|Darkwave|Techno-Industrial|" +
            "Electronic|Pop-Folk|Eurodance|Dream|Southern Rock|Comedy|Cult|Gangsta|Top 40|" +
            "Christian Rap|Pop/Funk|Jungle|Native American|Cabaret|New Wave|Psychadelic|Rave|" +
            "Showtunes|Trailer|Lo-Fi|Tribal|Acid Punk|Acid Jazz|Polka|Retro|Musical|Rock & Roll|" +
            "Hard Rock|Folk|Folk-Rock|National Folk|Swing|Fast Fusion|Bebob|Latin|Revival|Celtic|" +
            "Bluegrass|Avantgarde|Gothic Rock|Progressive Rock|Psychedelic Rock|Symphonic Rock|" +
            "Slow Rock|Big Band|Chorus|Easy Listening|Acoustic|Humour|Speech|Chanson|Opera|" +
            "Chamber Music|Sonata|Symphony|Booty Bass|Primus|Porn Groove|Satire|Slow Jam|Club|" +
            "Tango|Samba|Folklore|Ballad|Power Ballad|Rhythmic Soul|Freestyle|Duet|Punk Rock|" +
            "Drum Solo|A capella|Euro-House|Dance Hall|Goa|Drum & Bass|Club-House|Hardcore|Terror|" +
            "Indie|BritPop|Negerpunk|Polsk Punk|Beat|Christian Gangsta Rap|Heavy Metal|Black Metal|" +
            "Crossover|Contemporary Christian|Christian Rock|Merengue|Salsa|Thrash Metal|Anime|" +
            "JPop|Synthpop"
        ).split('|')

    private fun genreName(id3v1Index: Int): String? = GENRE_NAMES.getOrNull(id3v1Index)

    // ------------------------------------------------------------ byte utils

    private fun ascii(s: String): ByteArray = s.toByteArray(Charsets.US_ASCII)

    private fun ByteArray.matchesAscii(offset: Int, s: String): Boolean {
        if (offset < 0 || offset + s.length > size) return false
        for (i in s.indices) if (this[offset + i] != s[i].code.toByte()) return false
        return true
    }

    private fun u16be(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)

    private fun u32be(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xFF) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
            (bytes[offset + 3].toLong() and 0xFF)

    private fun u64be(bytes: ByteArray, offset: Int): Long {
        var value = 0L
        for (i in 0 until 8) value = (value shl 8) or (bytes[offset + i].toLong() and 0xFF)
        return value
    }

    private fun u32le(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFF) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFF) shl 24)

    private fun putU16be(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value shr 8).toByte()
        bytes[offset + 1] = value.toByte()
    }

    private fun putU32be(bytes: ByteArray, offset: Int, value: Long) {
        bytes[offset] = (value shr 24).toByte()
        bytes[offset + 1] = (value shr 16).toByte()
        bytes[offset + 2] = (value shr 8).toByte()
        bytes[offset + 3] = value.toByte()
    }

    private fun putU64be(bytes: ByteArray, offset: Int, value: Long) {
        for (i in 0 until 8) bytes[offset + i] = (value shr (56 - 8 * i)).toByte()
    }

    private fun u32leBytes(value: Long): ByteArray = byteArrayOf(
        value.toByte(),
        (value shr 8).toByte(),
        (value shr 16).toByte(),
        (value shr 24).toByte(),
    )

    private fun synchsafe(bytes: ByteArray, offset: Int): Int? {
        var value = 0
        for (i in 0 until 4) {
            val b = bytes[offset + i].toInt() and 0xFF
            if (b and 0x80 != 0) return null
            value = (value shl 7) or b
        }
        return value
    }

    private fun synchsafeBytes(value: Int): ByteArray = byteArrayOf(
        ((value shr 21) and 0x7F).toByte(),
        ((value shr 14) and 0x7F).toByte(),
        ((value shr 7) and 0x7F).toByte(),
        (value and 0x7F).toByte(),
    )

    private fun writeBoxHeader(out: ByteArrayOutputStream, type: ByteArray, totalSize: Long) {
        if (totalSize > 0xFFFFFFFFL) {
            val head = ByteArray(16)
            putU32be(head, 0, 1)
            type.copyInto(head, 4)
            putU64be(head, 8, totalSize)
            out.write(head)
        } else {
            val head = ByteArray(8)
            putU32be(head, 0, totalSize)
            type.copyInto(head, 4)
            out.write(head)
        }
    }

    private fun makeBox(type: ByteArray, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(payload.size + 16)
        writeBoxHeader(out, type, payload.size + 8L + if (payload.size + 8L > 0xFFFFFFFFL) 8 else 0)
        out.write(payload)
        return out.toByteArray()
    }

    // --------------------------------------------------------------- file io

    private fun readAt(raf: RandomAccessFile, offset: Long, length: Int): ByteArray {
        val bytes = ByteArray(length)
        raf.seek(offset)
        raf.readFully(bytes)
        return bytes
    }

    private fun copyRange(raf: RandomAccessFile, offset: Long, length: Long, out: OutputStream) {
        raf.seek(offset)
        val buffer = ByteArray(COPY_BUFFER)
        var remaining = length
        while (remaining > 0) {
            val toRead = minOf(remaining, buffer.size.toLong()).toInt()
            val read = raf.read(buffer, 0, toRead)
            if (read < 0) throw IOException("Unexpected end of input file")
            out.write(buffer, 0, read)
            remaining -= read
        }
    }

    private fun copyWholeFile(raf: RandomAccessFile, output: File) {
        BufferedOutputStream(FileOutputStream(output)).use { out ->
            copyRange(raf, 0, raf.length(), out)
        }
    }
}
