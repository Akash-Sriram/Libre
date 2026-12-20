package app.libre.ui.navigation

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.libre.constants.PreferenceKeys
import app.libre.extensions.toID
import app.libre.helpers.NavigationHelper
import app.libre.helpers.PreferenceHelper
import app.libre.parcelable.PlayerData
import app.libre.services.OnlinePlayerService
import app.libre.ui.activities.MainActivity
import app.libre.ui.fragments.AudioPlayerFragment
import app.libre.ui.fragments.PlayerFragment
import app.libre.util.PlayingQueue
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper

/**
 * Behavioral multi-step UI & playback navigation suite:
 * exercises MainActivity + NavigationHelper + PlayerFragment/AudioPlayerFragment + OnlinePlayerService
 * across play -> minimize to mini-player -> play next item transitions.
 */
@RunWith(RobolectricTestRunner::class)
class PlayerMiniPlayerFlowTest {

    private lateinit var activity: MainActivity
    private lateinit var service: OnlinePlayerService

    @Before
    fun setUp() {
        PlayingQueue.clear()

        // Bind a real OnlinePlayerService instance so MediaController in fragments can connect
        val app = ApplicationProvider.getApplicationContext<Application>()
        PreferenceHelper.initialize(app)
        PreferenceHelper.putBoolean(PreferenceKeys.ONBOARDING_COMPLETED, true)
        val serviceController = Robolectric.buildService(OnlinePlayerService::class.java).create()
        service = serviceController.get()
        val serviceIntent = Intent(androidx.media3.session.MediaLibraryService.SERVICE_INTERFACE).apply {
            setClass(app, OnlinePlayerService::class.java)
        }
        val binder = service.onBind(serviceIntent)
        shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, OnlinePlayerService::class.java),
            binder
        )

        activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        ShadowLooper.idleMainLooper()
    }

    @After
    fun tearDown() {
        PlayingQueue.clear()
        service.onDestroy()
        ShadowLooper.idleMainLooper(200, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    @Test
    fun audioSong_minimizeToMiniPlayer_thenPlayAnotherAudioSong_loadsSecondSongAndExpands() {
        // 1. Play first song (JioSaavn / audio-only)
        NavigationHelper.navigateVideo(
            activity,
            PlayerData(videoId = "jsa_song_111", source = "jiosaavn")
        )
        ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)

        val audioFrag = activity.supportFragmentManager.fragments
            .filterIsInstance<AudioPlayerFragment>()
            .firstOrNull()
        assertNotNull("First audio song should open AudioPlayerFragment", audioFrag)

        // 2. Collapse to mini-player via back press (user returns to search/library)
        activity.onBackPressedDispatcher.onBackPressed()
        ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)

        // 3. Play second audio song from search results while mini-player is active
        NavigationHelper.navigateVideo(
            activity,
            PlayerData(videoId = "jsa_song_222", source = "jiosaavn")
        )
        ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)

        // Verify the player is expanded and actively targeting the second song
        val activeAudioFrag = activity.supportFragmentManager.fragments
            .filterIsInstance<AudioPlayerFragment>()
            .firstOrNull()
        assertNotNull(activeAudioFrag)
        assertEquals(
            "OnlinePlayerService should switch target videoId to second song",
            "jsa_song_222",
            service.videoId.toID()
        )
        assertTrue(
            "Second song should expand player from mini state",
            activeAudioFrag!!.isPlayerExpanded() || activity.isPlayerExpanded()
        )
    }

    @Test
    fun videoItem_minimizeToMiniPlayer_thenPlayAnotherVideo_loadsSecondVideoAndExpands() {
        NavigationHelper.navigateVideo(
            activity,
            PlayerData(videoId = "vidAAAAAAAA", forceVideo = true)
        )
        ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)

        val videoFrag = activity.supportFragmentManager.fragments
            .filterIsInstance<PlayerFragment>()
            .firstOrNull()
        assertNotNull("First video should open PlayerFragment", videoFrag)

        // Collapse to mini-player
        videoFrag!!.collapsePlayerToMini()
        ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)

        // Play another video from search results
        NavigationHelper.navigateVideo(
            activity,
            PlayerData(videoId = "vidBBBBBBBB", forceVideo = true)
        )
        ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)

        val activeVideoFrag = activity.supportFragmentManager.fragments
            .filterIsInstance<PlayerFragment>()
            .firstOrNull()
        assertNotNull(activeVideoFrag)
        assertEquals("vidBBBBBBBB", service.videoId.toID())
        assertTrue(
            "Second video should expand player from mini state",
            activeVideoFrag!!.isPlayerExpanded() || activity.isPlayerExpanded()
        )
    }

    @Test
    fun videoItem_minimizeToMiniPlayer_thenPlayAudioSong_switchesAndLoadsAudioSong() {
        NavigationHelper.navigateVideo(
            activity,
            PlayerData(videoId = "vidAAAAAAAA", forceVideo = true)
        )
        ShadowLooper.idleMainLooper()

        val videoFrag = activity.supportFragmentManager.fragments
            .filterIsInstance<PlayerFragment>()
            .firstOrNull()
        assertNotNull(videoFrag)

        videoFrag!!.collapsePlayerToMini()
        ShadowLooper.idleMainLooper()

        // Now user taps a JioSaavn / YTM song in search results
        NavigationHelper.navigateVideo(
            activity,
            PlayerData(videoId = "jsa_song_333", source = "jiosaavn")
        )
        ShadowLooper.idleMainLooper()

        // Should have switched to AudioPlayerFragment (or triggered audio mode) and expanded
        val audioFrag = activity.supportFragmentManager.fragments
            .filterIsInstance<AudioPlayerFragment>()
            .firstOrNull()
        assertNotNull("Switching from minimized video to JioSaavn song should open AudioPlayerFragment", audioFrag)
        assertTrue(audioFrag!!.isPlayerExpanded() || activity.isPlayerExpanded())
    }

    @Test
    fun audioSong_minimizeToMiniPlayer_thenPlayOfflineSong_switchesOfflineFlag() {
        NavigationHelper.navigateVideo(
            activity,
            PlayerData(videoId = "jsa_song_111", isOffline = false, source = "jiosaavn")
        )
        ShadowLooper.idleMainLooper()

        val audioFrag = activity.supportFragmentManager.fragments
            .filterIsInstance<AudioPlayerFragment>()
            .firstOrNull()
        assertNotNull(audioFrag)
        assertFalse(audioFrag!!.isOffline)

        audioFrag.collapsePlayerToMini()
        ShadowLooper.idleMainLooper()

        NavigationHelper.navigateVideo(
            activity,
            PlayerData(videoId = "/storage/emulated/0/Music/Songs/local.mp3", isOffline = true)
        )
        ShadowLooper.idleMainLooper()

        val updatedAudioFrag = activity.supportFragmentManager.fragments
            .filterIsInstance<AudioPlayerFragment>()
            .firstOrNull()
        assertNotNull(updatedAudioFrag)
        assertTrue("Offline flag must update when switching from online to offline track", updatedAudioFrag!!.isOffline)
    }

    @Test
    fun audioSong_minimizeBeforeControllerReady_thenPlaySecondSong_stillLoadsSecondSong() {
        NavigationHelper.navigateVideo(
            activity,
            PlayerData(videoId = "jsa_song_fast1", source = "jiosaavn")
        )
        // User minimizes right away without waiting for async service bind
        val audioFrag = activity.supportFragmentManager.fragments
            .filterIsInstance<AudioPlayerFragment>()
            .firstOrNull()
        assertNotNull(audioFrag)
        audioFrag!!.collapsePlayerToMini()

        // Immediately tap second song in search results
        NavigationHelper.navigateVideo(
            activity,
            PlayerData(videoId = "jsa_song_fast2", source = "jiosaavn")
        )
        ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)

        assertEquals(
            "Second song must load even if minimized before initial controller bind completed",
            "jsa_song_fast2",
            service.videoId.toID()
        )
    }

    @Test
    fun audioSong_minimizeToMiniPlayer_thenPlayStandardYouTubeVideo_loadsSecondItem() {
        NavigationHelper.navigateVideo(
            activity,
            PlayerData(videoId = "jsa_song_yt1", source = "jiosaavn")
        )
        ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)

        val audioFrag = activity.supportFragmentManager.fragments
            .filterIsInstance<AudioPlayerFragment>()
            .firstOrNull()
        assertNotNull(audioFrag)
        audioFrag!!.collapsePlayerToMini()
        ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)

        // User taps a regular YouTube video in search results
        NavigationHelper.navigateVideo(
            activity,
            PlayerData(videoId = "dQw4w9WgXcQ")
        )
        ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)

        assertEquals(
            "OnlinePlayerService must transition to the YouTube video ID",
            "dQw4w9WgXcQ",
            service.videoId.toID()
        )
        val videoFrag = activity.supportFragmentManager.fragments
            .filterIsInstance<PlayerFragment>()
            .firstOrNull()
        assertNotNull("Switching to a regular YouTube video should open PlayerFragment", videoFrag)
        val newPlayerData = videoFrag!!.arguments?.let {
            androidx.core.os.BundleCompat.getParcelable(it, app.libre.constants.IntentData.playerData, PlayerData::class.java)
        }
        assertEquals(0L, newPlayerData?.timestamp)
    }
}
