package app.libre.helpers

import app.libre.api.obj.StreamItem
import app.libre.db.obj.LocalPlayStats
import app.libre.extensions.toID

data class StatGroupEntry(
    val name: String,
    val playCount: Int,
    val listenMs: Long,
    val trackCount: Int
)

data class ListeningStatsReport(
    val totalTracks: Int,
    val playedTracks: Int,
    val unheardTracks: Int,
    val exploredPercent: Int,
    val favoriteCount: Int,
    val totalPlays: Int,
    val totalListenMs: Long,
    val habits: HabitSummary,
    val topArtists: List<StatGroupEntry>,
    val topAlbums: List<StatGroupEntry>,
    val topGenres: List<StatGroupEntry>,
    val topDecades: List<StatGroupEntry>,
    val topTracks: List<StreamItem>,
    val mostSkippedTracks: List<StreamItem>,
    val unheardPool: List<StreamItem>
)

/**
 * Aggregates per-track [LocalPlayStats], metadata from [LocalAudioMatcher],
 * and [HabitSummary] into a local listening report for the Offline Stats tab.
 */
object ListeningStatsHelper {
    private val yearRegex = Regex("\\b(19\\d{2}|20\\d{2})\\b")

    fun buildReport(
        tracks: List<StreamItem>,
        playStats: Map<String, LocalPlayStats>,
        habits: HabitSummary
    ): ListeningStatsReport {
        val artistAgg = linkedMapOf<String, MutableList<Long>>() // [plays, listenMs, trackCount]
        val albumAgg = linkedMapOf<String, MutableList<Long>>()
        val genreAgg = linkedMapOf<String, MutableList<Long>>()
        val decadeAgg = linkedMapOf<String, MutableList<Long>>()

        var playedTracks = 0
        var favoriteCount = 0
        var totalPlays = 0
        var totalListenMs = 0L

        val playedItems = mutableListOf<Pair<StreamItem, LocalPlayStats>>()
        val skippedItems = mutableListOf<Pair<StreamItem, LocalPlayStats>>()
        val unheardPool = mutableListOf<StreamItem>()

        fun bump(map: MutableMap<String, MutableList<Long>>, key: String?, plays: Int, listenMs: Long) {
            val clean = key?.trim().orEmpty()
            if (clean.isEmpty()) return
            val bucket = map.getOrPut(clean) { mutableListOf(0L, 0L, 0L) }
            bucket[0] += plays.toLong()
            bucket[1] += listenMs
            bucket[2] += 1L
        }

        for (item in tracks) {
            val vid = item.url.orEmpty().toID()
            val st = playStats[vid]
            val plays = st?.playCount ?: 0
            val listenMs = st?.totalListenMs ?: 0L
            if (st?.isFavorite == true) favoriteCount++

            if (plays > 0 && st != null) {
                playedTracks++
                totalPlays += plays
                totalListenMs += listenMs
                playedItems.add(item to st)

                val tags = LocalAudioMatcher.tagCache[vid]
                val primaryArtist = LocalArtistFormatter.splitArtists(tags?.artist ?: item.uploaderName).firstOrNull()
                bump(artistAgg, primaryArtist, plays, listenMs)
                bump(albumAgg, tags?.album ?: item.albumName, plays, listenMs)
                bump(genreAgg, tags?.genre, plays, listenMs)

                val rawYear = item.uploadedDate?.takeIf { it.isNotBlank() } ?: tags?.year.orEmpty()
                val yr = yearRegex.find(rawYear)?.value?.toIntOrNull()
                if (yr != null) {
                    bump(decadeAgg, "${(yr / 10) * 10}s", plays, listenMs)
                }
            } else {
                unheardPool.add(item)
            }

            if (st != null && st.skipCount > 0) {
                skippedItems.add(item to st)
            }
        }

        fun topList(map: Map<String, MutableList<Long>>, limit: Int = 5): List<StatGroupEntry> =
            map.entries
                .map { (name, v) -> StatGroupEntry(name, v[0].toInt(), v[1], v[2].toInt()) }
                .sortedWith(compareByDescending<StatGroupEntry> { it.playCount }.thenByDescending { it.listenMs })
                .take(limit)

        val total = tracks.size
        val exploredPct = if (total > 0) ((playedTracks * 100.0) / total).toInt().coerceIn(0, 100) else 0

        return ListeningStatsReport(
            totalTracks = total,
            playedTracks = playedTracks,
            unheardTracks = unheardPool.size,
            exploredPercent = exploredPct,
            favoriteCount = favoriteCount,
            totalPlays = totalPlays,
            totalListenMs = totalListenMs,
            habits = habits,
            topArtists = topList(artistAgg),
            topAlbums = topList(albumAgg),
            topGenres = topList(genreAgg),
            topDecades = topList(decadeAgg),
            topTracks = playedItems
                .sortedWith(compareByDescending<Pair<StreamItem, LocalPlayStats>> { it.second.playCount }.thenByDescending { it.second.totalListenMs })
                .take(10)
                .map { it.first },
            mostSkippedTracks = skippedItems
                .sortedByDescending { it.second.skipCount }
                .take(5)
                .map { it.first },
            unheardPool = unheardPool
        )
    }

    fun formatDurationSummary(ms: Long): String {
        val totalMins = (ms / 60_000L).toInt()
        val hours = totalMins / 60
        val mins = totalMins % 60
        return if (hours > 0) "${hours}h ${mins}m" else "${mins}m"
    }
}
