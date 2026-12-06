package app.libre.ui.adapters

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ListAdapter
import app.libre.api.obj.StreamItem
import app.libre.constants.IntentData
import app.libre.databinding.PlaylistTrackRowBinding
import app.libre.extensions.addSpringTouchFeedback
import app.libre.extensions.toID
import app.libre.helpers.ImageHelper
import app.libre.helpers.ThemeHelper
import app.libre.ui.adapters.callbacks.DiffUtilItemCallback
import app.libre.ui.base.BaseActivity
import app.libre.ui.extensions.setFormattedDuration
import app.libre.ui.extensions.setWatchProgressLength
import app.libre.ui.sheets.VideoOptionsBottomSheet
import app.libre.ui.sheets.VideoOptionsBottomSheet.Companion.VIDEO_OPTIONS_SHEET_REQUEST_KEY
import app.libre.ui.viewholders.PlaylistViewHolder
import app.libre.util.PlayingQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PlaylistItem(
    val item: StreamItem,
    /**
     * The original index of the playlist item before sorting the feed.
     */
    val originalPlaylistIndex: Int,
)

class PlaylistAdapter(
    private val playlistId: String,
    private val isLocalPlaylist: Boolean = true,
    private val showSourceBadge: Boolean = true,
    private val onVideoClick: (StreamItem) -> Unit
) : ListAdapter<PlaylistItem, PlaylistViewHolder>(DiffUtilItemCallback(
    areItemsTheSame = { old, new -> old.item.url == new.item.url },
    areContentsTheSame = { old, new -> old.item == new.item }
)) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PlaylistViewHolder {
        val layoutInflater = LayoutInflater.from(parent.context)
        val binding = PlaylistTrackRowBinding.inflate(layoutInflater, parent, false)
        return PlaylistViewHolder(binding)
    }

    override fun onBindViewHolder(holder: PlaylistViewHolder, position: Int) {
        val playlistItem = getItem(holder.bindingAdapterPosition)
        bindTrackRow(
            binding = holder.binding,
            streamItem = playlistItem.item,
            playlistId = playlistId,
            isLocalPlaylist = isLocalPlaylist,
            showSourceBadge = showSourceBadge,
            customBadgeText = null,
            onOptionsUpdated = {
                val pos = holder.bindingAdapterPosition
                if (pos != androidx.recyclerview.widget.RecyclerView.NO_POSITION) {
                    notifyItemChanged(pos)
                }
            },
            onVideoClick = onVideoClick
        )
    }

    companion object {
        private val TOPIC_SUFFIX_REGEX = Regex("""\s*-\s*Topic\b""", RegexOption.IGNORE_CASE)

        /**
         * Shared binder for track rows so [PlaylistAdapter] and [OfflineHomeAdapter] stay consistent.
         */
        fun bindTrackRow(
            binding: PlaylistTrackRowBinding,
            streamItem: StreamItem,
            playlistId: String,
            isLocalPlaylist: Boolean,
            showSourceBadge: Boolean,
            customBadgeText: String? = null,
            onOptionsUpdated: () -> Unit = {},
            onVideoClick: (StreamItem) -> Unit
        ) {
            val videoId = streamItem.url.orEmpty().toID()
            val context = binding.root.context
            val activity = context as BaseActivity
            val fragmentManager = activity.supportFragmentManager

            with(binding) {
                val displayTitle: String
                val subtitleText: String

                val isOfflinePlaylist = playlistId == app.libre.api.PlaylistsHelper.OFFLINE_PLAYLIST_ID
                val isOfflineSynced = !isOfflinePlaylist &&
                    app.libre.helpers.LocalAudioMatcher.getLocalPathFast(
                        videoId,
                        streamItem.title.orEmpty(),
                        streamItem.uploaderName.orEmpty()
                    ) != null
                offlineDot.isVisible = isOfflineSynced

                if (isLocalPlaylist) {
                    val tags = app.libre.helpers.LocalAudioMatcher.getTags(videoId, streamItem.title)
                    val baseTitle = (tags?.title ?: streamItem.title).orEmpty()
                    displayTitle = app.libre.helpers.LocalAudioMatcher.formatTitleWithTrackNumber(baseTitle, tags?.trackNumber)

                    val album = tags?.album ?: streamItem.albumName.orEmpty().trim()
                    val year = tags?.year

                    subtitleText = when {
                        album.isNotEmpty() && !year.isNullOrBlank() -> "$album • $year"
                        album.isNotEmpty() -> album
                        !year.isNullOrBlank() -> year
                        else -> {
                            val rawArtist = (tags?.artist ?: streamItem.uploaderName.orEmpty())
                                .replace(TOPIC_SUFFIX_REGEX, "").trim()
                            app.libre.helpers.LocalAudioMatcher.normalizeArtistString(rawArtist) ?: rawArtist
                        }
                    }
                } else {
                    displayTitle = streamItem.title.orEmpty()
                    val rawArtist = streamItem.uploaderName.orEmpty().replace(TOPIC_SUFFIX_REGEX, "").trim()
                    val cleanArtist = app.libre.helpers.LocalAudioMatcher.normalizeArtistString(rawArtist) ?: rawArtist
                    val album = streamItem.albumName.orEmpty().trim()

                    subtitleText = when {
                        cleanArtist.isNotEmpty() && album.isNotEmpty() -> "$cleanArtist • $album"
                        album.isNotEmpty() -> album
                        cleanArtist.isNotEmpty() -> cleanArtist
                        else -> ""
                    }
                }

                val isCurrent = PlayingQueue.getCurrent()?.url?.toID() == videoId
                if (isCurrent) {
                    val primaryColor = ThemeHelper.getThemeColor(context, androidx.appcompat.R.attr.colorPrimary)
                    videoTitle.setTextColor(primaryColor)
                    videoTitle.text = "▶  $displayTitle"
                } else {
                    val defaultTextColor = ThemeHelper.getThemeColor(context, android.R.attr.textColorPrimary)
                    videoTitle.setTextColor(defaultTextColor)
                    videoTitle.text = displayTitle
                }
                channelName.text = subtitleText

                if (!customBadgeText.isNullOrBlank()) {
                    sourceBadge.text = customBadgeText
                    val primaryColor = ThemeHelper.getThemeColor(context, androidx.appcompat.R.attr.colorPrimary)
                    sourceBadge.setTextColor(primaryColor)
                    sourceBadge.backgroundTintList = android.content.res.ColorStateList.valueOf(
                        androidx.core.graphics.ColorUtils.setAlphaComponent(primaryColor, 34)
                    )
                    sourceBadge.isVisible = true
                } else if (showSourceBadge && !isOfflinePlaylist) {
                    val isJioSaavn = app.libre.helpers.JioSaavnHelper.isJioSaavn(videoId)
                    val isPureLocal = videoId.startsWith("/")
                    sourceBadge.text = when {
                        isPureLocal -> "Local"
                        isJioSaavn -> "JioSaavn"
                        else -> "YouTube"
                    }
                    val badgeColor = if (isPureLocal || isJioSaavn) android.graphics.Color.parseColor("#00B368") else android.graphics.Color.parseColor("#E53935")
                    val badgeBg = if (isPureLocal || isJioSaavn) android.graphics.Color.parseColor("#2200B368") else android.graphics.Color.parseColor("#22E53935")
                    sourceBadge.setTextColor(badgeColor)
                    sourceBadge.backgroundTintList = android.content.res.ColorStateList.valueOf(badgeBg)
                    sourceBadge.isVisible = true
                } else {
                    sourceBadge.isGone = true
                }

                val dur = streamItem.duration
                if (dur != null && dur > 0L) {
                    thumbnailDuration.isVisible = true
                    thumbnailDuration.setFormattedDuration(dur, streamItem.isShort, streamItem.uploaded)
                } else {
                    thumbnailDuration.isGone = true
                }
                val thumbUrl = streamItem.thumbnail?.takeIf { it.isNotBlank() }
                    ?: app.libre.helpers.LocalAudioMatcher.getCachedEmbeddedArtUri(context, videoId)
                if (!thumbUrl.isNullOrBlank()) {
                    thumbnail.clearColorFilter()
                    thumbnail.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                    thumbnail.setPadding(0, 0, 0, 0)
                    ImageHelper.loadImage(thumbUrl, thumbnail)
                } else {
                    thumbnail.setImageResource(app.libre.R.drawable.ic_audio)
                    thumbnail.scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
                    thumbnail.setColorFilter(
                        ThemeHelper.getThemeColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant)
                    )
                }

                root.addSpringTouchFeedback(0.96f)

                root.setOnClickListener {
                    onVideoClick(streamItem)
                }

                fun showTrackOptions() {
                    fragmentManager.setFragmentResultListener(
                        VIDEO_OPTIONS_SHEET_REQUEST_KEY,
                        activity
                    ) { _, _ ->
                        onOptionsUpdated()
                    }
                    VideoOptionsBottomSheet().apply {
                        arguments = android.os.Bundle().apply {
                            putParcelable(IntentData.streamItem, streamItem)
                            putString(IntentData.playlistId, playlistId)
                            putBoolean("is_local_playlist", isLocalPlaylist)
                            putBoolean("is_in_album", !isLocalPlaylist)
                        }
                    }.show(fragmentManager, VideoOptionsBottomSheet::class.java.name)
                }

                optionsMenu.setOnClickListener {
                    showTrackOptions()
                }

                root.setOnLongClickListener {
                    showTrackOptions()
                    true
                }

                streamItem.duration?.let { watchProgress.setWatchProgressLength(videoId, it) }

                if (isLocalPlaylist) {
                    downloadBadge.clearColorFilter()
                    downloadBadge.isGone = true
                } else {
                    val isInPlaylist = app.libre.helpers.LocalPlaylistsCache.isSongInAnyPlaylist(streamItem)
                    if (isInPlaylist) {
                        downloadBadge.setImageResource(app.libre.R.drawable.ic_bookmark)
                        downloadBadge.setColorFilter(
                            ThemeHelper.getThemeColor(
                                activity, androidx.appcompat.R.attr.colorPrimary
                            )
                        )
                        downloadBadge.isVisible = true
                    } else {
                        downloadBadge.clearColorFilter()
                        downloadBadge.isGone = true
                    }
                }
            }
        }
    }
}
