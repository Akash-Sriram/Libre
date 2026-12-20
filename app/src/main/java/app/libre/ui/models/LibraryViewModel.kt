package app.libre.ui.models

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.libre.api.PlaylistsHelper
import app.libre.api.obj.Playlists
import app.libre.db.DatabaseHolder
import app.libre.db.obj.PlaylistBookmark
import app.libre.helpers.LocalSearchText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class LibraryUiState(
    val playlists: List<Playlists> = emptyList(),
    val bookmarks: List<PlaylistBookmark> = emptyList(),
    val hasLoadedPlaylists: Boolean = false,
    val playlistsError: Boolean = false
)

/**
 * Owns playlist & bookmark loading and filtering for [app.libre.ui.fragments.LibraryFragment],
 * keeping direct DAO / matcher calls out of the Fragment.
 */
class LibraryViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(LibraryUiState())
    val uiState: StateFlow<LibraryUiState> = _uiState.asStateFlow()

    fun refreshAll() {
        fetchPlaylists()
        fetchBookmarks()
    }

    fun fetchPlaylists() {
        viewModelScope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    PlaylistsHelper.getPlaylists()
                }
            }
            result.onSuccess { playlists ->
                _uiState.update {
                    it.copy(
                        playlists = playlists,
                        hasLoadedPlaylists = true,
                        playlistsError = false
                    )
                }
            }.onFailure { e ->
                Log.e("LibraryViewModel", e.toString())
                _uiState.update { it.copy(playlistsError = true) }
            }
        }
    }

    fun fetchBookmarks() {
        viewModelScope.launch {
            val bookmarks = withContext(Dispatchers.IO) {
                runCatching {
                    DatabaseHolder.Database.playlistBookmarkDao().getAll()
                }.getOrDefault(emptyList())
            }
            _uiState.update { it.copy(bookmarks = bookmarks) }
        }
    }

    fun clearPlaylistsError() {
        _uiState.update { it.copy(playlistsError = false) }
    }

    fun filterPlaylists(query: String?): List<Playlists> {
        val q = query?.trim().orEmpty()
        val all = _uiState.value.playlists
        if (q.isEmpty()) return all
        return all.filter {
            LocalSearchText.matchesFoldedQuery(
                "${it.name.orEmpty()} ${it.shortDescription.orEmpty()}",
                q
            )
        }
    }

    fun filterBookmarks(query: String?): List<PlaylistBookmark> {
        val q = query?.trim().orEmpty()
        val all = _uiState.value.bookmarks
        if (q.isEmpty()) return all
        return all.filter {
            LocalSearchText.matchesFoldedQuery(
                "${it.playlistName.orEmpty()} ${it.uploader.orEmpty()}",
                q
            )
        }
    }

    suspend fun getPlaylistsForPicker(): List<Playlists> = withContext(Dispatchers.IO) {
        runCatching { PlaylistsHelper.getPlaylists() }.getOrDefault(emptyList())
    }
}
