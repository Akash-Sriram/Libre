package app.libre.helpers

import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class JioSaavnHelperTest {

    @Before
    fun setUp() {
        JioSaavnHelper.clearPermaUrlCacheForTesting()
    }

    @Test
    fun extractShareToken_preservesUnderscoreInside8CharPid() {
        assertEquals("x2z_VPDG", JioSaavnHelper.extractShareToken("x2z_VPDG"))
        assertEquals("x2z_VPDG", JioSaavnHelper.extractShareToken("jsa:x2z_VPDG"))
        assertEquals(
            "https://www.jiosaavn.com/song/track/x2z_VPDG",
            JioSaavnHelper.buildShareUrl("jsa:x2z_VPDG")
        )
    }

    @Test
    fun extractShareToken_extractsWebTokenWhenAppendedToPid() {
        assertEquals(
            "CFoRbiJgc3Q",
            JioSaavnHelper.extractShareToken("jsa_song_x2z_VPDG_CFoRbiJgc3Q")
        )
        assertEquals(
            "https://www.jiosaavn.com/song/track/CFoRbiJgc3Q",
            JioSaavnHelper.buildShareUrl("jsa_song_x2z_VPDG_CFoRbiJgc3Q")
        )
    }

    @Test
    fun buildShareUrl_prefersCachedPermaUrlWhenAvailable() {
        val realUrl = "https://www.jiosaavn.com/song/enjoy-enjaami/CFoRbiJgc3Q"
        JioSaavnHelper.cachePermaUrl("x2z_VPDG", realUrl)
        assertEquals(realUrl, JioSaavnHelper.buildShareUrl("jsa:x2z_VPDG"))
        assertEquals(realUrl, JioSaavnHelper.buildShareUrl("jsa_song_x2z_VPDG_CFoRbiJgc3Q"))
    }
}
