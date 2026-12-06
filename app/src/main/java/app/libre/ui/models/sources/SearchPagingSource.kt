package app.libre.ui.models.sources

import androidx.paging.PagingSource
import androidx.paging.PagingState
import app.libre.api.MediaServiceRepository
import app.libre.api.obj.ContentItem
import app.libre.extensions.toID
import app.libre.helpers.LocalAudioMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class SearchPagingSource(
    private val searchQuery: String,
    private val searchFilter: String,
    private val onSearchSuggestion: (Pair<String, Boolean>?) -> Unit
) : PagingSource<String, ContentItem>() {
    override fun getRefreshKey(state: PagingState<String, ContentItem>) = null

    override suspend fun load(params: LoadParams<String>): LoadResult<String, ContentItem> {
        return try {
            if (searchFilter == "local") {
                onSearchSuggestion(null)
                val localOnly = LocalAudioMatcher.searchLocalTracks(searchQuery, limit = 100)
                return LoadResult.Page(localOnly, null, null)
            }

            val result = withContext(Dispatchers.IO) {
                params.key?.let {
                    MediaServiceRepository.instance.getSearchResultsNextPage(
                        searchQuery, searchFilter, it
                    )
                } ?: MediaServiceRepository.instance.getSearchResults(searchQuery, searchFilter)
                    .also {
                        if (it.suggestion.isNullOrEmpty()) onSearchSuggestion(null)
                        else onSearchSuggestion(it.suggestion to it.corrected)
                    }
            }

            val items = result.items.toMutableList()
            val isSongFilter = searchFilter in listOf("music_songs", "songs")
            if (params.key == null && searchQuery.isNotBlank() && isSongFilter) {
                val studioMaster = withContext(Dispatchers.IO) {
                    try {
                        app.libre.api.YtMusicApi.resolveStudioMaster(searchQuery)
                    } catch (_: Exception) { null }
                }
                if (studioMaster != null) {
                    val cleanId = studioMaster.url?.toID().orEmpty()
                    if (cleanId.isNotEmpty()) {
                        items.removeAll { it.url.toID() == cleanId }
                        items.add(0, studioMaster.toContentItem())
                    }
                }
            }

            if (params.key == null && searchQuery.isNotBlank() &&
                searchFilter in listOf("videos", "music_songs", "songs", "jiosaavn", "music_albums", "jiosaavn_albums")
            ) {
                val strictLocalMatches = LocalAudioMatcher.searchLocalTracks(searchQuery, limit = 5)
                    .filter { it.url.startsWith("/") }
                if (strictLocalMatches.isNotEmpty()) {
                    val existingUrls = items.map { it.url }.toHashSet()
                    strictLocalMatches.reversed().forEach { localItem ->
                        if (localItem.url !in existingUrls) {
                            items.add(0, localItem)
                        }
                    }
                }
            }

            LoadResult.Page(items, null, result.nextpage)
        } catch (e: Exception) {
            LoadResult.Error(e)
        }
    }
}
