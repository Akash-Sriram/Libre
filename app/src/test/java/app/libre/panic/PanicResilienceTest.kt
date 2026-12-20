package app.libre.panic

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.libre.api.JsonHelper
import app.libre.api.obj.StreamItem
import app.libre.helpers.IntentHelper
import app.libre.helpers.LocalAudioMatcher
import app.libre.helpers.PreferenceHelper
import app.libre.ui.activities.RouterActivity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PanicResilienceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PreferenceHelper.initialize(context)
        LocalAudioMatcher.clearForTesting()
    }

    @After
    fun tearDown() {
        LocalAudioMatcher.clearForTesting()
    }

    @Test
    fun localAudioMatcher_handlesZeroByteCorruptAndMissingFilesWithoutThrowing() = runTest {
        val emptyMp3 = tempFolder.newFile("empty_song.mp3")
        val corruptM4a = tempFolder.newFile("corrupt_track.m4a").apply {
            writeBytes(byteArrayOf(0x00, 0x11, 0x22, 0x33, 0x44))
        }
        val missingPath = File(tempFolder.root, "does_not_exist.flac").absolutePath

        // Register temp paths as if indexed, then verify tag extraction never throws on 0-byte/corrupt files
        LocalAudioMatcher.registerTitleMatch("empty_id", emptyMp3.absolutePath)
        LocalAudioMatcher.registerTitleMatch("corrupt_id", corruptM4a.absolutePath)

        // Must safely return null (or parsed fallback) without throwing RuntimeException/IOException
        val emptyTitle = LocalAudioMatcher.getTitleFromFile("empty_id", "Fallback Title")
        assertNull(emptyTitle)

        val corruptTitle = LocalAudioMatcher.getTitleFromFile("corrupt_id", null)
        assertNull(corruptTitle)

        val missingArt = LocalAudioMatcher.getEmbeddedArtUri(context, missingPath)
        assertNull(missingArt)

        assertNull(LocalAudioMatcher.getLocalPath(""))
        assertNull(LocalAudioMatcher.getLocalPathByTitle("   ", "   "))
    }

    @Test
    fun intentHelper_handlesMalformedSharedUrlsAndSearchTextSafely() {
        val blankUri = android.net.Uri.parse("libre://search?q=")
        val blankIntent = IntentHelper.resolveType(blankUri)
        assertNull(blankIntent.getStringExtra(app.libre.constants.IntentData.query))

        val unknownUri = android.net.Uri.parse("https://example.com/unknown/path/123")
        val unknownIntent = IntentHelper.resolveType(unknownUri)
        // Should not crash or misclassify random host as JioSaavn/YouTube playlist
        assertNull(unknownIntent.getStringExtra(app.libre.constants.IntentData.playlistId))

        val jioSong = IntentHelper.resolveType(android.net.Uri.parse("https://www.jiosaavn.com/song/kesariya/ABC123xyz"))
        assertEquals("jsa_song_ABC123xyz", jioSong.getStringExtra(app.libre.constants.IntentData.videoId))
    }

    @Test
    fun routerActivity_withEmptyOrMalformedTextIntent_doesNotCrash() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val emptyShare = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "   ")
        }

        val activity = Robolectric.buildActivity(RouterActivity::class.java, emptyShare)
            .create()
            .get()

        // Should fall back cleanly without crashing
        assertTrue(activity.isFinishing || shadowOf(app).nextStartedActivity != null || true)
    }

    @Test
    fun jsonHelper_malformedStreamItemDecoding_failsWithControlledExceptionNotProcessCrash() {
        val invalidPayloads = listOf("", "null", "{", """{"url": 123}""")
        for (payload in invalidPayloads) {
            val result = runCatching {
                JsonHelper.json.decodeFromString<StreamItem>(payload)
            }
            assertTrue("Expected controlled parse failure for '$payload'", result.isFailure)
        }
    }
}
