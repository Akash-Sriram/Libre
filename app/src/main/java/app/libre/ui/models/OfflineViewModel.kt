package app.libre.ui.models

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.libre.api.obj.StreamItem
import app.libre.db.obj.LocalPlayStats
import app.libre.helpers.LocalAudioMatcher
import app.libre.helpers.LocalPlayStatsHelper
import app.libre.helpers.OfflineLibraryHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class OfflineUiState(
    val tracks: List<StreamItem> = emptyList(),
    val searchHaystacks: Map<String, String> = emptyMap(),
    val curatedIds: Set<String> = emptySet(),
    val modifiedTimestamps: Map<String, Long> = emptyMap(),
    val playStats: Map<String, LocalPlayStats> = emptyMap(),
    val isLoading: Boolean = false,
    val isLoaded: Boolean = false
)

/**
 * Owns offline library snapshot, search index, and playback stats for
 * [app.libre.ui.fragments.OfflineFragment], decoupling the UI from storage singletons.
 */
class OfflineViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(OfflineUiState())
    val uiState: StateFlow<OfflineUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            var lastVersion = LocalAudioMatcher.scanVersion.value
            LocalAudioMatcher.scanVersion.collect { version ->
                if (version != lastVersion || !_uiState.value.isLoaded) {
                    lastVersion = version
                    loadOfflineTracks()
                }
            }
        }
        viewModelScope.launch {
            var lastStatsVersion = LocalPlayStatsHelper.statsVersion.value
            LocalPlayStatsHelper.statsVersion.collect { statsVer ->
                if (statsVer != lastStatsVersion && _uiState.value.tracks.isNotEmpty()) {
                    lastStatsVersion = statsVer
                    val updatedStats = LocalPlayStatsHelper.loadPlayStatsMap()
                    _uiState.update { it.copy(playStats = updatedStats) }
                }
            }
        }
    }

    fun refreshIfNeeded() {
        if (_uiState.value.tracks.isEmpty() && LocalAudioMatcher.indexedTrackCount > 0) {
            loadOfflineTracks()
        }
    }

    private var loadJob: kotlinx.coroutines.Job? = null

    fun loadOfflineTracks() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            if (_uiState.value.tracks.isEmpty() && !_uiState.value.isLoaded) {
                _uiState.update { it.copy(isLoading = true) }
            }
            val loaded = withContext(Dispatchers.IO) {
                val all = LocalAudioMatcher.getAllOfflineStreamItems()
                val curated = LocalAudioMatcher.getCuratedPlaylistTrackIds()
                val times = LocalAudioMatcher.getOfflineModifiedTimestamps()
                val stats = LocalPlayStatsHelper.loadPlayStatsMap()
                OfflineUiState(
                    tracks = all,
                    searchHaystacks = _uiState.value.searchHaystacks,
                    curatedIds = curated,
                    modifiedTimestamps = times,
                    playStats = stats,
                    isLoading = false,
                    isLoaded = true
                )
            }
            _uiState.value = loaded

            if (loaded.tracks.isNotEmpty() && _uiState.value.searchHaystacks.isEmpty()) {
                kotlinx.coroutines.delay(1500L)
                val haystacks = withContext(Dispatchers.IO) {
                    OfflineLibraryHelper.buildSearchHaystacks(loaded.tracks)
                }
                _uiState.update { it.copy(searchHaystacks = haystacks) }
            }
        }
    }

    fun rescanLibrary(context: Context, onComplete: () -> Unit = {}) {
        _uiState.update { it.copy(isLoading = true) }
        LocalAudioMatcher.rescanOfflineLibrary(context.applicationContext) {
            loadOfflineTracks()
            onComplete()
        }
    }
}
