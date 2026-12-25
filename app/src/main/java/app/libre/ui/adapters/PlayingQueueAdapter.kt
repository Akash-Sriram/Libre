package app.libre.ui.adapters

import android.annotation.SuppressLint
import android.graphics.Color
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import app.libre.databinding.QueueRowBinding
import app.libre.extensions.addSpringTouchFeedback
import app.libre.extensions.toID
import app.libre.helpers.ImageHelper
import app.libre.helpers.ThemeHelper
import app.libre.ui.viewholders.PlayingQueueViewHolder
import app.libre.util.PlayingQueue

class PlayingQueueAdapter(
    private val onQueueItemSelected: (String) -> Unit
) : RecyclerView.Adapter<PlayingQueueViewHolder>() {

    private data class RowDisplayCache(
        val title: String,
        val subtitle: String,
        val duration: String
    )

    private val displayCache = HashMap<String, RowDisplayCache>()

    init {
        setHasStableIds(true)
    }

    override fun getItemId(position: Int): Long {
        val item = PlayingQueue.get(position) ?: return position.toLong()
        return (item.url.orEmpty() + ":" + position).hashCode().toLong()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PlayingQueueViewHolder {
        val binding = QueueRowBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        binding.root.addSpringTouchFeedback(0.96f)
        return PlayingQueueViewHolder(binding)
    }

    override fun getItemCount() = PlayingQueue.size()

    @SuppressLint("SetTextI18n")
    override fun onBindViewHolder(holder: PlayingQueueViewHolder, position: Int) {
        val streamItem = PlayingQueue.get(position) ?: return
        val currentId = PlayingQueue.getCurrent()?.url?.toID()
        val videoId = streamItem.url.orEmpty().toID()
        val isCurrent = currentId != null && currentId == videoId

        val cached = displayCache.getOrPut(videoId) {
            val localArtist = app.libre.helpers.LocalAudioMatcher.getArtistFromFile(videoId, streamItem.title)
            val localAlbum = app.libre.helpers.LocalAudioMatcher.getAlbumFromFile(videoId, streamItem.title)

            val rawArtist = localArtist
                ?: app.libre.helpers.LocalArtistFormatter.stripTopicSuffix(streamItem.uploaderName)
            val displayArtist = app.libre.helpers.LocalAudioMatcher.normalizeArtistString(rawArtist).orEmpty()
            val displayAlbum = localAlbum ?: streamItem.albumName.orEmpty().trim()

            val sub = when {
                displayArtist.isNotEmpty() && displayAlbum.isNotEmpty() && !displayArtist.equals(displayAlbum, ignoreCase = true) -> "$displayArtist • $displayAlbum"
                displayArtist.isNotEmpty() -> displayArtist
                displayAlbum.isNotEmpty() -> displayAlbum
                else -> ""
            }
            val dur = DateUtils.formatElapsedTime(streamItem.duration ?: 0)
            val localTitle = app.libre.helpers.LocalAudioMatcher.getTitleFromFile(videoId, streamItem.title)
            val baseTitle = (localTitle ?: streamItem.title).orEmpty()
            val trackNumber = app.libre.helpers.LocalAudioMatcher.getTrackNumberFromFile(videoId, streamItem.title)
            val titleText = app.libre.helpers.LocalAudioMatcher.formatTitleWithTrackNumber(baseTitle, trackNumber)
            RowDisplayCache(titleText, sub, dur)
        }

        holder.binding.apply {
            ImageHelper.loadImage(streamItem.thumbnail, thumbnail)
            videoInfo.text = cached.subtitle
            duration.text = cached.duration

            if (isCurrent) {
                val primaryColor = ThemeHelper.getThemeColor(root.context, androidx.appcompat.R.attr.colorPrimary)
                title.setTextColor(primaryColor)
                title.text = "▶  " + cached.title
            } else {
                val defaultTextColor = ThemeHelper.getThemeColor(root.context, android.R.attr.textColorPrimary)
                title.setTextColor(defaultTextColor)
                title.text = cached.title
            }

            root.setOnClickListener {
                val newVideoId = streamItem.url?.toID() ?: return@setOnClickListener

                val oldPosition = PlayingQueue.currentIndex()
                val newPosition = holder.bindingAdapterPosition.takeIf { it != RecyclerView.NO_POSITION } ?: position
                PlayingQueue.updateCurrent(streamItem)

                onQueueItemSelected(newVideoId)
                if (oldPosition >= 0) notifyItemChanged(oldPosition)
                notifyItemChanged(newPosition)
            }
        }
    }
}
