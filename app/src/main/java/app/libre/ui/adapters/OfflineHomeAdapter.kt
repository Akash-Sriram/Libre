package app.libre.ui.adapters

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import app.libre.api.PlaylistsHelper
import app.libre.api.obj.StreamItem
import app.libre.databinding.ItemOfflineSectionHeaderBinding
import app.libre.databinding.PlaylistTrackRowBinding
import app.libre.ui.adapters.callbacks.DiffUtilItemCallback

sealed class OfflineHomeRow(val rowId: String) {
    data class Header(
        val id: String,
        val title: String,
        val trailingLabel: String? = null,
        val subtitle: String? = null,
        val onTrailingClick: (() -> Unit)? = null
    ) : OfflineHomeRow("header:$id")

    data class Track(
        val sectionTag: String,
        val item: StreamItem,
        val queueSource: List<StreamItem>,
        val playCountBadge: String? = null
    ) : OfflineHomeRow("track:$sectionTag:${item.url.orEmpty()}")
}

/**
 * Multi-section adapter for the Offline Home tab: renders Recent, Most Played, and All Tracks
 * in one smooth flat RecyclerView while reusing [PlaylistAdapter.bindTrackRow].
 */
class OfflineHomeAdapter(
    private val onTrackClick: (StreamItem, List<StreamItem>) -> Unit
) : ListAdapter<OfflineHomeRow, RecyclerView.ViewHolder>(
    DiffUtilItemCallback(
        areItemsTheSame = { old, new -> old.rowId == new.rowId },
        areContentsTheSame = { old, new -> old == new }
    )
) {

    class HeaderHolder(val binding: ItemOfflineSectionHeaderBinding) : RecyclerView.ViewHolder(binding.root)
    class TrackHolder(val binding: PlaylistTrackRowBinding) : RecyclerView.ViewHolder(binding.root)

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is OfflineHomeRow.Header -> VIEW_TYPE_HEADER
        is OfflineHomeRow.Track -> VIEW_TYPE_TRACK
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == VIEW_TYPE_HEADER) {
            HeaderHolder(ItemOfflineSectionHeaderBinding.inflate(inflater, parent, false))
        } else {
            TrackHolder(PlaylistTrackRowBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is OfflineHomeRow.Header -> with((holder as HeaderHolder).binding) {
                sectionTitle.text = row.title
                if (!row.trailingLabel.isNullOrBlank()) {
                    sectionAction.text = row.trailingLabel
                    sectionAction.isVisible = true
                    sectionAction.isClickable = row.onTrailingClick != null
                    sectionAction.setOnClickListener { row.onTrailingClick?.invoke() }
                } else {
                    sectionAction.isGone = true
                    sectionAction.setOnClickListener(null)
                }
                if (!row.subtitle.isNullOrBlank()) {
                    sectionSubtitle.text = row.subtitle
                    sectionSubtitle.isVisible = true
                } else {
                    sectionSubtitle.isGone = true
                }
            }

            is OfflineHomeRow.Track -> PlaylistAdapter.bindTrackRow(
                binding = (holder as TrackHolder).binding,
                streamItem = row.item,
                playlistId = PlaylistsHelper.OFFLINE_PLAYLIST_ID,
                isLocalPlaylist = true,
                showSourceBadge = false,
                customBadgeText = row.playCountBadge,
                onOptionsUpdated = {
                    val pos = holder.bindingAdapterPosition
                    if (pos != RecyclerView.NO_POSITION) {
                        notifyItemChanged(pos)
                    }
                },
                onVideoClick = { clicked ->
                    onTrackClick(clicked, row.queueSource)
                }
            )
        }
    }

    companion object {
        const val VIEW_TYPE_HEADER = 0
        const val VIEW_TYPE_TRACK = 1
    }
}
