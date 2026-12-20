package app.libre.ui.fragments

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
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
import app.libre.databinding.FragmentLibraryBinding
import app.libre.extensions.addSpringTouchFeedback
import app.libre.extensions.dpToPx
import app.libre.helpers.PreferenceHelper
import app.libre.ui.adapters.PlaylistBookmarkAdapter
import app.libre.ui.adapters.PlaylistsAdapter
import app.libre.ui.base.DynamicLayoutManagerFragment
import app.libre.ui.dialogs.CreatePlaylistDialog
import app.libre.ui.dialogs.CreatePlaylistDialog.Companion.CREATE_PLAYLIST_DIALOG_REQUEST_KEY
import app.libre.ui.extensions.animatePaddingBottom
import app.libre.ui.models.CommonPlayerViewModel
import app.libre.ui.models.LibraryViewModel
import app.libre.ui.sheets.BaseBottomSheet
import app.libre.ui.sheets.PlaylistOptionsBottomSheet
import kotlinx.coroutines.launch

class LibraryFragment : DynamicLayoutManagerFragment(R.layout.fragment_library) {
    private var _binding: FragmentLibraryBinding? = null
    private val binding get() = _binding!!

    private val commonPlayerViewModel: CommonPlayerViewModel by activityViewModels()
    private val libraryViewModel: LibraryViewModel by viewModels()

    private val playlistsAdapter = PlaylistsAdapter(PlaylistsHelper.getPrivatePlaylistType())
    private val playlistBookmarkAdapter = PlaylistBookmarkAdapter()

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

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                libraryViewModel.uiState.collect { state ->
                    if (state.playlistsError) {
                        Toast.makeText(context, R.string.unknown_error, Toast.LENGTH_SHORT).show()
                        libraryViewModel.clearPlaylistsError()
                    }
                    if (state.hasLoadedPlaylists || state.bookmarks.isNotEmpty()) {
                        renderFilteredCollections()
                    }
                }
            }
        }

        // Apply tactile spring feedback to cards and action buttons
        binding.btnCreatePlaylist.addSpringTouchFeedback()
        binding.sortTV.addSpringTouchFeedback()
        binding.btnCollectSearch.addSpringTouchFeedback()

        binding.btnCollectSearch.setOnClickListener {
            findNavController().navigate(R.id.openSearch)
        }

        // listen for playlists to become deleted
        playlistsAdapter.registerAdapterDataObserver(object :
            RecyclerView.AdapterDataObserver() {
            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
                _binding?.nothingHere?.isVisible = playlistsAdapter.itemCount == 0
                _binding?.sortTV?.isVisible = playlistsAdapter.itemCount > 0
                super.onItemRangeRemoved(positionStart, itemCount)
            }
        })

        libraryViewModel.refreshAll()

        binding.btnCreatePlaylist.setOnClickListener {
            CreatePlaylistDialog().show(childFragmentManager, CreatePlaylistDialog::class.java.name)
        }

        childFragmentManager.setFragmentResultListener(
            CREATE_PLAYLIST_DIALOG_REQUEST_KEY,
            this
        ) { _, resultBundle ->
            val isPlaylistCreated = resultBundle.getBoolean(IntentData.playlistTask)
            if (isPlaylistCreated) {
                libraryViewModel.fetchPlaylists()
            }
        }

        val updateCallback: (String, Bundle) -> Unit = { _, _ ->
            libraryViewModel.refreshAll()
        }
        parentFragmentManager.setFragmentResultListener("playlist_reload_key", viewLifecycleOwner, updateCallback)
        parentFragmentManager.setFragmentResultListener(PlaylistOptionsBottomSheet.PLAYLIST_OPTIONS_REQUEST_KEY, viewLifecycleOwner, updateCallback)
        activity?.supportFragmentManager?.setFragmentResultListener("playlist_reload_key", viewLifecycleOwner, updateCallback)
        activity?.supportFragmentManager?.setFragmentResultListener(PlaylistOptionsBottomSheet.PLAYLIST_OPTIONS_REQUEST_KEY, viewLifecycleOwner, updateCallback)

        val updateLibraryBottomPadding = {
            val b = _binding
            if (b != null) {
                val isMini = commonPlayerViewModel.isMiniPlayerVisible.value == true
                val bottomOffset = commonPlayerViewModel.bottomNavOffsetPx.value ?: 0
                val navBottom = if (bottomOffset > 0) 0 else (commonPlayerViewModel.systemBarInsets.value?.bottom ?: 0)
                val fabBottom = if (isMini) (88f.dpToPx() + navBottom) else (16f.dpToPx() + navBottom)
                val bottomInset = if (isMini) (152f.dpToPx() + navBottom) else (84f.dpToPx() + navBottom)
                b.libraryScrollView.animatePaddingBottom(bottomInset)
                (b.btnCollectSearch.layoutParams as? android.view.ViewGroup.MarginLayoutParams)?.let { lp ->
                    if (lp.bottomMargin != fabBottom) {
                        lp.bottomMargin = fabBottom
                        b.btnCollectSearch.layoutParams = lp
                    }
                }
            }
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
                    libraryViewModel.fetchPlaylists()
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
        libraryViewModel.refreshAll()
    }

    private fun renderFilteredCollections() {
        val binding = _binding ?: return
        val filteredBookmarks = libraryViewModel.filterBookmarks(null)
        binding.bookmarksContainer.isVisible = filteredBookmarks.isNotEmpty()
        playlistBookmarkAdapter.submitList(filteredBookmarks)

        val filteredPlaylists = libraryViewModel.filterPlaylists(null)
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
