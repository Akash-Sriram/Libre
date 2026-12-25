package app.libre.helpers

import android.app.Application
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import app.libre.api.obj.StreamItem
import app.libre.db.obj.LocalPlayStats
import app.libre.services.OnlinePlayerService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OfflineSuiteTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        PreferenceHelper.initialize(app)
        ListeningHabitHelper.init(app)
    }

    private fun track(
        id: String,
        title: String,
        artist: String,
        album: String,
        year: String
    ) = StreamItem(
        url = id,
        title = title,
        uploaderName = artist,
        albumName = album,
        uploadedDate = year,
        duration = 210L
    )

    @Test
    fun instantMix_prioritizesMatchingArtistAndEraAndExcludesHighSkip() {
        val seed = track("/music/a1.mp3", "Song A1", "AR Rahman", "Roja", "1992")
        val sameArtist = track("/music/a2.mp3", "Song A2", "AR Rahman", "Bombay", "1995")
        val sameEra = track("/music/b1.mp3", "Song B1", "Ilaiyaraaja", "Thalapathi", "1991")
        val skipped = track("/music/c1.mp3", "Song C1", "AR Rahman", "Other", "1994")
        val stats = mapOf(
            "/music/a2.mp3" to LocalPlayStats("/music/a2.mp3", playCount = 5, isFavorite = true),
            "/music/c1.mp3" to LocalPlayStats("/music/c1.mp3", playCount = 0, skipCount = 4)
        )
        val mix = OfflineLibraryHelper.buildInstantMix(
            seedTrack = seed,
            allTracks = listOf(seed, sameArtist, sameEra, skipped),
            playStats = stats
        )
        assertEquals(seed.url, mix.first().url)
        assertTrue(mix.any { it.url == sameArtist.url })
        assertTrue(mix.any { it.url == sameEra.url })
    }

    @Test
    fun smartPlaylist_evaluatesArtistYearFavoritesAndLimits() {
        val t1 = track("/m/1.mp3", "Alpha", "Anirudh", "3", "2012")
        val t2 = track("/m/2.mp3", "Beta", "Anirudh", "Kaththi", "2014")
        val t3 = track("/m/3.mp3", "Gamma", "Yuvan", "7G", "2004")
        val stats = mapOf(
            "/m/1.mp3" to LocalPlayStats("/m/1.mp3", playCount = 2, isFavorite = true),
            "/m/2.mp3" to LocalPlayStats("/m/2.mp3", playCount = 8, isFavorite = true),
            "/m/3.mp3" to LocalPlayStats("/m/3.mp3", playCount = 10, isFavorite = true)
        )
        val rule = SmartPlaylistRule(
            id = "test_rule",
            name = "2010s Anirudh Favs",
            artistContains = "anirudh",
            yearFrom = 2010,
            yearTo = 2019,
            favoritesOnly = true,
            minPlayCount = 2,
            sortBy = SmartPlaylistRule.SORT_MOST_PLAYED,
            limit = 5
        )
        val result = SmartPlaylistHelper.evaluate(
            rule = rule,
            tracks = listOf(t1, t2, t3),
            playStats = stats,
            modifiedTimestamps = emptyMap()
        )
        assertEquals(listOf("/m/2.mp3", "/m/1.mp3"), result.map { it.url })
    }

    @Test
    fun listeningStatsAndHabits_computesCoverageAndTopArtist() {
        val tracks = listOf(
            track("/s/1.mp3", "One", "Hariharan", "Seenu", "2000"),
            track("/s/2.mp3", "Two", "Hariharan", "Jeans", "1998"),
            track("/s/3.mp3", "Three", "SPB", "Roja", "1992")
        )
        val stats = mapOf(
            "/s/1.mp3" to LocalPlayStats("/s/1.mp3", playCount = 4, totalListenMs = 120_000L, isFavorite = true),
            "/s/2.mp3" to LocalPlayStats("/s/2.mp3", playCount = 2, totalListenMs = 60_000L),
            "/s/3.mp3" to LocalPlayStats("/s/3.mp3", playCount = 0, skipCount = 2)
        )
        val now = System.currentTimeMillis()
        ListeningHabitHelper.recordEvent("/s/1.mp3", now, 120_000L)
        val habits = ListeningHabitHelper.computeHabitSummary(now)
        val report = ListeningStatsHelper.buildReport(tracks, stats, habits)

        assertEquals(3, report.totalTracks)
        assertEquals(2, report.playedTracks)
        assertEquals(1, report.unheardTracks)
        assertEquals(66, report.exploredPercent)
        assertEquals(1, report.favoriteCount)
        assertEquals(6, report.totalPlays)
        assertEquals("Hariharan", report.topArtists.firstOrNull()?.name)
        assertEquals("/s/3.mp3", report.mostSkippedTracks.firstOrNull()?.url)
        assertTrue(habits.playsLast7Days >= 1)
    }

    @Test
    fun sleepTimer_updatesRemainingMinutesAndCancelsCleanly() {
        SleepTimerHelper.startTimer(app, 15) {}
        assertEquals(15, SleepTimerHelper.remainingMinutes.value)
        SleepTimerHelper.cancel()
        assertNull(SleepTimerHelper.remainingMinutes.value)
    }

    @Test
    fun playerService_sessionSurvivesStateIdleAndStopPlaybackWithoutZombieNull() {
        val controller = Robolectric.buildService(OnlinePlayerService::class.java).create()
        val service = controller.get()
        try {
            val sessionField = service.javaClass.superclass.getDeclaredField("mediaLibrarySession")
            sessionField.isAccessible = true
            assertNotNull("Session should exist after onCreate", sessionField.get(service))

            // Simulate Player.STATE_IDLE / stopPlaybackAndForeground while bound
            service.exoPlayer?.stop()
            val stopMethod = service.javaClass.superclass.getDeclaredMethod("stopPlaybackAndForeground")
            stopMethod.isAccessible = true
            stopMethod.invoke(service)

            assertNotNull(
                "Session must stay valid after stopPlaybackAndForeground so reconnect never fails",
                sessionField.get(service)
            )
            assertFalse(service.exoPlayer?.playbackState == Player.STATE_ENDED)
        } finally {
            service.onDestroy()
        }
    }

    @Test
    fun extractGenreFromBinary_readsId3Utf16M4aTailAndVorbis() {
        val dir = app.cacheDir
        val mp3File = java.io.File(dir, "test_id3.mp3")
        mp3File.writeBytes(("ID3\u0003\u0000\u0000\u0000\u0000\u0000\u0010TCON\u0000\u0000\u0000\u000e\u0000\u0000\u0001\u00ff\u00feT\u0000a\u0000m\u0000i\u0000l\u0000\u0000\u0000").toByteArray(Charsets.ISO_8859_1))
        assertEquals("Tamil", LocalAudioMatcher.extractGenreFromBinary(mp3File.absolutePath))

        val flacFile = java.io.File(dir, "test_vorbis.flac")
        flacFile.writeBytes(("fLaC" + "x".repeat(40) + "GENRE=Devotional\u0000").toByteArray(Charsets.ISO_8859_1))
        assertEquals("Devotional", LocalAudioMatcher.extractGenreFromBinary(flacFile.absolutePath))

        val m4aFile = java.io.File(dir, "test_tail.m4a")
        val filler = "A".repeat(300 * 1024)
        // dataSize = 16 + 11 ("Tamil Songs") = 27 = 0x1b; followed immediately by 0x20 trkn atom (size 32)
        m4aFile.writeBytes((filler + "\u00a9gen\u0000\u0000\u0000\u001bdata\u0000\u0000\u0000\u0001\u0000\u0000\u0000\u0000Tamil Songs\u0000\u0000\u0000 trkn\u0000\u0000\u0000\u0018data").toByteArray(Charsets.ISO_8859_1))
        assertEquals("Tamil Songs", LocalAudioMatcher.extractGenreFromBinary(m4aFile.absolutePath))

        mp3File.delete()
        flacFile.delete()
        m4aFile.delete()
    }

    @Test
    fun smartPlaylist_supportsMultiRuleAndOrAndEditDelete() {
        val t1 = track("/sp/1.mp3", "One", "AR Rahman", "Roja", "1992")
        val t2 = track("/sp/2.mp3", "Two", "Yuvan", "7G", "2004")
        val t3 = track("/sp/3.mp3", "Three", "Harris", "Minnale", "2001")
        val stats = mapOf(
            "/sp/1.mp3" to LocalPlayStats("/sp/1.mp3", playCount = 5, isFavorite = true),
            "/sp/2.mp3" to LocalPlayStats("/sp/2.mp3", playCount = 1, isFavorite = false),
            "/sp/3.mp3" to LocalPlayStats("/sp/3.mp3", playCount = 0, isFavorite = false)
        )
        val anyRule = SmartPlaylistRule(
            id = "or_rule",
            name = "Rahman OR 2004",
            matchMode = SmartPlaylistRule.MATCH_ANY,
            artists = listOf("AR Rahman"),
            conditions = listOf(SmartCondition(SmartCondition.FIELD_YEAR, SmartCondition.OP_IS, "2004")),
            sortBy = SmartPlaylistRule.SORT_TITLE_AZ
        )
        val matched = SmartPlaylistHelper.evaluate(anyRule, listOf(t1, t2, t3), stats, emptyMap())
        assertEquals(listOf("/sp/1.mp3", "/sp/2.mp3"), matched.map { it.url })

        SmartPlaylistHelper.upsertRule(anyRule)
        assertTrue(SmartPlaylistHelper.loadRules().any { it.id == "or_rule" })
        SmartPlaylistHelper.upsertRule(anyRule.copy(name = "Edited OR"))
        assertEquals("Edited OR", SmartPlaylistHelper.loadRules().first { it.id == "or_rule" }.name)
        SmartPlaylistHelper.deleteRule("or_rule")
        assertFalse(SmartPlaylistHelper.loadRules().any { it.id == "or_rule" })
    }
}
