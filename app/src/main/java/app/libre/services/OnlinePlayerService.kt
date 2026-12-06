package app.libre.services

import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaItem.SubtitleConfiguration
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleExtractor
import app.libre.R
import app.libre.api.MediaServiceRepository
import app.libre.api.obj.Streams
import app.libre.constants.IntentData
import app.libre.constants.PreferenceKeys
import app.libre.db.DatabaseHelper
import app.libre.extensions.TAG
import app.libre.extensions.parcelable
import app.libre.extensions.setMetadata
import app.libre.extensions.toID
import app.libre.extensions.toastFromMainDispatcher
import app.libre.extensions.toastFromMainThread
import app.libre.extensions.updateParameters
import app.libre.helpers.PlayerHelper
import app.libre.helpers.PlayerHelper.getSubtitleRoleFlags
import app.libre.helpers.PreferenceHelper
import app.libre.parcelable.PlayerData
import app.libre.player.SabrMediaSource
import app.libre.player.manifest.SabrManifest
import app.libre.util.PlayingQueue
import app.libre.util.YoutubeHlsPlaylistParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Loads the selected videos audio in background mode with a notification area.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
open class OnlinePlayerService : AbstractPlayerService() {
    override val isOfflinePlayer: Boolean = false

    // PlaylistId/ChannelId for autoplay
    private var playlistId: String? = null
    private var channelId: String? = null

    /**
     * The response that gets when called the Api.
     */
    private var streams: Streams? = null

    private val scope = CoroutineScope(Dispatchers.IO)

    /*
    Current job that's loading a new video (the value is null if no video is loading at the moment).
     */
    private var fetchVideoInfoJob: Job? = null
    private var prefetchJob: Job? = null

    @androidx.annotation.VisibleForTesting
    internal fun prefetchNextTrack() {
        prefetchJob?.cancel()
        val nextVideoId = PlayingQueue.getNext() ?: return

        prefetchJob = scope.launch(Dispatchers.IO) {
            try {
                // 1. Local Track Fast-Path Pre-Check & Gapless MediaSource Preload
                val localPath = if (isAudioOnlyPlayer) app.libre.helpers.LocalAudioMatcher.getLocalPathAsync(nextVideoId) else null
                if (localPath != null && java.io.File(localPath).exists()) {
                    app.libre.helpers.LocalAudioMatcher.registerTitleMatch(nextVideoId, localPath)
                    val nextStreams = buildLocalStreams(nextVideoId, localPath, PlayingQueue.getItem(nextVideoId))
                    if (PlayingQueue.repeatMode != Player.REPEAT_MODE_ONE) {
                        val nextSource = createLocalMediaSource(nextVideoId, localPath, nextStreams)
                        withContext(Dispatchers.Main) {
                            val player = exoPlayer ?: return@withContext
                            val currentIdx = player.currentMediaItemIndex.coerceAtLeast(0)
                            val nextIdx = currentIdx + 1
                            if (nextIdx < player.mediaItemCount && player.getMediaItemAt(nextIdx).mediaId == nextVideoId) {
                                return@withContext
                            }
                            if (player.mediaItemCount > nextIdx) {
                                player.removeMediaItems(nextIdx, player.mediaItemCount)
                            }
                            player.addMediaSource(nextSource)
                        }
                    }
                    return@launch
                }

                // 2. Online Track Pre-fetch into LRU Cache
                if (app.libre.helpers.NetworkHelper.isNetworkAvailable(this@OnlinePlayerService)) {
                    MediaServiceRepository.instance.getStreams(nextVideoId)
                }
            } catch (_: Exception) {}
        }
    }

    private var isRecoveringFromError = false
    private var startPausedOnLaunch = false
    private var restorePositionMsOnLaunch = 0L
    private var isCurrentTrackOffline = false

    private fun persistPlaybackSnapshot() {
        if (!hasVideoId() || PlayingQueue.isEmpty()) return
        val pos = exoPlayer?.currentPosition ?: 0L
        app.libre.helpers.QueuePersistenceHelper.saveState(
            context = this,
            currentVideoId = videoId,
            positionMs = pos,
            isOffline = isCurrentTrackOffline
        )
    }

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val transitionedId = mediaItem?.mediaId?.takeIf { it.isNotBlank() } ?: return
            if (transitionedId == videoId) return

            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK
            ) {
                videoId = transitionedId
                app.libre.helpers.LocalPlayStatsHelper.recordPlayAsync(transitionedId)
                PlayingQueue.getItem(transitionedId)?.let { PlayingQueue.updateCurrent(it) }
                updatePlaylistMetadata {
                    setExtras(Bundle().apply {
                        putString(IntentData.videoId, transitionedId)
                    })
                }
                prefetchNextTrack()
                persistPlaybackSnapshot()
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!isPlaying && PlayingQueue.isNotEmpty()) {
                persistPlaybackSnapshot()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_ENDED -> {
                    if (!isTransitioning) playNextVideo()
                }

                Player.STATE_IDLE -> {
                    if (!isTransitioning) onDestroy()
                }

                Player.STATE_BUFFERING -> {}
                Player.STATE_READY -> {
                    isTransitioning = false
                    isRecoveringFromError = false
                    prefetchNextTrack()
                    persistPlaybackSnapshot()
                }
            }
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            val errorMsg = error.localizedMessage.orEmpty()
            Log.w("OnlinePlayerService", "Playback error encountered: $errorMsg (code=${error.errorCodeName})")

            val isHttpError = error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
                    || errorMsg.contains("403")
                    || errorMsg.contains("Response code: 403")
                    || error.cause?.message?.contains("403") == true

            if (isHttpError && !isRecoveringFromError && videoId.length == 11) {
                isRecoveringFromError = true
                Log.i("OnlinePlayerService", "HTTP 403 / IO error detected for $videoId. Attempting auto-recovery with StreamFallbackResolver...")

                val currentPos = exoPlayer?.currentPosition ?: 0L
                scope.launch {
                    try {
                        app.libre.player.StreamFallbackResolver.invalidateCache(videoId)
                        val fallback = app.libre.player.StreamFallbackResolver.resolveStream(videoId)
                        if (fallback != null) {
                            streams = fallback
                            withContext(Dispatchers.Main) {
                                Log.i("OnlinePlayerService", "Re-applying stream source from fallback resolution at pos $currentPos ms")
                                setStreamSource()
                                exoPlayer?.seekTo(currentPos)
                                exoPlayer?.prepare()
                                exoPlayer?.play()
                            }
                            return@launch
                        }
                    } catch (e: Exception) {
                        Log.e("OnlinePlayerService", "Error during fallback stream recovery: ${e.message}")
                    }
                    withContext(Dispatchers.Main) {
                        isRecoveringFromError = false
                        toastFromMainThread(errorMsg)
                    }
                }
                return
            }

            val isLocalPlayback = videoId.startsWith("/") || app.libre.helpers.LocalAudioMatcher.getLocalPath(videoId) != null
            if (isLocalPlayback) {
                val nextId = PlayingQueue.getNext()
                if (nextId != null && nextId != videoId) {
                    Log.w("OnlinePlayerService", "Local audio playback failed for $videoId; skipping to next track $nextId")
                    playNextVideo(nextId)
                    return
                }
            }

            super.onPlayerError(error)
        }
    }

    override suspend fun onServiceCreated(args: Bundle) {
        val playerData = args.parcelable<PlayerData>(IntentData.playerData)
        if (playerData == null) {
            stopSelf()
            return
        }
        isAudioOnlyPlayer = args.getBoolean(IntentData.audioOnly)
        startPausedOnLaunch = args.getBoolean(IntentData.startPaused, false)
        restorePositionMsOnLaunch = args.getLong(IntentData.restorePositionMs, 0L)
        updateAudioAttributes()

        // get the intent arguments
        // call toID() to strip any URL path prefix (e.g. /watch?v=, /watch/)
        // since the adapter may pass the full item.url instead of a bare videoId
        videoId = playerData.videoId!!.toID()
        isCurrentTrackOffline = playerData.isOffline
        playlistId = playerData.playlistId
        channelId = playerData.channelId
        startTimestampSeconds = playerData.timestamp

        if (!playerData.keepQueue) PlayingQueue.clear()

        exoPlayer?.addListener(playerListener)
        trackSelector?.updateParameters {
            setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, isAudioOnlyPlayer)
        }
    }

    override suspend fun startPlayback() {
        super.startPlayback()

        val timestampMs = if (restorePositionMsOnLaunch > 0L) {
            restorePositionMsOnLaunch.also { restorePositionMsOnLaunch = 0L }
        } else {
            startTimestampSeconds?.times(1000) ?: 0L
        }
        startTimestampSeconds = null

        // stop any previous task for loading video info
        fetchVideoInfoJob?.cancelAndJoin()

        // start loading the video info while keeping a reference to the job
        // so that it can be canceled once a different video is loaded
        fetchVideoInfoJob = scope.launch {
            val currentQueueItem = PlayingQueue.getItem(videoId) ?: PlayingQueue.getCurrent()
            if (currentQueueItem != null && currentQueueItem.url?.toID() == videoId.toID()) {
                PlayingQueue.updateCurrent(currentQueueItem)
            }
            val isJio = app.libre.helpers.JioSaavnHelper.isJioSaavn(videoId)

            val isLocalFile = videoId.startsWith("/") && java.io.File(videoId).exists()
            val localPath = if (isLocalFile) {
                videoId
            } else {
                app.libre.helpers.LocalAudioMatcher.getLocalPathAsync(videoId)
                    ?: currentQueueItem?.title?.let { app.libre.helpers.LocalAudioMatcher.getLocalPathByTitle(it, currentQueueItem.uploaderName.orEmpty()) }
            }

            if (localPath != null) {
                // LOCAL FILE EXISTS — play instantly with cached/local metadata with ZERO network calls!
                app.libre.helpers.LocalAudioMatcher.registerTitleMatch(videoId, localPath)
                streams = buildLocalStreams(videoId, localPath, currentQueueItem)

                streams?.toStreamItem(videoId)?.let {
                    PlayingQueue.updateCurrent(it)
                    if (!PlayingQueue.hasNext() && PlayingQueue.size() <= 1) {
                        PlayingQueue.updateQueue(it, playlistId, channelId, streams!!.relatedStreams)
                    }
                }

                withContext(Dispatchers.Main) {
                    setStreamSource()   // setStreamSource sees localPath and routes to local file
                    configurePlayer(timestampMs)
                }
                app.libre.helpers.LocalPlayStatsHelper.recordPlayAsync(videoId)
                return@launch
            }

            if (videoId.startsWith("/")) {
                Log.w("OnlinePlayerService", "Local file missing on disk: $videoId; skipping instead of fetching online.")
                withContext(Dispatchers.Main) {
                    val nextId = PlayingQueue.getNext()
                    if (nextId != null && nextId != videoId) {
                        playNextVideo(nextId)
                    } else {
                        isTransitioning = false
                        toastFromMainThread(getString(R.string.error))
                    }
                }
                return@launch
            }

            // NO LOCAL FILE — stream normally from online
            streams = withContext(Dispatchers.IO) {
                try {
                    MediaServiceRepository.instance.getStreams(videoId)
                } catch (e: Exception) {
                    Log.e(TAG(), e.stackTraceToString())
                    val rawMsg = e.localizedMessage.orEmpty()
                    val friendlyMsg = if (rawMsg.contains("Unexpected JSON token") || rawMsg.contains("Expected start of the object")) {
                        getString(R.string.error)
                    } else {
                        rawMsg
                    }
                    if (friendlyMsg.isNotBlank()) {
                        toastFromMainDispatcher(friendlyMsg)
                    }
                    return@withContext null
                }
            } ?: return@launch

            // Only preserve album artwork if this is an official album playlist
            val isFromAlbum = !currentQueueItem?.albumName.isNullOrBlank() || playlistId?.startsWith("OLAK") == true || playlistId?.startsWith("MPRE") == true
            val queueThumb = currentQueueItem?.thumbnail
            if (isFromAlbum && !queueThumb.isNullOrBlank() && streams != null && streams!!.thumbnailUrl.isNullOrBlank()) {
                streams = streams!!.copy(thumbnailUrl = queueThumb)
            }

            streams?.toStreamItem(videoId)?.let {
                PlayingQueue.updateCurrent(it)
                if (!PlayingQueue.hasNext() && PlayingQueue.size() <= 1) {
                    PlayingQueue.updateQueue(it, playlistId, channelId, streams!!.relatedStreams)
                }
            }

            withContext(Dispatchers.Main) {
                setStreamSource()
                configurePlayer(timestampMs)
            }

        }

        fetchVideoInfoJob?.join()
        fetchVideoInfoJob = null
    }

    private fun configurePlayer(seekToPositionMs: Long) {
        // seek to the previous position if available
        if (seekToPositionMs != 0L) {
            exoPlayer?.seekTo(seekToPositionMs)
        }

        val startPaused = startPausedOnLaunch
        startPausedOnLaunch = false
        exoPlayer?.apply {
            // automatically start playback unless restoring a paused session on cold launch
            playWhenReady = if (startPaused) false else (PlayerHelper.playAutomatically || isAudioOnlyPlayer)
            prepare()
        }
        persistPlaybackSnapshot()
    }

    override fun onDestroy() {
        persistPlaybackSnapshot()
        super.onDestroy()
    }

    /**
     * Plays the next video from the queue
     */
    private fun playNextVideo(nextId: String? = null) {
        if (nextId == null) {
            if (PlayingQueue.repeatMode == Player.REPEAT_MODE_ONE) {
                exoPlayer?.seekTo(0)
                return
            }

            // In audio-only mode always advance — the user is listening to a playlist.
            // In video mode respect the autoplay and shouldHandleAutoplay guards.
            val canAutoPlay = isAudioOnlyPlayer ||
                (PlayerHelper.isAutoPlayEnabled(playlistId != null) && shouldHandleAutoplay)
            if (!canAutoPlay) return
        }

        val nextVideo = nextId ?: PlayingQueue.getNext() ?: return

        // play new video on background
        navigateVideo(nextVideo)
    }



    override fun navigateVideo(videoId: String) {
        this.streams = null

        super.navigateVideo(videoId)
    }

    /**
     * Sets the [MediaItem] with the [streams] into the [exoPlayer]
     */
    private fun setStreamSource() {
        val streams = streams ?: return

        val isLocalFile = videoId.startsWith("/") && java.io.File(videoId).exists()
        val localPath = if (isLocalFile) videoId else app.libre.helpers.LocalAudioMatcher.getLocalPath(videoId)
        if (localPath != null) {
            android.util.Log.i("OnlinePlayerService", "Local audio match found: $localPath. Playing locally instead of streaming!")
            val localSource = createLocalMediaSource(videoId, localPath, streams)
            exoPlayer?.setMediaSource(localSource)
            return
        }

        when {
            // SABR
            // skip SABR for livestreams, as the player impl has no support for it
            !streams.isLive && streams.serverAbrStreamingUrl != null && streams.videoPlaybackUstreamerConfig != null -> {
                val sabrMediaSourceFactory = SabrMediaSource.Factory(
                    SabrManifest(videoId, streams)
                )
                val mediaItem = createMediaItem(
                    streams.serverAbrStreamingUrl.toUri(),
                    "application/vnd.yt-ump",
                    streams
                )
                val mediaSource = sabrMediaSourceFactory.createMediaSource(mediaItem)
                val mediaSources = listOf<MediaSource>(mediaSource) + streams.subtitles.map {
                    val format = Format.Builder()
                        .setSampleMimeType(it.mimeType)
                        .setLanguage(it.code)
                        .setRoleFlags(getSubtitleRoleFlags(it))
                        .build()
                    val subtitleParserFactory = DefaultSubtitleParserFactory()
                    val extractorsFactory = ExtractorsFactory {
                        arrayOf(
                            SubtitleExtractor(
                                subtitleParserFactory.create(format), format
                            )
                        )
                    }
                    val progressiveMediaSourceFactory = ProgressiveMediaSource.Factory(
                        DefaultDataSource.Factory(this), extractorsFactory
                    ).setLoadOnlySelectedTracks(true)
                    try {
                        // `enableLazyLoadingWithSingleTrack` is private
                        val method =
                            ProgressiveMediaSource.Factory::class.java.getDeclaredMethod(
                                "enableLazyLoadingWithSingleTrack",
                                Int::class.java,
                                Format::class.java
                            )
                        method.isAccessible = true
                        method.invoke(
                            progressiveMediaSourceFactory, SubtitleExtractor.TRACK_ID,
                            format
                                .buildUpon()
                                .setSampleMimeType(MimeTypes.APPLICATION_MEDIA3_CUES)
                                .setCodecs(format.sampleMimeType)
                                .setCueReplacementBehavior( subtitleParserFactory.getCueReplacementBehavior(format))
                                .build()
                        )
                    } catch (e: Exception) {
                        Log.w(this::class.simpleName, "failed to set subtitle lazy-loading: ${e.stackTrace}")
                    }
                    progressiveMediaSourceFactory.createMediaSource(MediaItem.fromUri(it.url!!))
                }.toList()

                exoPlayer?.setMediaSource(MergingMediaSource(*mediaSources.toTypedArray()))
                return
            }
            // DASH
            streams.videoStreams.isNotEmpty() -> {
                // only use the dash manifest generated by YT if either it's a livestream or no other source is available
                val dashUri =
                    if (streams.isLive && streams.dash != null) {
                        streams.dash.toUri()
                    } else {
                        PlayerHelper.createDashSource(streams, this)
                    }

                val mediaItem = createMediaItem(dashUri, MimeTypes.APPLICATION_MPD, streams)
                exoPlayer?.setMediaItem(mediaItem)
            }
            // HLS as last fallback
            streams.hls != null -> {
                val hlsMediaSourceFactory = HlsMediaSource.Factory(DefaultDataSource.Factory(this))
                    .setPlaylistParserFactory(YoutubeHlsPlaylistParser.Factory())

                val mediaItem = createMediaItem(
                    streams.hls.toUri(),
                    MimeTypes.APPLICATION_M3U8,
                    streams
                )
                val mediaSource = hlsMediaSourceFactory.createMediaSource(mediaItem)

                exoPlayer?.setMediaSource(mediaSource)
                return
            }
            // Progressive audio fallback (e.g. JioSaavn progressive audio streams)
            streams.audioStreams.isNotEmpty() -> {
                val audioStream = streams.audioStreams.first()
                val audioUri = audioStream.url.orEmpty().toUri()
                val mediaItem = createMediaItem(
                    audioUri,
                    audioStream.mimeType ?: MimeTypes.AUDIO_UNKNOWN,
                    streams
                )
                exoPlayer?.setMediaItem(mediaItem)
            }
            // NO STREAM FOUND
            else -> {
                toastFromMainThread(R.string.unknown_error)
                return
            }
        }
    }

    private fun getSubtitleConfigs(): List<SubtitleConfiguration> = streams?.subtitles?.map {
        val roleFlags = getSubtitleRoleFlags(it)
        SubtitleConfiguration.Builder(it.url!!.toUri())
            .setRoleFlags(roleFlags)
            .setLanguage(it.code)
            .setMimeType(it.mimeType).build()
    }.orEmpty()

    private fun resolveLocalMimeType(localPath: String): String =
        when (localPath.substringAfterLast('.').lowercase()) {
            "m4a" -> MimeTypes.AUDIO_MP4
            "aac" -> MimeTypes.AUDIO_AAC
            "flac" -> MimeTypes.AUDIO_FLAC
            "ogg", "opus" -> MimeTypes.AUDIO_OGG
            "wav" -> MimeTypes.AUDIO_WAV
            else -> MimeTypes.AUDIO_MPEG
        }

    private suspend fun buildLocalStreams(
        targetVideoId: String,
        localPath: String,
        queueItem: app.libre.api.obj.StreamItem?
    ): Streams {
        val cached = app.libre.helpers.LocalAudioMatcher.getCachedMetadata(targetVideoId)
        val playlistItem = if (cached == null) {
            withContext(Dispatchers.IO) {
                try {
                    app.libre.db.DatabaseHolder.Database.localPlaylistsDao().getPlaylistItemByVideoId(targetVideoId)
                } catch (_: Exception) { null }
            }
        } else null

        val streamItem = queueItem ?: playlistItem?.toStreamItem()
        val localArt = app.libre.helpers.LocalAudioMatcher.getEmbeddedArtUri(this@OnlinePlayerService, targetVideoId)
            ?: app.libre.helpers.LocalAudioMatcher.getEmbeddedArtUri(this@OnlinePlayerService, localPath)
        val thumbnailUrl = localArt
            ?: streamItem?.thumbnail?.takeIf { it.isNotBlank() }
            ?: cached?.thumbnailUrl.orEmpty()

        val isFilePath = targetVideoId.startsWith("/")
        val fileTitle = app.libre.helpers.LocalAudioMatcher.getTitleFromFile(localPath, streamItem?.title)
            ?: cached?.title?.takeIf { it.isNotBlank() }
            ?: streamItem?.title
            ?: if (isFilePath) java.io.File(localPath).nameWithoutExtension else "Local Audio"
        val fileArtist = app.libre.helpers.LocalAudioMatcher.getArtistFromFile(localPath, streamItem?.title)
            ?: cached?.uploader?.takeIf { it.isNotBlank() }
            ?: streamItem?.uploaderName
            ?: "Local Artist"

        return Streams(
            title = fileTitle,
            uploader = fileArtist,
            artist = fileArtist,
            thumbnailUrl = thumbnailUrl,
            duration = cached?.duration?.takeIf { it > 0 } ?: streamItem?.duration ?: 0L
        )
    }

    private fun createLocalMediaSource(
        targetVideoId: String,
        localPath: String,
        trackStreams: Streams
    ): MediaSource {
        val localUri = Uri.fromFile(java.io.File(localPath))
        val mediaItem = createMediaItem(localUri, resolveLocalMimeType(localPath), trackStreams, targetVideoId)
        // Bypass SimpleCache so local storage tracks stream directly from disk
        return ProgressiveMediaSource.Factory(DefaultDataSource.Factory(this)).createMediaSource(mediaItem)
    }

    private fun createMediaItem(
        uri: Uri,
        mimeType: String,
        streams: Streams,
        itemId: String = videoId
    ) = MediaItem.Builder()
        .setMediaId(itemId)
        .setUri(uri)
        .setMimeType(mimeType)
        .setSubtitleConfigurations(getSubtitleConfigs())
        .setMetadata(streams, itemId)
        .build()
}
