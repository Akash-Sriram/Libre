package app.libre.ui.fragments

import android.annotation.SuppressLint
import android.content.res.Configuration
import android.os.Bundle
import android.os.Parcelable
import android.text.format.DateUtils
import java.util.Locale
import android.util.Log
import android.view.View
import androidx.core.text.parseAsHtml
import androidx.core.view.doOnPreDraw
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.core.view.setPadding
import androidx.core.view.updatePadding
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.libre.R
import app.libre.api.MediaServiceRepository
import app.libre.api.PlaylistsHelper
import app.libre.api.obj.Playlist
import app.libre.api.obj.StreamItem
import app.libre.constants.IntentData
import app.libre.constants.PreferenceKeys
import app.libre.databinding.FragmentPlaylistBinding
import app.libre.db.DatabaseHolder
import app.libre.enums.PlaylistType
import app.libre.extensions.TAG
import app.libre.extensions.addSpringTouchFeedback
import app.libre.extensions.ceilHalf
import app.libre.extensions.dpToPx
import app.libre.ui.extensions.animatePaddingBottom
import app.libre.extensions.setOnDismissListener
import app.libre.extensions.toID
import app.libre.extensions.toastFromMainDispatcher
import app.libre.extensions.toastFromMainThread
import app.libre.helpers.ImageHelper
import app.libre.helpers.NavigationHelper
import app.libre.helpers.OfflineLibraryHelper
import app.libre.helpers.OfflinePivot
import app.libre.helpers.PreferenceHelper
import app.libre.helpers.ThemeHelper
import app.libre.parcelable.PlayerData
import app.libre.ui.adapters.PlaylistAdapter
import app.libre.ui.adapters.PlaylistItem
import app.libre.ui.base.BaseActivity
import app.libre.ui.base.DynamicLayoutManagerFragment
import app.libre.ui.extensions.addOnBottomReachedListener
import app.libre.ui.models.CommonPlayerViewModel
import app.libre.ui.models.PlaylistViewModel
import app.libre.ui.sheets.BaseBottomSheet
import app.libre.ui.sheets.PlaylistOptionsBottomSheet
import app.libre.util.PlayingQueue
import app.libre.util.TextUtils
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.timeago.patterns.it

class PlaylistFragment : DynamicLayoutManagerFragment(R.layout.fragment_playlist) {
    private var _binding: FragmentPlaylistBinding? = null
    private val binding get() = _binding!!
    private val args by navArgs<PlaylistFragmentArgs>()

    // general playlist information
    private lateinit var playlistId: String
    private var playlistName: String? = null
    private var playlistThumbnailUrl: String? = null
    private var playlistType = PlaylistType.PUBLIC

    // runtime variables
    private var playlistFeed = mutableListOf<StreamItem>()
    private var playlistAdapter: PlaylistAdapter? = null
    private var nextPage: String? = null
    private var isLoading = true
    private var isBookmarked = false
    private var headerTopColor: Int? = null
    private var headerBgColor: Int? = null

    // view models
    private val commonPlayerViewModel: CommonPlayerViewModel by activityViewModels()
    private val playlistViewModel: PlaylistViewModel by activityViewModels()
    private var selectedSortOrder = 1
    private val sortOptions by lazy { resources.getStringArray(R.array.playlistSortOptions) }
    private var recyclerViewState: Parcelable? = null

    private var isOfflineSongs = false
    private var offlinePivot = OfflinePivot.TRACKS
    private var selectedOfflineGroup: app.libre.ui.adapters.OfflineGroupEntry? = null
    private var offlineGroupAdapter: app.libre.ui.adapters.OfflineGroupAdapter? = null
    private var offlineGroupBackCallback: androidx.activity.OnBackPressedCallback? = null
    private var offlineCuratedIds: Set<String> = emptySet()
    private var offlineTimestamps: Map<String, Long> = emptyMap()
    private var durationJob: kotlinx.coroutines.Job? = null
    private var groupJob: kotlinx.coroutines.Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        playlistId = args.playlistId
        isOfflineSongs = playlistId == PlaylistsHelper.OFFLINE_PLAYLIST_ID
        val detectedType = PlaylistsHelper.getPlaylistType(playlistId)
        playlistType = if (detectedType == PlaylistType.LOCAL) PlaylistType.LOCAL else args.playlistType
        if (isOfflineSongs && !args.initialPivot.isNullOrBlank()) {
            offlinePivot = runCatching { OfflinePivot.valueOf(args.initialPivot!!) }.getOrDefault(OfflinePivot.TRACKS)
        }
        selectedSortOrder = PreferenceHelper.getInt(
            "playlist_sort_$playlistId",
            PreferenceHelper.getInt(app.libre.constants.PreferenceKeys.DEFAULT_PLAYLIST_SORT_ORDER, 1)
        )
    }

    override fun setLayoutManagers(gridItems: Int) {
        updateRecyclerLayoutManager(gridItems)
    }

    private fun updateRecyclerLayoutManager(baseGridItems: Int? = null) {
        val isLandscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val g = baseGridItems ?: resources.getInteger(
            if (isLandscape) R.integer.grid_items_landscape else R.integer.grid_items
        )
        val span = g.ceilHalf()
        val lm = _binding?.playlistRecView?.layoutManager as? GridLayoutManager
        if (lm != null) {
            lm.spanCount = span
        } else {
            _binding?.playlistRecView?.layoutManager = GridLayoutManager(context, span)
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        _binding = FragmentPlaylistBinding.bind(view)
        super.onViewCreated(view, savedInstanceState)

        binding.playlistProgress.isVisible = true

        parentFragmentManager.setFragmentResultListener("playlist_reload_key", viewLifecycleOwner) { _, _ ->
            fetchPlaylist()
        }

        if (isOfflineSongs) {
            setupOfflinePivotUi()
            viewLifecycleOwner.lifecycleScope.launch {
                var lastObservedVersion = app.libre.helpers.LocalAudioMatcher.scanVersion.value
                viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    app.libre.helpers.LocalAudioMatcher.scanVersion.collect { version ->
                        if (version != lastObservedVersion && !isLoading) {
                            lastObservedVersion = version
                            fetchPlaylist()
                        }
                    }
                }
            }
        }

        lifecycleScope.launch(Dispatchers.IO) {
            isBookmarked = DatabaseHolder.Database.playlistBookmarkDao().includes(playlistId)
            withContext(Dispatchers.Main) {
                updateBookmarkRes()
            }
        }

        binding.playAll.addSpringTouchFeedback()
        binding.shuffleBTN.addSpringTouchFeedback()
        binding.bookmark.addSpringTouchFeedback()
        binding.sortBTN.addSpringTouchFeedback()
        binding.optionsMenu.addSpringTouchFeedback()

        binding.playlistAppBar.addOnOffsetChangedListener { appBarLayout, verticalOffset ->
            val topC = headerTopColor ?: return@addOnOffsetChangedListener
            val bgC = headerBgColor ?: return@addOnOffsetChangedListener
            val totalRange = appBarLayout.totalScrollRange.toFloat()
            if (totalRange <= 0f) return@addOnOffsetChangedListener
            val ratio = (Math.abs(verticalOffset) / totalRange).coerceIn(0f, 1f)

            // Smoothly blend toolbar color from topColor (expanded) to bgColor (collapsed)
            val currentColor = androidx.core.graphics.ColorUtils.blendARGB(topC, bgC, ratio)
            val mainAct = activity as? app.libre.ui.activities.MainActivity
            mainAct?.findViewById<View>(R.id.appBarLayout)?.setBackgroundColor(currentColor)
            mainAct?.findViewById<View>(R.id.toolbar)?.setBackgroundColor(currentColor)

            // Show collapsed playlist title when scrolled up
            if (ratio > 0.7f) {
                mainAct?.findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)?.title = playlistName.orEmpty()
            } else {
                mainAct?.findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)?.title = ""
            }
        }

        val updateRecyclerBottomPadding = {
            val isMini = commonPlayerViewModel.isMiniPlayerVisible.value == true
            val navBottom = commonPlayerViewModel.systemBarInsets.value?.bottom ?: 0
            val targetPad = if (isMini) (82f.dpToPx() + navBottom) else (navBottom + 16f.dpToPx())
            binding.playlistRecView.animatePaddingBottom(targetPad)
        }

        commonPlayerViewModel.isMiniPlayerVisible.observe(viewLifecycleOwner) {
            updateRecyclerBottomPadding()
        }

        commonPlayerViewModel.systemBarInsets.observe(viewLifecycleOwner) {
            updateRecyclerBottomPadding()
        }

        binding.scrollToTopFab.setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
            binding.playlistRecView.scrollToPosition(0)
            binding.playlistAppBar.setExpanded(true, true)
            binding.scrollToTopFab.hide()
        }

        // manually restore the recyclerview state due to https://github.com/material-components/material-components-android/issues/3473
        binding.playlistRecView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                super.onScrollStateChanged(recyclerView, newState)
                recyclerViewState = recyclerView.layoutManager?.onSaveInstanceState()
            }

            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                super.onScrolled(recyclerView, dx, dy)
                val layoutManager = recyclerView.layoutManager as? LinearLayoutManager
                val firstVisible = layoutManager?.findFirstVisibleItemPosition() ?: 0
                if (firstVisible > 12) {
                    if (!binding.scrollToTopFab.isShown) binding.scrollToTopFab.show()
                } else {
                    if (binding.scrollToTopFab.isShown) binding.scrollToTopFab.hide()
                }
            }
        })

        fetchPlaylist()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        val mainAct = activity as? app.libre.ui.activities.MainActivity
        mainAct?.findViewById<View>(R.id.appBarLayout)?.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        mainAct?.findViewById<View>(R.id.toolbar)?.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        mainAct?.findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)?.title = ""
        _binding = null
    }

    private fun updateBookmarkRes() {
        binding.bookmark.setIconResource(
            if (isBookmarked) R.drawable.ic_bookmark else R.drawable.ic_bookmark_outlined
        )
    }

    private fun fetchPlaylist() {
        lifecycleScope.launch {
            val response = try {
                withContext(Dispatchers.IO) {
                    if (isOfflineSongs) {
                        offlineCuratedIds = app.libre.helpers.LocalAudioMatcher.getCuratedPlaylistTrackIds()
                        offlineTimestamps = app.libre.helpers.LocalAudioMatcher.getOfflineModifiedTimestamps()
                    }
                    PlaylistsHelper.getPlaylist(playlistId)
                }
            } catch (e: Exception) {
                Log.e(TAG(), e.toString())
                val currentBinding = _binding ?: return@launch
                currentBinding.playlistProgress.isGone = true
                currentBinding.nothingHere.isVisible = true
                context?.let { ctx ->
                    ctx.toastFromMainThread(R.string.unknown_error)
                }
                return@launch
            }
            val binding = _binding ?: return@launch

            playlistFeed = response.relatedStreams.toMutableList()
            invalidateSortedCache()
            nextPage = response.nextpage
            playlistName = response.name
            isLoading = false

            setPlaylistThumbnail(response.thumbnailUrl)

            binding.playlistProgress.isGone = true
            binding.playlistRecView.isVisible = true
            binding.playlistName.text = response.name

            binding.playlistInfo.text = getChannelAndVideoString(response, response.videos)
            binding.playlistInfo.setOnClickListener {
                NavigationHelper.navigateChannel(requireContext(), response.uploaderUrl, response.uploader)
            }

            playlistAdapter = PlaylistAdapter(playlistId, playlistType == PlaylistType.LOCAL) { streamItem ->
                startVideoItemPlayback(streamItem)
            }
            binding.playlistRecView.setHasFixedSize(true)
            binding.playlistRecView.setItemViewCacheSize(20)
            binding.playlistRecView.adapter = playlistAdapter

            // listen for playlist items to become deleted
            playlistAdapter!!.registerAdapterDataObserver(object :
                RecyclerView.AdapterDataObserver() {
                override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
                    if (positionStart == 0) {
                        ImageHelper.loadImage(
                            playlistFeed.firstOrNull()?.thumbnail.orEmpty(),
                            binding.thumbnail
                        )
                    }

                    binding.playlistInfo.text =
                        getChannelAndVideoString(response, playlistFeed.size)
                }
            })

            binding.playlistRecView.addOnBottomReachedListener {
                if (isLoading) return@addOnBottomReachedListener

                // append more playlists to the recycler view
                if (playlistType == PlaylistType.PUBLIC) {
                    fetchNextPage()
                }
            }

            // For dynamic Mixes or public playlists, continuously prefetch radio pages in background as much as possible
            if (playlistType == PlaylistType.PUBLIC && nextPage != null) {
                lifecycleScope.launch(Dispatchers.IO) {
                    var backgroundFetches = 0
                    // Prefetch continuously in the background up to 100 pages (~2,000 songs)
                    while (nextPage != null && backgroundFetches < 100 && _binding != null) {
                        kotlinx.coroutines.delay(600)
                        if (!isLoading && _binding != null && nextPage != null) {
                            withContext(Dispatchers.Main) {
                                if (!isLoading && _binding != null && nextPage != null) {
                                    fetchNextPage()
                                }
                            }
                            backgroundFetches++
                        }
                    }
                }
            }

            // listener for swiping to the left or right
            if (playlistType != PlaylistType.PUBLIC) {
                binding.playlistRecView.setOnDismissListener { position ->
                    removeFromPlaylist(position)
                }
            }

            showPlaylistVideos()

            playlistViewModel.searchQuery.observe(viewLifecycleOwner) {
                showPlaylistVideos()
            }

            // show playlist options
            binding.optionsMenu.setOnClickListener {
                val sheet = PlaylistOptionsBottomSheet()
                sheet.arguments = android.os.Bundle().apply {
                    putString(IntentData.playlistId, playlistId)
                    putString(IntentData.playlistName, playlistName.orEmpty())
                    putSerializable(IntentData.playlistType, playlistType)
                }

                val fragmentManager = (context as BaseActivity).supportFragmentManager
                fragmentManager.setFragmentResultListener(
                    PlaylistOptionsBottomSheet.PLAYLIST_OPTIONS_REQUEST_KEY,
                    viewLifecycleOwner
                ) { _, resultBundle ->
                    val newPlaylistName =
                        resultBundle.getString(IntentData.playlistName)
                    val isPlaylistToBeDeleted =
                        resultBundle.getBoolean(IntentData.playlistTask)

                    newPlaylistName?.let {
                        binding.playlistName.text = it
                        playlistName = it
                    }

                    if (isPlaylistToBeDeleted) {
                        findNavController().popBackStack()
                        return@setFragmentResultListener
                    }
                }

                sheet.show(fragmentManager)
            }

            if (playlistFeed.isEmpty()) {
                binding.nothingHere.isVisible = true
                binding.playAll.isGone = true
                binding.shuffleBTN.isGone = true
                if (!isOfflineSongs) binding.bookmark.isGone = true
            } else {
                binding.playAll.isVisible = true
                binding.shuffleBTN.isVisible = true
                binding.playAll.setOnClickListener {
                    val active = getActiveSortedVideos()
                    val first = active.firstOrNull()?.item ?: return@setOnClickListener
                    startVideoItemPlayback(first, active)
                }
                binding.shuffleBTN.setOnClickListener {
                    val albumArt = playlistThumbnailUrl
                    val isTrueAlbum = playlistId.startsWith("OLAK") || playlistId.startsWith("MPRE") || playlistId.startsWith("jsa_album_")
                    val sortedStreams = getActiveSortedVideos()
                    val queueItems = sortedStreams.map {
                        val base = it.item
                        val cleanUrl = base.url?.toID() ?: base.url
                        if (!albumArt.isNullOrBlank() && isTrueAlbum) {
                            base.copy(url = cleanUrl, thumbnail = albumArt, albumName = playlistName, albumId = playlistId, source = base.source ?: if (isTrueAlbum) "ytm" else null)
                        } else {
                            base.copy(url = cleanUrl)
                        }
                    }
                    val shuffled = PlayingQueue.smartShuffleList(queueItems)
                    val firstItem = shuffled.firstOrNull() ?: return@setOnClickListener
                    PlayingQueue.setStreams(shuffled, firstItem)
                    navigateVideo(firstItem)
                }
            }

            if (isOfflineSongs) {
                binding.bookmark.isVisible = true
                binding.bookmark.setIconResource(R.drawable.ic_refresh)
                binding.bookmark.contentDescription = getString(R.string.rescan_offline_audio)
                binding.bookmark.tooltipText = getString(R.string.rescan_offline_audio)
                binding.bookmark.setOnClickListener {
                    it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                    binding.bookmark.isEnabled = false
                    binding.playlistProgress.isVisible = true
                    app.libre.helpers.LocalAudioMatcher.rescanOfflineLibrary(requireContext()) {
                        if (_binding == null) return@rescanOfflineLibrary
                        binding.bookmark.isEnabled = true
                        fetchPlaylist()
                    }
                }
            }

            if (playlistType == PlaylistType.PUBLIC) {
                binding.bookmark.isVisible = true
                binding.bookmark.setOnClickListener {
                    isBookmarked = !isBookmarked
                    updateBookmarkRes()
                    lifecycleScope.launch(Dispatchers.IO) {
                        if (!isBookmarked) {
                            DatabaseHolder.Database.playlistBookmarkDao()
                                .deleteById(playlistId)
                        } else {
                            val liveCount = playlistFeed.size
                            val bestThumb = playlistThumbnailUrl?.takeIf { it.isNotBlank() }
                                ?: response.thumbnailUrl?.takeIf { it.isNotBlank() }
                                ?: playlistFeed.firstOrNull { !it.thumbnail.isNullOrBlank() }?.thumbnail
                            val currentBookmark = response.copy(
                                name = playlistName ?: response.name,
                                thumbnailUrl = bestThumb,
                                videos = if (liveCount > 0) liveCount else response.videos
                            ).toPlaylistBookmark(playlistId)
                            DatabaseHolder.Database.playlistBookmarkDao()
                                .insert(currentBookmark)
                        }
                    }
                }
            } else {
                if (!isOfflineSongs) binding.bookmark.isGone = true

                if (playlistFeed.isEmpty()) {
                    binding.sortBTN.isGone = true
                } else {
                    binding.sortBTN.isVisible = true
                    binding.sortBTN.setOnClickListener {
                        BaseBottomSheet().apply {
                            setSimpleItems(sortOptions.toList()) { index ->
                                selectedSortOrder = index
                                invalidateSortedCache()
                                PreferenceHelper.putInt(app.libre.constants.PreferenceKeys.DEFAULT_PLAYLIST_SORT_ORDER, index)
                                PreferenceHelper.putInt("playlist_sort_$playlistId", index)
                                binding.sortBTN.tooltipText = sortOptions[index]
                                showPlaylistVideos()
                            }
                        }.show(childFragmentManager)
                    }
                }

                binding.sortBTN.tooltipText = sortOptions[selectedSortOrder]

            }

            updatePlaylistBookmark(response)
        }
    }

    private fun navigateVideo(streamItem: StreamItem) {
        val isTrueAlbum = playlistId.startsWith("OLAK") || playlistId.startsWith("MPRE") || playlistId.startsWith("jsa_album_")
        val isLocal = playlistType == PlaylistType.LOCAL || playlistId == PlaylistsHelper.OFFLINE_PLAYLIST_ID
        NavigationHelper.navigateVideo(
            requireContext(),
            playerData = PlayerData(
                videoId = streamItem.url!!.toID(),
                playlistId = playlistId,
                keepQueue = true,
                isOffline = isLocal,
                source = streamItem.source ?: if (isLocal) "offline" else if (isTrueAlbum) "ytm" else null
            ),
            audioOnlyPlayerRequested = isTrueAlbum || isLocal
        )
    }

    private fun startVideoItemPlayback(
        streamItem: StreamItem,
        overrideSorted: List<PlaylistItem>? = null
    ) {
        if (playlistFeed.isEmpty()) return

        val albumArt = playlistThumbnailUrl
        val isTrueAlbum = playlistId.startsWith("OLAK") || playlistId.startsWith("MPRE") || playlistId.startsWith("jsa_album_")
        val isLocal = playlistType == PlaylistType.LOCAL || isOfflineSongs
        val sortedStreams = overrideSorted ?: getActiveSortedVideos()
        val queueItems = sortedStreams.map {
            val base = it.item
            val cleanUrl = base.url?.toID() ?: base.url
            if (!albumArt.isNullOrBlank() && isTrueAlbum) {
                base.copy(url = cleanUrl, thumbnail = albumArt, albumName = playlistName, albumId = playlistId, source = base.source ?: if (isTrueAlbum) "ytm" else null)
            } else {
                base.copy(url = cleanUrl, source = base.source ?: if (isLocal) "offline" else null)
            }
        }
        val targetId = streamItem.url?.toID() ?: streamItem.url
        val targetItem = queueItems.firstOrNull { it.url?.toID() == targetId } ?: streamItem

        PlayingQueue.setStreams(queueItems, targetItem)
        navigateVideo(targetItem)
    }

    /**
     * If the playlist is bookmarked, update its content if modified by the uploader
     */
    private suspend fun updatePlaylistBookmark(playlist: Playlist) {
        if (!isBookmarked) return
        withContext(Dispatchers.IO) {
            // update the playlist thumbnail and title if bookmarked
            val playlistBookmark =
                DatabaseHolder.Database.playlistBookmarkDao().findById(playlistId)
                    ?: return@withContext
            if (playlistBookmark.thumbnailUrl != playlist.thumbnailUrl ||
                playlistBookmark.playlistName != playlist.name ||
                playlistBookmark.videos != playlist.videos
            ) {
                DatabaseHolder.Database.playlistBookmarkDao()
                    .update(playlist.toPlaylistBookmark(playlistBookmark.playlistId))
            }
        }
    }

    private class SortablePlaylistItem(
        val playlistItem: PlaylistItem,
        val sortTitle: String,
        val sortAlbum: String,
        val trackNumber: Int,
        val duration: Long
    )

    private fun getSortedVideos(): List<PlaylistItem> {
        val cached = cachedSortedVideos
        if (cached != null) return cached

        val items = playlistFeed.mapIndexed { index, item -> PlaylistItem(item, index) }

        if (playlistType == PlaylistType.PUBLIC && selectedSortOrder in listOf(0, 1)) {
            val res = if (selectedSortOrder == 0) items else items.reversed()
            cachedSortedVideos = res
            return res
        }

        if (selectedSortOrder == 0) {
            cachedSortedVideos = items
            return items
        }
        if (selectedSortOrder == 1) {
            val res = items.reversed()
            cachedSortedVideos = res
            return res
        }

        val isLocal = playlistType != PlaylistType.PUBLIC
        val sortables = items.map { item ->
            val videoId = item.item.url.orEmpty().toID()
            val title: String
            val album: String
            val trackNumber: Int

            if (isLocal) {
                val tags = app.libre.helpers.LocalAudioMatcher.getTags(videoId, item.item.title)
                title = tags?.title ?: item.item.title.orEmpty()
                album = tags?.album ?: item.item.albumName.orEmpty()
                trackNumber = tags?.trackNumber ?: Int.MAX_VALUE
            } else {
                title = item.item.title.orEmpty()
                album = item.item.albumName.orEmpty()
                trackNumber = Int.MAX_VALUE
            }
            val duration = item.item.duration ?: 0L

            SortablePlaylistItem(item, title, album, trackNumber, duration)
        }

        val sorted = when (selectedSortOrder) {
            2 -> sortables.sortedBy { it.duration }
            3 -> sortables.sortedByDescending { it.duration }
            4 -> sortables.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.sortTitle })
            5 -> sortables.sortedWith(compareByDescending(String.CASE_INSENSITIVE_ORDER) { it.sortTitle })
            6 -> sortables.sortedWith(
                compareBy<SortablePlaylistItem, String>(String.CASE_INSENSITIVE_ORDER) { it.sortAlbum }
                    .thenBy { it.trackNumber }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.sortTitle }
            )
            7 -> sortables.sortedWith(
                compareByDescending<SortablePlaylistItem, String>(String.CASE_INSENSITIVE_ORDER) { it.sortAlbum }
                    .thenBy { it.trackNumber }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.sortTitle }
            )
            else -> sortables
        }

        val res = sorted.map { it.playlistItem }
        cachedSortedVideos = res
        return res
    }

    private var cachedSortedVideos: List<PlaylistItem>? = null
    private var cachedSearchList: List<Pair<PlaylistItem, String>>? = null

    private fun invalidateSortedCache() {
        cachedSortedVideos = null
        cachedSearchList = null
    }

    private fun ensureSearchList(sorted: List<PlaylistItem>): List<Pair<PlaylistItem, String>> {
        val existing = cachedSearchList
        if (existing != null && existing.size == sorted.size) return existing

        val isLocal = playlistType != PlaylistType.PUBLIC
        val list = sorted.map { item ->
            val videoId = item.item.url.orEmpty().toID()
            val tags = if (isLocal) {
                app.libre.helpers.LocalAudioMatcher.getTags(videoId, item.item.title)
            } else null

            val genre = tags?.genre.orEmpty()
            val albumArtist = tags?.albumArtist.orEmpty()
            val artist = tags?.artist ?: item.item.uploaderName.orEmpty()
            val album = tags?.album ?: item.item.albumName.orEmpty()
            val year = tags?.year.orEmpty()
            val isJio = app.libre.helpers.JioSaavnHelper.isJioSaavn(videoId)
            val sourceText = if (isJio) "jiosaavn jio" else "youtube yt"

            val combinedText = "${item.item.title.orEmpty()} ${item.item.uploaderName.orEmpty()} ${item.item.albumName.orEmpty()} $artist $album $year $genre $albumArtist $sourceText".lowercase(Locale.US)
            item to combinedText
        }
        cachedSearchList = list
        return list
    }

    private fun setupOfflinePivotUi() {
        binding.offlinePivotContainer.isVisible = true
        val initialChipId = when (offlinePivot) {
            OfflinePivot.ALBUMS -> R.id.chipOfflineAlbums
            OfflinePivot.ARTISTS -> R.id.chipOfflineArtists
            OfflinePivot.FOLDERS -> R.id.chipOfflineFolders
            OfflinePivot.RECENT -> R.id.chipOfflineRecent
            OfflinePivot.LOCAL_ONLY -> R.id.chipOfflineLocalOnly
            OfflinePivot.HOME, OfflinePivot.TRACKS -> R.id.chipOfflineTracks
        }
        binding.offlinePivotChips.check(initialChipId)

        offlineGroupAdapter = app.libre.ui.adapters.OfflineGroupAdapter { entry ->
            selectedOfflineGroup = entry
            showPlaylistVideos()
        }

        val backCallback = object : androidx.activity.OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                if (selectedOfflineGroup != null) {
                    selectedOfflineGroup = null
                    showPlaylistVideos()
                }
            }
        }
        offlineGroupBackCallback = backCallback
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, backCallback)

        binding.offlineGroupHeader.setOnClickListener {
            selectedOfflineGroup = null
            showPlaylistVideos()
        }

        binding.offlinePivotChips.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            offlinePivot = when (checkedId) {
                R.id.chipOfflineAlbums -> OfflinePivot.ALBUMS
                R.id.chipOfflineArtists -> OfflinePivot.ARTISTS
                R.id.chipOfflineFolders -> OfflinePivot.FOLDERS
                R.id.chipOfflineRecent -> OfflinePivot.RECENT
                R.id.chipOfflineLocalOnly -> OfflinePivot.LOCAL_ONLY
                else -> OfflinePivot.TRACKS
            }
            selectedOfflineGroup = null
            showPlaylistVideos()
        }
    }

    private fun getActiveSortedVideos(): List<PlaylistItem> {
        val base = cachedSortedVideos ?: getSortedVideos()
        if (isOfflineSongs && selectedOfflineGroup == null) {
            when (offlinePivot) {
                OfflinePivot.RECENT -> {
                    return base.sortedByDescending { item ->
                        val vid = item.item.url.orEmpty().toID()
                        offlineTimestamps[vid] ?: 0L
                    }
                }
                OfflinePivot.LOCAL_ONLY -> {
                    return base.filter { item ->
                        val vid = item.item.url.orEmpty().toID()
                        val clean = vid.substringBefore("?")
                        clean !in offlineCuratedIds && vid !in offlineCuratedIds
                    }
                }
                else -> Unit
            }
        }
        val group = selectedOfflineGroup ?: return base
        val groupUrls = group.tracks.mapNotNull { it.url?.toID() }.toHashSet()
        val filtered = base.filter { it.item.url?.toID() in groupUrls }
        return if (offlinePivot == OfflinePivot.ALBUMS) {
            filtered.sortedWith(
                compareBy<PlaylistItem> {
                    app.libre.helpers.LocalAudioMatcher.getTrackNumberFromFile(
                        it.item.url.orEmpty().toID(),
                        it.item.title
                    ) ?: Int.MAX_VALUE
                }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.item.title.orEmpty() }
            )
        } else {
            filtered
        }
    }

    private var filterJob: kotlinx.coroutines.Job? = null

    private fun showPlaylistVideos() {
        filterJob?.cancel()
        groupJob?.cancel()
        val rawQuery = playlistViewModel.searchQuery.value?.trim()?.lowercase(Locale.US)
        offlineGroupBackCallback?.isEnabled = isOfflineSongs && selectedOfflineGroup != null
        updateRecyclerLayoutManager()

        val isGroupPivot = isOfflineSongs &&
            (offlinePivot == OfflinePivot.ALBUMS || offlinePivot == OfflinePivot.ARTISTS || offlinePivot == OfflinePivot.FOLDERS)

        if (isGroupPivot && selectedOfflineGroup == null) {
            binding.offlineGroupHeader.isGone = true
            binding.playlistName.text = playlistName
            offlineGroupAdapter?.useGridCards = false
            if (binding.playlistRecView.adapter !== offlineGroupAdapter) {
                binding.playlistRecView.adapter = offlineGroupAdapter
            }
            groupJob = viewLifecycleOwner.lifecycleScope.launch {
                val groups = withContext(Dispatchers.Default) {
                    OfflineLibraryHelper.buildGroups(playlistFeed, offlinePivot, rawQuery)
                }
                val b = _binding ?: return@launch
                offlineGroupAdapter?.submitList(groups)
                b.playlistInfo.text = if (groups.size == 1) {
                    "1 ${offlinePivot.name.lowercase(Locale.US).dropLast(1)}"
                } else {
                    "${groups.size} ${offlinePivot.name.lowercase(Locale.US)}"
                }
            }
            return
        }

        if (binding.playlistRecView.adapter !== playlistAdapter) {
            binding.playlistRecView.adapter = playlistAdapter
        }

        val activeGroup = selectedOfflineGroup
        if (isOfflineSongs && activeGroup != null) {
            val pivotName = when (offlinePivot) {
                OfflinePivot.ALBUMS -> getString(R.string.offline_tab_albums)
                OfflinePivot.ARTISTS -> getString(R.string.offline_tab_artists)
                OfflinePivot.FOLDERS -> getString(R.string.offline_tab_folders)
                OfflinePivot.RECENT -> getString(R.string.offline_tab_recent)
                OfflinePivot.LOCAL_ONLY -> getString(R.string.offline_tab_local_only)
                OfflinePivot.HOME, OfflinePivot.TRACKS -> getString(R.string.offline_tab_tracks)
            }
            binding.offlineGroupHeader.text = "← $pivotName / ${activeGroup.title}"
            binding.offlineGroupHeader.isVisible = true
            binding.playlistName.text = activeGroup.title
        } else {
            binding.offlineGroupHeader.isGone = true
            if (playlistName != null) binding.playlistName.text = playlistName
        }

        // 1. Immediately compute or retrieve sorted items using in-memory metadata
        val sorted = getActiveSortedVideos()

        if (rawQuery.isNullOrEmpty()) {
            // Instant render: submit to adapter immediately without blocking on search indexing
            playlistAdapter?.submitList(sorted)
            updatePlaylistDuration(sorted)

            // Warm the search index asynchronously in the background so future search queries are instant
            filterJob = viewLifecycleOwner.lifecycleScope.launch(Dispatchers.Default) {
                ensureSearchList(sorted)
            }
            return
        }

        // 2. If a search query is active, filter using the search list (including transliteration folding)
        filterJob = viewLifecycleOwner.lifecycleScope.launch(Dispatchers.Default) {
            val searchList = ensureSearchList(sorted)
            val result = searchList.filter { (_, combinedText) ->
                app.libre.helpers.LocalAudioMatcher.matchesFoldedQuery(combinedText, rawQuery)
            }.map { it.first }

            withContext(Dispatchers.Main) {
                playlistAdapter?.submitList(result)
                updatePlaylistDuration(result)
            }
        }
    }



    @SuppressLint("StringFormatInvalid")
    private fun removeFromPlaylist(sortedFeedPosition: Int) {
        val playlistAdapter = playlistAdapter ?: return
        if (sortedFeedPosition !in playlistAdapter.currentList.indices) return

        val (video, originalPlaylistPosition) = playlistAdapter.currentList[sortedFeedPosition]

        val updatedList = playlistAdapter.currentList.toMutableList()
        updatedList.removeAt(sortedFeedPosition)
        val fixedList = fixItemIndices(updatedList, originalPlaylistPosition, -1)
        playlistAdapter.submitList(fixedList)

        // Keep master in-memory cache synchronized
        if (originalPlaylistPosition in playlistFeed.indices) {
            playlistFeed.removeAt(originalPlaylistPosition)
            invalidateSortedCache()
        }

        // try to remove the video from the playlist and show an undo snackbar if successful
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                PlaylistsHelper.removeFromPlaylist(playlistId, originalPlaylistPosition)

                val shortTitle = TextUtils.limitTextToLength(video.title.orEmpty(), 50)
                val snackBarText = getString(
                    R.string.successfully_removed_from_playlist,
                    shortTitle
                )

                withContext(Dispatchers.Main) {
                    Snackbar.make(binding.root, snackBarText, Snackbar.LENGTH_LONG)
                        .setTextMaxLines(3)
                        .setAction(R.string.undo) {
                            reAddToPlaylist(
                                video,
                                sortedFeedPosition,
                                originalPlaylistPosition
                            )
                        }
                        .show()
                    updateInfo(updatedList)
                }
            } catch (e: Exception) {
                Log.e(TAG(), e.toString())
                context?.toastFromMainDispatcher(R.string.unknown_error)
            }
        }
    }

    private fun updateInfo(updatedList: List<PlaylistItem>) {
        val playlistCount = updatedList.size
        binding.playlistInfo.text = getChannelAndVideoString(
            Playlist(name = playlistName, videos = playlistCount),
            playlistCount
        )
        updatePlaylistDuration(updatedList)
        setPlaylistThumbnail(updatedList.firstOrNull()?.item?.thumbnail)
    }

    private fun reAddToPlaylist(
        streamItem: StreamItem,
        sortedFeedPosition: Int,
        originalFeedPosition: Int
    ) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                PlaylistsHelper.addToPlaylist(playlistId, streamItem)

                // Keep in-memory cache synchronized
                if (originalFeedPosition <= playlistFeed.size) {
                    playlistFeed.add(originalFeedPosition, streamItem)
                } else {
                    playlistFeed.add(streamItem)
                }
                invalidateSortedCache()

                val playlistAdapter = playlistAdapter ?: return@launch
                val updatedList = playlistAdapter.currentList.toMutableList()
                val targetIndex = sortedFeedPosition.coerceAtMost(updatedList.size)
                updatedList.add(targetIndex, PlaylistItem(streamItem, originalFeedPosition))
                val fixedList = fixItemIndices(updatedList, originalFeedPosition, +1)

                withContext(Dispatchers.Main) {
                    playlistAdapter.submitList(fixedList)
                    updateInfo(fixedList)
                }
            } catch (e: Exception) {
                Log.e(TAG(), e.toString())
                context?.toastFromMainDispatcher(R.string.unknown_error)
            }
        }
    }

    /**
     * After removing or adding a video to a playlist, the original positions of all videos
     * after the removed/added one change by one.
     *
     * E.g., if you remove the video at index 7, all videos after it move one to the left (8 -> 7, 9 -> 8, ...).
     * In this example, the offset would be 1.
     *
     * I.e., this method adds the given offset to all videos with an originalPlaylistIndex > modifiedPosition.
     */
    private fun fixItemIndices(
        items: List<PlaylistItem>,
        modifiedPosition: Int,
        offset: Int
    ): List<PlaylistItem> {
        return items.map {
            if (it.originalPlaylistIndex > modifiedPosition) {
                it.copy(originalPlaylistIndex = it.originalPlaylistIndex + offset)
            } else {
                it
            }
        }
    }

    private fun fetchNextPage() {
        if (nextPage == null || isLoading) return
        isLoading = true

        lifecycleScope.launch {
            val response = try {
                withContext(Dispatchers.IO) {
                    MediaServiceRepository.instance.getPlaylistNextPage(playlistId, nextPage!!)
                }
            } catch (e: Exception) {
                context?.toastFromMainDispatcher(e.localizedMessage.orEmpty())
                Log.e(TAG(), e.toString())
                return@launch
            }

            nextPage = response.nextpage
            playlistFeed.addAll(response.relatedStreams)
            val currentList = playlistAdapter?.currentList.orEmpty()
            val newList = currentList + response.relatedStreams.mapIndexed { index, item ->
                PlaylistItem(item, currentList.size + index)
            }
            playlistAdapter?.submitList(newList)
            updateInfo(newList)
            isLoading = false
        }
    }

    private fun formatCleanDuration(totalSeconds: Long): String {
        if (totalSeconds <= 0) return ""
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        return when {
            hours > 0 && minutes > 0 -> "${hours} hr ${minutes} min"
            hours > 0 -> "${hours} hr"
            minutes > 0 -> "${minutes} min"
            else -> "${totalSeconds} sec"
        }
    }

    @SuppressLint("StringFormatInvalid", "StringFormatMatches")
    private fun getChannelAndVideoString(playlist: Playlist, count: Int, totalDuration: Long = 0): String {
        val countFormatted = java.text.NumberFormat.getIntegerInstance().format(count.coerceAtLeast(0))
        val countStr = if (count == 1) "1 song" else "$countFormatted songs"
        val durationStr = formatCleanDuration(totalDuration)

        val metaList = mutableListOf<String>()
        if (!playlist.uploader.isNullOrEmpty()) {
            metaList.add(playlist.uploader)
        }
        metaList.add(countStr)
        if (durationStr.isNotEmpty()) {
            metaList.add(durationStr)
        }
        return metaList.joinToString(" • ")
    }

    @SuppressLint("SetTextI18n")
    private fun updatePlaylistDuration(updatedList: List<PlaylistItem>) {
        durationJob?.cancel()
        val totalDuration = updatedList.sumOf { it.item.duration ?: 0 }
        val playlistCount = updatedList.size
        val baseInfo = getChannelAndVideoString(
            Playlist(name = playlistName, videos = playlistCount),
            playlistCount,
            totalDuration
        )
        binding.playlistInfo.text = baseInfo
        if (playlistType == PlaylistType.LOCAL && !isOfflineSongs && playlistCount > 0) {
            val itemsSnapshot = updatedList.map {
                Triple(
                    it.item.url.orEmpty().toID(),
                    it.item.title.orEmpty(),
                    it.item.uploaderName.orEmpty()
                )
            }
            durationJob = viewLifecycleOwner.lifecycleScope.launch {
                val offlineMatchedCount = withContext(Dispatchers.Default) {
                    itemsSnapshot.count { (vid, title, artist) ->
                        app.libre.helpers.LocalAudioMatcher.getLocalPath(vid) != null ||
                            (vid.startsWith("/") && java.io.File(vid).exists()) ||
                            app.libre.helpers.LocalAudioMatcher.getLocalPathByTitle(title, artist) != null
                    }
                }
                val b = _binding ?: return@launch
                b.playlistInfo.text = "$baseInfo • $offlineMatchedCount/$playlistCount offline"
            }
        }
    }

    // Update the Cover/Thumbnail of the playlist if the first video was removed
    private fun setPlaylistThumbnail(thumbnailUrl: String?) {
        val effectiveThumbnail = thumbnailUrl?.takeIf { it.isNotBlank() }
            ?: playlistFeed.firstOrNull { !it.thumbnail.isNullOrBlank() }?.thumbnail
            ?: playlistFeed.lastOrNull { !it.thumbnail.isNullOrBlank() }?.thumbnail
        playlistThumbnailUrl = effectiveThumbnail
        if (!effectiveThumbnail.isNullOrEmpty()) {
            ImageHelper.loadImage(effectiveThumbnail, binding.thumbnail)
            lifecycleScope.launch {
                val ctx = context ?: return@launch
                val bitmap = ImageHelper.getImage(ctx, effectiveThumbnail)
                if (bitmap != null) {
                    withContext(Dispatchers.Default) {
                        val softBitmap = if (bitmap.config == android.graphics.Bitmap.Config.HARDWARE) {
                            bitmap.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                        } else bitmap

                        val palette = runCatching {
                            androidx.palette.graphics.Palette.from(softBitmap).generate()
                        }.getOrNull() ?: return@withContext

                        val dominantColor = palette.getDominantColor(android.graphics.Color.TRANSPARENT)
                        val darkVibrant = palette.getDarkVibrantColor(dominantColor)
                        val currentCtx = context ?: return@withContext
                        val bgColor = ThemeHelper.getThemeColor(currentCtx, android.R.attr.colorBackground)

                        val topColor = androidx.core.graphics.ColorUtils.blendARGB(darkVibrant, bgColor, 0.45f)
                        val gradient = android.graphics.drawable.GradientDrawable(
                            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                            intArrayOf(topColor, bgColor)
                        )

                        withContext(Dispatchers.Main) {
                            headerTopColor = topColor
                            headerBgColor = bgColor
                            _binding?.playlistCollapsingTb?.background = gradient
                            val mainAct = activity as? app.libre.ui.activities.MainActivity
                            mainAct?.findViewById<View>(R.id.appBarLayout)?.setBackgroundColor(topColor)
                            mainAct?.findViewById<View>(R.id.toolbar)?.setBackgroundColor(topColor)
                        }
                    }
                }
            }
        } else {
            binding.thumbnail.setImageResource(R.drawable.ic_empty_playlist)
            binding.thumbnail.setPadding(64f.dpToPx())
            binding.thumbnail.setBackgroundColor(com.google.android.material.R.attr.colorSurface)
        }
    }


    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // manually restore the recyclerview state due to https://github.com/material-components/material-components-android/issues/3473
        binding.playlistRecView.layoutManager?.onRestoreInstanceState(recyclerViewState)
    }
}
