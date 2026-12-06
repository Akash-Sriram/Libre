package app.libre.helpers

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.libre.api.obj.StreamItem
import app.libre.util.PlayingQueue
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class QueuePersistenceHelperTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        QueuePersistenceHelper.clearState(context)
        PlayingQueue.clear()
    }

    @After
    fun tearDown() {
        QueuePersistenceHelper.clearState(context)
        PlayingQueue.clear()
    }

    @Test
    fun saveLoadAndClearState_roundTripsQueueAndPositionSafely() {
        val t1 = StreamItem(url = "/storage/emulated/0/Music/Songs/a.mp3", title = "Song A", uploaderName = "Artist A", duration = 180L)
        val t2 = StreamItem(url = "/storage/emulated/0/Music/Songs/b.flac", title = "Song B", uploaderName = "Artist B", duration = 220L)
        PlayingQueue.setStreams(listOf(t1, t2), t2)

        QueuePersistenceHelper.saveState(
            context = context,
            currentVideoId = "/storage/emulated/0/Music/Songs/b.flac",
            positionMs = 47_500L,
            isOffline = true
        )

        val loaded = QueuePersistenceHelper.loadState(context)
        assertNotNull(loaded)
        assertEquals(2, loaded!!.streams.size)
        assertEquals("/storage/emulated/0/Music/Songs/b.flac", loaded.currentVideoId)
        assertEquals(47_500L, loaded.positionMs)
        assertTrue(loaded.isOffline)

        QueuePersistenceHelper.clearState(context)
        assertNull(QueuePersistenceHelper.loadState(context))
    }

    @Test
    fun loadState_withCorruptedFile_returnsNullGracefully() {
        File(context.filesDir, "last_playback_state.json").writeText("{invalid_json")
        assertNull(QueuePersistenceHelper.loadState(context))
    }
}
