package app.libre.ui.sheets

import android.os.Bundle
import android.view.View
import androidx.core.view.isGone
import androidx.core.view.isVisible
import app.libre.R
import app.libre.api.obj.StreamItem
import app.libre.constants.IntentData
import app.libre.databinding.SheetVideoOptionsBinding
import app.libre.extensions.addSpringTouchFeedback
import app.libre.extensions.parcelable
import app.libre.extensions.toID
import app.libre.extensions.toastFromMainDispatcher
import app.libre.helpers.ImageHelper
import app.libre.helpers.NavigationHelper
import app.libre.parcelable.PlayerData
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.libre.helpers.ShareHelper
import app.libre.ui.dialogs.AddToPlaylistDialog
import app.libre.util.PlayingQueue

/**
 * Modern Material 3 bottom sheet with rich track header and styled options for a selected video.
 */
class VideoOptionsBottomSheet : ExpandedBottomSheet(R.layout.sheet_video_options) {
    private lateinit var streamItem: StreamItem

    var onPlaybackSpeedClick: (() -> Unit)? = null
    var onSleepTimerClick: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        streamItem = arguments?.parcelable(IntentData.streamItem)!!
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val binding = SheetVideoOptionsBinding.bind(view)
        val videoId = streamItem.url?.toID() ?: return

        // 1. Resolve metadata (sync with local tags ONLY for local playlists)
        val isLocalPlaylist = arguments?.getBoolean("is_local_playlist", false) ?: false
        val isFromPlayer = arguments?.getBoolean("is_from_player", false) ?: false
        val displayTitle: String
        val subtitleText: String

        if (isLocalPlaylist || isFromPlayer) {
            val tags = app.libre.helpers.LocalAudioMatcher.getTags(videoId, streamItem.title)
            val baseTitle = (tags?.title ?: streamItem.title).orEmpty()
            displayTitle = app.libre.helpers.LocalAudioMatcher.formatTitleWithTrackNumber(baseTitle, tags?.trackNumber)

            val album = tags?.album ?: streamItem.albumName.orEmpty().trim()
            val year = tags?.year
            val rawArtist = app.libre.helpers.LocalArtistFormatter.stripTopicSuffix(tags?.artist ?: streamItem.uploaderName)
            val artist = app.libre.helpers.LocalAudioMatcher.normalizeArtistString(rawArtist) ?: rawArtist

            subtitleText = when {
                artist.isNotEmpty() && album.isNotEmpty() && !year.isNullOrBlank() -> "$artist • $album ($year)"
                artist.isNotEmpty() && album.isNotEmpty() -> "$artist • $album"
                artist.isNotEmpty() && !year.isNullOrBlank() -> "$artist • $year"
                artist.isNotEmpty() -> artist
                album.isNotEmpty() -> album
                else -> ""
            }
        } else {
            // Online search results, albums, public playlists: direct authentic online metadata
            displayTitle = streamItem.title.orEmpty()
            val rawArtist = app.libre.helpers.LocalArtistFormatter.stripTopicSuffix(streamItem.uploaderName)
            val artist = app.libre.helpers.LocalAudioMatcher.normalizeArtistString(rawArtist) ?: rawArtist
            val album = streamItem.albumName.orEmpty().trim()

            subtitleText = when {
                artist.isNotEmpty() && album.isNotEmpty() -> "$artist • $album"
                album.isNotEmpty() -> album
                artist.isNotEmpty() -> artist
                else -> ""
            }
        }

        binding.sheetTitle.text = displayTitle
        binding.sheetSubtitle.text = subtitleText
        binding.sheetSubtitle.isVisible = subtitleText.isNotBlank()

        val isOfflineOrigin = streamItem.source == "offline" || videoId.startsWith("/")

        // 2. Source badge
        val isJioSaavn = !isOfflineOrigin && app.libre.helpers.JioSaavnHelper.isJioSaavn(videoId)
        val isYtm = !isOfflineOrigin && (streamItem.source == "ytm" || (!isJioSaavn && (streamItem.url?.contains("music.youtube.com") == true || streamItem.url?.contains("/album/") == true || videoId.startsWith("OLAK") || videoId.startsWith("MPRE"))))
        binding.sheetSourceBadge.text = when {
            isOfflineOrigin -> getString(R.string.source_offline_label)
            isJioSaavn -> "JioSaavn"
            isYtm -> "YouTube Music"
            else -> "YouTube"
        }
        val badgeColor = when {
            isOfflineOrigin || isJioSaavn -> android.graphics.Color.parseColor("#00B368")
            isYtm -> android.graphics.Color.parseColor("#FF0000")
            else -> android.graphics.Color.parseColor("#E53935")
        }
        val badgeBg = when {
            isOfflineOrigin || isJioSaavn -> android.graphics.Color.parseColor("#2200B368")
            isYtm -> android.graphics.Color.parseColor("#22FF0000")
            else -> android.graphics.Color.parseColor("#22E53935")
        }
        binding.sheetSourceBadge.setTextColor(badgeColor)
        binding.sheetSourceBadge.backgroundTintList = android.content.res.ColorStateList.valueOf(badgeBg)

        // 3. Thumbnail
        ImageHelper.loadImage(streamItem.thumbnail, binding.sheetThumbnail)

        // 4. Spring feedback
        binding.actionPlayNext.addSpringTouchFeedback()
        binding.actionAddToQueue.addSpringTouchFeedback()
        binding.actionPlayBackground.addSpringTouchFeedback()
        binding.actionAddToPlaylist.addSpringTouchFeedback()
        binding.actionToggleFavorite.addSpringTouchFeedback()

        val hasLocalTrack = isOfflineOrigin ||
            app.libre.helpers.LocalAudioMatcher.getLocalPathFast(videoId) != null
        val showOfflineTrackActions = isOfflineOrigin || (isFromPlayer && hasLocalTrack)
        if (showOfflineTrackActions) {
            binding.actionToggleFavorite.isVisible = true
            viewLifecycleOwner.lifecycleScope.launch {
                val isFav = app.libre.helpers.LocalPlayStatsHelper.isFavorite(videoId)
                if (!isAdded) return@launch
                binding.labelToggleFavorite.setText(if (isFav) R.string.favorite_remove else R.string.favorite_add)
                binding.iconToggleFavorite.setColorFilter(
                    if (isFav) androidx.core.content.ContextCompat.getColor(requireContext(), R.color.offline_status_green)
                    else app.libre.helpers.ThemeHelper.getThemeColor(requireContext(), com.google.android.material.R.attr.colorOnSurface)
                )
            }
            binding.actionToggleFavorite.setOnClickListener {
                val appCtx = context?.applicationContext
                viewLifecycleOwner.lifecycleScope.launch {
                    val nowFav = app.libre.helpers.LocalPlayStatsHelper.toggleFavorite(videoId)
                    appCtx?.let { ctx ->
                        android.widget.Toast.makeText(
                            ctx,
                            if (nowFav) R.string.added_to_favorites else R.string.removed_from_favorites,
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                    }
                    dismiss()
                }
            }

            binding.actionInstantMix.isVisible = true
            binding.actionInstantMix.addSpringTouchFeedback()
            binding.actionInstantMix.setOnClickListener {
                val activity = activity ?: return@setOnClickListener
                val appCtx = activity.applicationContext
                dismiss()
                activity.lifecycleScope.launch {
                    val queue = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        app.libre.helpers.LocalAudioMatcher.ensureLoaded(appCtx)
                        val allTracks = app.libre.helpers.LocalAudioMatcher.getAllOfflineStreamItems()
                        val stats = app.libre.helpers.LocalPlayStatsHelper.loadPlayStatsMap()
                        app.libre.helpers.OfflineLibraryHelper.buildInstantMix(streamItem, allTracks, stats)
                    }
                    if (queue.isEmpty()) return@launch
                    PlayingQueue.setStreams(queue)
                    NavigationHelper.navigateVideo(
                        activity,
                        playerData = PlayerData(
                            videoId = queue.first().url.orEmpty().toID().ifBlank { videoId },
                            timestamp = 0L
                        ),
                        audioOnlyPlayerRequested = true
                    )
                }
            }

            binding.actionSleepTimer.isVisible = true
            binding.actionSleepTimer.addSpringTouchFeedback()
            val activeMin = app.libre.helpers.SleepTimerHelper.remainingMinutes.value
            binding.labelSleepTimer.text = if (activeMin != null) {
                "${getString(R.string.sleep_timer)} ($activeMin min left)"
            } else {
                getString(R.string.sleep_timer)
            }
            binding.actionSleepTimer.setOnClickListener {
                val ctx = context ?: return@setOnClickListener
                val labels = arrayOf("Off", "15 minutes", "30 minutes", "45 minutes", "60 minutes")
                val mins = intArrayOf(0, 15, 30, 45, 60)
                com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
                    .setTitle(R.string.sleep_timer)
                    .setItems(labels) { _, which ->
                        val chosen = mins[which]
                        if (chosen == 0) {
                            app.libre.helpers.SleepTimerHelper.cancel()
                        } else {
                            app.libre.helpers.SleepTimerHelper.startTimer(ctx, chosen) {
                                app.libre.helpers.BackgroundHelper.stopBackgroundPlay(ctx)
                            }
                        }
                        dismiss()
                    }
                    .show()
            }

            if (isFromPlayer) {
                binding.actionPlaybackSpeed.isVisible = true
                binding.actionPlaybackSpeed.addSpringTouchFeedback()
                binding.actionPlaybackSpeed.setOnClickListener {
                    val cb = onPlaybackSpeedClick
                    if (cb != null) {
                        dismiss()
                        cb.invoke()
                        return@setOnClickListener
                    }
                    val ctx = context ?: return@setOnClickListener
                    val labels = arrayOf("0.75x", "1.0x (Normal)", "1.25x", "1.5x", "2.0x")
                    val speeds = floatArrayOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
                    com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
                        .setTitle(R.string.playback_speed)
                        .setItems(labels) { _, which ->
                            val speed = speeds[which]
                            val token = androidx.media3.session.SessionToken(
                                ctx.applicationContext,
                                android.content.ComponentName(ctx.applicationContext, app.libre.services.OnlinePlayerService::class.java)
                            )
                            val future = androidx.media3.session.MediaController.Builder(ctx.applicationContext, token).buildAsync()
                            com.google.common.util.concurrent.Futures.addCallback(
                                future,
                                object : com.google.common.util.concurrent.FutureCallback<androidx.media3.session.MediaController> {
                                    override fun onSuccess(result: androidx.media3.session.MediaController?) {
                                        result?.setPlaybackSpeed(speed)
                                        result?.release()
                                    }
                                    override fun onFailure(t: Throwable) = Unit
                                },
                                androidx.core.content.ContextCompat.getMainExecutor(ctx)
                            )
                            dismiss()
                        }
                        .show()
                }
            }

            binding.actionAudioInfo.isVisible = true
            binding.actionAudioInfo.addSpringTouchFeedback()
            binding.actionAudioInfo.setOnClickListener {
                val ctx = context ?: return@setOnClickListener
                val resolvedPath = if (videoId.startsWith("/")) videoId else app.libre.helpers.LocalAudioMatcher.getLocalPathFast(videoId)
                if (resolvedPath.isNullOrBlank()) return@setOnClickListener
                viewLifecycleOwner.lifecycleScope.launch {
                    val (info, stats) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        val tech = app.libre.helpers.LocalAudioTagReader.readAudioTechInfo(resolvedPath)
                        val key = app.libre.helpers.LocalPlayStatsHelper.normalizeKey(videoId)
                        val st = runCatching {
                            app.libre.db.DatabaseHolder.Database.localPlayStatsDao().getByKey(key)
                        }.getOrNull()
                        tech to st
                    }
                    if (!isAdded || info == null) return@launch
                    val sizeText = android.text.format.Formatter.formatShortFileSize(ctx, info.fileSizeBytes)
                    val channelLabel = when (info.channelCount) {
                        1 -> "Mono (1 ch)"
                        2 -> "Stereo (2 ch)"
                        in 3..16 -> "${info.channelCount} ch"
                        else -> "—"
                    }
                    val details = buildString {
                        appendLine("Format: ${info.codec}")
                        if (info.bitrateKbps > 0) appendLine("Bitrate: ${info.bitrateKbps} kbps")
                        if (info.sampleRateHz > 0) appendLine("Sample rate: ${info.sampleRateHz} Hz")
                        appendLine("Channels: $channelLabel")
                        appendLine("Size: $sizeText")
                        if (stats != null) {
                            appendLine("Plays: ${stats.playCount} · Skips: ${stats.skipCount}")
                            if (stats.isFavorite) appendLine("Favorite: Yes")
                        }
                        append("Path: ${info.filePath}")
                    }
                    com.google.android.material.dialog.MaterialAlertDialogBuilder(ctx)
                        .setTitle(displayTitle.ifBlank { getString(R.string.audio_details) })
                        .setMessage(details)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }
        binding.actionShare.addSpringTouchFeedback()
        binding.actionCopyLink.addSpringTouchFeedback()
        binding.actionChannel.addSpringTouchFeedback()

        // 5. Actions visibility (strictly screen-specific)
        val isCurrentPlaying = isFromPlayer || PlayingQueue.getCurrent()?.url?.toID() == videoId
        binding.actionPlayNext.isGone = isCurrentPlaying
        binding.actionAddToQueue.isGone = isCurrentPlaying
        binding.actionPlayBackground.isGone = isFromPlayer || isOfflineOrigin
        binding.actionShare.isGone = isOfflineOrigin
        binding.actionCopyLink.isGone = isOfflineOrigin
        binding.actionChannel.isGone = if (isOfflineOrigin) {
            streamItem.uploaderName.isNullOrBlank()
        } else {
            streamItem.uploaderUrl.isNullOrEmpty()
        }

        binding.actionPlaybackSpeed.isVisible = isFromPlayer
        binding.actionSleepTimer.isVisible = isFromPlayer

        // 6. Action Clicks
        binding.actionPlayNext.setOnClickListener {
            dismiss()
            PlayingQueue.addAsNext(streamItem)
        }

        binding.actionAddToQueue.setOnClickListener {
            dismiss()
            val context = requireContext()
            if (PlayingQueue.getCurrent() == null) {
                PlayingQueue.setStreams(listOf(streamItem))
                NavigationHelper.navigateVideo(
                    context,
                    playerData = PlayerData(
                        videoId = videoId,
                        timestamp = 0L
                    ),
                    audioOnlyPlayerRequested = true
                )
            } else {
                PlayingQueue.add(streamItem)
            }
            android.widget.Toast.makeText(context, R.string.added_to_queue, android.widget.Toast.LENGTH_SHORT).show()
        }

        binding.actionPlayBackground.setOnClickListener {
            dismiss()
            val context = requireContext()
            PlayingQueue.setStreams(listOf(streamItem))
            NavigationHelper.navigateVideo(
                context,
                playerData = PlayerData(
                    videoId = videoId,
                    timestamp = 0L
                ),
                audioOnlyPlayerRequested = true
            )
        }

        binding.actionAddToPlaylist.setOnClickListener {
            dismiss()
            AddToPlaylistDialog().apply {
                arguments = Bundle().apply { putParcelable(IntentData.videoInfo, streamItem) }
            }.show(parentFragmentManager, AddToPlaylistDialog::class.java.name)
        }

        binding.actionShare.setOnClickListener {
            dismiss()
            val source = if (isJioSaavn) "jiosaavn" else if (isYtm) "ytm" else "youtube"
            ShareHelper.share(
                context = requireContext(),
                id = videoId,
                title = streamItem.title,
                source = source
            )
        }

        binding.actionCopyLink.setOnClickListener {
            dismiss()
            val source = if (isJioSaavn) "jiosaavn" else if (isYtm) "ytm" else "youtube"
            ShareHelper.copyLink(
                context = requireContext(),
                id = videoId,
                source = source
            )
        }

        binding.actionChannel.setOnClickListener {
            val artistName = app.libre.helpers.LocalArtistFormatter.stripTopicSuffix(streamItem.uploaderName)
            val fm = parentFragmentManager
            dismiss()
            if (isOfflineOrigin) {
                if (artistName.isNotBlank()) {
                    OfflineGroupBottomSheet.newInstance(
                        app.libre.helpers.OfflinePivot.ARTISTS,
                        artistName
                    ).show(fm, OfflineGroupBottomSheet::class.java.name)
                }
            } else {
                NavigationHelper.navigateChannel(requireContext(), streamItem.uploaderUrl, streamItem.uploaderName)
            }
        }

        // 8. Go to album
        val isYouTube = videoId.length == 11
        val isInAlbum = arguments?.getBoolean("is_in_album", false) ?: false
        val candidateAlbumId = streamItem.albumId
        val albumName = streamItem.albumName?.takeIf { it.isNotBlank() }
            ?: if (isOfflineOrigin || isLocalPlaylist || isFromPlayer) app.libre.helpers.LocalAudioMatcher.getAlbumFromFile(videoId, streamItem.title) else null
        val hasAlbum = !isInAlbum && if (isOfflineOrigin) {
            !albumName.isNullOrBlank()
        } else {
            isYouTube || !candidateAlbumId.isNullOrBlank() || !albumName.isNullOrBlank()
        }
        binding.actionAlbum.isVisible = hasAlbum
        if (hasAlbum) {
            binding.actionAlbum.addSpringTouchFeedback()
            binding.actionAlbumText.text = "Go to album"
            binding.actionAlbum.setOnClickListener {
                val fm = parentFragmentManager
                dismiss()
                if (isOfflineOrigin) {
                    if (!albumName.isNullOrBlank()) {
                        OfflineGroupBottomSheet.newInstance(
                            app.libre.helpers.OfflinePivot.ALBUMS,
                            albumName
                        ).show(fm, OfflineGroupBottomSheet::class.java.name)
                    }
                    return@setOnClickListener
                }
                val context = requireContext()
                if (!candidateAlbumId.isNullOrBlank() && (candidateAlbumId.startsWith("MPRE") || candidateAlbumId.startsWith("OLAK") || candidateAlbumId.startsWith("VL") || candidateAlbumId.startsWith("PL") || candidateAlbumId.startsWith("jsa_album_"))) {
                    NavigationHelper.navigatePlaylist(context, candidateAlbumId, app.libre.enums.PlaylistType.PUBLIC)
                } else {
                    val act = activity as? app.libre.ui.activities.MainActivity
                    act?.lifecycleScope?.launch(Dispatchers.IO) {
                        var resolvedId: String? = null
                        if (videoId.length == 11) {
                            resolvedId = app.libre.api.YtMusicApi.resolveAlbumForVideo(videoId)
                        }

                        if (resolvedId.isNullOrBlank()) {
                            val rawArtist = app.libre.helpers.LocalArtistFormatter.stripTopicSuffix(streamItem.uploaderName)
                            val artist = app.libre.helpers.LocalAudioMatcher.normalizeArtistString(rawArtist) ?: rawArtist
                            var targetAlbum = albumName
                            if (targetAlbum.isNullOrBlank()) {
                                val master = app.libre.api.YtMusicApi.resolveStudioMaster(streamItem.title.orEmpty(), artist)
                                targetAlbum = master?.albumName?.takeIf { it.isNotBlank() }
                                resolvedId = master?.albumId?.takeIf { it.isNotBlank() }
                            }
                            if (resolvedId.isNullOrBlank() && !targetAlbum.isNullOrBlank()) {
                                resolvedId = app.libre.api.YtMusicApi.resolveAlbumId(targetAlbum, artist)
                                if (resolvedId.isNullOrBlank() && isJioSaavn) {
                                    resolvedId = runCatching {
                                        app.libre.api.JioSaavnMediaServiceRepository().getSearchResults(targetAlbum, "music_albums").items.firstOrNull()?.url
                                    }.getOrNull()
                                }
                            }
                            if (resolvedId.isNullOrBlank()) {
                                resolvedId = app.libre.api.YtMusicApi.resolveAlbumId(streamItem.title.orEmpty(), artist)
                            }
                        }

                        withContext(Dispatchers.Main) {
                            if (!resolvedId.isNullOrBlank()) {
                                NavigationHelper.navigatePlaylist(context, resolvedId, app.libre.enums.PlaylistType.PUBLIC)
                            } else {
                                android.widget.Toast.makeText(context, R.string.error, android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun minimizeAudioPlayer() {
        val host = activity as? app.libre.ui.activities.AbstractPlayerHostActivity ?: return
        val audioFrag = host.supportFragmentManager.fragments
            .filterIsInstance<app.libre.ui.fragments.AudioPlayerFragment>()
            .firstOrNull()
        if (audioFrag != null) {
            audioFrag.minimizePlayerToMini()
        } else {
            host.minimizePlayerContainerLayout()
        }
    }

    companion object {
        const val VIDEO_OPTIONS_SHEET_REQUEST_KEY = "video_options_sheet_request_key"
    }
}
