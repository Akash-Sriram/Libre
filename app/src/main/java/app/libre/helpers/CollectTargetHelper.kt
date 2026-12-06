package app.libre.helpers

import app.libre.api.PlaylistsHelper
import app.libre.api.obj.StreamItem
import app.libre.constants.PreferenceKeys
import app.libre.extensions.toID

/**
 * Manages the optional sticky target playlist used by the Collect assistant
 * so users can 1-tap add search results to a chosen playlist or ask every time.
 */
object CollectTargetHelper {
    data class TargetPlaylist(val id: String, val name: String)

    fun getTargetPlaylist(): TargetPlaylist? {
        val id = PreferenceHelper.getString(PreferenceKeys.ACTIVE_COLLECT_PLAYLIST_ID, "")
        val name = PreferenceHelper.getString(PreferenceKeys.ACTIVE_COLLECT_PLAYLIST_NAME, "")
        return if (id.isNotBlank() && name.isNotBlank()) TargetPlaylist(id, name) else null
    }

    fun setTargetPlaylist(id: String?, name: String?) {
        PreferenceHelper.putString(PreferenceKeys.ACTIVE_COLLECT_PLAYLIST_ID, id.orEmpty())
        PreferenceHelper.putString(PreferenceKeys.ACTIVE_COLLECT_PLAYLIST_NAME, name.orEmpty())
    }

    suspend fun quickAddToTarget(item: StreamItem): TargetPlaylist? {
        val target = getTargetPlaylist() ?: return null
        val playlists = runCatching { PlaylistsHelper.getPlaylists() }.getOrDefault(emptyList())
        val stillExists = playlists.any { it.id == target.id }
        if (!stillExists) {
            setTargetPlaylist(null, null)
            return null
        }
        val normalizedItem = item.copy(url = item.url?.toID() ?: item.url)
        PlaylistsHelper.addToPlaylist(target.id, normalizedItem)
        LocalPlaylistsCache.reload()
        return target
    }
}
