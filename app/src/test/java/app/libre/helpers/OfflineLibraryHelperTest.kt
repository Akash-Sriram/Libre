package app.libre.helpers

import app.libre.api.obj.StreamItem
import app.libre.db.obj.LocalPlayStats
import app.libre.ui.models.SearchViewModel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class OfflineLibraryHelperTest {

    @Before
    fun setUp() {
        LocalAudioMatcher.clearForTesting()
    }

    @After
    fun tearDown() {
        LocalAudioMatcher.clearForTesting()
    }

    @Test
    fun buildGroups_groupsAlbumsAndMatchesFoldedSpellingQuery() {
        val tracks = listOf(
            StreamItem(url = "/music/Shiva-Thaandavam.mp3", title = "Shiva Thaandavam", albumName = "Thaandavam", uploaderName = "S. P. Balasubramanian"),
            StreamItem(url = "/music/Adhigaalai-Pookal.mp3", title = "Adhigaalai Pookal", albumName = "Thaandavam", uploaderName = "G. V. Prakash"),
            StreamItem(url = "yt123456789", title = "Vaa Vaathi", albumName = "Vaathi", uploaderName = "Dhanush")
        )

        val groups = OfflineLibraryHelper.buildGroups(tracks, OfflinePivot.ALBUMS, "thandavam")
        assertEquals(1, groups.size)
        assertEquals("Thaandavam", groups.first().title)
        assertEquals(2, groups.first().tracks.size)
    }

    @Test
    fun filterTrackList_localOnlyAndRecentRespectCuratedAndTimestamps() {
        val curatedId = "yt123456789"
        val strictlyLocalPath = "/storage/emulated/0/Music/Songs/Manual Songs/Shiva-Thaandavam.mp3"
        val olderLocalPath = "/storage/emulated/0/Music/Songs/Manual Songs/Old.mp3"
        val tracks = listOf(
            StreamItem(url = curatedId, title = "Curated Song"),
            StreamItem(url = strictlyLocalPath, title = "Shiva Thaandavam"),
            StreamItem(url = olderLocalPath, title = "Old Song")
        )

        val localOnly = OfflineLibraryHelper.filterTrackList(
            tracks = tracks,
            pivot = OfflinePivot.LOCAL_ONLY,
            selectedGroup = null,
            curatedIds = setOf(curatedId),
            modifiedTimestamps = emptyMap(),
            rawQuery = null
        )
        assertEquals(2, localOnly.size)
        assertEquals(strictlyLocalPath, localOnly[0].url)

        val recent = OfflineLibraryHelper.filterTrackList(
            tracks = tracks,
            pivot = OfflinePivot.RECENT,
            selectedGroup = null,
            curatedIds = setOf(curatedId),
            modifiedTimestamps = mapOf(
                curatedId to 100L,
                olderLocalPath to 200L,
                strictlyLocalPath to 500L
            ),
            rawQuery = null
        )
        assertEquals(listOf(strictlyLocalPath, olderLocalPath, curatedId), recent.map { it.url })
    }

    @Test
    fun buildGroups_splitsMultiArtistCreditsAndMergesInitialPunctuationVariants() {
        val tracks = listOf(
            StreamItem(url = "/m/1.mp3", title = "Mannipaaya", uploaderName = "A. R. Rahman, Shreya Ghoshal"),
            StreamItem(url = "/m/2.mp3", title = "Engeyum Eppothum", uploaderName = "A.M. Rajah, P. Suseela"),
            StreamItem(url = "/m/3.mp3", title = "Paattu", uploaderName = "A. M. Rajah; S. Janaki"),
            StreamItem(url = "/m/4.mp3", title = "Collab", uploaderName = "Dhanush & Arivu / Anirudh Ravichander"),
            StreamItem(url = "/m/5.mp3", title = "Remix", uploaderName = "G. V. Prakash Kumar feat. Saindhavi")
        )

        val artistGroups = OfflineLibraryHelper.buildGroups(tracks, OfflinePivot.ARTISTS, null)
        val byName = artistGroups.associateBy { it.title }

        assertEquals(1, byName["A. R. Rahman"]?.tracks?.size)
        assertEquals(1, byName["Shreya Ghoshal"]?.tracks?.size)
        // "A.M. Rajah" and "A. M. Rajah" merge cleanly under one entry with both songs
        assertEquals(2, byName["A. M. Rajah"]?.tracks?.size)
        assertEquals(1, byName["P. Suseela"]?.tracks?.size)
        assertEquals(1, byName["S. Janaki"]?.tracks?.size)
        assertEquals(1, byName["Dhanush"]?.tracks?.size)
        assertEquals(1, byName["Arivu"]?.tracks?.size)
        assertEquals(1, byName["Anirudh Ravichander"]?.tracks?.size)
        assertEquals(1, byName["G. V. Prakash Kumar"]?.tracks?.size)
        assertEquals(1, byName["Saindhavi"]?.tracks?.size)
    }

    @Test
    fun buildSearchHaystacks_precomputesAndFiltersSubstringAndFoldedQueries() {
        val tracks = listOf(
            StreamItem(url = "/m/1.mp3", title = "Siva Thaandavam", albumName = "Thaandavam", uploaderName = "A. R. Rahman"),
            StreamItem(url = "/m/2.mp3", title = "Vaa Vaathi", albumName = "Vaathi", uploaderName = "G. V. Prakash")
        )
        val haystacks = OfflineLibraryHelper.buildSearchHaystacks(tracks)
        val filtered = OfflineLibraryHelper.filterTrackList(
            tracks = tracks,
            pivot = OfflinePivot.TRACKS,
            selectedGroup = null,
            curatedIds = emptySet(),
            modifiedTimestamps = emptyMap(),
            rawQuery = "tandavam rahman",
            searchHaystacks = haystacks
        )
        assertEquals(listOf("/m/1.mp3"), filtered.map { it.url })
    }

    @Test
    fun searchViewModel_filtersHistoryCaseInsensitivelyBeyondFirstFiveAndDeduplicatesSuggestions() {
        val history = listOf(
            "One", "Two", "Three", "Four", "Five",
            "Anirudh Hits", "Shiva Thaandavam", "Ilaiyaraaja Classics"
        )
        assertEquals(
            listOf("Anirudh Hits"),
            SearchViewModel.filterHistoryItems(history, "aniru")
        )
        assertEquals(
            listOf("Shiva Thaandavam"),
            SearchViewModel.filterHistoryItems(history, "tandavam")
        )
        assertEquals(
            listOf("Shiva Thaandavam", "Shiva Bhajan", "Siva Putrudu"),
            SearchViewModel.mergeSuggestionLists(
                first = listOf("Shiva Thaandavam", "Shiva Bhajan"),
                second = listOf("shiva thaandavam", "Siva Putrudu", "  "),
                third = emptyList()
            )
        )
    }

    @Test
    fun buildHomeSections_prioritizesPlayedRecentAndMostPlayedWithModifiedFallback() {
        val t1 = StreamItem(url = "/m/1.mp3", title = "Song One")
        val t2 = StreamItem(url = "/m/2.mp3", title = "Song Two")
        val t3 = StreamItem(url = "/m/3.mp3", title = "Song Three")
        val t4 = StreamItem(url = "/m/4.mp3", title = "Song Four")

        val stats = mapOf(
            "/m/2.mp3" to LocalPlayStats("/m/2.mp3", playCount = 3, lastPlayedAtMs = 900L),
            "/m/1.mp3" to LocalPlayStats("/m/1.mp3", playCount = 10, lastPlayedAtMs = 500L)
        )
        val modified = mapOf(
            "/m/1.mp3" to 100L,
            "/m/2.mp3" to 200L,
            "/m/3.mp3" to 800L,
            "/m/4.mp3" to 400L
        )

        val sections = OfflineLibraryHelper.buildHomeSections(
            tracks = listOf(t1, t2, t3, t4),
            playStats = stats,
            modifiedTimestamps = modified,
            maxQuickItems = 3
        )

        // Recent: strictly played tracks newest-first (t2@900, t1@500)
        assertEquals(listOf("/m/2.mp3", "/m/1.mp3"), sections.recent.map { it.url })
        // Recently Added: strictly sorted by addedAtMs descending (t3@800, t4@400, t2@200)
        assertEquals(listOf("/m/3.mp3", "/m/4.mp3", "/m/2.mp3"), sections.recentlyAdded.map { it.url })
        // Most Played: strictly highest playCount first (t1:10, t2:3), unplayed excluded
        assertEquals(listOf("/m/1.mp3", "/m/2.mp3"), sections.mostPlayed.map { it.url })
        assertEquals(4, sections.allTracks.size)
    }

    @Test
    fun localPlaylistsCache_matchesExactVideoIdOnlyAndDoesNotCrossMatchYtAndJioSaavn() {
        val ytItem = StreamItem(url = "yt123456789", title = "Oru Paadhi Kadhavu", albumName = "Thaandavam", uploaderName = "G. V. Prakash")
        val jioItem = StreamItem(url = "jsa_song_999_token", title = "Oru Paadhi Kadhavu", albumName = "Thaandavam", uploaderName = "G. V. Prakash")
        val canonicalYt = DuplicateAudioMatcher.resolveCanonicalTrackSync(ytItem)

        LocalPlaylistsCache.setCacheForTesting(
            listOf(
                CachedPlaylistData(
                    playlist = app.libre.db.obj.LocalPlaylist(id = 1, name = "Favorites"),
                    songCount = 1,
                    rawVideoIds = setOf("yt123456789"),
                    titleMap = mapOf(canonicalYt.cleanTitle to listOf(canonicalYt)),
                    canonicalTracks = listOf(canonicalYt)
                )
            )
        )

        org.junit.Assert.assertTrue(LocalPlaylistsCache.isSongInAnyPlaylist(ytItem))
        org.junit.Assert.assertFalse(LocalPlaylistsCache.isSongInAnyPlaylist(jioItem))

        val displayJio = LocalPlaylistsCache.getDisplayItemsSync(listOf(jioItem))
        assertEquals(1, displayJio.size)
        org.junit.Assert.assertFalse(displayJio.first().isAlreadyInPlaylist)

        LocalPlaylistsCache.setCacheForTesting(emptyList())
    }

    @Test
    fun `buildRediscoverTracks excludes recent and most played and prioritizes unplayed distinct albums`() {
        val tRecent = StreamItem(url = "id1", title = "Recent", albumName = "Album1", thumbnail = "art1")
        val tMost = StreamItem(url = "id2", title = "Most", albumName = "Album2", thumbnail = "art2")
        val tOld = StreamItem(url = "id3", title = "Old", albumName = "Album3", thumbnail = "art3")
        val tUnplayed = StreamItem(url = "id4", title = "Unplayed", albumName = "Album4", thumbnail = "art4")
        val tSameAlbum = StreamItem(url = "id5", title = "Unplayed2", albumName = "Album4", thumbnail = "art5")

        val stats = mapOf(
            "id3" to app.libre.db.obj.LocalPlayStats("id3", playCount = 3, lastPlayedAtMs = 100L)
        )
        val rediscover = OfflineLibraryHelper.buildRediscoverTracks(
            tracks = listOf(tRecent, tMost, tOld, tUnplayed, tSameAlbum),
            playStats = stats,
            recent = listOf(tRecent),
            mostPlayed = listOf(tMost),
            limit = 10
        )

        val ids = rediscover.map { it.url }
        org.junit.Assert.assertFalse("id1" in ids)
        org.junit.Assert.assertFalse("id2" in ids)
        assertEquals(2, rediscover.size)
        org.junit.Assert.assertTrue(rediscover.first().url in setOf("id4", "id5"))
        assertEquals("id3", rediscover.last().url)
    }
}
