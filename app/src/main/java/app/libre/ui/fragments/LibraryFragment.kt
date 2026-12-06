package app.libre.ui.fragments

import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import android.widget.Toast
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.libre.R
import app.libre.api.PlaylistsHelper
import app.libre.api.obj.Playlists
import app.libre.constants.IntentData
import app.libre.constants.PreferenceKeys
import app.libre.databinding.FragmentLibraryBinding
import app.libre.db.DatabaseHolder
import app.libre.db.obj.PlaylistBookmark
import app.libre.enums.PlaylistType
import app.libre.extensions.TAG
import app.libre.extensions.addSpringTouchFeedback
import app.libre.extensions.ceilHalf
import app.libre.extensions.dpToPx
import app.libre.extensions.toID
import app.libre.ui.extensions.animatePaddingBottom
import app.libre.helpers.LocalAudioMatcher
import app.libre.helpers.NavigationHelper
import app.libre.helpers.PreferenceHelper
import app.libre.parcelable.PlayerData
import app.libre.util.PlayingQueue
import app.libre.ui.adapters.PlaylistBookmarkAdapter
import app.libre.ui.adapters.PlaylistsAdapter
import app.libre.ui.base.DynamicLayoutManagerFragment
import app.libre.ui.dialogs.CreatePlaylistDialog
import app.libre.ui.dialogs.CreatePlaylistDialog.Companion.CREATE_PLAYLIST_DIALOG_REQUEST_KEY
import app.libre.ui.models.CommonPlayerViewModel
import app.libre.ui.models.PlaylistViewModel
import app.libre.ui.activities.MainActivity
import app.libre.ui.sheets.BaseBottomSheet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

import app.libre.ui.sheets.PlaylistOptionsBottomSheet

class LibraryFragment : DynamicLayoutManagerFragment(R.layout.fragment_library) {
    private var _binding: FragmentLibraryBinding? = null
    private val binding get() = _binding!!

    private val commonPlayerViewModel: CommonPlayerViewModel by activityViewModels()
    private val playlistViewModel: PlaylistViewModel by activityViewModels()

    private val playlistsAdapter = PlaylistsAdapter(PlaylistsHelper.getPrivatePlaylistType())
    private val playlistBookmarkAdapter = PlaylistBookmarkAdapter()

    private var allPlaylists: List<Playlists> = emptyList()
    private var allBookmarks: List<PlaylistBookmark> = emptyList()

    override fun setLayoutManagers(gridItems: Int) {
        val isLandscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        _binding?.playlistRecView?.layoutManager = GridLayoutManager(context, if (isLandscape) 2 else 1)
        _binding?.bookmarksRecView?.layoutManager = GridLayoutManager(context, if (isLandscape) 5 else 3)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        _binding = FragmentLibraryBinding.bind(view)
        super.onViewCreated(view, savedInstanceState)

        val isLandscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        binding.playlistRecView.layoutManager = GridLayoutManager(context, if (isLandscape) 2 else 1)
        binding.bookmarksRecView.layoutManager = GridLayoutManager(context, if (isLandscape) 5 else 3)

        binding.bookmarksRecView.itemAnimator = null
        binding.playlistRecView.itemAnimator = null
        binding.bookmarksRecView.adapter = playlistBookmarkAdapter
        binding.playlistRecView.adapter = playlistsAdapter

        playlistViewModel.searchQuery.observe(viewLifecycleOwner) {
            renderFilteredCollections()
        }

        // Apply tactile spring feedback to cards and action buttons
        binding.btnCreatePlaylist.addSpringTouchFeedback()
        binding.sortTV.addSpringTouchFeedback()
        binding.btnGlobalShuffle.addSpringTouchFeedback()
        binding.collectSearchBar.addSpringTouchFeedback(0.97f)

        binding.collectSearchBar.setOnClickListener {
            findNavController().navigate(R.id.openSearch)
        }
        binding.chipCollectTarget.setOnClickListener {
            showCollectTargetPicker()
        }
        updateCollectTargetChip()

        // listen for playlists to become deleted
        playlistsAdapter.registerAdapterDataObserver(object :
            RecyclerView.AdapterDataObserver() {
            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
                _binding?.nothingHere?.isVisible = playlistsAdapter.itemCount == 0
                _binding?.sortTV?.isVisible = playlistsAdapter.itemCount > 0
                super.onItemRangeRemoved(positionStart, itemCount)
            }
        })

        fetchPlaylists()
        initBookmarks()

        binding.btnGlobalShuffle.setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
            shuffleAllLibrary()
        }

        binding.btnCreatePlaylist.setOnClickListener {
            CreatePlaylistDialog().show(childFragmentManager, CreatePlaylistDialog::class.java.name)
        }

        childFragmentManager.setFragmentResultListener(
            CREATE_PLAYLIST_DIALOG_REQUEST_KEY,
            this
        ) { _, resultBundle ->
            val isPlaylistCreated = resultBundle.getBoolean(IntentData.playlistTask)
            if (isPlaylistCreated) {
                fetchPlaylists()
            }
        }

        val updateCallback: (String, Bundle) -> Unit = { _, _ ->
            fetchPlaylists()
            initBookmarks()
        }
        parentFragmentManager.setFragmentResultListener("playlist_reload_key", viewLifecycleOwner, updateCallback)
        parentFragmentManager.setFragmentResultListener(PlaylistOptionsBottomSheet.PLAYLIST_OPTIONS_REQUEST_KEY, viewLifecycleOwner, updateCallback)
        activity?.supportFragmentManager?.setFragmentResultListener("playlist_reload_key", viewLifecycleOwner, updateCallback)
        activity?.supportFragmentManager?.setFragmentResultListener(PlaylistOptionsBottomSheet.PLAYLIST_OPTIONS_REQUEST_KEY, viewLifecycleOwner, updateCallback)

        val updateLibraryBottomPadding = {
            val isMini = commonPlayerViewModel.isMiniPlayerVisible.value == true
            val bottomOffset = commonPlayerViewModel.bottomNavOffsetPx.value ?: 0
            val navBottom = if (bottomOffset > 0) 0 else (commonPlayerViewModel.systemBarInsets.value?.bottom ?: 0)
            val bottomInset = if (isMini) (82f.dpToPx() + navBottom) else (navBottom + 16f.dpToPx())
            binding.libraryScrollView.animatePaddingBottom(bottomInset)
        }

        commonPlayerViewModel.isMiniPlayerVisible.observe(viewLifecycleOwner) {
            updateLibraryBottomPadding()
        }
        commonPlayerViewModel.systemBarInsets.observe(viewLifecycleOwner) {
            updateLibraryBottomPadding()
        }
        commonPlayerViewModel.bottomNavOffsetPx.observe(viewLifecycleOwner) {
            updateLibraryBottomPadding()
        }

        val sortOptions = resources.getStringArray(R.array.playlistSortingOptions)
        val sortOptionValues = resources.getStringArray(R.array.playlistSortingOptionsValues)
        val order = PreferenceHelper.getString(
            "playlists_order",
            sortOptionValues.first()
        )
        val orderIndex = sortOptionValues.indexOf(order)
        val currentSort = sortOptions.getOrNull(orderIndex) ?: sortOptions.firstOrNull().orEmpty()
        binding.sortTV.contentDescription = currentSort
        binding.sortTV.tooltipText = currentSort

        binding.sortTV.setOnClickListener {
            BaseBottomSheet().apply {
                setSimpleItems(sortOptions.toList()) { index ->
                    val selectedSort = sortOptions[index]
                    binding.sortTV.contentDescription = selectedSort
                    binding.sortTV.tooltipText = selectedSort
                    val value = sortOptionValues[index]
                    PreferenceHelper.putString("playlists_order", value)
                    fetchPlaylists()
                }
            }.show(childFragmentManager)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    override fun onResume() {
        super.onResume()
        updateCollectTargetChip()
        fetchPlaylists()
        initBookmarks()
    }

    private fun updateCollectTargetChip() {
        val b = _binding ?: return
        val target = app.libre.helpers.CollectTargetHelper.getTargetPlaylist()
        b.chipCollectTarget.text = if (target != null) {
            getString(R.string.collect_target_selected, target.name)
        } else {
            getString(R.string.collect_target_ask)
        }
    }

    private fun showCollectTargetPicker() {
        viewLifecycleOwner.lifecycleScope.launch {
            val playlists = withContext(Dispatchers.IO) {
                runCatching { PlaylistsHelper.getPlaylists() }.getOrDefault(emptyList())
            }
            if (!isAdded) return@launch
            val labels = listOf(getString(R.string.collect_target_ask)) + playlists.map { it.name.orEmpty() }
            BaseBottomSheet().apply {
                setSimpleItems(labels) { index ->
                    if (index == 0) {
                        app.libre.helpers.CollectTargetHelper.setTargetPlaylist(null, null)
                    } else {
                        val chosen = playlists[index - 1]
                        app.libre.helpers.CollectTargetHelper.setTargetPlaylist(chosen.id, chosen.name)
                    }
                    updateCollectTargetChip()
                }
            }.show(childFragmentManager)
        }
    }

    private fun shuffleAllLibrary() {
        viewLifecycleOwner.lifecycleScope.launch {
            val (offlineTracks, localPlaylists) = withContext(Dispatchers.IO) {
                val offline = LocalAudioMatcher.getAllOfflineStreamItems()
                val playlists = try {
                    DatabaseHolder.Database.localPlaylistsDao().getAll()
                } catch (e: Exception) {
                    emptyList()
                }
                offline to playlists
            }
            val playlistStreams = localPlaylists.flatMap { it.videos.map { v -> v.toStreamItem() } }
            val combined = (offlineTracks + playlistStreams).distinctBy { (it.url ?: "").toID() }
            if (combined.isNotEmpty()) {
                val shuffled = combined.shuffled()
                val first = shuffled.first()
                val firstUrl = first.url.orEmpty()
                PlayingQueue.setStreams(shuffled, first)
                val isLocal = first.source == "offline" || LocalAudioMatcher.getLocalPath(firstUrl) != null || (firstUrl.startsWith("/") && java.io.File(firstUrl).exists())
                NavigationHelper.navigateVideo(
                    requireContext(),
                    playerData = PlayerData(
                        videoId = firstUrl.toID(),
                        isOffline = isLocal,
                        keepQueue = true,
                        source = if (isLocal) "offline" else first.source
                    ),
                    audioOnlyPlayerRequested = true
                )
            } else {
                Toast.makeText(context, R.string.emptyList, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun initBookmarks() {
        viewLifecycleOwner.lifecycleScope.launch {
            val bookmarks = withContext(Dispatchers.IO) {
                DatabaseHolder.Database.playlistBookmarkDao().getAll()
            }

            val binding = _binding ?: return@launch
            allBookmarks = bookmarks
            renderFilteredCollections()
        }
    }

    private fun fetchPlaylists() {
        viewLifecycleOwner.lifecycleScope.launch {
            val playlists = try {
                withContext(Dispatchers.IO) {
                    PlaylistsHelper.getPlaylists()
                }
            } catch (e: Exception) {
                Log.e(TAG(), e.toString())
                Toast.makeText(context, R.string.unknown_error, Toast.LENGTH_SHORT).show()
                return@launch
            }

            if (_binding == null) return@launch
            allPlaylists = playlists
            renderFilteredCollections()
        }
    }

    private fun renderFilteredCollections() {
        val binding = _binding ?: return
        val q = playlistViewModel.searchQuery.value?.trim().orEmpty()
        val filteredBookmarks = if (q.isEmpty()) {
            allBookmarks
        } else {
            allBookmarks.filter {
                LocalAudioMatcher.matchesFoldedQuery(
                    "${it.playlistName.orEmpty()} ${it.uploader.orEmpty()}",
                    q
                )
            }
        }
        binding.bookmarksContainer.isVisible = filteredBookmarks.isNotEmpty()
        playlistBookmarkAdapter.submitList(filteredBookmarks)

        val filteredPlaylists = if (q.isEmpty()) {
            allPlaylists
        } else {
            allPlaylists.filter {
                LocalAudioMatcher.matchesFoldedQuery(
                    "${it.name.orEmpty()} ${it.shortDescription.orEmpty()}",
                    q
                )
            }
        }
        showPlaylists(filteredPlaylists)
        if (filteredPlaylists.isEmpty()) {
            binding.sortTV.isVisible = false
            binding.nothingHere.isVisible = true
        }
    }

    private fun showPlaylists(playlists: List<Playlists>) {
        val binding = _binding ?: return

        binding.nothingHere.isGone = true
        binding.sortTV.isVisible = true
        playlistsAdapter.submitList(playlists)
    }
}
