package app.libre.ui.adapters

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import app.libre.api.obj.StreamItem
import app.libre.databinding.ItemOfflineQuickMixesBinding
import app.libre.databinding.ItemOfflineRediscoverCardBinding
import app.libre.databinding.ItemOfflineRediscoverCarouselBinding
import app.libre.databinding.ItemOfflineSectionHeaderBinding
import app.libre.databinding.ItemOfflineShelfTrackBinding
import app.libre.databinding.PlaylistTrackRowBinding
import app.libre.extensions.addSpringTouchFeedback
import app.libre.extensions.toID
import app.libre.helpers.ImageHelper
import app.libre.helpers.LocalAudioMatcher
import app.libre.ui.adapters.callbacks.DiffUtilItemCallback

sealed class OfflineHomeRow(val rowId: String) {
    data class Header(
        val id: String,
        val title: String,
        val trailingLabel: String? = null,
        val subtitle: String? = null,
        val onTrailingClick: (() -> Unit)? = null
    ) : OfflineHomeRow("header:$id")

    data class HorizontalShelf(
        val shelfId: String,
        val items: List<StreamItem>,
        val queueSource: List<StreamItem>,
        val isGridTrackRows: Boolean = false
    ) : OfflineHomeRow("shelf:$shelfId:${items.size}")

    data class QuickMixes(
        val onTrackMix: () -> Unit,
        val onAlbumMix: () -> Unit,
        val onDecadeMix: () -> Unit
    ) : OfflineHomeRow("quick_mixes")

    data class Track(
        val sectionTag: String,
        val item: StreamItem,
        val queueSource: List<StreamItem>,
        val playCountBadge: String? = null
    ) : OfflineHomeRow("track:$sectionTag:${item.url.orEmpty()}")
}

/**
 * Multi-section adapter for the Offline Home tab: renders Rediscover carousel,
 * Quick Mixes, Favorites, Recent, and Most Played shelves.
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
    class CarouselHolder(val binding: ItemOfflineRediscoverCarouselBinding) : RecyclerView.ViewHolder(binding.root)
    class QuickMixesHolder(val binding: ItemOfflineQuickMixesBinding) : RecyclerView.ViewHolder(binding.root)
    class TrackHolder(val binding: PlaylistTrackRowBinding) : RecyclerView.ViewHolder(binding.root)

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is OfflineHomeRow.Header -> VIEW_TYPE_HEADER
        is OfflineHomeRow.HorizontalShelf -> VIEW_TYPE_CAROUSEL
        is OfflineHomeRow.QuickMixes -> VIEW_TYPE_QUICK_MIXES
        is OfflineHomeRow.Track -> VIEW_TYPE_TRACK
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_HEADER -> HeaderHolder(ItemOfflineSectionHeaderBinding.inflate(inflater, parent, false))
            VIEW_TYPE_CAROUSEL -> CarouselHolder(ItemOfflineRediscoverCarouselBinding.inflate(inflater, parent, false))
            VIEW_TYPE_QUICK_MIXES -> QuickMixesHolder(ItemOfflineQuickMixesBinding.inflate(inflater, parent, false))
            else -> TrackHolder(PlaylistTrackRowBinding.inflate(inflater, parent, false))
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

            is OfflineHomeRow.HorizontalShelf -> {
                val rv = (holder as CarouselHolder).binding.rediscoverRecycler
                if (row.isGridTrackRows) {
                    val spanRows = row.items.size.coerceIn(1, 3)
                    val gm = rv.layoutManager as? GridLayoutManager
                    if (gm == null || gm.orientation != RecyclerView.HORIZONTAL || gm.spanCount != spanRows) {
                        rv.layoutManager = GridLayoutManager(rv.context, spanRows, RecyclerView.HORIZONTAL, false)
                    }
                    rv.adapter = ShelfTrackAdapter(row.items) { clicked ->
                        onTrackClick(clicked, row.queueSource)
                    }
                } else {
                    if (rv.layoutManager !is LinearLayoutManager || rv.layoutManager is GridLayoutManager) {
                        rv.layoutManager = LinearLayoutManager(rv.context, LinearLayoutManager.HORIZONTAL, false)
                    }
                    rv.adapter = RediscoverCardAdapter(row.items) { clicked ->
                        onTrackClick(clicked, row.queueSource)
                    }
                }
            }

            is OfflineHomeRow.QuickMixes -> with((holder as QuickMixesHolder).binding) {
                mixTrack.addSpringTouchFeedback(0.95f)
                mixAlbum.addSpringTouchFeedback(0.95f)
                mixDecade.addSpringTouchFeedback(0.95f)
                mixTrack.setOnClickListener { row.onTrackMix() }
                mixAlbum.setOnClickListener { row.onAlbumMix() }
                mixDecade.setOnClickListener { row.onDecadeMix() }
            }

            is OfflineHomeRow.Track -> PlaylistAdapter.bindTrackRow(
                binding = (holder as TrackHolder).binding,
                streamItem = row.item,
                playlistId = "offline_home",
                isLocalPlaylist = true,
                showSourceBadge = false,
                customBadgeText = row.playCountBadge,
                onVideoClick = { onTrackClick(row.item, row.queueSource) }
            )
        }
    }

    private class RediscoverCardAdapter(
        private val items: List<StreamItem>,
        private val onClick: (StreamItem) -> Unit
    ) : RecyclerView.Adapter<RediscoverCardAdapter.CardHolder>() {

        class CardHolder(val binding: ItemOfflineRediscoverCardBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CardHolder {
            val binding = ItemOfflineRediscoverCardBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return CardHolder(binding)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: CardHolder, position: Int) {
            val item = items[position]
            holder.binding.cardTitle.text = item.title.orEmpty()
            holder.binding.cardSubtitle.text = item.albumName?.takeIf { it.isNotBlank() } ?: item.uploaderName.orEmpty()
            ImageHelper.loadImage(item.thumbnail, holder.binding.cardArtwork, true)
            holder.binding.root.addSpringTouchFeedback(0.96f)
            holder.binding.root.setOnClickListener { onClick(item) }
        }
    }

    private class ShelfTrackAdapter(
        private val items: List<StreamItem>,
        private val onClick: (StreamItem) -> Unit
    ) : RecyclerView.Adapter<ShelfTrackAdapter.ShelfHolder>() {

        class ShelfHolder(val binding: ItemOfflineShelfTrackBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ShelfHolder {
            val binding = ItemOfflineShelfTrackBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return ShelfHolder(binding)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: ShelfHolder, position: Int) {
            val item = items[position]
            val vid = item.url.orEmpty().toID()
            val tags = LocalAudioMatcher.getTags(vid, item.title)
            val artist = (tags?.artist ?: item.uploaderName).orEmpty()
            val year = tags?.year?.takeIf { it.isNotBlank() }
            holder.binding.trackTitle.text = tags?.title?.takeIf { it.isNotBlank() } ?: item.title.orEmpty()
            holder.binding.trackSubtitle.text = when {
                artist.isNotBlank() && year != null -> "$artist • $year"
                artist.isNotBlank() -> artist
                else -> item.albumName.orEmpty()
            }
            val dur = item.duration ?: 0L
            holder.binding.trackDuration.text = if (dur > 0L) {
                android.text.format.DateUtils.formatElapsedTime(dur)
            } else {
                ""
            }
            ImageHelper.loadImage(item.thumbnail, holder.binding.trackArtwork, true)
            holder.binding.root.addSpringTouchFeedback(0.98f)
            holder.binding.root.setOnClickListener { onClick(item) }
        }
    }

    companion object {
        const val VIEW_TYPE_HEADER = 0
        const val VIEW_TYPE_TRACK = 1
        const val VIEW_TYPE_CAROUSEL = 2
        const val VIEW_TYPE_QUICK_MIXES = 3
    }
}
