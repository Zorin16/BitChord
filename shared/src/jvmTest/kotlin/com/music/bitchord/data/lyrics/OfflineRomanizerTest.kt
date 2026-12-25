package com.music.bitchord.data.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Offline romanization fallback (fork feature): local romanizers ported
 * from Loda's ArchiveTune fork. Online Google romanization is untouched;
 * these only run when it cannot answer.
 */
class OfflineRomanizerTest {

    @Test
    fun urduLineRomanizesNaturally() {
        val out = OfflineRomanizer.romanizeLine("تم ہی ہو میرے دل کی دھڑکن")
        assertNotNull(out)
        assertTrue(out.contains("tum"), out)
        assertTrue(out.contains("dil"), out)
    }

    @Test
    fun urduMainMeinPositionRule() {
        val start = OfflineRomanizer.romanizeLine("میں تیرا")
        assertNotNull(start)
        assertTrue(start.startsWith("main"), start)
    }

    @Test
    fun hindiSchwaDeletion() {
        val out = OfflineRomanizer.romanizeLine("ज़िंदगी एक सफ़र है सुहाना")
        assertNotNull(out)
        assertTrue(out.contains("zindagi"), out)
        assertTrue(!out.contains("tuma"), out)
    }

    @Test
    fun latinLineUnchangedReturnsNull() {
        assertNull(OfflineRomanizer.romanizeLine("hello world, this is latin"))
    }

    @Test
    fun mixedLineKeepsLatinWords() {
        val out = OfflineRomanizer.romanizeLine("دل mera hai")
        assertNotNull(out)
        assertTrue(out.contains("mera"), out)
        assertTrue(out.contains("dil"), out)
    }

    @Test
    fun koreanHangulRomanizes() {
        val out = OfflineRomanizer.romanizeLine("사랑")
        assertNotNull(out)
        assertTrue(out.all { it.code < 128 }, out)
    }

    @Test
    fun japaneseKanaRomanizes() {
        assertEquals("sakura", OfflineRomanizer.romanizeLine("さくら"))
    }

    @Test
    fun pureChineseReturnsNull() {
        // No local Chinese reading: caller keeps "unavailable" behaviour.
        assertNull(OfflineRomanizer.romanizeLine("我爱你"))
    }
}
