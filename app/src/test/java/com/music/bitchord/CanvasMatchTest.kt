package com.music.bitchord

import com.music.bitchord.data.canvas.CanvasArtwork
import com.music.bitchord.data.canvas.CanvasRepository
import com.music.bitchord.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Morphe-style soft canvas matching: primary artist + duration, no album gate. */
class CanvasMatchTest {

    @Test
    fun collaborationMatchesOnPrimaryArtist() {
        val clip = CanvasArtwork(
            url = "https://example.invalid/clip.mp4",
            title = "BbY WOW",
            artist = "KAROL G",
            album = "Some Other Edition",
            durationMs = 180_000,
        )
        assertTrue(
            clip.matches(
                wantTitle = "BbY WOW",
                wantArtist = "KAROL G, Judeline, rusowsky",
                wantAlbum = "Tropicoqueta",
                wantDurationMs = 182_000,
            ),
        )
    }

    @Test
    fun wrongPrimaryArtistRejects() {
        val clip = CanvasArtwork(
            url = "https://example.invalid/clip.mp4",
            title = "Bichota",
            artist = "Someone Else",
        )
        assertFalse(clip.matches("Bichota", "KAROL G", null))
    }

    @Test
    fun durationMismatchRejects() {
        val clip = CanvasArtwork(
            url = "https://example.invalid/clip.mp4",
            title = "We Don't Talk Anymore",
            artist = "Charlie Puth",
            durationMs = 600_000,
        )
        assertFalse(
            clip.matches("We Don't Talk Anymore", "Charlie Puth", null, wantDurationMs = 218_000),
        )
    }

    @Test
    fun titlePackagingContainmentMatches() {
        val clip = CanvasArtwork(
            url = "https://example.invalid/clip.mp4",
            title = "Bichota",
            artist = "KAROL G",
        )
        assertTrue(clip.matches("Bichota (Official Video)", "KAROL G", null))
    }

    @Test
    fun durationTextParses() {
        fun song(duration: String?) = Song(
            videoId = "x", title = "t", artist = "a",
            thumbnailUrl = null, durationText = duration,
        )
        assertEquals(225_000L, CanvasRepository.durationMsOf(song("3:45")))
        assertEquals(3_723_000L, CanvasRepository.durationMsOf(song("1:02:03")))
        assertEquals(0L, CanvasRepository.durationMsOf(song(null)))
        assertEquals(0L, CanvasRepository.durationMsOf(song("")))
    }
}
