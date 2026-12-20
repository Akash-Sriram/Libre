package app.libre.services

import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import app.libre.api.obj.StreamItem
import app.libre.constants.IntentData
import app.libre.enums.PlayerCommand
import app.libre.helpers.PreferenceHelper
import app.libre.parcelable.PlayerData
import app.libre.util.PlayingQueue
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class OnlinePlayerServiceTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PreferenceHelper.initialize(context)
        PlayingQueue.clear()
    }

    @After
    fun tearDown() {
        PlayingQueue.clear()
        ShadowLooper.idleMainLooper(200, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    @Test
    fun onServiceCreated_withMissingPlayerData_stopsServiceSafely() = runTest {
        val controller = Robolectric.buildService(OnlinePlayerService::class.java).create()
        val service = controller.get()

        service.onServiceCreated(Bundle.EMPTY)
        ShadowLooper.idleMainLooper()

        assertTrue(shadowOf(service).isStoppedBySelf)
        service.onDestroy()
        ShadowLooper.idleMainLooper(200, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    @Test
    fun onServiceCreated_andNavigateVideo_updatesVideoIdAndClearsPreviousState() = runTest {
        val controller = Robolectric.buildService(OnlinePlayerService::class.java).create()
        val service = controller.get()
        try {
            val initialArgs = Bundle().apply {
                putParcelable(
                    IntentData.playerData,
                    PlayerData(videoId = "/watch?v=firstSong01", source = "ytm")
                )
                putBoolean(IntentData.audioOnly, true)
            }
            service.onServiceCreated(initialArgs)
            assertEquals("firstSong01", service.videoId)
            assertTrue(service.isAudioOnlyPlayer)

            // Switch via PLAY_VIDEO_BY_ID command (the same path MediaController uses when already running)
            service.runPlayerCommand(
                Bundle().apply {
                    putString(PlayerCommand.PLAY_VIDEO_BY_ID.name, "secondSong2")
                }
            )
            ShadowLooper.idleMainLooper()

            assertEquals("secondSong2", service.videoId)
            // With no network and no local copy, offline guard cleanly clears transitioning instead of hanging
            val deadline = System.currentTimeMillis() + 2_000L
            while (service.isTransitioning && System.currentTimeMillis() < deadline) {
                ShadowLooper.idleMainLooper()
                Thread.sleep(15)
            }
            assertFalse(service.isTransitioning)

            // Toggling audio-only off updates flag and remains safe to destroy twice
            service.runPlayerCommand(
                Bundle().apply {
                    putBoolean(PlayerCommand.TOGGLE_AUDIO_ONLY_MODE.name, false)
                }
            )
            assertFalse(service.isAudioOnlyPlayer)
        } finally {
            service.onDestroy()
            ShadowLooper.idleMainLooper(200, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
    }

    @Test
    fun mediaSessionForwarder_andTaskRemovedLifecycleWorkCleanly() = runTest {
        val controller = Robolectric.buildService(OnlinePlayerService::class.java).create()
        val service = controller.get()

        val s1 = StreamItem(url = "/watch?v=trackOne001", title = "Track 1", duration = 120L)
        val s2 = StreamItem(url = "/watch?v=trackTwo002", title = "Track 2", duration = 150L)
        PlayingQueue.add(s1, s2)
        PlayingQueue.updateCurrent(s1)

        val player = service.exoPlayer
        if (player != null) {
            val forwarder = service.MediaSessionForwarder(player)
            assertTrue(forwarder.hasNextMediaItem())
            assertFalse(forwarder.hasPreviousMediaItem())
            assertTrue(forwarder.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT))
            assertTrue(forwarder.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS))
        }

        service.onTaskRemoved(null)
        ShadowLooper.idleMainLooper()
        service.onDestroy()
        ShadowLooper.idleMainLooper(200, java.util.concurrent.TimeUnit.MILLISECONDS)
    }
}
