package app.libre.ui.fragments

import android.content.res.Configuration
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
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
import app.libre.helpers.LocalAudioMatcher
import app.libre.helpers.LocalPlayStatsHelper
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

    private var allTracks: List<StreamItem> = emptyList()
    private var trackSearchHaystacks: Map<String, String> = emptyMap()
    private var curatedIds: Set<String> = emptySet()
    private var modifiedTimestamps: Map<String, Long> = emptyMap()
    private var playStatsMap: Map<String, LocalPlayStats> = emptyMap()
    private var offlinePivot = OfflinePivot.HOME
    private var selectedGroup: OfflineGroupEntry? = null
    private var renderJob: Job? = null
    private var shuffleJob: Job? = null
    private var lastRenderedQuery: String? = null

    private lateinit var homeAdapter: OfflineHomeAdapter
    private lateinit var trackAdapter: PlaylistAdapter
    private lateinit var groupAdapter: OfflineGroupAdapter
    private var groupBackCallback: OnBackPressedCallback? = null

    override fun setLayoutManagers(gridItems: Int) {
        updateRecyclerLayoutManager(gridItems)
    }

    private fun updateRecyclerLayoutManager(baseGridItems: Int? = null) {
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val g = baseGridItems ?: resources.getInteger(
            if (isLandscape) R.integer.grid_items_landscape else R.integer.grid_items
        )
        val span = g.ceilHalf()
        val recView = _binding?.offlineRecView ?: return
        val existing = recView.layoutManager as? GridLayoutManager
        val lm = existing ?: GridLayoutManager(context, span).also { recView.layoutManager = it }
        if (lm.spanCount != span) {
            lm.spanCount = span
        }
        lm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int {
                if (recView.adapter === homeAdapter &&
                    position in 0 until homeAdapter.currentList.size &&
                    homeAdapter.getItemViewType(position) == OfflineHomeAdapter.VIEW_TYPE_HEADER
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

        binding.btnOfflineShuffle.addSpringTouchFeedback()
        binding.btnOfflineRescan.addSpringTouchFeedback()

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
            if (snapshot.isEmpty()) return@setOnClickListener

            shuffleJob = viewLifecycleOwner.lifecycleScope.launch {
                val (cleanedStart, queueItems) = withContext(Dispatchers.Default) {
                    val sourceTracks = if (activeGroup != null || !query.isNullOrBlank() ||
                        activePivot == OfflinePivot.RECENT || activePivot == OfflinePivot.LOCAL_ONLY
                    ) {
                        OfflineLibraryHelper.filterTrackList(
                            snapshot, activePivot, activeGroup, curated, timestamps, query, haystacks
                        )
                    } else {
                        snapshot
                    }
                    if (sourceTracks.isEmpty()) return@withContext null
                    val shuffled = PlayingQueue.smartShuffleList(sourceTracks)
                    val prepared = shuffled.map { item ->
                        val clean = item.url?.toID() ?: item.url
                        item.copy(url = clean, source = item.source ?: "offline")
                    }
                    prepared.first() to prepared
                } ?: return@launch

                if (_binding == null) return@launch
                launchPreparedQueue(cleanedStart, queueItems)
            }
        }

        binding.btnOfflineRescan.setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            binding.btnOfflineRescan.isEnabled = false
            binding.offlineProgress.isVisible = true
            LocalAudioMatcher.rescanOfflineLibrary(requireContext()) {
                if (_binding == null) return@rescanOfflineLibrary
                binding.btnOfflineRescan.isEnabled = true
                loadOfflineTracks()
            }
        }

        val backCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                if (selectedGroup != null) {
                    selectedGroup = null
                    renderCurrentView()
                }
            }
        }
        groupBackCallback = backCallback
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, backCallback)

        binding.offlineGroupHeader.setOnClickListener {
            selectedGroup = null
            renderCurrentView()
        }

        binding.offlinePivotChips.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            offlinePivot = when (checkedId) {
                R.id.chip_offline_tracks -> OfflinePivot.TRACKS
                R.id.chip_offline_albums -> OfflinePivot.ALBUMS
                R.id.chip_offline_artists -> OfflinePivot.ARTISTS
                else -> OfflinePivot.HOME
            }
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
                val navInset = commonPlayerViewModel.systemBarInsets.value?.bottom ?: 0
                val fabBottom = if (isMini) (88f.dpToPx() + navInset) else (16f.dpToPx() + navInset)
                val targetPad = if (isMini) (152f.dpToPx() + navInset) else (84f.dpToPx() + navInset)
                b.offlineRecView.animatePaddingBottom(targetPad)
                (b.btnOfflineShuffle.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.let { lp ->
                    if (lp.bottomMargin != fabBottom) {
                        lp.bottomMargin = fabBottom
                        b.btnOfflineShuffle.layoutParams = lp
                    }
                }
            }
        }
        updateBottomPadding()
        commonPlayerViewModel.isMiniPlayerVisible.observe(viewLifecycleOwner) { updateBottomPadding() }
        commonPlayerViewModel.systemBarInsets.observe(viewLifecycleOwner) { updateBottomPadding() }

        viewLifecycleOwner.lifecycleScope.launch {
            var lastVersion = LocalAudioMatcher.scanVersion.value
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    LocalAudioMatcher.scanVersion.collect { version ->
                        if (version != lastVersion || allTracks.isEmpty()) {
                            lastVersion = version
                            loadOfflineTracks()
                        }
                    }
                }
                launch {
                    var lastStatsVer = LocalPlayStatsHelper.statsVersion.value
                    LocalPlayStatsHelper.statsVersion.collect { statsVer ->
                        if (statsVer != lastStatsVer && allTracks.isNotEmpty()) {
                            lastStatsVer = statsVer
                            playStatsMap = LocalPlayStatsHelper.loadPlayStatsMap()
                            renderCurrentView()
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (allTracks.isEmpty() && LocalAudioMatcher.indexedTrackCount > 0) {
            loadOfflineTracks()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun playLocalQueue(startItem: StreamItem, list: List<StreamItem>) {
        viewLifecycleOwner.lifecycleScope.launch {
            val (cleanedStart, queueItems) = withContext(Dispatchers.Default) {
                val cleanId = startItem.url.orEmpty().toID()
                val items = list.map {
                    val clean = it.url?.toID() ?: it.url
                    it.copy(url = clean, source = it.source ?: "offline")
                }
                val start = startItem.copy(url = cleanId, source = startItem.source ?: "offline")
                start to items
            }
            if (_binding == null) return@launch
            launchPreparedQueue(cleanedStart, queueItems)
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

    private fun loadOfflineTracks() {
        viewLifecycleOwner.lifecycleScope.launch {
            val b0 = _binding ?: return@launch
            if (allTracks.isEmpty()) b0.offlineProgress.isVisible = true

            val (tracks, haystacks, cIds, timestamps, stats) = withContext(Dispatchers.IO) {
                val all = LocalAudioMatcher.getAllOfflineStreamItems()
                val searchIndex = OfflineLibraryHelper.buildSearchHaystacks(all)
                val curated = LocalAudioMatcher.getCuratedPlaylistTrackIds()
                val times = LocalAudioMatcher.getOfflineModifiedTimestamps()
                val playStats = LocalPlayStatsHelper.loadPlayStatsMap()
                Tuple5(all, searchIndex, curated, times, playStats)
            }

            val b = _binding ?: return@launch
            allTracks = tracks
            trackSearchHaystacks = haystacks
            curatedIds = cIds
            modifiedTimestamps = timestamps
            playStatsMap = stats
            b.btnOfflineShuffle.isVisible = tracks.isNotEmpty()
            b.btnOfflineShuffle.contentDescription = if (tracks.isNotEmpty()) {
                "${getString(R.string.shuffle_all)} · ${tracks.size}"
            } else {
                getString(R.string.shuffle_all)
            }
            b.offlineProgress.isGone = true
            b.nothingHere.isVisible = tracks.isEmpty()
            renderCurrentView()
        }
    }

    private fun renderCurrentView() {
        val b = _binding ?: return
        renderJob?.cancel()
        val query = playlistViewModel.searchQuery.value
        val activeGroup = selectedGroup
        groupBackCallback?.isEnabled = activeGroup != null
        updateRecyclerLayoutManager()

        val trimmedQuery = query?.trim().orEmpty()
        if (offlinePivot == OfflinePivot.HOME && trimmedQuery.isEmpty() && activeGroup == null) {
            b.offlineGroupHeader.isGone = true
            if (b.offlineRecView.adapter !== homeAdapter) {
                b.offlineRecView.adapter = homeAdapter
            }
            renderJob = viewLifecycleOwner.lifecycleScope.launch {
                val rows = withContext(Dispatchers.Default) {
                    val sections = OfflineLibraryHelper.buildHomeSections(
                        tracks = allTracks,
                        playStats = playStatsMap,
                        modifiedTimestamps = modifiedTimestamps
                    )
                    buildList {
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
                            sections.recent.forEach { item ->
                                add(OfflineHomeRow.Track("recent", item, sections.recent))
                            }
                        }

                        if (sections.mostPlayed.isNotEmpty()) {
                            add(
                                OfflineHomeRow.Header(
                                    id = "most_played",
                                    title = getString(R.string.offline_section_most_played),
                                    trailingLabel = getString(R.string.play_all)
                                ) {
                                    playLocalQueue(sections.mostPlayed.first(), sections.mostPlayed)
                                }
                            )
                            sections.mostPlayed.forEach { item ->
                                val vid = item.url.orEmpty().toID()
                                val count = playStatsMap[vid]?.playCount ?: 0
                                val label = if (count == 1) "1 play" else "$count plays"
                                add(
                                    OfflineHomeRow.Track(
                                        sectionTag = "most_played",
                                        item = item,
                                        queueSource = sections.mostPlayed,
                                        playCountBadge = if (count > 0) label else null
                                    )
                                )
                            }
                        } else if (sections.allTracks.isNotEmpty()) {
                            add(
                                OfflineHomeRow.Header(
                                    id = "most_played",
                                    title = getString(R.string.offline_section_most_played),
                                    subtitle = getString(R.string.offline_most_played_empty_hint)
                                )
                            )
                        }

                        if (sections.allTracks.isNotEmpty()) {
                            add(
                                OfflineHomeRow.Header(
                                    id = "all_tracks",
                                    title = getString(R.string.offline_section_all_tracks),
                                    trailingLabel = sections.allTracks.size.toString()
                                )
                            )
                            sections.allTracks.forEach { item ->
                                add(OfflineHomeRow.Track("all", item, sections.allTracks))
                            }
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
            offlinePivot == OfflinePivot.FOLDERS

        if (isGroupPivot && activeGroup == null) {
            b.offlineGroupHeader.isGone = true
            groupAdapter.useGridCards = false
            if (b.offlineRecView.adapter !== groupAdapter) {
                b.offlineRecView.adapter = groupAdapter
            }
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

        if (activeGroup != null) {
            val pivotLabel = when (offlinePivot) {
                OfflinePivot.ALBUMS -> getString(R.string.offline_tab_albums)
                OfflinePivot.ARTISTS -> getString(R.string.offline_tab_artists)
                OfflinePivot.FOLDERS -> getString(R.string.offline_tab_folders)
                else -> getString(R.string.offline_tab_tracks)
            }
            b.offlineGroupHeader.text = "← $pivotLabel / ${activeGroup.title}"
            b.offlineGroupHeader.isVisible = true
        } else {
            b.offlineGroupHeader.isGone = true
        }

        renderJob = viewLifecycleOwner.lifecycleScope.launch {
            val filtered = withContext(Dispatchers.Default) {
                OfflineLibraryHelper.filterTrackList(
                    allTracks,
                    offlinePivot,
                    activeGroup,
                    curatedIds,
                    modifiedTimestamps,
                    query,
                    trackSearchHaystacks
                ).mapIndexed { index, streamItem -> PlaylistItem(streamItem, index) }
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

    private data class Tuple5<A, B, C, D, E>(val first: A, val second: B, val third: C, val fourth: D, val fifth: E)
}
