package app.libre.ui.adapters

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import app.libre.R
import app.libre.api.obj.Playlists
import app.libre.constants.IntentData
import app.libre.databinding.ItemCollectPlaylistRowBinding
import app.libre.enums.PlaylistType
import app.libre.extensions.addSpringTouchFeedback
import app.libre.helpers.ImageHelper
import app.libre.helpers.NavigationHelper
import app.libre.helpers.ThemeHelper
import app.libre.ui.adapters.callbacks.DiffUtilItemCallback
import app.libre.ui.base.BaseActivity
import app.libre.ui.sheets.PlaylistOptionsBottomSheet

class PlaylistsAdapter(
    private val playlistType: PlaylistType
) : ListAdapter<Playlists, PlaylistsAdapter.ViewHolder>(
    DiffUtilItemCallback(areItemsTheSame = { oldItem, newItem -> oldItem.id == newItem.id })
) {

    class ViewHolder(val binding: ItemCollectPlaylistRowBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemCollectPlaylistRowBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val playlist = getItem(holder.bindingAdapterPosition)
        holder.binding.apply {
            val ctx = root.context
            if (playlist.thumbnail.isNullOrBlank()) {
                playlistThumbnail.setImageResource(R.drawable.ic_playlist)
                playlistThumbnail.scaleType = ImageView.ScaleType.CENTER_INSIDE
                playlistThumbnail.setColorFilter(
                    ThemeHelper.getThemeColor(ctx, com.google.android.material.R.attr.colorOnSurfaceVariant)
                )
            } else {
                playlistThumbnail.clearColorFilter()
                playlistThumbnail.scaleType = ImageView.ScaleType.CENTER_CROP
                ImageHelper.loadImage(playlist.thumbnail, playlistThumbnail)
            }
            playlistTitle.text = playlist.name

            val count = playlist.videos
            val formattedCount = java.text.NumberFormat.getNumberInstance().format(count)
            videoCount.text = if (count == 1L) "1 song" else "$formattedCount songs"

            root.addSpringTouchFeedback(0.97f)
            root.setOnClickListener {
                NavigationHelper.navigatePlaylist(ctx, playlist.id, playlistType)
            }

            val showPlaylistOptions = {
                val fragmentManager = (ctx as BaseActivity).supportFragmentManager
                PlaylistOptionsBottomSheet().apply {
                    arguments = android.os.Bundle().apply {
                        putString(IntentData.playlistId, playlist.id)
                        putString(IntentData.playlistName, playlist.name)
                        putSerializable(IntentData.playlistType, playlistType)
                    }
                }.show(fragmentManager, PlaylistOptionsBottomSheet::class.java.name)
            }

            optionsMenu.setOnClickListener { showPlaylistOptions() }
            root.setOnLongClickListener {
                showPlaylistOptions()
                true
            }
        }
    }
}
