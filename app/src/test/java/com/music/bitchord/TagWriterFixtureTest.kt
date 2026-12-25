package com.music.bitchord

import com.music.bitchord.localmedia.tagging.Mp4WavTagWriter
import com.music.bitchord.localmedia.tagging.TagEdit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Fixture check for the ported tag writers: a generated WAV gets lyrics +
 * cover embedded and read back, with the audio chunk byte-identical.
 */
class TagWriterFixtureTest {

    private fun minimalWav(): ByteArray {
        val sampleRate = 8000
        val samples = ByteArray(sampleRate) // 0.5s of 16-bit mono silence-ish
        for (i in samples.indices step 2) {
            samples[i] = (i % 251).toByte()
            samples[i + 1] = 0
        }
        val out = ByteBuffer.allocate(44 + samples.size).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray())
        out.putInt(36 + samples.size)
        out.put("WAVE".toByteArray())
        out.put("fmt ".toByteArray())
        out.putInt(16)
        out.putShort(1) // PCM
        out.putShort(1) // mono
        out.putInt(sampleRate)
        out.putInt(sampleRate * 2)
        out.putShort(2)
        out.putShort(16)
        out.put("data".toByteArray())
        out.putInt(samples.size)
        out.put(samples)
        return out.array()
    }

    @Test
    fun wavLyricsAndCoverEmbedAndReadBack() {
        val dir = java.nio.file.Files.createTempDirectory("tagwriter").toFile()
        try {
            val input = File(dir, "song.wav").apply { writeBytes(minimalWav()) }
            val output = File(dir, "song-tagged.wav")
            val cover = byteArrayOf(
                0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
                0, 16, 74, 70, 73, 70, 0, 1, 0xFF.toByte(), 0xD9.toByte(),
            )
            Mp4WavTagWriter.writeTags(
                input,
                output,
                TagEdit(
                    title = "Fixture Song",
                    lyrics = "[00:01.00]hello fixture",
                    coverBytes = cover,
                    coverMime = "image/jpeg",
                ),
            )
            val tags = Mp4WavTagWriter.readTags(output)
            assertNotNull(tags)
            assertEquals("Fixture Song", tags!!.title)
            assertEquals("[00:01.00]hello fixture", tags.lyrics)
            assertTrue(tags.coverBytes?.contentEquals(cover) == true)
            // Audio payload survives: original data chunk bytes still present.
            val original = input.readBytes()
            val tagged = output.readBytes()
            val payload = original.copyOfRange(44, original.size)
            val charset = Charsets.ISO_8859_1
            assertTrue(String(tagged, charset).contains(String(payload, charset)))
        } finally {
            dir.deleteRecursively()
        }
    }
}
