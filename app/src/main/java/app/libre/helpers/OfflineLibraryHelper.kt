package app.libre.helpers

import app.libre.api.obj.StreamItem
import app.libre.db.obj.LocalPlayStats
import app.libre.extensions.toID
import app.libre.ui.adapters.OfflineGroupEntry
import java.io.File
import java.util.Locale

enum class OfflinePivot { HOME, TRACKS, ALBUMS, ARTISTS, FOLDERS, GENRES, YEARS, FAVORITES, SMART_PLAYLISTS, RECENT, LOCAL_ONLY }

enum class OfflineSortOrder { TITLE_AZ, DATE_ADDED_DESC, ARTIST_AZ, ALBUM_AZ, YEAR_DESC, DURATION_DESC }

data class OfflineHomeSections(
    val recent: List<StreamItem>,
    val mostPlayed: List<StreamItem>,
    val allTracks: List<StreamItem>,
    val favorites: List<StreamItem> = emptyList(),
    val recentlyAdded: List<StreamItem> = emptyList()
)

data class ListeningInsights(
    val totalPlays: Int,
    val totalListenMs: Long,
    val topArtist: String?
)

data class OfflineNavigationTarget(
    val pivot: OfflinePivot,
    val groupTitle: String
)

object OfflineNavigationBridge {
    val pendingTarget = kotlinx.coroutines.flow.MutableStateFlow<OfflineNavigationTarget?>(null)

    fun requestOpenGroup(pivot: OfflinePivot, groupTitle: String) {
        val clean = groupTitle.trim()
        if (clean.isEmpty()) return
        pendingTarget.value = OfflineNavigationTarget(pivot, clean)
    }
}

/**
 * Shared grouping and filtering logic for browsing on-device audio across
 * [app.libre.ui.fragments.OfflineFragment] and [app.libre.ui.fragments.PlaylistFragment].
 */
object OfflineLibraryHelper {

    private val YEAR_FOUR_DIGIT_REGEX = Regex("""\d{4}""")

    fun buildSearchHaystacks(tracks: List<StreamItem>): Map<String, String> {
        val map = HashMap<String, String>(tracks.size)
        for (item in tracks) {
            val vid = item.url.orEmpty().toID()
            val tags = LocalAudioMatcher.getTags(vid, item.title)
            val key = vid.ifEmpty { item.title.orEmpty() }
            map[key] = buildTrackHaystack(item, tags)
        }
        return map
    }

    private fun buildTrackHaystack(item: StreamItem, tags: LocalAudioMatcher.LocalAudioTags?): String {
        return "${item.title.orEmpty()} ${item.uploaderName.orEmpty()} ${item.albumName.orEmpty()} " +
            "${tags?.artist.orEmpty()} ${tags?.album.orEmpty()} ${tags?.albumArtist.orEmpty()} ${tags?.genre.orEmpty()} ${tags?.year.orEmpty()}"
    }

    fun buildGroups(
        tracks: List<StreamItem>,
        pivot: OfflinePivot,
        rawQuery: String?,
        searchHaystacks: Map<String, String>? = null
    ): List<OfflineGroupEntry> {
        // Canonical group key -> (display title, deduplicated track list)
        val grouped = linkedMapOf<String, MutableList<StreamItem>>()
        val canonicalDisplayNames = hashMapOf<String, String>()
        val seenTrackIds = hashMapOf<String, HashSet<String>>()

        fun addTrackToGroup(groupKey: String, displayName: String, item: StreamItem, trackId: String) {
            canonicalDisplayNames[groupKey] = canonicalDisplayNames[groupKey]
                ?.let { existing ->
                    if (pivot == OfflinePivot.ARTISTS) {
                        LocalAudioMatcher.pickCanonicalArtistName(existing, displayName)
                    } else {
                        existing
                    }
                } ?: displayName
            val seen = seenTrackIds.getOrPut(groupKey) { HashSet() }
            if (seen.add(trackId)) {
                grouped.getOrPut(groupKey) { mutableListOf() }.add(item)
            }
        }

        for (item in tracks) {
            val vid = item.url.orEmpty().toID()
            val tags = LocalAudioMatcher.getTags(vid, item.title)
            val trackKey = vid.ifEmpty { "${item.title.orEmpty()}:${item.uploaderName.orEmpty()}" }
            when (pivot) {
                OfflinePivot.ALBUMS -> {
                    val albumName = (tags?.album ?: item.albumName)?.trim()?.takeIf { it.isNotBlank() } ?: "Unknown Album"
                    addTrackToGroup(albumName, albumName, item, trackKey)
                }
                OfflinePivot.ARTISTS -> {
                    val artists = LocalAudioMatcher.extractUniqueArtists(
                        tags?.artist,
                        item.uploaderName,
                        tags?.albumArtist
                    )
                    if (artists.isEmpty()) {
                        addTrackToGroup("unknown_artist", "Unknown Artist", item, trackKey)
                    } else {
                        for (artist in artists) {
                            val canonicalKey = LocalAudioMatcher.canonicalArtistKey(artist)
                                .ifEmpty { artist.lowercase(Locale.US) }
                            addTrackToGroup(canonicalKey, artist, item, trackKey)
                        }
                    }
                }
                OfflinePivot.FOLDERS -> {
                    val path = LocalAudioMatcher.getLocalPath(vid) ?: vid
                    val folderName = File(path).parentFile?.name?.takeIf { it.isNotBlank() } ?: "Music"
                    addTrackToGroup(folderName, folderName, item, trackKey)
                }
                OfflinePivot.GENRES -> {
                    val rawGenre = tags?.genre?.trim().orEmpty()
                    val genre = rawGenre.takeIf { it.isNotBlank() } ?: "Unknown Genre"
                    addTrackToGroup(genre.lowercase(Locale.US), genre, item, trackKey)
                }
                OfflinePivot.YEARS -> {
                    val rawYear = tags?.year?.trim().orEmpty()
                    val year = YEAR_FOUR_DIGIT_REGEX.find(rawYear)?.value ?: "Unknown Year"
                    addTrackToGroup(year, year, item, trackKey)
                }
                OfflinePivot.HOME, OfflinePivot.TRACKS, OfflinePivot.RECENT, OfflinePivot.LOCAL_ONLY, OfflinePivot.FAVORITES, OfflinePivot.SMART_PLAYLISTS -> Unit
            }
        }

        val q = rawQuery?.trim().orEmpty()
        val entries = grouped.entries
            .map { (groupKey, groupTracks) ->
                val title = canonicalDisplayNames[groupKey] ?: groupKey
                val countLabel = if (groupTracks.size == 1) "1 song" else "${groupTracks.size} songs"
                val subtitle = if (pivot == OfflinePivot.ALBUMS) {
                    val firstVid = groupTracks.firstOrNull()?.url.orEmpty().toID()
                    val albumArtist = LocalAudioMatcher.getTags(firstVid, groupTracks.firstOrNull()?.title)
                        ?.albumArtist?.trim()?.takeIf { it.isNotBlank() }
                    if (albumArtist != null) "$albumArtist • $countLabel" else countLabel
                } else {
                    countLabel
                }
                val thumb = groupTracks.firstOrNull { !it.thumbnail.isNullOrBlank() }?.thumbnail.orEmpty()
                OfflineGroupEntry(
                    key = "${pivot.name}:$groupKey",
                    title = title,
                    subtitle = subtitle,
                    thumbnailUrl = thumb,
                    tracks = groupTracks
                )
            }
            .filter {
                if (q.isEmpty()) true
                else LocalAudioMatcher.matchesFoldedQuery(it.title, q) ||
                    it.tracks.any { track ->
                        val vid = track.url.orEmpty().toID()
                        val haystack = searchHaystacks?.get(vid.ifEmpty { track.title.orEmpty() })
                            ?: "${track.title.orEmpty()} ${track.uploaderName.orEmpty()} ${track.albumName.orEmpty()}"
                        LocalAudioMatcher.matchesFoldedQuery(haystack, q)
                    }
            }
        return if (pivot == OfflinePivot.YEARS) {
            entries.sortedByDescending { it.title }
        } else {
            entries.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
        }
    }

    fun sortTrackList(
        tracks: List<StreamItem>,
        sortOrder: OfflineSortOrder,
        modifiedTimestamps: Map<String, Long>
    ): List<StreamItem> {
        return when (sortOrder) {
            OfflineSortOrder.TITLE_AZ -> tracks.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title.orEmpty() })
            OfflineSortOrder.DATE_ADDED_DESC -> tracks.sortedByDescending { modifiedTimestamps[it.url.orEmpty().toID()] ?: 0L }
            OfflineSortOrder.ARTIST_AZ -> tracks.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.uploaderName.orEmpty() })
            OfflineSortOrder.ALBUM_AZ -> tracks.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.albumName.orEmpty() })
            OfflineSortOrder.YEAR_DESC -> tracks.sortedByDescending { item ->
                val vid = item.url.orEmpty().toID()
                LocalAudioMatcher.getTags(vid, item.title)?.year?.toIntOrNull() ?: 0
            }
            OfflineSortOrder.DURATION_DESC -> tracks.sortedByDescending { it.duration ?: 0L }
        }
    }

    fun filterTrackList(
        tracks: List<StreamItem>,
        pivot: OfflinePivot,
        selectedGroup: OfflineGroupEntry?,
        curatedIds: Set<String>,
        modifiedTimestamps: Map<String, Long>,
        rawQuery: String?,
        searchHaystacks: Map<String, String>? = null,
        playStats: Map<String, LocalPlayStats> = emptyMap()
    ): List<StreamItem> {
        var result = tracks
        if (selectedGroup != null) {
            val groupUrls = selectedGroup.tracks.mapNotNull { it.url?.toID() }.toHashSet()
            result = result.filter { it.url?.toID() in groupUrls }
            if (pivot == OfflinePivot.ALBUMS) {
                result = result.sortedWith(
                    compareBy<StreamItem> {
                        LocalAudioMatcher.getTrackNumberFromFile(it.url.orEmpty().toID(), it.title) ?: Int.MAX_VALUE
                    }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.title.orEmpty() }
                )
            }
        } else {
            result = when (pivot) {
                OfflinePivot.RECENT -> result.sortedByDescending { item ->
                    val vid = item.url.orEmpty().toID()
                    modifiedTimestamps[vid] ?: 0L
                }
                OfflinePivot.LOCAL_ONLY -> result.filter { item ->
                    val vid = item.url.orEmpty().toID()
                    val clean = vid.substringBefore("?")
                    clean !in curatedIds && vid !in curatedIds
                }
                OfflinePivot.FAVORITES -> result.filter { item ->
                    playStats[item.url.orEmpty().toID()]?.isFavorite == true
                }
                else -> result
            }
        }

        val q = rawQuery?.trim().orEmpty()
        if (q.isEmpty()) return result
        return result.filter { item ->
            val vid = item.url.orEmpty().toID()
            val key = vid.ifEmpty { item.title.orEmpty() }
            val haystack = searchHaystacks?.get(key)
                ?: buildTrackHaystack(item, LocalAudioMatcher.getTags(vid, item.title))
            LocalAudioMatcher.matchesFoldedQuery(haystack, q)
        }
    }

    /**
     * Builds curated landing sections for Offline Home:
     * - [OfflineHomeSections.recent]: recently played tracks first, falling back to recently added files
     * - [OfflineHomeSections.mostPlayed]: tracks sorted by play count descending
     * - [OfflineHomeSections.allTracks]: the full list
     */
    fun buildHomeSections(
        tracks: List<StreamItem>,
        playStats: Map<String, LocalPlayStats>,
        modifiedTimestamps: Map<String, Long>,
        maxQuickItems: Int = 5
    ): OfflineHomeSections {
        if (tracks.isEmpty()) return OfflineHomeSections(emptyList(), emptyList(), emptyList())

        val playedSorted = tracks
            .mapNotNull { item ->
                val vid = item.url.orEmpty().toID()
                val stats = playStats[vid]
                val playedAt = stats?.lastPlayedAtMs ?: 0L
                if (playedAt > 0L) item to playedAt else null
            }
            .sortedByDescending { it.second }
            .map { it.first }

        val recent = ArrayList<StreamItem>(maxQuickItems)
        val seenRecentIds = HashSet<String>()
        for (item in playedSorted) {
            val vid = item.url.orEmpty().toID()
            if (seenRecentIds.add(vid)) {
                recent.add(item)
                if (recent.size >= maxQuickItems) break
            }
        }

        val recentlyAdded = tracks
            .filter { (modifiedTimestamps[it.url.orEmpty().toID()] ?: 0L) > 0L }
            .sortedByDescending { modifiedTimestamps[it.url.orEmpty().toID()] ?: 0L }
            .distinctBy { it.url.orEmpty().toID() }
            .take(maxQuickItems)

        val mostPlayed = tracks
            .mapNotNull { item ->
                val vid = item.url.orEmpty().toID()
                val stats = playStats[vid]
                val count = stats?.playCount ?: 0
                if (count > 0) Triple(item, count, stats?.lastPlayedAtMs ?: 0L) else null
            }
            .sortedWith(
                compareByDescending<Triple<StreamItem, Int, Long>> { it.second }
                    .thenByDescending { it.third }
            )
            .take(maxQuickItems)
            .map { it.first }

        val favorites = tracks.filter { item ->
            val vid = item.url.orEmpty().toID()
            playStats[vid]?.isFavorite == true
        }

        return OfflineHomeSections(
            recent = recent,
            mostPlayed = mostPlayed,
            allTracks = tracks,
            favorites = favorites,
            recentlyAdded = recentlyAdded
        )
    }

    /**
     * Picks distinct-album tracks the user hasn't heard recently, excluding tracks already
     * featured in [recent] or [mostPlayed].
     */
    fun buildRediscoverTracks(
        tracks: List<StreamItem>,
        playStats: Map<String, LocalPlayStats>,
        recent: List<StreamItem>,
        mostPlayed: List<StreamItem>,
        limit: Int = 10
    ): List<StreamItem> {
        val excludeIds = (recent + mostPlayed).mapTo(HashSet()) { it.url.orEmpty().toID() }
        val candidates = tracks.filter { item ->
            val vid = item.url.orEmpty().toID()
            vid !in excludeIds && !item.thumbnail.isNullOrBlank()
        }
        val pool = if (candidates.isNotEmpty()) candidates else tracks.filter { !it.thumbnail.isNullOrBlank() }
        return pool
            .shuffled()
            .distinctBy { it.albumName?.takeIf { a -> a.isNotBlank() } ?: it.url }
            .sortedWith(
                compareBy<StreamItem> {
                    val st = playStats[it.url.orEmpty().toID()]
                    (st?.skipCount ?: 0) > (st?.playCount ?: 0)
                }
                    .thenBy { playStats[it.url.orEmpty().toID()]?.playCount ?: 0 }
                    .thenBy { playStats[it.url.orEmpty().toID()]?.skipCount ?: 0 }
                    .thenBy { playStats[it.url.orEmpty().toID()]?.lastPlayedAtMs ?: 0L }
            )
            .take(limit)
    }

    /**
     * Builds an affinity-aware track mix that boosts favorites/well-liked tracks and
     * deprioritizes frequently skipped tracks, then spaces artists via smart shuffle.
     */
    fun buildSmartTrackMix(
        tracks: List<StreamItem>,
        playStats: Map<String, LocalPlayStats>
    ): List<StreamItem> {
        if (tracks.size <= 2) return tracks.shuffled()
        val nonSkipped = tracks.filter { item ->
            val st = playStats[item.url.orEmpty().toID()]
            st == null || st.isFavorite || st.skipCount <= st.playCount + 1
        }
        val basePool = if (nonSkipped.size >= 10) nonSkipped else tracks
        val weighted = ArrayList<StreamItem>(basePool.size + 40)
        for (item in basePool) {
            weighted.add(item)
            val st = playStats[item.url.orEmpty().toID()]
            if (st != null && (st.isFavorite || (st.playCount >= 3 && st.skipCount == 0))) {
                weighted.add(item)
            }
        }
        return app.libre.util.PlayingQueue.smartShuffleList(weighted)
            .distinctBy { it.url.orEmpty().toID() }
    }

    /**
     * Groups tracks by decade (e.g. 1990s, 2000s, 2010s) and returns one smart-shuffled decade mix.
     */
    fun buildDecadeMix(tracks: List<StreamItem>): List<StreamItem> {
        val byDecade = linkedMapOf<Int, MutableList<StreamItem>>()
        for (item in tracks) {
            val year = extractYear(item) ?: continue
            val decade = (year / 10) * 10
            byDecade.getOrPut(decade) { mutableListOf() }.add(item)
        }
        val eligible = byDecade.values.filter { it.size >= 5 }.ifEmpty { byDecade.values.toList() }
        val picked = eligible.randomOrNull() ?: tracks
        return app.libre.util.PlayingQueue.smartShuffleList(picked)
    }

    /**
     * Builds an Instant Mix ("Play Similar") starting with [seedTrack], scoring candidate
     * tracks by shared artist, genre, release era (±5 years / same decade), and [playStats].
     */
    fun buildInstantMix(
        seedTrack: StreamItem,
        allTracks: List<StreamItem>,
        playStats: Map<String, LocalPlayStats>,
        limit: Int = 50
    ): List<StreamItem> {
        val seedId = seedTrack.url.orEmpty().toID()
        val seedArtists = LocalArtistFormatter.splitArtists(seedTrack.uploaderName)
            .map { it.lowercase() }
            .toSet()
        val seedYear = extractYear(seedTrack)
        val seedGenre = LocalAudioMatcher.tagCache[seedId]?.genre?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

        val candidates = allTracks.filter { it.url.orEmpty().toID() != seedId }
        if (candidates.isEmpty()) return listOf(seedTrack)

        val scored = candidates.map { item ->
            val vid = item.url.orEmpty().toID()
            var score = 0
            val itemArtists = LocalArtistFormatter.splitArtists(item.uploaderName)
                .map { it.lowercase() }
            if (seedArtists.isNotEmpty() && itemArtists.any { it in seedArtists }) {
                score += 40
            }
            val itemGenre = LocalAudioMatcher.tagCache[vid]?.genre?.trim()?.lowercase()
            if (seedGenre != null && itemGenre == seedGenre) {
                score += 25
            }
            val itemYear = extractYear(item)
            if (seedYear != null && itemYear != null) {
                val diff = kotlin.math.abs(seedYear - itemYear)
                when {
                    diff <= 5 -> score += 20
                    (seedYear / 10) == (itemYear / 10) -> score += 10
                }
            }
            val st = playStats[vid]
            if (st != null) {
                if (st.isFavorite) score += 15
                if (st.playCount > 0) score += minOf(st.playCount * 2, 12)
                if (!st.isFavorite && st.skipCount > st.playCount + 1) score -= 20
            }
            item to score
        }

        val similar = scored
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .take(limit - 1)
            .map { it.first }

        val tail = if (similar.size >= 5) {
            app.libre.util.PlayingQueue.smartShuffleList(similar)
        } else {
            val fallback = buildSmartTrackMix(candidates, playStats)
                .filter { it.url.orEmpty().toID() !in similar.map { s -> s.url.orEmpty().toID() }.toSet() }
            app.libre.util.PlayingQueue.smartShuffleList(similar) + fallback.take((limit - 1 - similar.size).coerceAtLeast(0))
        }
        return listOf(seedTrack) + tail
    }

    private fun extractYear(item: StreamItem): Int? {
        val vid = item.url.orEmpty().toID()
        val rawYear = item.uploadedDate?.takeIf { it.isNotBlank() }
            ?: LocalAudioMatcher.tagCache[vid]?.year.orEmpty()
        return YEAR_FOUR_DIGIT_REGEX.find(rawYear)?.value?.toIntOrNull()
    }

    /**
     * Summarizes local listening intelligence (total plays, listen duration, and top artist).
     */
    fun buildListeningInsights(
        tracks: List<StreamItem>,
        playStats: Map<String, LocalPlayStats>
    ): ListeningInsights {
        var totalPlays = 0
        var totalListenMs = 0L
        val artistScores = linkedMapOf<String, Int>()
        val trackById = tracks.associateBy { it.url.orEmpty().toID() }

        for ((key, st) in playStats) {
            totalPlays += st.playCount
            totalListenMs += st.totalListenMs
            if (st.playCount > 0) {
                val track = trackById[key] ?: continue
                val primaryArtist = LocalArtistFormatter.splitArtists(track.uploaderName).firstOrNull()
                    ?.takeIf { it.isNotBlank() } ?: continue
                artistScores[primaryArtist] = (artistScores[primaryArtist] ?: 0) + st.playCount
            }
        }
        val topArtist = artistScores.maxByOrNull { it.value }?.key
        return ListeningInsights(totalPlays, totalListenMs, topArtist)
    }
}
