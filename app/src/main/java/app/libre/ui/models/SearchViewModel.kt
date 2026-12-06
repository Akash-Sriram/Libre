package app.libre.ui.models

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.libre.api.MediaServiceRepository
import app.libre.db.DatabaseHolder
import app.libre.enums.SearchDataType
import app.libre.helpers.LocalAudioMatcher
import app.libre.obj.SearchDataItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn
import java.util.Locale

class SearchViewModel : ViewModel() {
    data class Result(
        val historyList: List<SearchDataItem>? = null,
        val suggestionList: List<SearchDataItem>? = null,
    )

    private val searchQuery = MutableStateFlow<String?>(null)
    private val sharingStarted = SharingStarted.WhileSubscribed(replayExpirationMillis = 0L)

    private val isSearchSuggestionEnabled = flow {
        emit(true)
    }
        .stateIn(viewModelScope, sharingStarted, true)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val searchHistoryList = DatabaseHolder.Database.searchHistoryDao()
        .getAllNewestFirstFlow()
        .mapLatest { it.map { item -> item.query } }
        .stateIn(viewModelScope, sharingStarted, emptyList())

    /**
     * Emits a [Pair] of ([SearchDataType.HISTORY] and matching history entries).
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val filteredSearchHistory = combine(searchQuery, searchHistoryList) { query, list ->
        SearchDataType.HISTORY to filterHistoryItems(list, query, MAX_FILTERED_SEARCH_HISTORY)
    }

    /**
     * Immediate local track & playlist suggestions so typing filters instantly even offline
     * or before debounced online suggestions arrive.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val localSearchSuggestions = searchQuery.mapLatest { query ->
        val q = query?.trim().orEmpty()
        if (q.isEmpty()) return@mapLatest emptyList<String>()

        val playlistNames = try {
            DatabaseHolder.Database.localPlaylistsDao().getAll()
                .asSequence()
                .map { it.playlist.name }
                .filter { LocalAudioMatcher.matchesFoldedQuery(it, q) }
                .take(3)
                .toList()
        } catch (_: Exception) {
            emptyList()
        }

        val trackMatches = try {
            LocalAudioMatcher.searchLocalTracks(q, limit = MAX_LOCAL_SUGGESTIONS)
                .flatMap { track ->
                    listOfNotNull(
                        track.title?.takeIf { LocalAudioMatcher.matchesFoldedQuery(it, q) },
                        track.uploaderName?.takeIf { LocalAudioMatcher.matchesFoldedQuery(it, q) }
                    )
                }
        } catch (_: Exception) {
            emptyList()
        }

        mergeSuggestionLists(playlistNames, trackMatches, emptyList(), MAX_LOCAL_SUGGESTIONS)
    }

    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    private val debouncedQuery = searchQuery.debounce(250)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val onlineSearchSuggestions =
        combine(debouncedQuery, isSearchSuggestionEnabled) { query, suggestionsEnabled ->
            if (!suggestionsEnabled || query.isNullOrBlank()) {
                return@combine emptyList<String>()
            }
            try {
                MediaServiceRepository.instance.getSuggestions(query)
            } catch (e: Exception) {
                Log.e("failed to fetch suggestions", e.stackTraceToString())
                emptyList()
            }
        }

    private val combinedSuggestions = combine(
        searchQuery,
        localSearchSuggestions,
        onlineSearchSuggestions
    ) { query, localList, onlineList ->
        if (query.isNullOrBlank()) {
            SearchDataType.SUGGESTION to emptyList()
        } else {
            val merged = mergeSuggestionLists(localList, onlineList, emptyList(), MAX_TOTAL_SUGGESTIONS)
            SearchDataType.SUGGESTION to merged
        }
    }

    /**
     * Get filtered search history and search suggestions combined. Both history and suggestion
     * streams update concurrently so local/history matches appear immediately while online results
     * merge in cleanly.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val searchSuggestions = merge(filteredSearchHistory, combinedSuggestions)
        .runningFold(Result()) { prev, new ->
            when (new.first) {
                SearchDataType.HISTORY -> {
                    prev.copy(
                        historyList = new.second.map {
                            SearchDataItem(it, SearchDataType.HISTORY)
                        }
                    )
                }

                SearchDataType.SUGGESTION -> {
                    prev.copy(
                        suggestionList = new.second.map {
                            SearchDataItem(it, SearchDataType.SUGGESTION)
                        }
                    )
                }
            }
        }.flowOn(Dispatchers.IO)

    @OptIn(ExperimentalCoroutinesApi::class)
    val shouldShowEmptyHistoryMessage = combine(
        searchHistoryList,
        searchQuery
    ) { histories, query ->
        histories.isEmpty() && query.isNullOrBlank()
    }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, sharingStarted, true)

    fun setQuery(query: String?) {
        this.searchQuery.value = query
    }

    companion object {
        private const val MAX_FILTERED_SEARCH_HISTORY = 8
        private const val MAX_LOCAL_SUGGESTIONS = 6
        private const val MAX_TOTAL_SUGGESTIONS = 14

        /**
         * Filters full search [history] using case-insensitive, substring, and transliteration-folded
         * matching before capping results to [limit].
         */
        fun filterHistoryItems(
            history: List<String>,
            rawQuery: String?,
            limit: Int = MAX_FILTERED_SEARCH_HISTORY
        ): List<String> {
            val q = rawQuery?.trim().orEmpty()
            if (q.isEmpty()) return history
            return history.asSequence()
                .filter { LocalAudioMatcher.matchesFoldedQuery(it, q) }
                .take(limit)
                .toList()
        }

        /**
         * Merges local and online suggestion candidates into one case-insensitively deduplicated list.
         */
        fun mergeSuggestionLists(
            first: List<String>,
            second: List<String>,
            third: List<String>,
            limit: Int = MAX_TOTAL_SUGGESTIONS
        ): List<String> {
            val seen = HashSet<String>()
            val merged = ArrayList<String>(limit)
            for (list in listOf(first, second, third)) {
                for (raw in list) {
                    val clean = raw.trim()
                    if (clean.isEmpty()) continue
                    if (seen.add(clean.lowercase(Locale.US))) {
                        merged.add(clean)
                        if (merged.size >= limit) return merged
                    }
                }
            }
            return merged
        }
    }
}