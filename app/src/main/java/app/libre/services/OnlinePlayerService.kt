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

    private val serviceJob = kotlinx.coroutines.SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.IO + serviceJob)

    /*
    Current job that's loading a new video (the value is null if no video is loading at the moment).
     */
    private var fetchVideoInfoJob: Job? = null
    private var prefetchJob: Job? = null

    override fun onQueueOrderChanged() {
        prefetchJob?.cancel()
        handler.post {
            val player = exoPlayer ?: return@post
            val nextIdx = (player.currentMediaItemIndex.coerceAtLeast(0)) + 1
            if (player.mediaItemCount > nextIdx) {
                player.removeMediaItems(nextIdx, player.mediaItemCount)
            }
            prefetchNextTrack()
        }
    }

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
    private var consecutiveErrorCount = 0
    private var startPausedOnLaunch = false
    private var restorePositionMsOnLaunch = 0L
    private var isCurrentTrackOffline = false
    private var audioStreamIndex = 0
    private var playCountJob: kotlinx.coroutines.Job? = null
    private var playCountTrackId: String? = null
    private var playCountAccumulatedMs: Long = 0L
    private var playCountSegmentStartMs: Long = 0L
    private var crossfadeJob: kotlinx.coroutines.Job? = null
    private var targetTrackVolume: Float = 1f

    private fun schedulePlayCount(trackId: String?) {
        playCountJob?.cancel()
        val id = trackId?.takeIf { it.isNotBlank() } ?: return
        if (playCountTrackId != id) {
            playCountTrackId = id
            playCountAccumulatedMs = 0L
        }
        val remainingMs = (PLAY_COUNT_THRESHOLD_MS - playCountAccumulatedMs).coerceAtLeast(0L)
        if (remainingMs == 0L) return
        playCountSegmentStartMs = android.os.SystemClock.elapsedRealtime()
        playCountJob = scope.launch {
            kotlinx.coroutines.delay(remainingMs)
            val stillPlaying = withContext(Dispatchers.Main) {
                videoId == id && exoPlayer?.isPlaying == true
            }
            if (stillPlaying) {
                playCountAccumulatedMs = PLAY_COUNT_THRESHOLD_MS
                app.libre.helpers.LocalPlayStatsHelper.recordPlayAsync(id, listenMs = PLAY_COUNT_THRESHOLD_MS)
            }
        }
    }

    private fun pausePlayCountTimer() {
        playCountJob?.cancel()
        if (playCountSegmentStartMs > 0L) {
            playCountAccumulatedMs += (android.os.SystemClock.elapsedRealtime() - playCountSegmentStartMs).coerceAtLeast(0L)
            playCountSegmentStartMs = 0L
        }
    }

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
                audioStreamIndex = 0
                isCurrentTrackOffline = transitionedId.startsWith("/") ||
                    app.libre.helpers.LocalAudioMatcher.getLocalPath(transitionedId) != null
                isOfflineSession = isCurrentTrackOffline
                PlayingQueue.getItem(transitionedId)?.let { PlayingQueue.updateCurrent(it) }
                updatePlaylistMetadata {
                    setExtras(Bundle().apply {
                        putString(IntentData.videoId, transitionedId)
                    })
                }
                schedulePlayCount(transitionedId)
                prefetchNextTrack()
                persistPlaybackSnapshot()
                val transitionedPath = if (transitionedId.startsWith("/")) transitionedId else app.libre.helpers.LocalAudioMatcher.getLocalPath(transitionedId)
                applyTrackVolumeAndCrossfade(transitionedPath, animateFadeIn = true)
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            isActivelyPlayingAudio = isPlaying && isAudioOnlyPlayer
            if (isPlaying) {
                consecutiveErrorCount = 0
                schedulePlayCount(videoId)
            } else {
                pausePlayCountTimer()
                val player = exoPlayer
                if (player != null && player.playbackState == Player.STATE_READY) {
                    app.libre.crash.DiagnosticLogHelper.log(
                        "PLAYBACK_PAUSE",
                        "id=${if (hasVideoId()) videoId else "?"} suppression=${player.playbackSuppressionReason} playWhenReady=${player.playWhenReady}"
                    )
                }
                if (PlayingQueue.isNotEmpty()) {
                    persistPlaybackSnapshot()
                }
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_ENDED -> {
                    if (!isTransitioning) playNextVideo()
                }

                Player.STATE_IDLE -> {
                    if (!isTransitioning) stopPlaybackAndForeground()
                }

                Player.STATE_BUFFERING -> {}
                Player.STATE_READY -> {
                    isTransitioning = false
                    isRecoveringFromError = false
                    consecutiveErrorCount = 0
                    prefetchNextTrack()
                    persistPlaybackSnapshot()
                }
            }
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            val errorMsg = error.localizedMessage.orEmpty()
            Log.w("OnlinePlayerService", "Playback error encountered: $errorMsg (code=${error.errorCodeName})")
            app.libre.crash.DiagnosticLogHelper.log(
                "PLAYER_ERR",
                "id=${if (hasVideoId()) videoId else "?"} code=${error.errorCodeName} msg=$errorMsg"
            )

            val isHttpError = error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
                    || errorMsg.contains("403")
                    || errorMsg.contains("404")
                    || errorMsg.contains("Response code: 403")
                    || errorMsg.contains("Response code: 404")
                    || error.cause?.message?.contains("403") == true

            // JioSaavn progressive bitrate step-down (320 -> 160 -> 96 kbps) on HTTP/IO errors
            val availableAudio = streams?.audioStreams.orEmpty()
            if (isHttpError && availableAudio.size > audioStreamIndex + 1 &&
                app.libre.helpers.JioSaavnHelper.isJioSaavn(videoId)
            ) {
                audioStreamIndex += 1
                val fallbackStream = availableAudio[audioStreamIndex]
                val currentPos = exoPlayer?.currentPosition ?: 0L
                Log.i("OnlinePlayerService", "JioSaavn stream failed for $videoId; stepping down to ${fallbackStream.quality}")
                exoPlayer?.apply {
                    val mediaItem = createMediaItem(
                        fallbackStream.url.orEmpty().toUri(),
                        fallbackStream.mimeType ?: MimeTypes.AUDIO_UNKNOWN,
                        streams!!
                    )
                    setMediaItem(mediaItem)
                    if (currentPos > 0L) seekTo(currentPos)
                    prepare()
                    play()
                }
                return
            }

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
                consecutiveErrorCount += 1
                val nextId = PlayingQueue.getNext()
                if (consecutiveErrorCount <= 3 && nextId != null && nextId != videoId) {
                    Log.w("OnlinePlayerService", "Local audio playback failed for $videoId (#$consecutiveErrorCount); skipping to next track $nextId")
                    scope.launch {
                        kotlinx.coroutines.delay(400L)
                        withContext(Dispatchers.Main) {
                            playNextVideo(nextId)
                        }
                    }
                    return
                }
                consecutiveErrorCount = 0
                toastFromMainThread(errorMsg.ifBlank { getString(app.libre.R.string.unknown_error) })
                return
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
            }

            if (localPath != null) {
                // LOCAL FILE EXISTS — play instantly with cached/local metadata with ZERO network calls!
                isCurrentTrackOffline = true
                audioStreamIndex = 0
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
                        toastFromMainThread(getString(R.string.local_file_missing))
                    }
                }
                return@launch
            }

            isCurrentTrackOffline = false
            audioStreamIndex = 0

            // Offline guard: in mixed playlists without internet, skip cleanly instead of hanging/toasting raw errors
            if (!app.libre.helpers.NetworkHelper.isNetworkAvailable(this@OnlinePlayerService)) {
                withContext(Dispatchers.Main) {
                    val nextLocal = findNextPlayableOfflineTrack(videoId)
                    if (nextLocal != null) {
                        playNextVideo(nextLocal)
                    } else {
                        isTransitioning = false
                        toastFromMainThread(getString(R.string.no_internet_playback))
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

    override fun onCreate() {
        super.onCreate()
        isServiceRunning = true
        exoPlayer?.addListener(playerListener)
        app.libre.crash.DiagnosticLogHelper.log("SVC_CREATE", "OnlinePlayerService created")
    }

    private var serviceDestroyedLogged = false

    override fun onDestroy() {
        isServiceRunning = false
        isActivelyPlayingAudio = false
        playCountJob?.cancel()
        serviceJob.cancel()
        persistPlaybackSnapshot()
        if (!serviceDestroyedLogged) {
            serviceDestroyedLogged = true
            app.libre.crash.DiagnosticLogHelper.log("SVC_DESTROY", "OnlinePlayerService destroyed")
        }
        super.onDestroy()
    }

    private fun findNextPlayableOfflineTrack(currentId: String): String? {
        val snapshot = PlayingQueue.getStreams()
        if (snapshot.isEmpty()) return null
        val startIdx = snapshot.indexOfFirst { it.url?.toID() == currentId.toID() }
        for (offset in 1 until snapshot.size) {
            val idx = if (startIdx >= 0) (startIdx + offset) % snapshot.size else offset
            val candidate = snapshot[idx]
            val candidateId = candidate.url?.toID().orEmpty()
            if (candidateId.isEmpty() || candidateId == currentId.toID()) continue
            val exists = (candidateId.startsWith("/") && java.io.File(candidateId).exists()) ||
                app.libre.helpers.LocalAudioMatcher.getLocalPath(candidateId) != null
            if (exists) return candidateId
        }
        return null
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

        val nextVideo = nextId ?: PlayingQueue.getNext()
        if (nextVideo == null) {
            val autoContinueEnabled = runCatching {
                app.libre.helpers.PreferenceHelper.getBoolean(
                    app.libre.constants.PreferenceKeys.AUTO_CONTINUE_OFFLINE,
                    true
                )
            }.getOrDefault(true)
            if (autoContinueEnabled && isCurrentTrackOffline && isAudioOnlyPlayer && PlayingQueue.repeatMode == Player.REPEAT_MODE_OFF) {
                val seedItem = PlayingQueue.getCurrent() ?: return
                scope.launch {
                    val similarTail = withContext(Dispatchers.IO) {
                        app.libre.helpers.LocalAudioMatcher.ensureLoaded(applicationContext)
                        val allTracks = app.libre.helpers.LocalAudioMatcher.getAllOfflineStreamItems()
                        val stats = app.libre.helpers.LocalPlayStatsHelper.loadPlayStatsMap()
                        app.libre.helpers.OfflineLibraryHelper.buildInstantMix(seedItem, allTracks, stats).drop(1)
                    }
                    if (similarTail.isNotEmpty()) {
                        withContext(Dispatchers.Main) {
                            PlayingQueue.add(*similarTail.toTypedArray())
                            val autoNext = PlayingQueue.getNext()
                            if (autoNext != null) navigateVideo(autoNext)
                        }
                    }
                }
            }
            return
        }

        // play new video on background
        navigateVideo(nextVideo)
    }



    private fun applyTrackVolumeAndCrossfade(localPath: String?, animateFadeIn: Boolean) {
        crossfadeJob?.cancel()
        val replayGainEnabled = runCatching {
            app.libre.helpers.PreferenceHelper.getBoolean(
                app.libre.constants.PreferenceKeys.REPLAYGAIN_ENABLED,
                true
            )
        }.getOrDefault(true)
        val crossfadeMs = runCatching {
            app.libre.helpers.PreferenceHelper.getString(
                app.libre.constants.PreferenceKeys.CROSSFADE_DURATION_MS,
                "0"
            ).toLongOrNull() ?: 0L
        }.getOrDefault(0L)

        crossfadeJob = scope.launch {
            val vol = if (replayGainEnabled && localPath != null) {
                val gainDb = app.libre.helpers.LocalAudioTagReader.readReplayGainDb(localPath)
                app.libre.helpers.LocalAudioTagReader.computeVolumeMultiplier(gainDb)
            } else {
                1f
            }
            targetTrackVolume = vol
            withContext(Dispatchers.Main) {
                val player = exoPlayer ?: return@withContext
                if (animateFadeIn && crossfadeMs > 0L) {
                    val steps = 16
                    val stepDelay = (crossfadeMs / steps).coerceAtLeast(25L)
                    for (i in 1..steps) {
                        val fraction = i.toFloat() / steps
                        player.volume = (0.05f + 0.95f * fraction) * vol
                        if (i < steps) kotlinx.coroutines.delay(stepDelay)
                    }
                } else {
                    player.volume = vol
                }
            }
        }
    }

    override fun navigateVideo(videoId: String) {
        val previousId = if (hasVideoId()) this.videoId else null
        val prevPos = exoPlayer?.currentPosition ?: 0L
        val prevDuration = exoPlayer?.duration ?: 0L
        if (previousId != null && previousId != videoId && prevPos in 500L until PLAY_COUNT_THRESHOLD_MS && prevDuration > 30_000L) {
            app.libre.helpers.LocalPlayStatsHelper.recordSkipAsync(previousId, listenMs = prevPos)
        }

        this.streams = null
        this.audioStreamIndex = 0
        this.playCountJob?.cancel()
        this.crossfadeJob?.cancel()

        super.navigateVideo(videoId)
    }

    companion object {
        private const val PLAY_COUNT_THRESHOLD_MS = 15_000L

        @Volatile
        var isServiceRunning: Boolean = false
            private set

        @Volatile
        var isOfflineSession: Boolean = false
            private set

        @Volatile
        var isActivelyPlayingAudio: Boolean = false
            private set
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
            applyTrackVolumeAndCrossfade(localPath, animateFadeIn = false)
            return
        }
        applyTrackVolumeAndCrossfade(null, animateFadeIn = false)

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
                val safeIdx = audioStreamIndex.coerceIn(0, streams.audioStreams.lastIndex)
                val audioStream = streams.audioStreams[safeIdx]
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
