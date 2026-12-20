package app.libre.services

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import app.libre.api.obj.StreamItem
import app.libre.constants.IntentData
import app.libre.helpers.LocalAudioMatcher
import app.libre.helpers.PlayerHelper
import app.libre.parcelable.PlayerData
import app.libre.util.PlayingQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class OnlinePlayerServiceOfflineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var service: OnlinePlayerService

    @Before
    fun setUp() {
        LocalAudioMatcher.clearForTesting()
        PlayingQueue.clear()
        PlayingQueue.repeatMode = Player.REPEAT_MODE_OFF
        service = Robolectric.buildService(OnlinePlayerService::class.java).create().get()
    }

    @After
    fun tearDown() {
        PlayingQueue.clear()
        PlayingQueue.repeatMode = Player.REPEAT_MODE_OFF
        LocalAudioMatcher.clearForTesting()
        service.onDestroy()
        ShadowLooper.idleMainLooper()
    }

    private fun runStartPlaybackWithMainLooper() {
        val done = CountDownLatch(1)
        CoroutineScope(Dispatchers.IO).launch {
            try {
                service.startPlayback()
            } finally {
                done.countDown()
            }
        }
        val deadline = System.currentTimeMillis() + 4_000L
        while (!done.await(20, TimeUnit.MILLISECONDS) && System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
        }
        ShadowLooper.idleMainLooper()
        assertTrue("startPlayback timed out", done.count == 0L)
    }

    @Test(timeout = 10_000)
    fun startPlayback_withLocalFlacM4aMp3_loadsFileUriAndCorrectMimeTypeWithoutNetwork() {
        val cases = listOf(
            "song1.mp3" to MimeTypes.AUDIO_MPEG,
            "song2.m4a" to MimeTypes.AUDIO_MP4,
            "song3.flac" to MimeTypes.AUDIO_FLAC
        )

        for ((index, pair) in cases.withIndex()) {
            val (fileName, expectedMime) = pair
            val file = tempFolder.newFile(fileName).apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val trackId = "local_id_$index"
            LocalAudioMatcher.registerTitleMatch(trackId, file.absolutePath)

            val initLatch = CountDownLatch(1)
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    service.onServiceCreated(
                        Bundle().apply {
                            putParcelable(
                                IntentData.playerData,
                                PlayerData(videoId = trackId, isOffline = true)
                            )
                            putBoolean(IntentData.audioOnly, true)
                        }
                    )
                } finally {
                    initLatch.countDown()
                }
            }
            while (!initLatch.await(15, TimeUnit.MILLISECONDS)) {
                ShadowLooper.idleMainLooper()
            }
            ShadowLooper.idleMainLooper()

            runStartPlaybackWithMainLooper()

            val mediaItem = service.exoPlayer?.currentMediaItem
            assertNotNull("Expected MediaItem for $fileName", mediaItem)
            assertEquals(Uri.fromFile(file), mediaItem?.localConfiguration?.uri)
            assertEquals(expectedMime, mediaItem?.localConfiguration?.mimeType)
        }
    }

    @Test(timeout = 10_000)
    fun startPlayback_whenLocalFileDeletedBySyncthing_skipsToNextQueueItem() {
        val missingFile = File(tempFolder.root, "deleted_by_syncthing.mp3")
        val validFile = tempFolder.newFile("valid_next.mp3").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }

        val missingItem = StreamItem(url = missingFile.absolutePath, title = "Missing", duration = 120L)
        val validItem = StreamItem(url = validFile.absolutePath, title = "Valid", duration = 150L)

        PlayingQueue.add(missingItem, validItem)
        PlayingQueue.updateCurrent(missingItem)

        val initLatch = CountDownLatch(1)
        CoroutineScope(Dispatchers.IO).launch {
            try {
                service.onServiceCreated(
                    Bundle().apply {
                        putParcelable(
                            IntentData.playerData,
                            PlayerData(videoId = missingFile.absolutePath, isOffline = true, keepQueue = true)
                        )
                        putBoolean(IntentData.audioOnly, true)
                    }
                )
            } finally {
                initLatch.countDown()
            }
        }
        while (!initLatch.await(15, TimeUnit.MILLISECONDS)) {
            ShadowLooper.idleMainLooper()
        }
        ShadowLooper.idleMainLooper()

        runStartPlaybackWithMainLooper()
        // Allow the auto-skipped navigateVideo coroutine to finish updating videoId
        val skipDeadline = System.currentTimeMillis() + 3_000L
        while (service.videoId != validFile.absolutePath && System.currentTimeMillis() < skipDeadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(20)
        }

        assertEquals(validFile.absolutePath, service.videoId)
    }

    @Test(timeout = 10_000)
    fun audioAttributes_useContentTypeMusicForAudioAndMovieForVideo() {
        val musicAttrs = PlayerHelper.buildAudioAttributes(isAudioOnly = true)
        assertEquals(C.AUDIO_CONTENT_TYPE_MUSIC, musicAttrs.contentType)
        assertEquals(C.USAGE_MEDIA, musicAttrs.usage)

        val movieAttrs = PlayerHelper.buildAudioAttributes(isAudioOnly = false)
        assertEquals(C.AUDIO_CONTENT_TYPE_MOVIE, movieAttrs.contentType)

        val initLatch = CountDownLatch(1)
        CoroutineScope(Dispatchers.IO).launch {
            try {
                service.onServiceCreated(
                    Bundle().apply {
                        putParcelable(IntentData.playerData, PlayerData(videoId = "id1", isOffline = true))
                        putBoolean(IntentData.audioOnly, true)
                    }
                )
            } finally {
                initLatch.countDown()
            }
        }
        while (!initLatch.await(15, TimeUnit.MILLISECONDS)) {
            ShadowLooper.idleMainLooper()
        }
        ShadowLooper.idleMainLooper()
        assertEquals(C.AUDIO_CONTENT_TYPE_MUSIC, service.exoPlayer?.audioAttributes?.contentType)
    }

    @Test(timeout = 10_000)
    fun prefetchNextTrack_preloadsNextLocalTrackGaplesslyIntoExoPlayerAndRespectsRepeatOne() {
        val file1 = tempFolder.newFile("gapless1.mp3").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val file2 = tempFolder.newFile("gapless2.flac").apply { writeBytes(byteArrayOf(5, 6, 7, 8)) }

        val item1 = StreamItem(url = file1.absolutePath, title = "Track 1", duration = 120L)
        val item2 = StreamItem(url = file2.absolutePath, title = "Track 2", duration = 150L)
        PlayingQueue.add(item1, item2)
        PlayingQueue.updateCurrent(item1)

        val initLatch = CountDownLatch(1)
        CoroutineScope(Dispatchers.IO).launch {
            try {
                service.onServiceCreated(
                    Bundle().apply {
                        putParcelable(
                            IntentData.playerData,
                            PlayerData(videoId = file1.absolutePath, isOffline = true, keepQueue = true)
                        )
                        putBoolean(IntentData.audioOnly, true)
                    }
                )
            } finally {
                initLatch.countDown()
            }
        }
        while (!initLatch.await(15, TimeUnit.MILLISECONDS)) {
            ShadowLooper.idleMainLooper()
        }
        ShadowLooper.idleMainLooper()

        runStartPlaybackWithMainLooper()
        service.prefetchNextTrack()

        val deadline = System.currentTimeMillis() + 3_000L
        while ((service.exoPlayer?.mediaItemCount ?: 0) < 2 && System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(20)
        }

        assertEquals(2, service.exoPlayer?.mediaItemCount)
        assertEquals(file1.absolutePath, service.exoPlayer?.getMediaItemAt(0)?.mediaId)
        assertEquals(file2.absolutePath, service.exoPlayer?.getMediaItemAt(1)?.mediaId)
        assertEquals(MimeTypes.AUDIO_FLAC, service.exoPlayer?.getMediaItemAt(1)?.localConfiguration?.mimeType)

        // With REPEAT_MODE_ONE, preloading must not queue the next item
        PlayingQueue.repeatMode = Player.REPEAT_MODE_ONE
        service.exoPlayer?.removeMediaItems(1, 2)
        service.prefetchNextTrack()
        ShadowLooper.idleMainLooper()
        Thread.sleep(60)
        ShadowLooper.idleMainLooper()
        assertEquals(1, service.exoPlayer?.mediaItemCount)
    }
}
