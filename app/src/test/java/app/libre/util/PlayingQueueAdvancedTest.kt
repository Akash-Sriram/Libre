package app.libre.util

import androidx.media3.common.Player
import app.libre.api.obj.StreamItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PlayingQueueAdvancedTest {

    private fun item(url: String, title: String = "Title $url") = StreamItem(
        url = url,
        title = title,
        uploaderName = "Artist",
        duration = 180L
    )

    @Before
    fun setUp() {
        PlayingQueue.clear()
        PlayingQueue.repeatMode = Player.REPEAT_MODE_OFF
    }

    @Test
    fun getItem_resolvesBothPrefixedAndBareVideoIds() {
        val yt = item("/watch?v=abc12345678")
        val jsa = item("jsa_song_999")
        val local = item("/storage/emulated/0/Music/Songs/track.mp3")
        PlayingQueue.add(yt, jsa, local)

        assertEquals(yt, PlayingQueue.getItem("abc12345678"))
        assertEquals(jsa, PlayingQueue.getItem("jsa_song_999"))
        assertEquals(local, PlayingQueue.getItem("/storage/emulated/0/Music/Songs/track.mp3"))
    }

    @Test
    fun clearAfterCurrent_preservesCurrentAndRemovesUpcoming() {
        val s1 = item("/watch?v=id1")
        val s2 = item("/watch?v=id2")
        val s3 = item("/watch?v=id3")
        PlayingQueue.add(s1, s2, s3)
        PlayingQueue.updateCurrent(s2)

        PlayingQueue.clearAfterCurrent()

        assertEquals(2, PlayingQueue.size())
        assertEquals(s1, PlayingQueue.get(0))
        assertEquals(s2, PlayingQueue.get(1))
        assertFalse(PlayingQueue.hasNext())
    }

    @Test
    fun updateQueue_populatesRelatedStreamsWithoutDuplicatingCurrent() {
        val current = item("/watch?v=main1")
        val rel1 = item("/watch?v=rel1")
        val rel2 = item("/watch?v=rel2")

        PlayingQueue.updateQueue(current, playlistId = null, channelId = null, relatedStreams = listOf(current, rel1, rel2))

        assertEquals(current, PlayingQueue.getCurrent())
        assertEquals("rel1", PlayingQueue.getNext())
        assertTrue(PlayingQueue.size() >= 3)
    }

    @Test
    fun repeatModeOne_andEmptyQueueEdgeCasesDoNotThrow() {
        assertNull(PlayingQueue.getNext())
        assertNull(PlayingQueue.getPrev())
        assertEquals(0, PlayingQueue.currentIndex())

        val only = item("/watch?v=solo1")
        PlayingQueue.add(only)
        PlayingQueue.updateCurrent(only)
        PlayingQueue.repeatMode = Player.REPEAT_MODE_ONE

        // Even with repeat one, queue index remains valid and safe
        assertEquals(0, PlayingQueue.currentIndex())
        assertEquals(only, PlayingQueue.getCurrent())
    }

    @Test
    fun toggleShuffle_shufflesUpcomingAndRestoresOriginalOrderNonDestructively() {
        val original = (1..6).map { i ->
            StreamItem(
                url = "/watch?v=id$i",
                title = "Song $i",
                uploaderName = "Artist $i",
                duration = 180L
            )
        }
        PlayingQueue.setStreams(original, original[1])

        assertTrue(PlayingQueue.toggleShuffle())
        assertTrue(PlayingQueue.isShuffled)
        assertEquals(original[1], PlayingQueue.getCurrent())
        assertEquals(original.size, PlayingQueue.size())

        // Toggling shuffle off restores the exact original order while keeping current intact
        assertFalse(PlayingQueue.toggleShuffle())
        assertFalse(PlayingQueue.isShuffled)
        assertEquals(original[1], PlayingQueue.getCurrent())
        assertEquals(original.map { it.url }, PlayingQueue.getStreams().map { it.url })
    }
}
