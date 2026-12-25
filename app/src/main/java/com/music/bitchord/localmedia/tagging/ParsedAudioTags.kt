package com.music.bitchord.localmedia.tagging

/** Full tag read-back used to verify an edit landed exactly as written. */
data class ParsedAudioTags(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val year: Int? = null,
    val track: Int? = null,
    val genre: String? = null,
    val lyrics: String? = null,
    val coverBytes: ByteArray? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ParsedAudioTags) return false
        return title == other.title && artist == other.artist && album == other.album &&
            albumArtist == other.albumArtist && year == other.year && track == other.track &&
            genre == other.genre && lyrics == other.lyrics &&
            ((coverBytes == null && other.coverBytes == null) ||
                (coverBytes != null && other.coverBytes != null &&
                    coverBytes.contentEquals(other.coverBytes)))
    }

    override fun hashCode(): Int {
        var result = title?.hashCode() ?: 0
        result = 31 * result + (artist?.hashCode() ?: 0)
        result = 31 * result + (lyrics?.hashCode() ?: 0)
        result = 31 * result + (coverBytes?.contentHashCode() ?: 0)
        return result
    }
}
