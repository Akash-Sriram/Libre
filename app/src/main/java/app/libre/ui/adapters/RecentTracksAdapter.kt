package app.libre.ui.adapters

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import app.libre.R
import app.libre.api.obj.StreamItem
import app.libre.databinding.ItemRecentTrackCardBinding
import app.libre.extensions.addSpringTouchFeedback
import app.libre.extensions.toID
import app.libre.helpers.ImageHelper
import app.libre.helpers.LocalAudioMatcher
import app.libre.ui.adapters.callbacks.DiffUtilItemCallback

/**
 * Horizontal shelf adapter for displaying recently added/modified offline tracks on the Home screen.
 */
class RecentTracksAdapter(
    private val onTrackClick: (StreamItem, List<StreamItem>) -> Unit
) : ListAdapter<StreamItem, RecentTracksAdapter.ViewHolder>(
    DiffUtilItemCallback(
        areItemsTheSame = { old, new -> old.url == new.url },
        areContentsTheSame = { old, new -> old == new }
    )
) {

    class ViewHolder(val binding: ItemRecentTrackCardBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemRecentTrackCardBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = getItem(position)
        val vid = item.url.orEmpty().toID()
        with(holder.binding) {
            trackTitle.text = item.title.orEmpty()
            trackSubtitle.text = item.albumName?.takeIf { it.isNotBlank() }
                ?: item.uploaderName?.takeIf { it.isNotBlank() }
                ?: root.context.getString(R.string.local_source)
            localPill.isVisible = item.url.orEmpty().startsWith("/")

            val thumbUrl = item.thumbnail?.takeIf { it.isNotBlank() }
                ?: LocalAudioMatcher.getCachedEmbeddedArtUri(root.context, vid)
            if (!thumbUrl.isNullOrBlank()) {
                ImageHelper.loadImage(thumbUrl, trackThumbnail)
            } else {
                trackThumbnail.setImageResource(R.drawable.ic_empty_playlist)
            }

            root.addSpringTouchFeedback(0.95f)
            root.setOnClickListener { onTrackClick(item, currentList) }
        }
    }
}
