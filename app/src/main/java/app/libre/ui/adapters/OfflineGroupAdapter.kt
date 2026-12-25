package app.libre.ui.adapters

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import app.libre.R
import app.libre.api.obj.StreamItem
import app.libre.databinding.ItemLibraryPlaylistGridBinding
import app.libre.databinding.PlaylistTrackRowBinding
import app.libre.extensions.addSpringTouchFeedback
import app.libre.helpers.ImageHelper
import app.libre.helpers.LocalAudioMatcher
import app.libre.ui.adapters.callbacks.DiffUtilItemCallback

data class OfflineGroupEntry(
    val key: String,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String,
    val tracks: List<StreamItem>
)

/**
 * Displays grouped Albums, Artists, or Folders inside the Offline Songs view.
 * Renders square cover cards when [useGridCards] is enabled (Albums/Artists) and compact rows otherwise.
 */
class OfflineGroupAdapter(
    private val onGroupClick: (OfflineGroupEntry) -> Unit,
    private val onGroupLongClick: ((OfflineGroupEntry) -> Unit)? = null
) : ListAdapter<OfflineGroupEntry, RecyclerView.ViewHolder>(
    DiffUtilItemCallback(
        areItemsTheSame = { old, new -> old.key == new.key },
        areContentsTheSame = { old, new -> old == new }
    )
) {

    var useGridCards: Boolean = false

    class RowHolder(val binding: PlaylistTrackRowBinding) : RecyclerView.ViewHolder(binding.root)
    class GridHolder(val binding: ItemLibraryPlaylistGridBinding) : RecyclerView.ViewHolder(binding.root)

    override fun getItemViewType(position: Int): Int = if (useGridCards) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == 1) {
            GridHolder(ItemLibraryPlaylistGridBinding.inflate(inflater, parent, false))
        } else {
            RowHolder(PlaylistTrackRowBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val entry = getItem(position)
        val rootCtx = holder.itemView.context
        val resolvedThumb = entry.thumbnailUrl.takeIf { it.isNotBlank() }
            ?: entry.tracks.firstNotNullOfOrNull { track ->
                val id = track.url.orEmpty()
                if (id.isNotEmpty()) LocalAudioMatcher.getCachedEmbeddedArtUri(rootCtx, id) else null
            }.orEmpty()

        when (holder) {
            is GridHolder -> with(holder.binding) {
                playlistTitle.text = entry.title
                videoCount.text = entry.subtitle
                cardTrackBadge.isGone = true
                if (resolvedThumb.isNotBlank()) {
                    playlistThumbnail.clearColorFilter()
                    playlistThumbnail.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                    ImageHelper.loadImage(resolvedThumb, playlistThumbnail)
                } else {
                    playlistThumbnail.setImageResource(R.drawable.ic_audio)
                    playlistThumbnail.scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
                    playlistThumbnail.setColorFilter(
                        app.libre.helpers.ThemeHelper.getThemeColor(rootCtx, com.google.android.material.R.attr.colorOnSurfaceVariant)
                    )
                }
                root.addSpringTouchFeedback(0.96f)
                root.setOnClickListener { onGroupClick(entry) }
                root.setOnLongClickListener {
                    onGroupLongClick?.invoke(entry)
                    onGroupLongClick != null
                }
            }
            is RowHolder -> with(holder.binding) {
                videoTitle.text = entry.title
                channelName.text = entry.subtitle
                offlineDot.isGone = true
                downloadBadge.isGone = true
                sourceBadge.isGone = true
                thumbnailDuration.isGone = true
                quickAddBtn.isGone = true
                optionsMenu.isGone = true
                watchProgress.isGone = true
                if (resolvedThumb.isNotBlank()) {
                    thumbnail.clearColorFilter()
                    thumbnail.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                    ImageHelper.loadImage(resolvedThumb, thumbnail)
                } else {
                    thumbnail.setImageResource(R.drawable.ic_download_folder)
                    thumbnail.scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
                    thumbnail.setColorFilter(
                        app.libre.helpers.ThemeHelper.getThemeColor(rootCtx, com.google.android.material.R.attr.colorOnSurfaceVariant)
                    )
                }
                root.addSpringTouchFeedback(0.96f)
                root.setOnClickListener { onGroupClick(entry) }
                root.setOnLongClickListener {
                    onGroupLongClick?.invoke(entry)
                    onGroupLongClick != null
                }
            }
        }
    }
}
