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
    private var inStatsMode = false
    private var offlineSortOrder = app.libre.helpers.OfflineSortOrder.TITLE_AZ
    private var selectedGroup: OfflineGroupEntry? = null
    private var renderJob: Job? = null
    private var shuffleJob: Job? = null
    private var lastRenderedQuery: String? = null

    private lateinit var homeAdapter: OfflineHomeAdapter
    private lateinit var statsAdapter: app.libre.ui.adapters.OfflineStatsAdapter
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
                if (::statsAdapter.isInitialized && recView.adapter === statsAdapter) {
                    return lm.spanCount
                }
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
        statsAdapter = app.libre.ui.adapters.OfflineStatsAdapter { clicked, queueSource ->
            playLocalQueue(clicked, queueSource)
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
            if (entry.key == SMART_CREATE_KEY) {
                showCreateSmartPlaylistDialog()
            } else {
                selectedGroup = entry
                renderCurrentView()
            }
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
                app.libre.ui.adapters.OfflineLibraryTile(OfflinePivot.FAVORITES, R.string.offline_section_favorites, R.drawable.ic_hearted),
                app.libre.ui.adapters.OfflineLibraryTile(OfflinePivot.SMART_PLAYLISTS, R.string.smart_playlists, R.drawable.ic_playlist)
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
            when {
                inLibraryMode -> R.id.chip_offline_library
                inStatsMode -> R.id.chip_offline_stats
                else -> R.id.chip_offline_home
            }
        )

        binding.offlinePivotChips.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            inLibraryMode = checkedId == R.id.chip_offline_library
            inStatsMode = checkedId == R.id.chip_offline_stats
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
                        consumePendingNavigationIfReady()
                    }
                }
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.libre.helpers.OfflineNavigationBridge.pendingTarget.collect {
                    consumePendingNavigationIfReady()
                }
            }
        }
    }

    private fun consumePendingNavigationIfReady() {
        val target = app.libre.helpers.OfflineNavigationBridge.pendingTarget.value ?: return
        if (allTracks.isEmpty()) return
        app.libre.helpers.OfflineNavigationBridge.pendingTarget.value = null
        inLibraryMode = true
        inStatsMode = false
        offlinePivot = target.pivot
        val groups = OfflineLibraryHelper.buildGroups(allTracks, target.pivot, null)
        val matched = groups.firstOrNull { it.title.equals(target.groupTitle, ignoreCase = true) }
            ?: groups.firstOrNull { it.title.contains(target.groupTitle, ignoreCase = true) || target.groupTitle.contains(it.title, ignoreCase = true) }
        selectedGroup = matched
        _binding?.offlinePivotChips?.check(R.id.chip_offline_library)
        renderCurrentView()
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
        OfflinePivot.SMART_PLAYLISTS -> getString(R.string.smart_playlists)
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

        if (inStatsMode && offlinePivot == OfflinePivot.HOME && trimmedQuery.isEmpty() && activeGroup == null) {
            b.offlineGroupHeader.isGone = true
            if (b.offlineRecView.adapter !== statsAdapter) {
                b.offlineRecView.adapter = statsAdapter
            }
            updateRecyclerLayoutManager()
            renderJob = viewLifecycleOwner.lifecycleScope.launch {
                val rows = withContext(Dispatchers.Default) {
                    val habits = app.libre.helpers.ListeningHabitHelper.computeHabitSummary()
                    val report = app.libre.helpers.ListeningStatsHelper.buildReport(
                        tracks = allTracks,
                        playStats = playStatsMap,
                        habits = habits
                    )
                    buildList {
                        add(
                            app.libre.ui.adapters.OfflineStatsRow.OverviewCard(
                                report = report,
                                onPlayUnheard = {
                                    launchBackgroundMix {
                                        app.libre.util.PlayingQueue.smartShuffleList(report.unheardPool).take(100)
                                    }
                                },
                                onPlayFavorites = {
                                    launchBackgroundMix {
                                        app.libre.util.PlayingQueue.smartShuffleList(report.favoritePool)
                                    }
                                }
                            )
                        )
                        if (report.topArtists.isNotEmpty()) {
                            add(app.libre.ui.adapters.OfflineStatsRow.Header("top_artists", "Top Artists"))
                            report.topArtists.forEachIndexed { idx, g ->
                                val time = app.libre.helpers.ListeningStatsHelper.formatDurationSummary(g.listenMs)
                                add(
                                    app.libre.ui.adapters.OfflineStatsRow.GroupStat(
                                        category = "artist",
                                        rank = idx + 1,
                                        name = g.name,
                                        subtitle = "${g.playCount} plays · $time",
                                        thumbnailUrl = g.thumbnailUrl
                                    ) {
                                        app.libre.ui.sheets.OfflineGroupBottomSheet.newInstance(
                                            OfflinePivot.ARTISTS,
                                            g.name
                                        ).show(childFragmentManager, app.libre.ui.sheets.OfflineGroupBottomSheet::class.java.name)
                                    }
                                )
                            }
                        }
                        if (report.topAlbums.isNotEmpty()) {
                            add(app.libre.ui.adapters.OfflineStatsRow.Header("top_albums", "Top Albums"))
                            report.topAlbums.forEachIndexed { idx, g ->
                                val time = app.libre.helpers.ListeningStatsHelper.formatDurationSummary(g.listenMs)
                                add(
                                    app.libre.ui.adapters.OfflineStatsRow.GroupStat(
                                        category = "album",
                                        rank = idx + 1,
                                        name = g.name,
                                        subtitle = "${g.playCount} plays · $time",
                                        thumbnailUrl = g.thumbnailUrl
                                    ) {
                                        app.libre.ui.sheets.OfflineGroupBottomSheet.newInstance(
                                            OfflinePivot.ALBUMS,
                                            g.name
                                        ).show(childFragmentManager, app.libre.ui.sheets.OfflineGroupBottomSheet::class.java.name)
                                    }
                                )
                            }
                        }
                        if (report.topGenres.isNotEmpty()) {
                            add(app.libre.ui.adapters.OfflineStatsRow.Header("top_genres", "Top Genres"))
                            report.topGenres.forEachIndexed { idx, g ->
                                add(
                                    app.libre.ui.adapters.OfflineStatsRow.GroupStat(
                                        category = "genre",
                                        rank = idx + 1,
                                        name = g.name,
                                        subtitle = "${g.playCount} plays"
                                    ) {
                                        app.libre.helpers.OfflineNavigationBridge.requestOpenGroup(OfflinePivot.GENRES, g.name)
                                    }
                                )
                            }
                        }
                        if (report.topDecades.isNotEmpty()) {
                            add(app.libre.ui.adapters.OfflineStatsRow.Header("top_decades", "Top Eras"))
                            report.topDecades.forEachIndexed { idx, g ->
                                add(
                                    app.libre.ui.adapters.OfflineStatsRow.GroupStat(
                                        category = "decade",
                                        rank = idx + 1,
                                        name = g.name,
                                        subtitle = "${g.playCount} plays"
                                    ) {
                                        app.libre.helpers.OfflineNavigationBridge.requestOpenGroup(OfflinePivot.YEARS, g.name.removeSuffix("s"))
                                    }
                                )
                            }
                        }
                        if (report.topTracks.isNotEmpty()) {
                            add(
                                app.libre.ui.adapters.OfflineStatsRow.Header(
                                    id = "top_tracks",
                                    title = "Most Played Tracks",
                                    trailingLabel = getString(R.string.play_all)
                                ) {
                                    playLocalQueue(report.topTracks.first(), report.topTracks)
                                }
                            )
                            report.topTracks.forEach { item ->
                                val plays = playStatsMap[item.url.orEmpty().toID()]?.playCount ?: 0
                                add(app.libre.ui.adapters.OfflineStatsRow.Track("top", item, "$plays plays", report.topTracks))
                            }
                        }
                        if (report.mostSkippedTracks.isNotEmpty()) {
                            add(app.libre.ui.adapters.OfflineStatsRow.Header("most_skipped", "Frequently Skipped"))
                            report.mostSkippedTracks.forEach { item ->
                                val skips = playStatsMap[item.url.orEmpty().toID()]?.skipCount ?: 0
                                add(app.libre.ui.adapters.OfflineStatsRow.Track("skipped", item, "Skipped ${skips}x", report.mostSkippedTracks))
                            }
                        }
                    }
                }
                val currentBinding = _binding ?: return@launch
                currentBinding.nothingHere.isVisible = allTracks.isEmpty()
                statsAdapter.submitList(rows)
            }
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
            offlinePivot == OfflinePivot.YEARS ||
            offlinePivot == OfflinePivot.SMART_PLAYLISTS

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
                    if (offlinePivot == OfflinePivot.SMART_PLAYLISTS) {
                        val rules = app.libre.helpers.SmartPlaylistHelper.loadRules()
                        val createEntry = OfflineGroupEntry(
                            key = SMART_CREATE_KEY,
                            title = "+ New smart playlist",
                            subtitle = "Create a rule-based dynamic playlist",
                            thumbnailUrl = "",
                            tracks = emptyList()
                        )
                        val ruleEntries = rules.map { rule ->
                            val evaluated = app.libre.helpers.SmartPlaylistHelper.evaluate(
                                rule, allTracks, playStatsMap, modifiedTimestamps
                            )
                            val countLabel = if (evaluated.size == 1) "1 song" else "${evaluated.size} songs"
                            OfflineGroupEntry(
                                key = rule.id,
                                title = rule.name,
                                subtitle = countLabel,
                                thumbnailUrl = evaluated.firstOrNull()?.thumbnail.orEmpty(),
                                tracks = evaluated
                            )
                        }
                        listOf(createEntry) + ruleEntries
                    } else {
                        OfflineLibraryHelper.buildGroups(allTracks, offlinePivot, query, trackSearchHaystacks)
                    }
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

    private fun showCreateSmartPlaylistDialog() {
        val ctx = context ?: return
        val pad = (16 * resources.displayMetrics.density).toInt()
        val container = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val nameInput = android.widget.EditText(ctx).apply { hint = "Playlist name (e.g. 2000s Tamil)" }
        val artistInput = android.widget.EditText(ctx).apply { hint = "Artist contains (optional)" }
        val genreInput = android.widget.EditText(ctx).apply { hint = "Genre contains (optional)" }
        val yearFromInput = android.widget.EditText(ctx).apply {
            hint = "Year from (e.g. 2000)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val yearToInput = android.widget.EditText(ctx).apply {
            hint = "Year to (e.g. 2015)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val minPlaysInput = android.widget.EditText(ctx).apply {
            hint = "Min play count (default 0)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val limitInput = android.widget.EditText(ctx).apply {
            hint = "Max tracks (default 50, 0 = all)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val favCheck = android.widget.CheckBox(ctx).apply { text = "Favorites only" }
        val sortSpinner = android.widget.Spinner(ctx).apply {
            adapter = android.widget.ArrayAdapter(
                ctx,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("Smart shuffle", "Most played", "Recently played", "Recently added", "Title (A–Z)")
            )
        }
        listOf(nameInput, artistInput, genreInput, yearFromInput, yearToInput, minPlaysInput, limitInput, favCheck, sortSpinner)
            .forEach { container.addView(it) }

        val scroll = android.widget.ScrollView(ctx).apply { addView(container) }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
            .setTitle("New Smart Playlist")
            .setView(scroll)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.okay) { _, _ ->
                val name = nameInput.text?.toString()?.trim().orEmpty().ifBlank { "Smart Mix" }
                val sortBy = when (sortSpinner.selectedItemPosition) {
                    1 -> app.libre.helpers.SmartPlaylistRule.SORT_MOST_PLAYED
                    2 -> app.libre.helpers.SmartPlaylistRule.SORT_RECENTLY_PLAYED
                    3 -> app.libre.helpers.SmartPlaylistRule.SORT_RECENTLY_ADDED
                    4 -> app.libre.helpers.SmartPlaylistRule.SORT_TITLE_AZ
                    else -> app.libre.helpers.SmartPlaylistRule.SORT_SMART_SHUFFLE
                }
                val rule = app.libre.helpers.SmartPlaylistRule(
                    id = "smart_${System.currentTimeMillis()}",
                    name = name,
                    artistContains = artistInput.text?.toString()?.trim().orEmpty(),
                    genreContains = genreInput.text?.toString()?.trim().orEmpty(),
                    yearFrom = yearFromInput.text?.toString()?.toIntOrNull(),
                    yearTo = yearToInput.text?.toString()?.toIntOrNull(),
                    favoritesOnly = favCheck.isChecked,
                    minPlayCount = minPlaysInput.text?.toString()?.toIntOrNull() ?: 0,
                    sortBy = sortBy,
                    limit = limitInput.text?.toString()?.toIntOrNull() ?: 50
                )
                val updated = app.libre.helpers.SmartPlaylistHelper.loadRules() + rule
                app.libre.helpers.SmartPlaylistHelper.saveRules(updated)
                renderCurrentView()
            }
            .show()
    }

    companion object {
        private const val KEY_OFFLINE_PIVOT = "offline_pivot"
        private const val SMART_CREATE_KEY = "__smart_create__"
    }
}
