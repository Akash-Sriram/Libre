package app.libre.helpers

import app.libre.api.JsonHelper
import app.libre.api.obj.StreamItem
import app.libre.constants.PreferenceKeys
import app.libre.db.obj.LocalPlayStats
import app.libre.extensions.toID
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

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
    val limit: Int = 50
) {
    companion object {
        const val SORT_SMART_SHUFFLE = "SMART_SHUFFLE"
        const val SORT_MOST_PLAYED = "MOST_PLAYED"
        const val SORT_RECENTLY_PLAYED = "RECENTLY_PLAYED"
        const val SORT_RECENTLY_ADDED = "RECENTLY_ADDED"
        const val SORT_TITLE_AZ = "TITLE_AZ"
    }
}

/**
 * Persists and evaluates user-defined rule-based Smart Playlists against the local library.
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

    fun evaluate(
        rule: SmartPlaylistRule,
        tracks: List<StreamItem>,
        playStats: Map<String, LocalPlayStats>,
        modifiedTimestamps: Map<String, Long>
    ): List<StreamItem> {
        val artistQ = rule.artistContains.trim().lowercase()
        val albumQ = rule.albumContains.trim().lowercase()
        val genreQ = rule.genreContains.trim().lowercase()

        val filtered = tracks.filter { item ->
            val vid = item.url.orEmpty().toID()
            val tags = LocalAudioMatcher.tagCache[vid]
            val stats = playStats[vid]
            val plays = stats?.playCount ?: 0
            val skips = stats?.skipCount ?: 0

            if (rule.favoritesOnly && stats?.isFavorite != true) return@filter false
            if (plays < rule.minPlayCount) return@filter false
            if (rule.maxPlayCount != null && plays > rule.maxPlayCount) return@filter false
            if (rule.excludeHighSkip && stats?.isFavorite != true && skips > plays + 1) return@filter false

            if (artistQ.isNotEmpty()) {
                val artist = (tags?.artist ?: item.uploaderName).orEmpty().lowercase()
                if (!artist.contains(artistQ)) return@filter false
            }
            if (albumQ.isNotEmpty()) {
                val album = (tags?.album ?: item.albumName).orEmpty().lowercase()
                if (!album.contains(albumQ)) return@filter false
            }
            if (genreQ.isNotEmpty()) {
                val genre = tags?.genre.orEmpty().lowercase()
                if (!genre.contains(genreQ)) return@filter false
            }
            if (rule.yearFrom != null || rule.yearTo != null) {
                val rawYear = item.uploadedDate?.takeIf { it.isNotBlank() } ?: tags?.year.orEmpty()
                val yr = yearRegex.find(rawYear)?.value?.toIntOrNull() ?: return@filter false
                if (rule.yearFrom != null && yr < rule.yearFrom) return@filter false
                if (rule.yearTo != null && yr > rule.yearTo) return@filter false
            }
            true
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
}
