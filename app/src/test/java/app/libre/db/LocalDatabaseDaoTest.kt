package app.libre.db

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.libre.db.obj.LocalAudioMetadataCache
import app.libre.db.obj.LocalPlaylist
import app.libre.db.obj.LocalPlaylistItem
import kotlinx.coroutines.test.runTest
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

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class LocalDatabaseDaoTest {

    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun localAudioMetadataCacheDao_upsertPreservesMetadataAndPurgesOutOfScopeAndRecordings() = runTest {
        val dao = db.localAudioMetadataCacheDao()
        val songsPrefix = "/storage/emulated/0/Music/Songs"

        dao.insert(
            LocalAudioMetadataCache(
                videoId = "yt123456789",
                localFilePath = "$songsPrefix/song1.mp3",
                title = "Song One",
                uploader = "Artist A",
                thumbnailUrl = "https://example.com/1.jpg",
                duration = 210L
            )
        )
        dao.insert(
            LocalAudioMetadataCache(
                videoId = "rec_001",
                localFilePath = "/storage/emulated/0/Recordings/Call/call_123.m4a",
                title = "Call Recording",
                uploader = "",
                thumbnailUrl = "",
                duration = 45L
            )
        )
        dao.insert(
            LocalAudioMetadataCache(
                videoId = "outside_001",
                localFilePath = "/storage/emulated/0/Downloads/random.mp3",
                title = "Outside Song",
                uploader = "",
                thumbnailUrl = "",
                duration = 100L
            )
        )

        // upsertPath must update path while keeping previously cached metadata intact
        dao.upsertPath("yt123456789", "$songsPrefix/renamed_song1.mp3")
        val updated = dao.getByVideoId("yt123456789")
        assertNotNull(updated)
        assertEquals("$songsPrefix/renamed_song1.mp3", updated?.localFilePath)
        assertEquals("Song One", updated?.title)
        assertEquals("Artist A", updated?.uploader)
        assertEquals(210L, updated?.duration)

        dao.deleteRecordings()
        assertNull(dao.getByVideoId("rec_001"))

        dao.deletePathsOutsidePrefix(songsPrefix)
        assertNull(dao.getByVideoId("outside_001"))

        val remaining = dao.getAllLocalPaths()
        assertEquals(1, remaining.size)
        assertEquals("yt123456789", remaining.first().videoId)
    }

    @Test
    fun localPlaylistsDao_crudOperationsWorkEndToEnd() = runTest {
        val dao = db.localPlaylistsDao()
        val playlistId = dao.createPlaylist(LocalPlaylist(name = "Roadtrip"))
        assertTrue(playlistId > 0)

        dao.addPlaylistVideo(
            LocalPlaylistItem(
                playlistId = playlistId.toInt(),
                videoId = "dQw4w9WgXcQ",
                title = "Track A",
                uploader = "Artist A",
                duration = 180L
            )
        )
        dao.addPlaylistVideo(
            LocalPlaylistItem(
                playlistId = playlistId.toInt(),
                videoId = "jsa_song_xyz",
                title = "Track B",
                uploader = "Artist B",
                duration = 200L
            )
        )

        assertEquals(2, dao.getPlaylistCount(playlistId.toString()))
        assertTrue(dao.isVideoInAnyPlaylist("dQw4w9WgXcQ"))
        assertNotNull(dao.getPlaylistItemByVideoId("jsa_song_xyz"))

        dao.deletePlaylistItemsByVideoId(playlistId.toString(), "dQw4w9WgXcQ")
        assertEquals(1, dao.getPlaylistCount(playlistId.toString()))

        dao.deletePlaylistById(playlistId.toString())
        assertNull(dao.getById(playlistId))
    }

    @Test
    fun localPlayStatsDao_recordPlayIncrementsCountAndPreservesNewestTimestamp() = runTest {
        val dao = db.localPlayStatsDao()
        dao.recordPlay("/m/song.mp3", 1_000L)
        dao.recordPlay("/m/song.mp3", 2_500L)
        dao.recordPlay("/m/song.mp3", 1_800L)

        val row = dao.getByKey("/m/song.mp3")
        assertNotNull(row)
        assertEquals(3, row?.playCount)
        assertEquals(2_500L, row?.lastPlayedAtMs)
    }
}
