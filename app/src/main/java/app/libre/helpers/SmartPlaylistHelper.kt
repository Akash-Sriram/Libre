package app.libre.helpers

import app.libre.api.JsonHelper
import app.libre.api.obj.StreamItem
import app.libre.constants.PreferenceKeys
import app.libre.db.obj.LocalPlayStats
import app.libre.extensions.toID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
data class SmartCondition(
    val field: String,
    val op: String,
    val value: String
) {
    companion object {
        const val FIELD_GENRE = "GENRE"
        const val FIELD_ARTIST = "ARTIST"
        const val FIELD_ALBUM = "ALBUM"
        const val FIELD_YEAR = "YEAR"
        const val FIELD_PLAY_COUNT = "PLAY_COUNT"
        const val FIELD_FAVORITE = "FAVORITE"

        const val OP_IS = "IS"
        const val OP_NOT = "NOT"
        const val OP_CONTAINS = "CONTAINS"
        const val OP_GTE = "GTE"
        const val OP_LTE = "LTE"
    }
}

@Serializable
data class SmartPlaylistRule(
    val id: String,
    val name: String,
    val artistContains: String = "",
    val albumContains: String = "",
    val genreContains: String = "",
    val yearFrom: Int? = null,
    val yearTo: Int? = null,
    val favoritesOnly: Boolean = false,
    val minPlayCount: Int = 0,
    val maxPlayCount: Int? = null,
    val excludeHighSkip: Boolean = true,
    val sortBy: String = SORT_SMART_SHUFFLE,
    val limit: Int = 50,
    val matchMode: String = MATCH_ALL,
    val genres: List<String> = emptyList(),
    val artists: List<String> = emptyList(),
    val conditions: List<SmartCondition> = emptyList()
) {
    companion object {
        const val MATCH_ALL = "ALL"
        const val MATCH_ANY = "ANY"

        const val SORT_SMART_SHUFFLE = "SMART_SHUFFLE"
        const val SORT_MOST_PLAYED = "MOST_PLAYED"
        const val SORT_RECENTLY_PLAYED = "RECENTLY_PLAYED"
        const val SORT_RECENTLY_ADDED = "RECENTLY_ADDED"
        const val SORT_TITLE_AZ = "TITLE_AZ"
    }
}

/**
 * Persists and evaluates user-defined multi-rule Smart Playlists (AND/OR)
 * against the local library and [LocalPlayStats].
 */
object SmartPlaylistHelper {
    private val yearRegex = Regex("\\b(19\\d{2}|20\\d{2})\\b")

    fun defaultPresets(): List<SmartPlaylistRule> = listOf(
        SmartPlaylistRule(
            id = "preset_favorites",
            name = "Smart: Favorites Mix",
            favoritesOnly = true,
            sortBy = SmartPlaylistRule.SORT_SMART_SHUFFLE,
            limit = 100
        ),
        SmartPlaylistRule(
            id = "preset_top_played",
            name = "Smart: Top Played",
            minPlayCount = 2,
            sortBy = SmartPlaylistRule.SORT_MOST_PLAYED,
            limit = 50
        ),
        SmartPlaylistRule(
            id = "preset_unheard",
            name = "Smart: Unheard Gems",
            maxPlayCount = 0,
            sortBy = SmartPlaylistRule.SORT_RECENTLY_ADDED,
            limit = 50
        )
    )

    fun loadRules(): List<SmartPlaylistRule> {
        val raw = runCatching {
            PreferenceHelper.getString(PreferenceKeys.SMART_PLAYLISTS_JSON, "")
        }.getOrDefault("")
        if (raw.isBlank()) return defaultPresets()
        return runCatching {
            JsonHelper.json.decodeFromString<List<SmartPlaylistRule>>(raw)
        }.getOrNull()?.takeIf { it.isNotEmpty() } ?: defaultPresets()
    }

    fun saveRules(rules: List<SmartPlaylistRule>) {
        runCatching {
            val encoded = JsonHelper.json.encodeToString(rules)
            PreferenceHelper.putString(PreferenceKeys.SMART_PLAYLISTS_JSON, encoded)
        }
    }

    fun upsertRule(rule: SmartPlaylistRule) {
        val current = loadRules().toMutableList()
        val idx = current.indexOfFirst { it.id == rule.id }
        if (idx >= 0) {
            current[idx] = rule
        } else {
            current.add(rule)
        }
        saveRules(current)
    }

    fun deleteRule(id: String) {
        val updated = loadRules().filterNot { it.id == id }
        saveRules(updated)
    }

    fun extractLibraryGenres(tracks: List<StreamItem>): List<String> =
        OfflineLibraryHelper.buildGroups(tracks, OfflinePivot.GENRES, null)
            .map { it.title }
            .filter { it.isNotBlank() && !it.equals("Unknown Genre", ignoreCase = true) }

    fun extractLibraryArtists(tracks: List<StreamItem>): List<String> =
        OfflineLibraryHelper.buildGroups(tracks, OfflinePivot.ARTISTS, null)
            .map { it.title }
            .filter { it.isNotBlank() && !it.equals("Unknown Artist", ignoreCase = true) }

    fun evaluate(
        rule: SmartPlaylistRule,
        tracks: List<StreamItem>,
        playStats: Map<String, LocalPlayStats>,
        modifiedTimestamps: Map<String, Long>
    ): List<StreamItem> {
        val selectedGenres = rule.genres.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        val selectedArtists = rule.artists.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
        val artistQ = rule.artistContains.trim().lowercase()
        val albumQ = rule.albumContains.trim().lowercase()
        val genreQ = rule.genreContains.trim().lowercase()

        val filtered = tracks.filter { item ->
            val vid = item.url.orEmpty().toID()
            val tags = LocalAudioMatcher.getTags(vid, item.title) ?: LocalAudioMatcher.tagCache[vid]
            val stats = playStats[vid]
            val plays = stats?.playCount ?: 0
            val skips = stats?.skipCount ?: 0

            if (rule.excludeHighSkip && stats?.isFavorite != true && skips > plays + 1) {
                return@filter false
            }

            val trackArtist = (tags?.artist ?: item.uploaderName).orEmpty().trim()
            val trackArtistsLower = LocalArtistFormatter.splitArtists(trackArtist).map { it.lowercase() }
            val trackAlbum = (tags?.album ?: item.albumName).orEmpty().trim()
            val trackGenre = tags?.genre.orEmpty().trim()
            val rawYear = item.uploadedDate?.takeIf { it.isNotBlank() } ?: tags?.year.orEmpty()
            val trackYear = yearRegex.find(rawYear)?.value?.toIntOrNull()
            val isFav = stats?.isFavorite == true

            val checks = mutableListOf<Boolean>()
            if (rule.favoritesOnly) checks.add(isFav)
            if (rule.minPlayCount > 0) checks.add(plays >= rule.minPlayCount)
            if (rule.maxPlayCount != null) checks.add(plays <= rule.maxPlayCount)
            if (selectedGenres.isNotEmpty()) checks.add(trackGenre.lowercase() in selectedGenres)
            if (selectedArtists.isNotEmpty()) {
                checks.add(
                    trackArtist.lowercase() in selectedArtists ||
                        trackArtistsLower.any { it in selectedArtists }
                )
            }
            if (artistQ.isNotEmpty()) checks.add(trackArtist.lowercase().contains(artistQ))
            if (albumQ.isNotEmpty()) checks.add(trackAlbum.lowercase().contains(albumQ))
            if (genreQ.isNotEmpty()) checks.add(trackGenre.lowercase().contains(genreQ))
            if (rule.yearFrom != null) checks.add(trackYear != null && trackYear >= rule.yearFrom)
            if (rule.yearTo != null) checks.add(trackYear != null && trackYear <= rule.yearTo)

            for (cond in rule.conditions) {
                checks.add(evaluateCondition(cond, trackGenre, trackArtist, trackAlbum, trackYear, plays, isFav))
            }

            if (checks.isEmpty()) true
            else if (rule.matchMode == SmartPlaylistRule.MATCH_ANY) checks.any { it }
            else checks.all { it }
        }

        val ordered = when (rule.sortBy) {
            SmartPlaylistRule.SORT_MOST_PLAYED -> filtered.sortedByDescending {
                playStats[it.url.orEmpty().toID()]?.playCount ?: 0
            }
            SmartPlaylistRule.SORT_RECENTLY_PLAYED -> filtered.sortedByDescending {
                playStats[it.url.orEmpty().toID()]?.lastPlayedAtMs ?: 0L
            }
            SmartPlaylistRule.SORT_RECENTLY_ADDED -> filtered.sortedByDescending {
                modifiedTimestamps[it.url.orEmpty().toID()] ?: 0L
            }
            SmartPlaylistRule.SORT_TITLE_AZ -> filtered.sortedBy { it.title.orEmpty().lowercase() }
            else -> app.libre.util.PlayingQueue.smartShuffleList(filtered)
        }

        return if (rule.limit > 0) ordered.take(rule.limit) else ordered
    }

    private fun evaluateCondition(
        cond: SmartCondition,
        genre: String,
        artist: String,
        album: String,
        year: Int?,
        plays: Int,
        isFav: Boolean
    ): Boolean {
        val v = cond.value.trim()
        return when (cond.field) {
            SmartCondition.FIELD_GENRE -> matchText(genre, cond.op, v)
            SmartCondition.FIELD_ARTIST -> matchText(artist, cond.op, v)
            SmartCondition.FIELD_ALBUM -> matchText(album, cond.op, v)
            SmartCondition.FIELD_YEAR -> {
                val target = v.toIntOrNull() ?: return false
                if (year == null) return false
                when (cond.op) {
                    SmartCondition.OP_GTE -> year >= target
                    SmartCondition.OP_LTE -> year <= target
                    SmartCondition.OP_NOT -> year != target
                    else -> year == target
                }
            }
            SmartCondition.FIELD_PLAY_COUNT -> {
                val target = v.toIntOrNull() ?: return false
                when (cond.op) {
                    SmartCondition.OP_GTE -> plays >= target
                    SmartCondition.OP_LTE -> plays <= target
                    SmartCondition.OP_NOT -> plays != target
                    else -> plays == target
                }
            }
            SmartCondition.FIELD_FAVORITE -> if (cond.op == SmartCondition.OP_NOT) !isFav else isFav
            else -> true
        }
    }

    private fun matchText(actual: String, op: String, target: String): Boolean {
        val a = actual.lowercase()
        val t = target.lowercase()
        return when (op) {
            SmartCondition.OP_IS -> a == t
            SmartCondition.OP_NOT -> a != t && !a.contains(t)
            else -> a.contains(t)
        }
    }
}
