package app.libre.ui.sheets

import android.os.Bundle
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isGone
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.libre.R
import app.libre.api.PlaylistsHelper
import app.libre.api.obj.StreamItem
import app.libre.extensions.addSpringTouchFeedback
import app.libre.extensions.dpToPx
import app.libre.extensions.toID
import app.libre.helpers.ImageHelper
import app.libre.helpers.LocalAudioMatcher
import app.libre.helpers.NavigationHelper
import app.libre.helpers.OfflineLibraryHelper
import app.libre.helpers.OfflinePivot
import app.libre.helpers.ThemeHelper
import app.libre.parcelable.PlayerData
import app.libre.ui.adapters.PlaylistAdapter
import app.libre.util.PlayingQueue
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Dedicated offline Album / Artist detail sheet that resolves local tracks directly
 * from [LocalAudioMatcher] with Play All, Shuffle, and tracklist playback.
 */
class OfflineGroupBottomSheet : BottomSheetDialogFragment() {

    private var pivot: OfflinePivot = OfflinePivot.ALBUMS
    private var groupName: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pivot = runCatching {
            OfflinePivot.valueOf(arguments?.getString(ARG_PIVOT).orEmpty())
        }.getOrDefault(OfflinePivot.ALBUMS)
        groupName = arguments?.getString(ARG_GROUP_NAME).orEmpty()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        val pad = 16f.dpToPx()

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        val artwork = ImageView(ctx).apply {
            val size = 64f.dpToPx()
            layoutParams = LinearLayout.LayoutParams(size, size)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        val titleCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = 12f.dpToPx()
            }
        }
        val titleTv = TextView(ctx).apply {
            text = groupName
            textSize = 18f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(ThemeHelper.getThemeColor(ctx, com.google.android.material.R.attr.colorOnSurface))
            maxLines = 2
        }
        val subtitleTv = TextView(ctx).apply {
            textSize = 13f
            setTextColor(ThemeHelper.getThemeColor(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant))
            maxLines = 1
        }
        titleCol.addView(titleTv)
        titleCol.addView(subtitleTv)
        headerRow.addView(artwork)
        headerRow.addView(titleCol)
        root.addView(headerRow)

        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 12f.dpToPx(), 0, 8f.dpToPx())
        }
        val playAllBtn = MaterialButton(ctx).apply {
            text = getString(R.string.play_all)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = 6f.dpToPx()
            }
            addSpringTouchFeedback()
        }
        val shuffleBtn = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = getString(R.string.shuffle)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = 6f.dpToPx()
            }
            addSpringTouchFeedback()
        }
        btnRow.addView(playAllBtn)
        btnRow.addView(shuffleBtn)
        root.addView(btnRow)

        val recycler = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                380f.dpToPx()
            )
        }
        root.addView(recycler)

        viewLifecycleOwner.lifecycleScope.launch {
            val tracks = withContext(Dispatchers.IO) {
                LocalAudioMatcher.ensureLoaded(ctx.applicationContext)
                val all = LocalAudioMatcher.getAllOfflineStreamItems()
                val groups = OfflineLibraryHelper.buildGroups(all, pivot, null)
                val cleanTarget = groupName.trim()
                val matched = groups.firstOrNull { it.title.equals(cleanTarget, ignoreCase = true) }
                    ?: groups.firstOrNull {
                        it.title.contains(cleanTarget, ignoreCase = true) ||
                            cleanTarget.contains(it.title, ignoreCase = true)
                    }
                val raw = matched?.tracks.orEmpty()
                if (pivot == OfflinePivot.ALBUMS) {
                    raw.sortedWith(
                        compareBy<StreamItem> {
                            LocalAudioMatcher.getTrackNumberFromFile(it.url.orEmpty().toID(), it.title) ?: Int.MAX_VALUE
                        }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.title.orEmpty() }
                    )
                } else {
                    raw.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title.orEmpty() })
                }
            }

            if (!isAdded) return@launch
            if (tracks.isEmpty()) {
                subtitleTv.text = "No matching offline tracks"
                btnRow.isGone = true
                return@launch
            }

            val totalSec = tracks.sumOf { it.duration ?: 0L }
            val durStr = if (totalSec > 0L) " · ${DateUtils.formatElapsedTime(totalSec)}" else ""
            val kindLabel = if (pivot == OfflinePivot.ALBUMS) "Album" else "Artist"
            subtitleTv.text = "$kindLabel · ${tracks.size} songs$durStr"
            ImageHelper.loadImage(tracks.firstOrNull()?.thumbnail, artwork, false)

            val adapter = PlaylistAdapter(
                playlistId = PlaylistsHelper.OFFLINE_PLAYLIST_ID,
                isLocalPlaylist = true,
                showSourceBadge = false
            ) { clicked ->
                launchQueue(clicked, tracks)
            }
            recycler.adapter = adapter
            adapter.submitList(tracks.mapIndexed { idx, item -> app.libre.ui.adapters.PlaylistItem(item, idx) })

            playAllBtn.setOnClickListener {
                launchQueue(tracks.first(), tracks)
            }
            shuffleBtn.setOnClickListener {
                val shuffled = PlayingQueue.smartShuffleList(tracks)
                if (shuffled.isNotEmpty()) launchQueue(shuffled.first(), shuffled)
            }
        }

        return root
    }

    private fun launchQueue(startItem: StreamItem, queue: List<StreamItem>) {
        val ctx = context ?: return
        val startId = startItem.url.orEmpty().toID()
        if (startId.isBlank()) return
        PlayingQueue.setStreams(queue.map { it.copy(source = "offline") })
        PlayingQueue.updateCurrent(startItem.copy(source = "offline"))
        dismiss()
        NavigationHelper.navigateVideo(
            ctx,
            playerData = PlayerData(
                videoId = startId,
                isOffline = true,
                keepQueue = true,
                source = "offline"
            ),
            audioOnlyPlayerRequested = true
        )
    }

    companion object {
        private const val ARG_PIVOT = "arg_pivot"
        private const val ARG_GROUP_NAME = "arg_group_name"

        fun newInstance(pivot: OfflinePivot, groupName: String): OfflineGroupBottomSheet =
            OfflineGroupBottomSheet().apply {
                arguments = Bundle().apply {
                    putString(ARG_PIVOT, pivot.name)
                    putString(ARG_GROUP_NAME, groupName)
                }
            }
    }
}
