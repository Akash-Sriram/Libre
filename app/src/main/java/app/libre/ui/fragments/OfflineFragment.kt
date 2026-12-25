package app.libre.ui.fragments

import android.content.res.Configuration
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.GridLayoutManager
import app.libre.R
import app.libre.api.PlaylistsHelper
import app.libre.api.obj.StreamItem
import app.libre.databinding.FragmentOfflineBinding
import app.libre.db.obj.LocalPlayStats
import app.libre.extensions.addSpringTouchFeedback
import app.libre.extensions.ceilHalf
import app.libre.extensions.dpToPx
import app.libre.extensions.toID
import app.libre.helpers.NavigationHelper
import app.libre.helpers.OfflineLibraryHelper
import app.libre.helpers.OfflinePivot
import app.libre.parcelable.PlayerData
import app.libre.ui.adapters.OfflineGroupAdapter
import app.libre.ui.adapters.OfflineGroupEntry
import app.libre.ui.adapters.OfflineHomeAdapter
import app.libre.ui.adapters.OfflineHomeRow
import app.libre.ui.adapters.PlaylistAdapter
import app.libre.ui.adapters.PlaylistItem
import app.libre.ui.base.DynamicLayoutManagerFragment
import app.libre.ui.extensions.animatePaddingBottom
import app.libre.ui.models.CommonPlayerViewModel
import app.libre.ui.models.OfflineViewModel
import app.libre.ui.models.PlaylistViewModel
import app.libre.util.PlayingQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Pure local-only player home screen (Tab 0: Offline).
 * Ultra-minimalist edge-to-edge list with zero online chrome or badge noise.
 */
class OfflineFragment : DynamicLayoutManagerFragment(R.layout.fragment_offline) {

    private var _binding: FragmentOfflineBinding? = null
    private val binding get() = _binding!!

    private val commonPlayerViewModel: CommonPlayerViewModel by activityViewModels()
    private val playlistViewModel: PlaylistViewModel by activityViewModels()
    private val offlineViewModel: OfflineViewModel by viewModels()

    private var allTracks: List<StreamItem> = emptyList()
    private var trackSearchHaystacks: Map<String, String> = emptyMap()
    private var curatedIds: Set<String> = emptySet()
    private var modifiedTimestamps: Map<String, Long> = emptyMap()
    private var playStatsMap: Map<String, LocalPlayStats> = emptyMap()
    private var offlinePivot = OfflinePivot.HOME
    private var inLibraryMode = false
    private var offlineSortOrder = app.libre.helpers.OfflineSortOrder.TITLE_AZ
    private var selectedGroup: OfflineGroupEntry? = null
    private var renderJob: Job? = null
    private var shuffleJob: Job? = null
    private var lastRenderedQuery: String? = null

    private lateinit var homeAdapter: OfflineHomeAdapter
    private lateinit var trackAdapter: PlaylistAdapter
    private lateinit var groupAdapter: OfflineGroupAdapter
    private lateinit var tileAdapter: app.libre.ui.adapters.OfflineLibraryTileAdapter
    private var groupBackCallback: OnBackPressedCallback? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getString(KEY_OFFLINE_PIVOT)?.let { raw ->
            offlinePivot = runCatching { OfflinePivot.valueOf(raw) }.getOrDefault(OfflinePivot.HOME)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_OFFLINE_PIVOT, offlinePivot.name)
    }

    override fun setLayoutManagers(gridItems: Int) {
        updateRecyclerLayoutManager(gridItems)
    }

    private fun updateRecyclerLayoutManager(baseGridItems: Int? = null) {
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val g = baseGridItems ?: resources.getInteger(
            if (isLandscape) R.integer.grid_items_landscape else R.integer.grid_items
        )
        val recView = _binding?.offlineRecView ?: return
        val span = if (::tileAdapter.isInitialized && recView.adapter === tileAdapter) 3 else g.ceilHalf()
        val existing = recView.layoutManager as? GridLayoutManager
        val lm = existing ?: GridLayoutManager(context, span).also { recView.layoutManager = it }
        if (lm.spanCount != span) {
            lm.spanCount = span
        }
        lm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int {
                if (recView.adapter === homeAdapter &&
                    position in 0 until homeAdapter.currentList.size &&
                    homeAdapter.getItemViewType(position) != OfflineHomeAdapter.VIEW_TYPE_TRACK
                ) {
                    return lm.spanCount
                }
                return 1
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        _binding = FragmentOfflineBinding.bind(view)
        super.onViewCreated(view, savedInstanceState)

        homeAdapter = OfflineHomeAdapter { clicked, queueList ->
            playLocalQueue(clicked, queueList)
        }
        trackAdapter = PlaylistAdapter(
            playlistId = PlaylistsHelper.OFFLINE_PLAYLIST_ID,
            isLocalPlaylist = true,
            showSourceBadge = false
        ) { clicked ->
            val currentTracks = trackAdapter.currentList.map { it.item }
            playLocalQueue(clicked, currentTracks)
        }
        groupAdapter = OfflineGroupAdapter { entry ->
            selectedGroup = entry
            renderCurrentView()
        }

        binding.offlineRecView.setHasFixedSize(false)
        binding.offlineRecView.itemAnimator = null
        binding.offlineRecView.adapter = homeAdapter

        tileAdapter = app.libre.ui.adapters.OfflineLibraryTileAdapter(
            listOf(
                app.libre.ui.adapters.OfflineLibraryTile(OfflinePivot.TRACKS, R.string.offline_tab_tracks, R.drawable.ic_audio),
                app.libre.ui.adapters.OfflineLibraryTile(OfflinePivot.ALBUMS, R.string.offline_tab_albums, R.drawable.ic_album),
                app.libre.ui.adapters.OfflineLibraryTile(OfflinePivot.ARTISTS, R.string.offline_tab_artists, R.drawable.ic_person),
                app.libre.ui.adapters.OfflineLibraryTile(OfflinePivot.FOLDERS, R.string.offline_tab_folders, R.drawable.ic_download_folder),
                app.libre.ui.adapters.OfflineLibraryTile(OfflinePivot.GENRES, R.string.offline_browse_genres, R.drawable.ic_playlist),
                app.libre.ui.adapters.OfflineLibraryTile(OfflinePivot.YEARS, R.string.offline_browse_years, R.drawable.ic_history),
                app.libre.ui.adapters.OfflineLibraryTile(OfflinePivot.FAVORITES, R.string.offline_section_favorites, R.drawable.ic_hearted)
            )
        ) { tile ->
            offlinePivot = tile.pivot
            selectedGroup = null
            renderCurrentView()
        }

        binding.btnOfflineShuffle.addSpringTouchFeedback()
        binding.btnOfflineSearch.addSpringTouchFeedback()

        binding.btnOfflineShuffle.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            if (shuffleJob?.isActive == true) return@setOnClickListener
            val query = playlistViewModel.searchQuery.value
            val activeGroup = selectedGroup
            val activePivot = offlinePivot
            val snapshot = allTracks
            val haystacks = trackSearchHaystacks
            val curated = curatedIds
            val timestamps = modifiedTimestamps
            val statsSnapshot = playStatsMap
            if (snapshot.isEmpty()) return@setOnClickListener

            shuffleJob = viewLifecycleOwner.lifecycleScope.launch {
                val (cleanedStart, queueItems) = withContext(Dispatchers.Default) {
                    val sourceTracks = if (activeGroup != null || !query.isNullOrBlank() ||
                        activePivot == OfflinePivot.RECENT || activePivot == OfflinePivot.LOCAL_ONLY ||
                        activePivot == OfflinePivot.FAVORITES
                    ) {
                        OfflineLibraryHelper.filterTrackList(
                            snapshot, activePivot, activeGroup, curated, timestamps, query, haystacks, statsSnapshot
                        )
                    } else {
                        snapshot
                    }
                    if (sourceTracks.isEmpty()) return@withContext null
                    val shuffled = PlayingQueue.smartShuffleList(sourceTracks)
                    val prepared = prepareOfflineQueue(shuffled)
                    prepared.first() to prepared
                } ?: return@launch

                if (_binding == null) return@launch
                launchPreparedQueue(cleanedStart, queueItems)
            }
        }

        binding.btnOfflineSearch.setOnClickListener {
            (parentFragment as? HomeHostFragment)?.toggleOfflineFilter()
        }

        val backCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                if (selectedGroup != null) {
                    selectedGroup = null
                    renderCurrentView()
                } else if (inLibraryMode && offlinePivot != OfflinePivot.HOME) {
                    offlinePivot = OfflinePivot.HOME
                    renderCurrentView()
                }
            }
        }
        groupBackCallback = backCallback
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, backCallback)

        binding.offlineGroupHeader.setOnClickListener {
            if (selectedGroup != null) {
                selectedGroup = null
            } else {
                offlinePivot = OfflinePivot.HOME
            }
            renderCurrentView()
        }

        binding.offlinePivotChips.check(
            if (inLibraryMode) R.id.chip_offline_library else R.id.chip_offline_home
        )

        binding.offlinePivotChips.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            inLibraryMode = checkedId == R.id.chip_offline_library
            offlinePivot = OfflinePivot.HOME
            selectedGroup = null
            renderCurrentView()
        }

        playlistViewModel.searchQuery.observe(viewLifecycleOwner) {
            renderCurrentView()
        }

        val updateBottomPadding = {
            val b = _binding
            if (b != null) {
                val isMini = commonPlayerViewModel.isMiniPlayerVisible.value == true
                val bottomOffset = commonPlayerViewModel.bottomNavOffsetPx.value ?: 0
                val navInset = if (bottomOffset > 0) 0 else (commonPlayerViewModel.systemBarInsets.value?.bottom ?: 0)
                val fabBottom = if (isMini) (88f.dpToPx() + navInset) else (16f.dpToPx() + navInset)
                val targetPad = if (isMini) (196f.dpToPx() + navInset) else (144f.dpToPx() + navInset)
                b.offlineRecView.animatePaddingBottom(targetPad)
                (b.offlineFabStack.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.let { lp ->
                    if (lp.bottomMargin != fabBottom) {
                        lp.bottomMargin = fabBottom
                        b.offlineFabStack.layoutParams = lp
                    }
                }
            }
        }
        updateBottomPadding()
        commonPlayerViewModel.isMiniPlayerVisible.observe(viewLifecycleOwner) { updateBottomPadding() }
        commonPlayerViewModel.systemBarInsets.observe(viewLifecycleOwner) { updateBottomPadding() }
        commonPlayerViewModel.bottomNavOffsetPx.observe(viewLifecycleOwner) { updateBottomPadding() }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                var lastRenderedState: app.libre.ui.models.OfflineUiState? = null
                offlineViewModel.uiState.collect { state ->
                    val b = _binding ?: return@collect
                    allTracks = state.tracks
                    trackSearchHaystacks = state.searchHaystacks
                    curatedIds = state.curatedIds
                    modifiedTimestamps = state.modifiedTimestamps
                    playStatsMap = state.playStats
                    b.btnOfflineShuffle.isVisible = state.tracks.isNotEmpty()
                    b.btnOfflineShuffle.contentDescription = if (state.tracks.isNotEmpty()) {
                        "${getString(R.string.shuffle_all)} · ${state.tracks.size}"
                    } else {
                        getString(R.string.shuffle_all)
                    }
                    b.offlineProgress.isVisible = (state.isLoading || app.libre.helpers.LocalAudioMatcher.isScanning) && state.tracks.isEmpty()
                    if (state.isLoaded) {
                        b.nothingHere.isVisible = !state.isLoading && !app.libre.helpers.LocalAudioMatcher.isScanning && state.tracks.isEmpty()
                        val prev = lastRenderedState
                        val onlyHaystacksUpdated = prev != null &&
                            prev.isLoaded &&
                            prev.tracks === state.tracks &&
                            prev.curatedIds == state.curatedIds &&
                            prev.modifiedTimestamps == state.modifiedTimestamps &&
                            prev.playStats == state.playStats &&
                            playlistViewModel.searchQuery.value.isNullOrBlank()
                        if (!onlyHaystacksUpdated) {
                            lastRenderedState = state
                            renderCurrentView()
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        offlineViewModel.refreshIfNeeded()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun prepareOfflineQueue(tracks: List<StreamItem>): List<StreamItem> =
        tracks.map { item ->
            val clean = item.url?.toID() ?: item.url
            item.copy(url = clean, source = item.source ?: "offline")
        }

    private fun playLocalQueue(startItem: StreamItem, list: List<StreamItem>) {
        viewLifecycleOwner.lifecycleScope.launch {
            val (cleanedStart, queueItems) = withContext(Dispatchers.Default) {
                val cleanId = startItem.url.orEmpty().toID()
                val items = prepareOfflineQueue(list)
                val start = startItem.copy(url = cleanId, source = startItem.source ?: "offline")
                start to items
            }
            if (_binding == null) return@launch
            launchPreparedQueue(cleanedStart, queueItems)
        }
    }

    private fun launchBackgroundMix(buildMix: () -> List<StreamItem>) {
        if (shuffleJob?.isActive == true) return
        shuffleJob = viewLifecycleOwner.lifecycleScope.launch {
            val prepared = withContext(Dispatchers.Default) {
                val mix = buildMix()
                if (mix.isEmpty()) return@withContext null
                val items = prepareOfflineQueue(mix)
                items.first() to items
            } ?: return@launch
            if (_binding == null) return@launch
            launchPreparedQueue(prepared.first, prepared.second)
        }
    }

    private fun launchPreparedQueue(cleanedStart: StreamItem, queueItems: List<StreamItem>) {
        val cleanId = cleanedStart.url.orEmpty().toID()
        PlayingQueue.setStreams(queueItems, cleanedStart)
        NavigationHelper.navigateVideo(
            requireContext(),
            playerData = PlayerData(
                videoId = cleanId,
                playlistId = PlaylistsHelper.OFFLINE_PLAYLIST_ID,
                isOffline = true,
                keepQueue = true,
                source = "offline"
            ),
            audioOnlyPlayerRequested = true
        )
    }

    private fun pivotDisplayName(pivot: OfflinePivot): String = when (pivot) {
        OfflinePivot.ALBUMS -> getString(R.string.offline_tab_albums)
        OfflinePivot.ARTISTS -> getString(R.string.offline_tab_artists)
        OfflinePivot.FOLDERS -> getString(R.string.offline_tab_folders)
        OfflinePivot.GENRES -> getString(R.string.offline_browse_genres)
        OfflinePivot.YEARS -> getString(R.string.offline_browse_years)
        OfflinePivot.FAVORITES -> getString(R.string.offline_section_favorites)
        else -> getString(R.string.offline_tab_tracks)
    }

    private fun renderCurrentView() {
        val b = _binding ?: return
        renderJob?.cancel()
        val query = playlistViewModel.searchQuery.value
        val activeGroup = selectedGroup
        groupBackCallback?.isEnabled = activeGroup != null || (inLibraryMode && offlinePivot != OfflinePivot.HOME)

        val trimmedQuery = query?.trim().orEmpty()
        if (inLibraryMode && offlinePivot == OfflinePivot.HOME && trimmedQuery.isEmpty() && activeGroup == null) {
            b.offlineGroupHeader.isGone = true
            b.nothingHere.isGone = true
            if (b.offlineRecView.adapter !== tileAdapter) {
                b.offlineRecView.adapter = tileAdapter
            }
            updateRecyclerLayoutManager()
            return
        }

        if (!inLibraryMode && offlinePivot == OfflinePivot.HOME && trimmedQuery.isEmpty() && activeGroup == null) {
            b.offlineGroupHeader.isGone = true
            if (b.offlineRecView.adapter !== homeAdapter) {
                b.offlineRecView.adapter = homeAdapter
            }
            updateRecyclerLayoutManager()
            renderJob = viewLifecycleOwner.lifecycleScope.launch {
                val rows = withContext(Dispatchers.Default) {
                    val sections = OfflineLibraryHelper.buildHomeSections(
                        tracks = allTracks,
                        playStats = playStatsMap,
                        modifiedTimestamps = modifiedTimestamps,
                        maxQuickItems = 12
                    )
                    buildList {
                        val rediscover = OfflineLibraryHelper.buildRediscoverTracks(
                            tracks = sections.allTracks,
                            playStats = playStatsMap,
                            recent = sections.recent,
                            mostPlayed = sections.mostPlayed,
                            limit = 10
                        )
                        if (rediscover.isNotEmpty()) {
                            add(
                                OfflineHomeRow.Header(
                                    id = "rediscover",
                                    title = getString(R.string.offline_section_rediscover)
                                )
                            )
                            add(OfflineHomeRow.HorizontalShelf("rediscover", rediscover, rediscover))
                        }

                        if (sections.allTracks.isNotEmpty()) {
                            add(
                                OfflineHomeRow.QuickMixes(
                                    onTrackMix = {
                                        launchBackgroundMix {
                                            OfflineLibraryHelper.buildSmartTrackMix(sections.allTracks, playStatsMap)
                                        }
                                    },
                                    onAlbumMix = {
                                        launchBackgroundMix {
                                            val albums = OfflineLibraryHelper.buildGroups(
                                                sections.allTracks,
                                                OfflinePivot.ALBUMS,
                                                null
                                            )
                                            albums.randomOrNull()?.tracks.orEmpty()
                                        }
                                    },
                                    onDecadeMix = {
                                        launchBackgroundMix {
                                            OfflineLibraryHelper.buildDecadeMix(sections.allTracks)
                                        }
                                    }
                                )
                            )
                        }

                        if (sections.favorites.isNotEmpty()) {
                            add(
                                OfflineHomeRow.Header(
                                    id = "favorites",
                                    title = getString(R.string.offline_section_favorites),
                                    trailingLabel = getString(R.string.play_all)
                                ) {
                                    playLocalQueue(sections.favorites.first(), sections.favorites)
                                }
                            )
                            add(OfflineHomeRow.HorizontalShelf("favorites", sections.favorites, sections.favorites, isGridTrackRows = true))
                        }

                        if (sections.recent.isNotEmpty()) {
                            add(
                                OfflineHomeRow.Header(
                                    id = "recent",
                                    title = getString(R.string.offline_section_recent),
                                    trailingLabel = getString(R.string.play_all)
                                ) {
                                    playLocalQueue(sections.recent.first(), sections.recent)
                                }
                            )
                            add(OfflineHomeRow.HorizontalShelf("recent", sections.recent, sections.recent, isGridTrackRows = true))
                        }

                        if (sections.mostPlayed.isNotEmpty()) {
                            val insights = OfflineLibraryHelper.buildListeningInsights(sections.allTracks, playStatsMap)
                            val mins = (insights.totalListenMs / 60_000L).toInt()
                            val timeLabel = if (mins >= 60) "${mins / 60}h ${mins % 60}m" else "${mins}m"
                            val insightsSubtitle = if (insights.totalPlays > 0) {
                                buildString {
                                    append("${insights.totalPlays} plays · $timeLabel")
                                    if (!insights.topArtist.isNullOrBlank()) {
                                        append(" · Top: ${insights.topArtist}")
                                    }
                                }
                            } else {
                                null
                            }
                            add(
                                OfflineHomeRow.Header(
                                    id = "most_played",
                                    title = getString(R.string.offline_section_most_played),
                                    trailingLabel = getString(R.string.play_all),
                                    subtitle = insightsSubtitle
                                ) {
                                    playLocalQueue(sections.mostPlayed.first(), sections.mostPlayed)
                                }
                            )
                            add(OfflineHomeRow.HorizontalShelf("most_played", sections.mostPlayed, sections.mostPlayed, isGridTrackRows = true))
                        }

                        if (sections.recentlyAdded.isNotEmpty()) {
                            add(
                                OfflineHomeRow.Header(
                                    id = "recently_added",
                                    title = getString(R.string.offline_section_recently_added),
                                    trailingLabel = getString(R.string.play_all)
                                ) {
                                    playLocalQueue(sections.recentlyAdded.first(), sections.recentlyAdded)
                                }
                            )
                            add(OfflineHomeRow.HorizontalShelf("recently_added", sections.recentlyAdded, sections.recentlyAdded, isGridTrackRows = true))
                        }
                    }
                }
                val currentBinding = _binding ?: return@launch
                val queryChanged = query != lastRenderedQuery
                lastRenderedQuery = query
                currentBinding.nothingHere.isVisible = allTracks.isEmpty()
                homeAdapter.submitList(rows) {
                    if (queryChanged) {
                        (_binding?.offlineRecView?.layoutManager as? GridLayoutManager)
                            ?.scrollToPositionWithOffset(0, 0)
                    }
                }
            }
            return
        }

        val isGroupPivot = offlinePivot == OfflinePivot.ALBUMS ||
            offlinePivot == OfflinePivot.ARTISTS ||
            offlinePivot == OfflinePivot.FOLDERS ||
            offlinePivot == OfflinePivot.GENRES ||
            offlinePivot == OfflinePivot.YEARS

        if (isGroupPivot && activeGroup == null) {
            if (inLibraryMode) {
                b.offlineGroupHeader.text = "← ${getString(R.string.offline_tab_library)} / ${pivotDisplayName(offlinePivot)}"
                b.offlineGroupHeader.isVisible = true
            } else {
                b.offlineGroupHeader.isGone = true
            }
            groupAdapter.useGridCards = false
            if (b.offlineRecView.adapter !== groupAdapter) {
                b.offlineRecView.adapter = groupAdapter
            }
            updateRecyclerLayoutManager()
            renderJob = viewLifecycleOwner.lifecycleScope.launch {
                val groups = withContext(Dispatchers.Default) {
                    OfflineLibraryHelper.buildGroups(allTracks, offlinePivot, query, trackSearchHaystacks)
                }
                val currentBinding = _binding ?: return@launch
                val queryChanged = query != lastRenderedQuery
                lastRenderedQuery = query
                currentBinding.nothingHere.isVisible = allTracks.isEmpty() || groups.isEmpty()
                groupAdapter.submitList(groups) {
                    if (queryChanged) {
                        (_binding?.offlineRecView?.layoutManager as? GridLayoutManager)
                            ?.scrollToPositionWithOffset(0, 0)
                    }
                }
            }
            return
        }

        if (b.offlineRecView.adapter !== trackAdapter) {
            b.offlineRecView.adapter = trackAdapter
        }
        updateRecyclerLayoutManager()

        if (activeGroup != null) {
            b.offlineGroupHeader.text = "← ${pivotDisplayName(offlinePivot)} / ${activeGroup.title}"
            b.offlineGroupHeader.isVisible = true
        } else if (inLibraryMode && offlinePivot != OfflinePivot.HOME) {
            b.offlineGroupHeader.text = "← ${getString(R.string.offline_tab_library)} / ${pivotDisplayName(offlinePivot)}"
            b.offlineGroupHeader.isVisible = true
        } else {
            b.offlineGroupHeader.isGone = true
        }

        renderJob = viewLifecycleOwner.lifecycleScope.launch {
            val filtered = withContext(Dispatchers.Default) {
                val baseList = OfflineLibraryHelper.filterTrackList(
                    allTracks,
                    offlinePivot,
                    activeGroup,
                    curatedIds,
                    modifiedTimestamps,
                    query,
                    trackSearchHaystacks,
                    playStatsMap
                )
                val sortedList = if (offlinePivot == OfflinePivot.ALBUMS && activeGroup != null) {
                    baseList
                } else {
                    OfflineLibraryHelper.sortTrackList(baseList, offlineSortOrder, modifiedTimestamps)
                }
                sortedList.mapIndexed { index, streamItem -> PlaylistItem(streamItem, index) }
            }
            val currentBinding = _binding ?: return@launch
            val queryChanged = query != lastRenderedQuery
            lastRenderedQuery = query
            currentBinding.nothingHere.isVisible = allTracks.isEmpty() || filtered.isEmpty()
            trackAdapter.submitList(filtered) {
                if (queryChanged) {
                    (_binding?.offlineRecView?.layoutManager as? GridLayoutManager)
                        ?.scrollToPositionWithOffset(0, 0)
                }
            }
        }
    }

    companion object {
        private const val KEY_OFFLINE_PIVOT = "offline_pivot"
    }
}
