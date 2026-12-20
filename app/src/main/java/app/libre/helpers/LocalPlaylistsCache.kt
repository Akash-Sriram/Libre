package app.libre.helpers

import app.libre.api.obj.Playlist
import app.libre.api.obj.StreamItem
import app.libre.db.DatabaseHolder
import app.libre.db.obj.LocalPlaylist
import app.libre.extensions.toID
import app.libre.ui.dialogs.PlaylistDisplayItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class CachedPlaylistData(
    val playlist: LocalPlaylist,
    val songCount: Int,
    val rawVideoIds: Set<String>,
    val titleMap: Map<String, List<CanonicalTrack>>,
    val canonicalTracks: List<CanonicalTrack>
)

object LocalPlaylistsCache {
    private val mutex = Mutex()
    private var cachedList: List<CachedPlaylistData> = emptyList()
    @Volatile var isLoaded = false
        private set

    @androidx.annotation.VisibleForTesting
    internal fun setCacheForTesting(items: List<CachedPlaylistData>) {
        cachedList = items
        isLoaded = true
    }

    fun initialize() {
        CoroutineScope(Dispatchers.IO).launch {
            reloadInternal()
        }
    }

    suspend fun reload() {
        reloadInternal()
    }

    private suspend fun reloadInternal() {
        mutex.withLock {
            try {
                val fullRelations = DatabaseHolder.Database.localPlaylistsDao().getAll()
                cachedList = fullRelations.map { relation ->
                    val videoIds = HashSet<String>()
                    val canonicalList = ArrayList<CanonicalTrack>()
                    val tMap = HashMap<String, MutableList<CanonicalTrack>>()

                    for (video in relation.videos) {
                        videoIds.add(video.videoId)
                        val canonical = DuplicateAudioMatcher.resolveCanonicalTrackSync(video.toStreamItem())
                        canonicalList.add(canonical)
                        if (canonical.cleanTitle.isNotEmpty()) {
                            tMap.getOrPut(canonical.cleanTitle) { ArrayList() }.add(canonical)
                        }
                    }

                    val latestSongThumb = relation.videos.lastOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl
                    val effectiveThumb = latestSongThumb ?: relation.playlist.thumbnailUrl.orEmpty()
                    val effectivePlaylist = relation.playlist.copy(thumbnailUrl = effectiveThumb)

                    CachedPlaylistData(
                        playlist = effectivePlaylist,
                        songCount = relation.videos.size,
                        rawVideoIds = videoIds,
                        titleMap = tMap,
                        canonicalTracks = canonicalList
                    )
                }
                isLoaded = true
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    /**
     * Instantly retrieves a cached playlist and its streams from RAM in 0.001ms if loaded.
     */
    fun getCachedPlaylist(playlistId: String): Playlist? {
        if (!isLoaded) return null
        val cached = cachedList.firstOrNull { it.playlist.id.toString() == playlistId } ?: return null
        return Playlist(
            name = cached.playlist.name,
            description = cached.playlist.description,
            thumbnailUrl = cached.playlist.thumbnailUrl,
            videos = cached.songCount,
            relatedStreams = cached.canonicalTracks.map { it.originalItem }
        )
    }

    /**
     * Checks if a song is already in any local playlist by exact videoId/URL match
     * (never cross-matches YouTube vs JioSaavn solely by title/album).
     */
    fun isSongInAnyPlaylist(streamItem: StreamItem): Boolean {
        val list = cachedList
        if (list.isEmpty()) return false
        val targetVideoId = streamItem.url?.toID().orEmpty()
        if (targetVideoId.isEmpty()) return false

        return list.any { it.rawVideoIds.contains(targetVideoId) }
    }

    /**
     * Instantly returns display items with exact videoId duplicate status from RAM.
     */
    fun getDisplayItemsSync(targetStreams: List<StreamItem>): List<PlaylistDisplayItem> {
        val list = cachedList
        if (list.isEmpty() || targetStreams.isEmpty()) return emptyList()

        val targetIds = targetStreams.mapNotNull { it.url?.toID()?.takeIf(String::isNotEmpty) }

        return list.map { cached ->
            val isDuplicate = targetIds.any { cached.rawVideoIds.contains(it) }
            PlaylistDisplayItem(
                playlist = cached.playlist,
                songCount = cached.songCount,
                isAlreadyInPlaylist = isDuplicate
            )
        }
    }
}
