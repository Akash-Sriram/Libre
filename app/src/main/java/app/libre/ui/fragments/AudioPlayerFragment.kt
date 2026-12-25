package app.libre.ui.fragments

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.constraintlayout.motion.widget.MotionLayout
import androidx.constraintlayout.motion.widget.TransitionAdapter
import androidx.core.math.MathUtils.clamp
import androidx.core.net.toUri
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.commit
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import app.libre.R
import app.libre.api.JsonHelper
import app.libre.api.YtMusicApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.libre.api.obj.ChapterSegment
import app.libre.api.obj.Streams
import app.libre.api.obj.StreamItem
import app.libre.constants.IntentData
import app.libre.databinding.FragmentAudioPlayerBinding
import app.libre.enums.PlayerCommand
import app.libre.extensions.addSpringTouchFeedback
import app.libre.extensions.dpToPx
import app.libre.extensions.navigateVideo
import app.libre.extensions.normalize
import app.libre.extensions.seekBy
import app.libre.extensions.toID
import app.libre.extensions.togglePlayPauseState
import app.libre.extensions.updateIfChanged
import app.libre.helpers.AudioHelper
import app.libre.helpers.BackgroundHelper
import app.libre.helpers.ClipboardHelper
import app.libre.helpers.ImageHelper
import app.libre.helpers.JioSaavnHelper
import app.libre.helpers.MusicCategoryCache
import app.libre.helpers.NavigationHelper
import app.libre.helpers.PlayerHelper
import app.libre.helpers.ThemeHelper
import app.libre.parcelable.PlayerData
import app.libre.services.AbstractPlayerService
import app.libre.services.OnlinePlayerService
import app.libre.ui.base.BasePlayerFragment
import app.libre.ui.extensions.getSystemInsets
import app.libre.ui.models.ChaptersViewModel
import app.libre.ui.models.CommonPlayerViewModel
import app.libre.ui.models.PlaybackStatus
import app.libre.ui.dialogs.AddToPlaylistDialog
import app.libre.ui.sheets.BaseBottomSheet
import app.libre.ui.sheets.ChaptersBottomSheet
import app.libre.ui.sheets.PlaybackOptionsSheet
import app.libre.ui.sheets.PlayingQueueSheet
import app.libre.ui.sheets.SleepTimerSheet
import app.libre.ui.sheets.VideoOptionsBottomSheet
import app.libre.util.PlayingQueue
import kotlinx.coroutines.launch
import kotlin.math.absoluteValue

@UnstableApi
class AudioPlayerFragment : BasePlayerFragment(R.layout.fragment_audio_player) {
    private var _binding: FragmentAudioPlayerBinding? = null
    val binding get() = _binding!!

    private lateinit var audioHelper: AudioHelper
    private val activity get() = baseActivity
    private val viewModel: CommonPlayerViewModel get() = commonPlayerViewModel
    private val chaptersModel: ChaptersViewModel by activityViewModels()

    // for the transition
    private var transitionStartId = 0
    private var transitionEndId = 0

    private var handler = Handler(Looper.getMainLooper())
    private var isPaused = !PlayerHelper.playAutomatically

    var isOffline: Boolean = false
    private var isLocalPlaylist: Boolean = false
    private var syncedLines = emptyList<app.libre.lyrics.SyncedLine>()
    private var syncedAdapter: app.libre.ui.adapters.SyncedLyricsAdapter? = null
    private var lyricsFetchedVideoId: String? = null
    private var isUserScrollingLyrics: Boolean = false
    private val resetLyricsScrollRunnable = Runnable { isUserScrollingLyrics = false }
    // When true, the audio player will NOT auto-promote to the video player for non-music content.
    // Set when the user manually switches from the video player to the audio player.
    private var noAutoVideoSwitch: Boolean = false
    // Tracks whether the auto-switch decision has been made for the current track.
    // Reset each time metadata changes (new track) so queued videos are re-evaluated.
    private var autoSwitchChecked: Boolean = false
    private var playerController: MediaController? = null
    private var pendingVideoId: String? = null
    private var lastLoadedArtworkUri: Uri? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        audioHelper = AudioHelper(requireContext())

        isOffline = requireArguments().getBoolean(IntentData.offlinePlayer)
        noAutoVideoSwitch = requireArguments().getBoolean(IntentData.noAutoVideoSwitch, false)
        isLocalPlaylist = requireArguments().getBoolean(IntentData.isLocalPlaylist, false)

        BackgroundHelper.startMediaService(
            requireContext(),
            OnlinePlayerService::class.java,
        ) {
            if (_binding == null) {
                it.release()
                return@startMediaService
            }

            playerController = it
            handleServiceConnection()
            pendingVideoId?.let { queuedId ->
                pendingVideoId = null
                it.navigateVideo(queuedId)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        _binding = FragmentAudioPlayerBinding.bind(view)
        super.onViewCreated(view, savedInstanceState)

        // manually apply additional padding for edge-to-edge compatibility
        activity.getSystemInsets()?.let { systemBars ->
            with(binding.audioPlayerMain) {
                setPadding(
                    paddingLeft,
                    paddingTop + systemBars.top,
                    paddingRight,
                    paddingBottom + systemBars.bottom
                )
            }
        }

        initializeTransitionLayout()

        // select the title TV in order for it to automatically scroll
        binding.title.isSelected = true
        binding.uploader.isSelected = true

        binding.title.setOnLongClickListener {
            ClipboardHelper.save(requireContext(), text = binding.title.text.toString())
            true
        }

        PlayerHelper.autoPlayEnabled = true

        binding.prev.setOnClickListener {
            val prevId = PlayingQueue.getPrev() ?: return@setOnClickListener
            ensureActiveControllerOrRestart(prevId) { it.navigateVideo(prevId) }
        }

        binding.next.setOnClickListener {
            val nextId = PlayingQueue.getNext() ?: return@setOnClickListener
            ensureActiveControllerOrRestart(nextId) { it.navigateVideo(nextId) }
        }

        binding.rewindBTN.setOnClickListener {
            playerController?.seekBy(-PlayerHelper.seekIncrement)
        }
        binding.forwardBTN.setOnClickListener {
            playerController?.seekBy(PlayerHelper.seekIncrement)
        }

        childFragmentManager.setFragmentResultListener(
            PlayingQueueSheet.PLAYING_QUEUE_REQUEST_KEY,
            viewLifecycleOwner
        ) { _, args ->
            if (args.getBoolean(PlayingQueueSheet.EXTRA_QUEUE_REORDERED, false)) {
                playerController?.sendCustomCommand(
                    app.libre.services.AbstractPlayerService.runPlayerActionCommand,
                    androidx.core.os.bundleOf(app.libre.enums.PlayerCommand.REFRESH_QUEUE_PREFETCH.name to true)
                )
                updateShuffleButtonState()
                return@setFragmentResultListener
            }
            playerController?.navigateVideo(
                args.getString(IntentData.videoId) ?: return@setFragmentResultListener
            )
        }
        binding.openQueue.setOnClickListener {
            PlayingQueueSheet().show(childFragmentManager)
        }

        binding.openLyrics.setOnClickListener {
            toggleLyrics()
        }

        binding.btnFavorite.addSpringTouchFeedback()
        binding.btnFavorite.setOnClickListener {
            val currentId = PlayingQueue.getCurrent()?.url?.toID()?.takeIf { it.isNotBlank() }
                ?: return@setOnClickListener
            it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
            lifecycleScope.launch {
                val nowFav = app.libre.helpers.LocalPlayStatsHelper.toggleFavorite(currentId)
                if (_binding != null && PlayingQueue.getCurrent()?.url?.toID() == currentId) {
                    applyFavoriteIconState(nowFav)
                }
            }
        }

        binding.openVideo.setOnClickListener {
            val currentItem = PlayingQueue.getCurrent() ?: return@setOnClickListener
            val currentId = currentItem.url?.toID() ?: return@setOnClickListener
            if (JioSaavnHelper.isJioSaavn(currentId, isOffline)) return@setOnClickListener
            switchToVideoMode(currentId)
        }

        updateVideoModeButtonState()
        updateStreamInfo(androidx.media3.common.MediaMetadata.EMPTY)

        val updateMiniBottomMargin = {
            val insets = viewModel.systemBarInsets.value
            val bottomOffset = maxOf(insets?.bottom ?: 0, viewModel.bottomNavOffsetPx.value ?: 0)
            if (insets != null) {
                binding.audioPlayerContent.setPadding(
                    0,
                    insets.top,
                    0,
                    insets.bottom + 8f.dpToPx()
                )
            }
            try {
                val endConstraintSet = binding.playerMotionLayout.getConstraintSet(R.id.end)
                endConstraintSet?.setMargin(
                    R.id.audio_player_container,
                    androidx.constraintlayout.widget.ConstraintSet.BOTTOM,
                    10f.dpToPx() + bottomOffset
                )
                binding.playerMotionLayout.updateState(R.id.end, endConstraintSet)
            } catch (e: Exception) {
                android.util.Log.e("AudioPlayerFragment", "Error updating mini player margin", e)
            }
        }
        viewModel.systemBarInsets.observe(viewLifecycleOwner) { updateMiniBottomMargin() }
        viewModel.bottomNavOffsetPx.observe(viewLifecycleOwner) { updateMiniBottomMargin() }

        childFragmentManager.setFragmentResultListener(
            ChaptersBottomSheet.SEEK_TO_POSITION_REQUEST_KEY,
            viewLifecycleOwner
        ) { _, bundle ->
            playerController?.seekTo(bundle.getLong(IntentData.currentPosition))
        }

        binding.playerMotionLayout.addSwipeDismissListener {
            killFragment(true)
        }

        binding.playerMotionLayout.addSwipeUpListener {
            if (isAdded && childFragmentManager.findFragmentByTag(PlayingQueueSheet::class.java.name) == null) {
                PlayingQueueSheet().show(childFragmentManager, PlayingQueueSheet::class.java.name)
            }
        }

        binding.miniPlayerNext.setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
            val nextVideoId = PlayingQueue.getNext()
            if (nextVideoId != null) {
                playNextVideo(nextVideoId)
            } else {
                playerController?.seekToNextMediaItem()
            }
        }

        attachHorizontalSkipGesture(binding.thumbnail)
        attachHorizontalSkipGesture(binding.miniPlayerControls)

        binding.shuffleBTN.setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
            if (PlayingQueue.size() > 1) {
                PlayingQueue.toggleShuffle()
                playerController?.sendCustomCommand(
                    app.libre.services.AbstractPlayerService.runPlayerActionCommand,
                    androidx.core.os.bundleOf(app.libre.enums.PlayerCommand.REFRESH_QUEUE_PREFETCH.name to true)
                )
                updateShuffleButtonState()
                it.animate().rotationBy(360f).setDuration(400).start()
            }
        }

        binding.repeatBTN.setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
            val nextMode = when (PlayingQueue.repeatMode) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                else -> Player.REPEAT_MODE_OFF
            }
            PlayingQueue.repeatMode = nextMode
            playerController?.repeatMode = nextMode
            updateRepeatButtonState()
        }

        // Apply spring elasticity feedback to transport & action controls
        binding.playPause.addSpringTouchFeedback()
        binding.rewindBTN.addSpringTouchFeedback()
        binding.prev.addSpringTouchFeedback()
        binding.next.addSpringTouchFeedback()
        binding.forwardBTN.addSpringTouchFeedback()
        binding.shuffleBTN.addSpringTouchFeedback()
        binding.repeatBTN.addSpringTouchFeedback()
        binding.openQueue.addSpringTouchFeedback()
        binding.openLyrics.addSpringTouchFeedback()
        binding.openVideo.addSpringTouchFeedback()
        binding.miniPlayerPause.addSpringTouchFeedback()
        binding.miniPlayerNext.addSpringTouchFeedback()

        updateRepeatButtonState()
        updateShuffleButtonState()

        binding.thumbnail.setOnLongClickListener {
            showMoreOptionsSheet()
            true
        }

        binding.playPause.setOnClickListener {
            ensureActiveControllerOrRestart { it.togglePlayPauseState() }
        }

        binding.miniPlayerPause.setOnClickListener {
            ensureActiveControllerOrRestart { it.togglePlayPauseState() }
        }

        binding.lyricsContainer.setOnClickListener {
            toggleLyrics()
        }

        // update the currently shown volume
        binding.volumeProgressBar.let { bar ->
            bar.progress = audioHelper.getVolumeWithScale(bar.max)
        }

        if (!PlayerHelper.playAutomatically) updatePlayPauseButton()

        updateChapterIndex()
    }

    private fun updateVideoModeButtonState() {
        val currentId = PlayingQueue.getCurrent()?.url?.toID()
        val isJioSaavn = JioSaavnHelper.isJioSaavn(currentId, isOffline)
        val hideVideoButton = isOffline || isJioSaavn
        _binding?.openVideo?.apply {
            isVisible = !hideVideoButton
            isEnabled = !hideVideoButton
        }
        _binding?.rewindBTN?.isVisible = true
        _binding?.forwardBTN?.isVisible = true
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachHorizontalSkipGesture(targetView: View) {
        val detector = android.view.GestureDetector(
            targetView.context,
            object : android.view.GestureDetector.SimpleOnGestureListener() {
                override fun onFling(
                    e1: android.view.MotionEvent?,
                    e2: android.view.MotionEvent,
                    velocityX: Float,
                    velocityY: Float
                ): Boolean {
                    val startX = e1?.x ?: return false
                    val dx = e2.x - startX
                    val dy = e2.y - (e1.y)
                    if (kotlin.math.abs(dx) > kotlin.math.abs(dy) &&
                        kotlin.math.abs(dx) > 90f &&
                        kotlin.math.abs(velocityX) > 200f
                    ) {
                        targetView.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                        if (dx < 0) {
                            val nextId = PlayingQueue.getNext()
                            if (nextId != null) playNextVideo(nextId) else playerController?.seekToNextMediaItem()
                        } else {
                            val prevId = PlayingQueue.getPrev()
                            if (prevId != null) playNextVideo(prevId) else playerController?.seekToPreviousMediaItem()
                        }
                        return true
                    }
                    return false
                }
            }
        )
        targetView.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            false
        }
    }

    private fun updateRepeatButtonState() {
        val binding = _binding ?: return
        val context = binding.root.context
        val (iconRes, tintColor, contentDescRes) = when (PlayingQueue.repeatMode) {
            Player.REPEAT_MODE_ALL -> Triple(
                R.drawable.ic_repeat,
                ThemeHelper.getThemeColor(context, androidx.appcompat.R.attr.colorPrimary),
                R.string.repeat_all
            )
            Player.REPEAT_MODE_ONE -> Triple(
                R.drawable.ic_repeat_one,
                ThemeHelper.getThemeColor(context, androidx.appcompat.R.attr.colorPrimary),
                R.string.repeat_one
            )
            else -> Triple(
                R.drawable.ic_repeat,
                ThemeHelper.getThemeColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant),
                R.string.repeat_off
            )
        }
        binding.repeatBTN.setIconResource(iconRes)
        binding.repeatBTN.setIconTint(android.content.res.ColorStateList.valueOf(tintColor))
        binding.repeatBTN.contentDescription = getString(contentDescRes)
    }

    private fun updateShuffleButtonState() {
        val binding = _binding ?: return
        val context = binding.root.context
        val tintColor = if (PlayingQueue.isShuffled) {
            ThemeHelper.getThemeColor(context, androidx.appcompat.R.attr.colorPrimary)
        } else {
            ThemeHelper.getThemeColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant)
        }
        binding.shuffleBTN.setIconTint(android.content.res.ColorStateList.valueOf(tintColor))
    }

    fun switchToVideoMode(videoId: String, timestampOverride: Long? = null) {
        if (JioSaavnHelper.isJioSaavn(videoId, isOffline)) return
        val hasConnectedController = playerController?.isConnected == true
        val targetTimestamp = timestampOverride ?: (playerController?.currentPosition ?: 0L)
        playerController?.sendCustomCommand(
            AbstractPlayerService.runPlayerActionCommand,
            Bundle().apply {
                putBoolean(PlayerCommand.TOGGLE_AUDIO_ONLY_MODE.name, false)
                if (timestampOverride != null) {
                    putBoolean(IntentData.alreadyStarted, true)
                }
            }
        )

        killFragment(false)

        baseActivity.setPlayerContainerProgress(0f)
        baseActivity.maximizePlayerContainerLayout()
        commonPlayerViewModel.updateExpansionState(app.libre.ui.models.PlayerExpansionState.Expanded)

        NavigationHelper.openVideoPlayerFragment(
            context = requireContext(),
            playerData = PlayerData(
                videoId = videoId,
                isOffline = isOffline,
                timestamp = targetTimestamp,
                forceVideo = true
            ),
            alreadyStarted = hasConnectedController
        )
    }

    private fun killFragment(stopPlayer: Boolean) {
        viewModel.isMiniPlayerVisible.value = false

        if (stopPlayer) {
            context?.let { app.libre.helpers.QueuePersistenceHelper.clearState(it) }
            PlayingQueue.clear()
            playerController?.sendCustomCommand(
                AbstractPlayerService.stopServiceCommand,
                Bundle.EMPTY
            )
            _binding?.playerMotionLayout?.transitionToEnd()
        }
        playerController?.release()
        playerController = null

        viewModel.isFullscreen.value = false

        // Guard against fragment being detached before the swipe animation callback fires.
        if (!isAdded || isRemoving || isStateSaved) return
        requireActivity().supportFragmentManager.commit(allowStateLoss = true) {
            remove(this@AudioPlayerFragment)
        }
    }

    private fun ensureActiveControllerOrRestart(
        targetVideoId: String? = null,
        onReady: (MediaController) -> Unit
    ) {
        val ctrl = playerController
        if (ctrl != null && ctrl.isConnected && (ctrl.mediaItemCount > 0 || ctrl.playbackState != Player.STATE_IDLE)) {
            onReady(ctrl)
            return
        }
        val vid = targetVideoId
            ?: PlayingQueue.getCurrent()?.url?.toID()
            ?: pendingVideoId
            ?: return
        app.libre.crash.DiagnosticLogHelper.log(
            "PLAYER_RECOVER",
            "Reconnecting stale/idle controller (connected=${ctrl?.isConnected}, items=${ctrl?.mediaItemCount}, state=${ctrl?.playbackState}) for $vid"
        )
        runCatching { ctrl?.release() }
        playerController = null
        val startArgs = Bundle().apply {
            putParcelable(
                IntentData.playerData,
                PlayerData(
                    videoId = vid,
                    isOffline = isOffline,
                    keepQueue = true
                )
            )
            putBoolean(IntentData.audioOnly, true)
        }
        BackgroundHelper.startMediaService(
            requireContext(),
            OnlinePlayerService::class.java,
            startArgs
        ) { newCtrl ->
            if (_binding == null) {
                newCtrl.release()
                return@startMediaService
            }
            playerController = newCtrl
            handleServiceConnection()
        }
    }

    fun playNextVideo(videoId: String) {
        ensureActiveControllerOrRestart(videoId) { controller ->
            pendingVideoId = null
            controller.navigateVideo(videoId)
        }
    }

    /**
     * Navigates to [videoId] on the active controller when connected.
     * Returns false if the controller is not yet bound so the caller can start a fresh session.
     */
    fun refreshFromQueue() {
        lastLoadedArtworkUri = null
        updateStreamInfo(androidx.media3.common.MediaMetadata.EMPTY)
    }

    fun playNextVideoIfReady(videoId: String): Boolean {
        val controller = playerController ?: return false
        if (!controller.isConnected) return false
        if (controller.mediaItemCount == 0 && controller.playbackState == Player.STATE_IDLE) {
            return false
        }
        pendingVideoId = null
        controller.navigateVideo(videoId)
        return true
    }

    /**
     * Expands the audio player and host container from the minimized mini-player state.
     */
    fun minimizePlayerToMini() {
        val b = _binding ?: return
        b.playerMotionLayout.transitionToEnd()
        baseActivity.minimizePlayerContainerLayout()
        commonPlayerViewModel.updateExpansionState(app.libre.ui.models.PlayerExpansionState.Collapsed(1.0f))
        updateBackCallbackPriority()
    }

    fun expandFromMini() {
        val b = _binding ?: return
        b.audioPlayerContainer.isClickable = true
        b.playerMotionLayout.setTransition(R.id.start, R.id.end)
        b.playerMotionLayout.transitionToStart()
        baseActivity.setPlayerContainerProgress(0f)
        baseActivity.maximizePlayerContainerLayout()
        commonPlayerViewModel.updateExpansionState(app.libre.ui.models.PlayerExpansionState.Expanded)
        updateBackCallbackPriority()
    }

    override fun isPlayerExpanded(): Boolean {
        val b = _binding ?: return false
        return (b.playerMotionLayout.currentState == R.id.start || b.playerMotionLayout.progress < 0.95f) && b.playerMotionLayout.currentState != R.id.end
    }

    override fun collapsePlayerToMini() {
        val b = _binding ?: return
        b.audioPlayerContainer.isClickable = false
        b.playerMotionLayout.setTransition(R.id.start, R.id.end)
        b.playerMotionLayout.setTransitionDuration(350)
        b.playerMotionLayout.transitionToEnd()
        commonPlayerViewModel.updateExpansionState(app.libre.ui.models.PlayerExpansionState.Collapsed(1.0f))
        baseActivity.minimizePlayerContainerLayout()
        baseActivity.requestOrientationChange()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun initializeTransitionLayout() {
        transitionStartId = R.id.start
        transitionEndId = R.id.end

        activity.setPlayerContainerProgress(0f)

        binding.playerMotionLayout.addTransitionListener(object : TransitionAdapter() {
            override fun onTransitionChange(
                motionLayout: MotionLayout?,
                startId: Int,
                endId: Int,
                progress: Float
            ) {
                activity.setPlayerContainerProgress(progress.absoluteValue)
                transitionEndId = endId
                transitionStartId = startId
            }

            override fun onTransitionCompleted(motionLayout: MotionLayout?, currentId: Int) {
                if (_binding == null) return

                if (currentId == transitionEndId) {
                    commonPlayerViewModel.updateExpansionState(app.libre.ui.models.PlayerExpansionState.Collapsed(1.0f))
                    clearBackCallbackPriority()
                    activity.setPlayerContainerProgress(1f)
                    activity.minimizePlayerContainerLayout()
                    activity.requestOrientationChange()
                } else if (currentId == transitionStartId) {
                    commonPlayerViewModel.updateExpansionState(app.libre.ui.models.PlayerExpansionState.Expanded)
                    updateBackCallbackPriority()
                    activity.setPlayerContainerProgress(0f)
                    activity.maximizePlayerContainerLayout()
                    activity.clearSearchViewFocus()
                }
            }
        })

        if (arguments?.getBoolean(IntentData.minimizeByDefault, false) != true) {
            commonPlayerViewModel.updateExpansionState(app.libre.ui.models.PlayerExpansionState.Expanded)
            binding.playerMotionLayout.progress = 0f
            binding.playerMotionLayout.transitionToStart()
            activity.maximizePlayerContainerLayout()
            updateBackCallbackPriority()
        } else {
            commonPlayerViewModel.updateExpansionState(app.libre.ui.models.PlayerExpansionState.Collapsed(1.0f))
            commonPlayerViewModel.isMiniPlayerVisible.value = true
            binding.playerMotionLayout.progress = 1f
            binding.playerMotionLayout.transitionToEnd()
            activity.minimizePlayerContainerLayout()
        }
    }

    /**
     * Load the information from a new stream into the UI.
     * Also handles the auto-promote-to-video logic with a two-level cache:
     *   1. MusicCategoryCache (instant, in-memory) — used on 2nd+ play of any video
     *   2. Stream metadata extras — used on 1st play (with STATE_READY fallback)
     */
    private fun updateStreamInfo(metadata: MediaMetadata) {
        val binding = _binding ?: return

        val currentStream = PlayingQueue.getCurrent()
        val currentVideoId = currentStream?.url.orEmpty().toID()
        val streamTitle = currentStream?.title ?: metadata.title?.toString()

        val localArtist = app.libre.helpers.LocalAudioMatcher.getArtistFromFile(currentVideoId, streamTitle)
        val localAlbum = app.libre.helpers.LocalAudioMatcher.getAlbumFromFile(currentVideoId, streamTitle)
        val localYear = app.libre.helpers.LocalAudioMatcher.getYearFromFile(currentVideoId, streamTitle)

        val rawArtist = localArtist
            ?: metadata.artist?.toString()?.takeIf { it.isNotBlank() }
            ?: currentStream?.uploaderName.orEmpty()
        val cleanArtist = app.libre.helpers.LocalAudioMatcher.normalizeArtistString(
            app.libre.helpers.LocalArtistFormatter.stripTopicSuffix(rawArtist)
        ) ?: ""

        val albumName = localAlbum
            ?: metadata.albumTitle?.toString()?.takeIf { it.isNotBlank() }
            ?: currentStream?.albumName.orEmpty().trim()
        val year = localYear
            ?: metadata.recordingYear?.toString()?.takeIf { it.isNotBlank() }

        val albumYearText = when {
            albumName.isNotBlank() && !year.isNullOrBlank() -> "$albumName • $year"
            albumName.isNotBlank() -> albumName
            !year.isNullOrBlank() -> year
            else -> ""
        }

        val localTitle = app.libre.helpers.LocalAudioMatcher.getTitleFromFile(currentVideoId, streamTitle)
        val trackNumber = app.libre.helpers.LocalAudioMatcher.getTrackNumberFromFile(currentVideoId, streamTitle)
        val baseTitle = (localTitle ?: metadata.title ?: streamTitle).toString()
        val formattedTitle = app.libre.helpers.LocalAudioMatcher.formatTitleWithTrackNumber(baseTitle, trackNumber)

        binding.title.text = formattedTitle
        binding.miniPlayerTitle.text = formattedTitle
        binding.miniPlayerArtist.text = cleanArtist
        binding.miniPlayerArtist.visibility = if (cleanArtist.isNotBlank()) View.VISIBLE else View.GONE

        val activeId = currentVideoId.toID()
        val hasLocalCopy = activeId.startsWith("/") ||
            app.libre.helpers.LocalAudioMatcher.getLocalPath(activeId) != null
        val isOfflineOrigin = isOffline ||
            PlayingQueue.getCurrent()?.source == "offline" ||
            activeId.startsWith("/")

        binding.uploader.text = cleanArtist
        binding.uploader.setOnClickListener {
            if (isOfflineOrigin && cleanArtist.isNotBlank()) {
                app.libre.ui.sheets.OfflineGroupBottomSheet.newInstance(
                    app.libre.helpers.OfflinePivot.ARTISTS,
                    cleanArtist
                ).show(childFragmentManager, app.libre.ui.sheets.OfflineGroupBottomSheet::class.java.name)
            } else {
                val uploaderId = metadata.composer?.toString()
                NavigationHelper.navigateChannel(requireContext(), uploaderId, cleanArtist)
            }
        }

        binding.albumAndYear.text = albumYearText
        binding.albumAndYear.isVisible = albumYearText.isNotBlank()
        val sourceLabel = when {
            hasLocalCopy -> getString(R.string.source_offline_label)
            JioSaavnHelper.isJioSaavn(activeId, false) -> getString(R.string.source_jiosaavn_label)
            PlayingQueue.getCurrent()?.source == "ytm" -> getString(R.string.source_ytm_label)
            activeId.isNotBlank() -> getString(R.string.source_youtube_label)
            else -> ""
        }
        binding.playbackSourceBadge.text = sourceLabel
        binding.playbackSourceBadge.isVisible = sourceLabel.isNotBlank()
        val sourceTint = if (hasLocalCopy) {
            ThemeHelper.getThemeColor(requireContext(), androidx.appcompat.R.attr.colorPrimary)
        } else {
            ThemeHelper.getThemeColor(requireContext(), com.google.android.material.R.attr.colorOnSurfaceVariant)
        }
        binding.playbackSourceBadge.setTextColor(sourceTint)
        updateVideoModeButtonState()
        updateFavoriteButtonState(activeId)
        binding.albumAndYear.setOnClickListener {
            val currentItem = PlayingQueue.getCurrent() ?: return@setOnClickListener
            val candidateAlbumId = currentItem.albumId
            val resolvedAlbumName = albumName.takeIf { it.isNotBlank() }
                ?: currentItem.albumName?.takeIf { it.isNotBlank() }
                ?: if (isLocalPlaylist || hasLocalCopy) app.libre.helpers.LocalAudioMatcher.getAlbumFromFile(currentVideoId, streamTitle) else null

            if (isOfflineOrigin) {
                if (!resolvedAlbumName.isNullOrBlank()) {
                    app.libre.ui.sheets.OfflineGroupBottomSheet.newInstance(
                        app.libre.helpers.OfflinePivot.ALBUMS,
                        resolvedAlbumName
                    ).show(childFragmentManager, app.libre.ui.sheets.OfflineGroupBottomSheet::class.java.name)
                }
                return@setOnClickListener
            }

            val isJsa = JioSaavnHelper.isJioSaavn(currentVideoId, isOffline)

            if (!candidateAlbumId.isNullOrBlank() && (candidateAlbumId.startsWith("MPRE") || candidateAlbumId.startsWith("OLAK") || candidateAlbumId.startsWith("VL") || candidateAlbumId.startsWith("PL") || candidateAlbumId.startsWith("jsa_album_"))) {
                NavigationHelper.navigatePlaylist(requireContext(), candidateAlbumId, app.libre.enums.PlaylistType.PUBLIC)
            } else {
                val act = activity as? app.libre.ui.activities.MainActivity
                act?.lifecycleScope?.launch(Dispatchers.IO) {
                    var resolvedId: String? = null
                    if (currentVideoId.length == 11) {
                        resolvedId = app.libre.api.YtMusicApi.resolveAlbumForVideo(currentVideoId)
                    }

                    if (resolvedId.isNullOrBlank()) {
                        val rawArtist = app.libre.helpers.LocalArtistFormatter.stripTopicSuffix(currentItem.uploaderName)
                        val artist = app.libre.helpers.LocalAudioMatcher.normalizeArtistString(rawArtist) ?: rawArtist
                        var targetAlbum: String? = albumName
                        if (targetAlbum.isNullOrBlank()) {
                            val master = app.libre.api.YtMusicApi.resolveStudioMaster(currentItem.title.orEmpty(), artist)
                            targetAlbum = master?.albumName?.takeIf { it.isNotBlank() }
                            resolvedId = master?.albumId?.takeIf { it.isNotBlank() }
                        }
                        if (resolvedId.isNullOrBlank() && !targetAlbum.isNullOrBlank()) {
                            resolvedId = app.libre.api.YtMusicApi.resolveAlbumId(targetAlbum, artist)
                            if (resolvedId.isNullOrBlank() && isJsa) {
                                resolvedId = runCatching {
                                    app.libre.api.JioSaavnMediaServiceRepository().getSearchResults(targetAlbum, "music_albums").items.firstOrNull()?.url
                                }.getOrNull()
                            }
                        }
                        if (resolvedId.isNullOrBlank()) {
                            resolvedId = app.libre.api.YtMusicApi.resolveAlbumId(currentItem.title.orEmpty(), artist)
                        }
                    }

                    withContext(Dispatchers.Main) {
                        if (!resolvedId.isNullOrBlank() && isAdded) {
                            NavigationHelper.navigatePlaylist(requireContext(), resolvedId, app.libre.enums.PlaylistType.PUBLIC)
                        } else if (isAdded) {
                            android.widget.Toast.makeText(requireContext(), R.string.error, android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
        }

        val currentQueueItem = PlayingQueue.getCurrent()
        val currentId = currentQueueItem?.url?.toID()
        val cachedLocalArtUri = if (currentId != null) {
            app.libre.helpers.LocalAudioMatcher.getCachedEmbeddedArtUri(requireContext(), currentId)?.toUri()
        } else {
            null
        }
        val isAlbumPlaylist = currentQueueItem?.albumName?.isNotBlank() == true && (currentQueueItem.albumId?.startsWith("OLAK") == true || currentQueueItem.albumId?.startsWith("MPRE") == true || currentQueueItem.albumId?.startsWith("jsa_album_") == true)
        val preferredArtwork = cachedLocalArtUri
            ?: (if (isAlbumPlaylist) currentQueueItem.thumbnail?.takeIf { it.isNotBlank() }?.toUri() else null)
            ?: metadata.artworkUri
            ?: currentQueueItem?.thumbnail?.takeIf { it.isNotBlank() }?.toUri()
        preferredArtwork?.let { updateThumbnailAsync(it) }
        if (cachedLocalArtUri == null && currentId != null) {
            lifecycleScope.launch(Dispatchers.IO) {
                val extracted = app.libre.helpers.LocalAudioMatcher.getEmbeddedArtUri(requireContext(), currentId)?.toUri()
                if (extracted != null && extracted != lastLoadedArtworkUri) {
                    withContext(Dispatchers.Main) {
                        if (_binding != null && PlayingQueue.getCurrent()?.url?.toID() == currentId) {
                            updateThumbnailAsync(extracted)
                        }
                    }
                }
            }
        }

        if (noAutoVideoSwitch || isOffline) {
            autoSwitchChecked = true  // no auto-switching in these modes — suppress STATE_READY retries
        } else if (!autoSwitchChecked) {
            val currentId = PlayingQueue.getCurrent()?.url?.toID()
            val isJioSaavn = JioSaavnHelper.isJioSaavn(currentId, isOffline)

            if (isJioSaavn) {
                autoSwitchChecked = true  // JioSaavn always stays in audio
            } else if (currentId != null) {
                if (!PlayerHelper.autoMusicAudioMode) {
                    autoSwitchChecked = true
                    switchToVideoMode(currentId)
                    return
                }

                // --- Fast path: check in-memory cache first (populated on previous plays or scan) ---
                val cached = MusicCategoryCache.get(requireContext(), currentId)
                if (cached != null) {
                    autoSwitchChecked = true
                    if (!cached) {
                        // Previously identified as video content → switch immediately, no stream wait
                        switchToVideoMode(currentId)
                        return
                    }
                    // else cached as "stay in audio" — fall through to render audio UI
                } else {
                    // --- Slow path: decode from stream metadata (1st play of this video) ---
                    val streams: Streams? = metadata.extras?.getString(IntentData.streams)?.let {
                        JsonHelper.json.decodeFromString(it)
                    }
                    if (streams != null) {
                        autoSwitchChecked = true
                        val isMusic = streams.category.equals(Streams.CATEGORY_MUSIC, ignoreCase = true)
                        val hasVideo = streams.hasVideo || streams.videoStreams.isNotEmpty()
                        // Store for instant routing on all future plays
                        val stayInAudio = isMusic || !hasVideo
                        MusicCategoryCache.put(requireContext(), currentId, stayInAudio)
                        if (!stayInAudio) {
                            switchToVideoMode(currentId)
                            return
                        }
                    }
                    // If streams still null here, STATE_READY hook will retry
                }
            }
        }

        updateVideoModeButtonState()
        initializeSeekBar()
    }

    private fun updateFavoriteButtonState(trackId: String?) {
        val key = trackId?.takeIf { it.isNotBlank() }
        if (key == null) {
            applyFavoriteIconState(false)
            return
        }
        lifecycleScope.launch {
            val isFav = app.libre.helpers.LocalPlayStatsHelper.isFavorite(key)
            if (_binding != null && PlayingQueue.getCurrent()?.url?.toID() == key) {
                applyFavoriteIconState(isFav)
            }
        }
    }

    private fun applyFavoriteIconState(isFavorite: Boolean) {
        val b = _binding ?: return
        b.btnFavorite.setIconResource(
            if (isFavorite) R.drawable.ic_hearted else R.drawable.ic_heart_outline
        )
        val tint = if (isFavorite) {
            ThemeHelper.getThemeColor(requireContext(), androidx.appcompat.R.attr.colorPrimary)
        } else {
            ThemeHelper.getThemeColor(requireContext(), com.google.android.material.R.attr.colorOnSurfaceVariant)
        }
        b.btnFavorite.iconTint = android.content.res.ColorStateList.valueOf(tint)
        b.btnFavorite.contentDescription = getString(
            if (isFavorite) R.string.favorite_remove else R.string.favorite_add
        )
    }

    private fun updateThumbnailAsync(thumbnailUri: Uri) {
        if (thumbnailUri == lastLoadedArtworkUri && binding.thumbnail.drawable != null) {
            binding.progress.isGone = true
            return
        }
        lastLoadedArtworkUri = thumbnailUri
        if (binding.thumbnail.drawable == null) {
            binding.progress.isVisible = true
        }
        binding.thumbnail.setColorFilter(Color.TRANSPARENT)

        lifecycleScope.launch {
            val binding = _binding ?: return@launch
            val bitmap = ImageHelper.getImage(requireContext(), thumbnailUri)
            if (bitmap != null) {
                binding.thumbnail.setImageBitmap(bitmap)
                binding.miniPlayerThumbnail.setImageBitmap(bitmap)
            }
            binding.thumbnail.isVisible = true
            binding.progress.isGone = true

            if (bitmap != null) {
                withContext(Dispatchers.Main) {
                    val b = _binding ?: return@withContext
                    b.ambientBackground.setImageBitmap(bitmap)
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                        b.ambientBackground.setRenderEffect(
                            android.graphics.RenderEffect.createBlurEffect(
                                80f,
                                80f,
                                android.graphics.Shader.TileMode.CLAMP
                            )
                        )
                    }
                }

                withContext(Dispatchers.Default) {
                    // Palette requires a software bitmap — hardware bitmaps (GPU-allocated by Coil)
                    // crash with "pixel access is not supported on Config#HARDWARE bitmaps".
                    val softBitmap = if (bitmap.config == android.graphics.Bitmap.Config.HARDWARE) {
                        bitmap.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                    } else {
                        bitmap
                    }
                    val palette = runCatching {
                        androidx.palette.graphics.Palette.from(softBitmap).generate()
                    }.getOrNull() ?: return@withContext

                    val dominantColor = palette.getDominantColor(android.graphics.Color.DKGRAY)
                    val darkVibrant = palette.getDarkVibrantColor(dominantColor)
                    val bgColor = ThemeHelper.getThemeColor(requireContext(), android.R.attr.colorBackground)

                    val topColor = androidx.core.graphics.ColorUtils.blendARGB(darkVibrant, bgColor, 0.45f)
                    val midColor = androidx.core.graphics.ColorUtils.blendARGB(dominantColor, bgColor, 0.75f)

                    val gradient = android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                        intArrayOf(topColor, midColor, bgColor)
                    )

                    withContext(Dispatchers.Main) {
                        _binding?.ambientScrim?.background = gradient
                    }
                }
            }
        }
    }

    private fun initializeSeekBar() {
        binding.timeBar.addOnChangeListener { _, value, fromUser ->
            if (fromUser) playerController?.seekTo(value.toLong() * 1000)
        }
        updateSeekBar()
    }

    /**
     * Update the position, duration and text views belonging to the seek bar
     */
    private fun updateSeekBar() {
        val binding = _binding ?: return
        val duration = playerController?.duration?.takeIf { it > 0 } ?: let {
            // if there's no duration available, clear everything
            binding.timeBar.value = 0f
            binding.miniPlayerProgress.progress = 0
            binding.duration.text = ""
            binding.currentPosition.text = ""
            handler.postDelayed(this::updateSeekBar, 100)
            return
        }
        val currentPosition = playerController?.currentPosition?.toFloat() ?: 0f

        // set the text for the indicators
        binding.duration.text = DateUtils.formatElapsedTime(duration / 1000)
        binding.currentPosition.text = DateUtils.formatElapsedTime(
            (currentPosition / 1000).toLong()
        )

        val durationSec = (duration / 1000).toInt().coerceAtLeast(1)
        val posSec = (currentPosition / 1000).toInt().coerceIn(0, durationSec)
        binding.miniPlayerProgress.max = durationSec
        binding.miniPlayerProgress.progress = posSec

        // update the time bar current value and maximum value
        binding.timeBar.valueTo = (duration / 1000).toFloat()
        binding.timeBar.value = clamp(
            currentPosition / 1000,
            binding.timeBar.valueFrom,
            binding.timeBar.valueTo
        )

        val currentPos = playerController?.currentPosition ?: 0L
        updateActiveLyricsLine(currentPos)
        updateChapterIndex(currentPos)

        handler.postDelayed(this::updateSeekBar, 200)
    }

    private fun updatePlayPauseButton() {
        playerController?.let {
            val binding = _binding ?: return

            val iconRes = PlayerHelper.getPlayPauseActionIcon(it)
            binding.playPause.setIconResource(iconRes)
            binding.miniPlayerPause.setIconResource(iconRes)
        }
    }

    private fun handleServiceConnection() {
        playerController?.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                super.onIsPlayingChanged(isPlaying)

                updatePlayPauseButton()
                isPaused = !isPlaying
                viewModel.updatePlaybackStatus(if (isPlaying) PlaybackStatus.Playing else PlaybackStatus.Paused)
            }

            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                super.onMediaMetadataChanged(mediaMetadata)
                // New track → reset the switch decision so we re-evaluate for this video
                autoSwitchChecked = false
                updateStreamInfo(mediaMetadata)
                // JSON-encode as work-around for https://github.com/androidx/media/issues/564
                val chapters: List<ChapterSegment>? =
                    mediaMetadata.extras?.getString(IntentData.chapters)?.let {
                        JsonHelper.json.decodeFromString(it)
                    }
                chaptersModel.chaptersLiveData.value = chapters

                val metaVideoId = mediaMetadata.extras?.getString(IntentData.videoId)?.toID()
                if (!metaVideoId.isNullOrBlank() && PlayingQueue.getCurrent()?.url?.toID() != metaVideoId) {
                    PlayingQueue.getItem(metaVideoId)?.let { PlayingQueue.updateCurrent(it) }
                }

                val currentVideo = PlayingQueue.getCurrent()
                val videoId = currentVideo?.url?.toID() ?: metaVideoId
                viewModel.updateCurrentTrack(currentVideo, isAudioOnly = true)

                val binding = _binding
                if (binding != null && binding.lyricsContainer.visibility == View.VISIBLE && currentVideo != null && videoId != null) {
                    loadLyrics(currentVideo, videoId)
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                super.onPlaybackStateChanged(playbackState)
                when (playbackState) {
                    Player.STATE_BUFFERING -> viewModel.updatePlaybackStatus(PlaybackStatus.Buffering)
                    Player.STATE_ENDED -> viewModel.updatePlaybackStatus(PlaybackStatus.Ended)
                    Player.STATE_IDLE -> viewModel.updatePlaybackStatus(PlaybackStatus.Idle)
                    Player.STATE_READY -> viewModel.updatePlaybackStatus(if (playerController?.isPlaying == true) PlaybackStatus.Playing else PlaybackStatus.Paused)
                }
                // STATE_READY is a reliable fallback: streams are always loaded by now.
                // If the first metadata check had null streams, this ensures we retry.
                if (playbackState == Player.STATE_READY && !autoSwitchChecked) {
                    playerController?.mediaMetadata?.let { updateStreamInfo(it) }
                }
            }
        })
        playerController?.mediaMetadata?.let { updateStreamInfo(it) }
        // JSON-encode as work-around for https://github.com/androidx/media/issues/564
        chaptersModel.chaptersLiveData.value =
            playerController?.mediaMetadata?.extras?.getString(IntentData.chapters)?.let {
                JsonHelper.json.decodeFromString(it)
            }

        updatePlayPauseButton()
        initializeSeekBar()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun showMoreOptionsSheet() {
        val current = PlayingQueue.getCurrent() ?: return
        val targetFm = requireActivity().supportFragmentManager
        VideoOptionsBottomSheet().apply {
            arguments = Bundle().apply {
                putParcelable(IntentData.streamItem, current)
                putBoolean("is_from_player", true)
                putBoolean("is_local_playlist", true)
            }
            onPlaybackSpeedClick = {
                playerController?.let { PlaybackOptionsSheet(it).show(targetFm) }
            }
            onSleepTimerClick = {
                SleepTimerSheet().show(targetFm)
            }
        }.show(targetFm, VideoOptionsBottomSheet::class.java.name)
    }

    private fun updateChapterIndex(positionMs: Long = playerController?.currentPosition ?: 0L) {
        val chapters = chaptersModel.chapters
        if (chapters.isNotEmpty()) {
            val currentIndex = PlayerHelper.getCurrentChapterIndex(
                positionMs,
                chapters
            )
            if (currentIndex != null) {
                chaptersModel.currentChapterIndex.updateIfChanged(currentIndex)
            }
        }
    }

    private fun toggleLyrics() {
        val binding = _binding ?: return
        val currentVideo = PlayingQueue.getCurrent() ?: return
        val videoId = currentVideo.url?.toID() ?: return

        val isShowingLyrics = binding.lyricsContainer.visibility == android.view.View.VISIBLE

        if (isShowingLyrics) {
            // Switch back to thumbnail
            binding.lyricsContainer.visibility = android.view.View.INVISIBLE
            binding.thumbnail.parent.let { if (it is android.view.View) it.visibility = android.view.View.VISIBLE }
        } else {
            // Switch to lyrics
            binding.thumbnail.parent.let { if (it is android.view.View) it.visibility = android.view.View.INVISIBLE }
            binding.lyricsContainer.visibility = android.view.View.VISIBLE
            binding.lyricsContainer.requestLayout()

            // Check if we already have the lyrics for this song loaded
            if (lyricsFetchedVideoId != videoId) {
                loadLyrics(currentVideo, videoId)
            } else {
                updateActiveLyricsLine(playerController?.currentPosition ?: 0L)
            }
        }
    }

    private fun loadLyrics(currentVideo: StreamItem, videoId: String) {
        val binding = _binding ?: return
        binding.progress.visibility = android.view.View.VISIBLE
        binding.lyricsRecycler.visibility = android.view.View.INVISIBLE
        binding.plainLyricsScroll.visibility = android.view.View.INVISIBLE
        binding.noLyricsLayout.visibility = android.view.View.INVISIBLE

        lifecycleScope.launch {
            var syncedLrc: String? = null
            var plainText: String? = null

            var cleanTitle: String? = null
            var cleanArtist: String? = null
            var cleanAlbum: String? = null

            // 0. Check local companion .lrc or embedded audio tags first (offline instant)
            val localLyrics = withContext(Dispatchers.IO) {
                app.libre.helpers.LocalLyricsHelper.findLocalLyrics(videoId)
            }
            if (localLyrics != null) {
                if (app.libre.lyrics.LrcParser.hasSyncedTimestamps(localLyrics)) {
                    syncedLrc = localLyrics
                } else {
                    plainText = localLyrics
                }
            }

            // Check persistent cache next if local lyrics were not found
            if (syncedLrc == null && plainText == null) {
                val cached = YtMusicApi.LyricsCache.get(requireContext(), videoId)
                if (cached != null) {
                    syncedLrc = cached["synced"]?.takeIf { it.isNotBlank() }
                    plainText = cached["plain"]?.takeIf { it.isNotBlank() }
                    cleanTitle = cached["title"]?.takeIf { it.isNotBlank() }
                    cleanArtist = cached["artist"]?.takeIf { it.isNotBlank() }
                    cleanAlbum = cached["album"]?.takeIf { it.isNotBlank() }
                } else {
                    // 1. Try fetching from LRCLIB first to get synced lyrics!
                    val durationSec = playerController?.duration?.div(1000) ?: 0L

                    val lrcMap = YtMusicApi.fetchLrcLyrics(videoId, durationSec)
                    if (lrcMap != null) {
                        syncedLrc = lrcMap["synced"]?.takeIf { it.isNotBlank() }
                        plainText = lrcMap["plain"]?.takeIf { it.isNotBlank() }
                        cleanTitle = lrcMap["title"]?.takeIf { it.isNotBlank() }
                        cleanArtist = lrcMap["artist"]?.takeIf { it.isNotBlank() }
                        cleanAlbum = lrcMap["album"]?.takeIf { it.isNotBlank() }
                    }

                    // 2. If LRCLIB failed or returned nothing, query Apple Music TTML, Binimum, KuGou & Subtitles
                    if (syncedLrc == null && plainText == null) {
                        val trackTitle = currentVideo.title.orEmpty()
                        val trackArtist = currentVideo.uploaderName.orEmpty()
                        val streams: Streams? = playerController?.mediaMetadata?.extras?.getString(IntentData.streams)?.let {
                            runCatching { JsonHelper.json.decodeFromString<Streams>(it) }.getOrNull()
                        }
                        val subtitleUrl = streams?.subtitles?.firstOrNull { !it.url.isNullOrBlank() }?.url

                        val fallbackMap = app.libre.lyrics.LyricsFallbackHelper.fetchFallbackLyrics(
                            title = trackTitle,
                            artist = trackArtist,
                            durationSeconds = durationSec,
                            album = currentVideo.albumName,
                            subtitleUrl = subtitleUrl
                        )
                        if (fallbackMap != null) {
                            syncedLrc = fallbackMap["synced"]?.takeIf { it.isNotBlank() }
                            plainText = fallbackMap["plain"]?.takeIf { it.isNotBlank() }
                        }
                    }

                    // 3. If still no lyrics, check provider plain text (YouTube/JioSaavn)
                    if (syncedLrc == null && plainText == null) {
                        if (JioSaavnHelper.isJioSaavn(videoId, isOffline)) {
                            plainText = YtMusicApi.fetchJioSaavnLyrics(videoId.removePrefix("jsa_"))
                        } else {
                            plainText = YtMusicApi.fetchLyrics(videoId)
                        }
                    }

                    // Write back to persistent cache
                    if (syncedLrc != null || plainText != null || !cleanTitle.isNullOrBlank()) {
                        val mapToCache = mapOf(
                            "synced" to (syncedLrc ?: ""),
                            "plain" to (plainText ?: ""),
                            "title" to (cleanTitle ?: ""),
                            "artist" to (cleanArtist ?: ""),
                            "album" to (cleanAlbum ?: "")
                        )
                        YtMusicApi.LyricsCache.put(requireContext(), videoId, mapToCache)
                    }
                }
            }

            // Silently update local playlist database with clean YouTube Music metadata!
            if (!cleanTitle.isNullOrBlank()) {
                try {
                    app.libre.db.DatabaseHolder.Database.localPlaylistsDao().updateTrackMetadata(
                        videoId,
                        cleanTitle,
                        cleanArtist,
                        cleanAlbum
                    )
                } catch (e: Exception) {
                    android.util.Log.e("AudioPlayerLyrics", "Failed to update track metadata in database", e)
                }
            }

            withContext(Dispatchers.Main) {
                binding.progress.visibility = android.view.View.GONE
                lyricsFetchedVideoId = videoId

                if (syncedLrc != null) {
                    syncedLines = parsedLyricsMemoryCache.get(videoId)
                        ?: app.libre.lyrics.LrcParser.parse(syncedLrc).also {
                            parsedLyricsMemoryCache.put(videoId, it)
                        }
                    syncedAdapter = app.libre.ui.adapters.SyncedLyricsAdapter(syncedLines) { line ->
                        playerController?.seekTo(line.timeMs)
                    }
                    binding.lyricsRecycler.itemAnimator = null
                    binding.lyricsRecycler.clipToPadding = false
                    val containerHeight = binding.lyricsContainer.height.takeIf { it > 0 }
                        ?: (resources.displayMetrics.heightPixels / 2)
                    val verticalPad = (containerHeight / 2 - 32).coerceAtLeast(80)
                    binding.lyricsRecycler.setPadding(0, verticalPad, 0, verticalPad)
                    binding.lyricsRecycler.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(requireContext())
                    binding.lyricsRecycler.adapter = syncedAdapter
                    binding.lyricsRecycler.clearOnScrollListeners()
                    binding.lyricsRecycler.addOnScrollListener(object : androidx.recyclerview.widget.RecyclerView.OnScrollListener() {
                        override fun onScrollStateChanged(recyclerView: androidx.recyclerview.widget.RecyclerView, newState: Int) {
                            if (newState == androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_DRAGGING) {
                                isUserScrollingLyrics = true
                                handler.removeCallbacks(resetLyricsScrollRunnable)
                            } else if (newState == androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_IDLE) {
                                handler.removeCallbacks(resetLyricsScrollRunnable)
                                handler.postDelayed(resetLyricsScrollRunnable, 4000L)
                            }
                        }
                    })
                    binding.lyricsRecycler.visibility = android.view.View.VISIBLE
                    binding.plainLyricsScroll.visibility = android.view.View.INVISIBLE
                    binding.noLyricsLayout.visibility = android.view.View.INVISIBLE
                    forceLyricsRecyclerLayout(syncToPlayer = true)
                } else if (plainText != null) {
                    val plainLines = plainText.lines()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .map { app.libre.lyrics.SyncedLine(-1L, it) }
                    syncedLines = emptyList()
                    syncedAdapter = null
                    binding.lyricsRecycler.itemAnimator = null
                    binding.lyricsRecycler.clipToPadding = false
                    binding.lyricsRecycler.setPadding(0, 32, 0, 32)
                    binding.lyricsRecycler.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(requireContext())
                    binding.lyricsRecycler.adapter = app.libre.ui.adapters.SyncedLyricsAdapter(plainLines, isPlainMode = true) {}
                    binding.lyricsRecycler.clearOnScrollListeners()
                    binding.lyricsRecycler.visibility = android.view.View.VISIBLE
                    binding.plainLyricsScroll.visibility = android.view.View.INVISIBLE
                    binding.noLyricsLayout.visibility = android.view.View.INVISIBLE
                    forceLyricsRecyclerLayout(syncToPlayer = false)
                } else {
                    binding.noLyricsLayout.visibility = android.view.View.VISIBLE
                    binding.plainLyricsScroll.visibility = android.view.View.INVISIBLE
                    binding.lyricsRecycler.visibility = android.view.View.INVISIBLE
                    syncedLines = emptyList()
                    syncedAdapter = null
                }
            }
        }
    }

    private fun forceLyricsRecyclerLayout(syncToPlayer: Boolean) {
        val b = _binding ?: return
        b.lyricsRecycler.post {
            val r = _binding?.lyricsRecycler ?: return@post
            if (r.width > 0 && r.height > 0) {
                r.measure(
                    android.view.View.MeasureSpec.makeMeasureSpec(r.width, android.view.View.MeasureSpec.EXACTLY),
                    android.view.View.MeasureSpec.makeMeasureSpec(r.height, android.view.View.MeasureSpec.EXACTLY)
                )
                r.layout(r.left, r.top, r.right, r.bottom)
            }
            if (syncToPlayer) {
                updateActiveLyricsLine(playerController?.currentPosition ?: 0L)
            }
        }
    }

    private fun updateActiveLyricsLine(positionMs: Long) {
        val adapter = syncedAdapter ?: return
        if (binding.lyricsContainer.visibility != View.VISIBLE) return
        var activeIndex = -1
        for (i in syncedLines.indices) {
            if (positionMs >= syncedLines[i].timeMs) {
                activeIndex = i
            } else {
                break
            }
        }
        if (isUserScrollingLyrics) {
            if (activeIndex != -1 && adapter.currentPosition != activeIndex) {
                adapter.currentPosition = activeIndex
            }
            return
        }
        if (activeIndex != -1 && adapter.currentPosition != activeIndex) {
            adapter.currentPosition = activeIndex
            val smoothScroller = app.libre.ui.adapters.CenterSmoothScroller(binding.lyricsRecycler.context).apply {
                targetPosition = activeIndex
            }
            binding.lyricsRecycler.layoutManager?.startSmoothScroll(smoothScroller)
        }
    }

    companion object {
        private val parsedLyricsMemoryCache = android.util.LruCache<String, List<app.libre.lyrics.SyncedLine>>(100)
    }
}
