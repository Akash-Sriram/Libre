package app.libre.helpers

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Process
import android.os.Bundle
import android.view.View
import androidx.core.content.getSystemService
import androidx.fragment.app.commitNow
import androidx.fragment.app.replace
import app.libre.NavDirections
import app.libre.R
import app.libre.constants.IntentData
import app.libre.enums.PlaylistType
import app.libre.extensions.toID
import app.libre.parcelable.PlayerData
import app.libre.ui.activities.AbstractPlayerHostActivity
import app.libre.ui.activities.MainActivity
import app.libre.ui.activities.ZoomableImageActivity
import app.libre.ui.base.BaseActivity
import app.libre.ui.fragments.AudioPlayerFragment
import app.libre.ui.fragments.PlayerFragment
import app.libre.util.PlayingQueue

object NavigationHelper {
    fun navigateChannel(context: Context, channelUrlOrId: String?, channelName: String? = null) {
        val cleanId = channelUrlOrId?.toID()?.takeIf { it.isNotBlank() }
        val cleanName = channelName?.trim()?.takeIf { it.isNotBlank() }
        if (cleanId == null && cleanName == null) return

        // navigating to channels is only supported in the main activity, not in the no internet activity
        val activity = ContextHelper.tryUnwrapActivity<MainActivity>(context) ?: return
        activity.navController.navigate(
            NavDirections.openChannel(
                channelId = cleanId,
                channelName = cleanName
            )
        )
        try {
            // minimize player if currently expanded
            activity.runOnPlayerFragment {
                binding.playerMotionLayout.transitionToEnd()
                true
            }
            activity.minimizePlayerContainerLayout()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    /**
     * Navigate to the given video using the other provided parameters as well
     * If the audio only mode is enabled, play it in the background, else as a normal video
     */
    @SuppressLint("UnsafeOptInUsageError")
    fun navigateVideo(
        context: Context,
        playerData: PlayerData,
        alreadyStarted: Boolean = false,
        forceVideo: Boolean = false,
        audioOnlyPlayerRequested: Boolean = false,
    ) {
        val forceVideoMode = playerData.forceVideo || forceVideo
        val isJioSaavn = JioSaavnHelper.isJioSaavn(playerData.videoId, playerData.isOffline)
        val cleanYtId = playerData.videoId?.toID().orEmpty()
        val isYtm = playerData.source == "ytm" ||
            playerData.videoId?.contains("music.youtube.com") == true ||
            playerData.videoId?.contains("/album/") == true ||
            cleanYtId.startsWith("OLAK") ||
            cleanYtId.startsWith("MPRE") ||
            playerData.playlistId?.startsWith("OLAK") == true ||
            playerData.playlistId?.startsWith("MPRE") == true ||
            playerData.playlistId?.startsWith("jsa_album_") == true

        val cachedIsMusic = playerData.videoId?.let { MusicCategoryCache.get(context, it.toID()) }

        val isOfflineAudio = playerData.isOffline && !forceVideoMode

        val finalAudioOnlyPlayerRequested = !forceVideoMode && (
            audioOnlyPlayerRequested ||
            isJioSaavn ||
            isOfflineAudio ||
            (PlayerHelper.autoMusicAudioMode && (isYtm || cachedIsMusic == true))
        )


        // attempt to attach to the current media session first by using the corresponding
        // video/audio player instance
        val activity = ContextHelper.unwrapActivity<AbstractPlayerHostActivity>(context)
        val attachedToRunningPlayer = activity.runOnPlayerFragment {
            // can only continue using player if in same mode (online/offline)
            // otherwise, recreate the player
            if (playerData.isOffline != isOffline || playerData.videoId == null) return@runOnPlayerFragment false

            try {
                // Only clear after current if not keeping the playlist queue
                if (!playerData.keepQueue) PlayingQueue.clearAfterCurrent()
                this.forceVideo = forceVideoMode
                if (!this.playNextVideoIfReady(playerData.videoId.toID())) {
                    this.killPlayerFragment(stopPlayer = false)
                    return@runOnPlayerFragment false
                }

                if (finalAudioOnlyPlayerRequested) {
                    // switch to audio only player
                    this.switchToAudioMode()
                } else {
                    // maximize player
                    this.expandFromMini()
                }

                true
            } catch (e: Exception) {
                this.killPlayerFragment(stopPlayer = false)
                false
            }
        }
        if (attachedToRunningPlayer) return

        val audioOnlyMode = isJioSaavn || isOfflineAudio || (!forceVideoMode && isYtm && PlayerHelper.autoMusicAudioMode)
        val attachedToRunningAudioPlayer = activity.runOnAudioPlayerFragment {
            if (playerData.videoId == null) return@runOnAudioPlayerFragment false

            this.isOffline = playerData.isOffline
            // Only clear after current if we are NOT keeping the queue
            // (keepQueue=true means PlaylistFragment already set the full queue)
            if (!playerData.keepQueue) PlayingQueue.clearAfterCurrent()
            this.refreshFromQueue()
            if (!this.playNextVideoIfReady(playerData.videoId.toID())) {
                // Controller is not yet connected or was released; start a fresh playback session
                return@runOnAudioPlayerFragment false
            }

            if (!finalAudioOnlyPlayerRequested && !audioOnlyMode) {
                // switch to video only player without carrying over the previous track's position
                this.switchToVideoMode(playerData.videoId.toID(), playerData.timestamp)
            } else {
                // maximize player
                this.expandFromMini()
            }

            true
        }
        if (attachedToRunningAudioPlayer) return

        val isLocalPlaylist = playerData.playlistId?.let { app.libre.api.PlaylistsHelper.getPlaylistType(it) == app.libre.enums.PlaylistType.LOCAL } ?: false
        if (finalAudioOnlyPlayerRequested) {
            BackgroundHelper.playOnBackground(context, playerData)
            // Always expand the audio player by default (never minimize on open)
            openAudioPlayerFragment(
                context,
                offlinePlayer = playerData.isOffline,
                minimizeByDefault = false,
                noAutoVideoSwitch = isJioSaavn || (isYtm && PlayerHelper.autoMusicAudioMode),
                isLocalPlaylist = isLocalPlaylist
            )
        } else {
            openVideoPlayerFragment(context, playerData, alreadyStarted)
        }
    }

    fun navigatePlaylist(
        context: Context,
        playlistUrlOrId: String?,
        playlistType: PlaylistType,
        sharedElementView: View? = null,
        initialPivot: String? = null
    ) {
        if (playlistUrlOrId == null) return

        val cleanId = playlistUrlOrId.toID()
        if (cleanId.startsWith("RD")) {
            val baseVideoId = cleanId.removePrefix("RD").takeIf { it.length == 11 }
            navigateVideo(
                context,
                playerData = PlayerData(
                    videoId = baseVideoId,
                    playlistId = cleanId,
                    timestamp = 0L
                ),
                audioOnlyPlayerRequested = true
            )
            return
        }

        val activity = ContextHelper.unwrapActivity<MainActivity>(context)
        if (sharedElementView != null) {
            val extras = androidx.navigation.fragment.FragmentNavigatorExtras(
                sharedElementView to "playlist_transition_${cleanId}"
            )
            activity.navController.navigate(
                NavDirections.openPlaylist(cleanId, playlistType, initialPivot),
                extras
            )
        } else {
            activity.navController.navigate(
                NavDirections.openPlaylist(cleanId, playlistType, initialPivot)
            )
        }
    }

    /**
     * Start the audio player fragment
     */
    fun openAudioPlayerFragment(
        context: Context,
        offlinePlayer: Boolean = false,
        minimizeByDefault: Boolean = false,
        noAutoVideoSwitch: Boolean = false,
        isLocalPlaylist: Boolean = false
    ) {
        val activity = ContextHelper.unwrapActivity<BaseActivity>(context)
        activity.supportFragmentManager.commitNow {
            val args = Bundle().apply {
                putBoolean(IntentData.minimizeByDefault, minimizeByDefault)
                putBoolean(IntentData.offlinePlayer, offlinePlayer)
                putBoolean(IntentData.noAutoVideoSwitch, noAutoVideoSwitch)
                putBoolean(IntentData.isLocalPlaylist, isLocalPlaylist)
            }
            replace<AudioPlayerFragment>(R.id.container, args = args)
        }
    }

    /**
     * Starts the video player fragment for an already existing med
     */
    fun openVideoPlayerFragment(
        context: Context,
        playerData: PlayerData,
        alreadyStarted: Boolean = false,
    ) {
        if (JioSaavnHelper.isJioSaavn(playerData.videoId, playerData.isOffline)) {
            openAudioPlayerFragment(
                context = context,
                offlinePlayer = playerData.isOffline,
                minimizeByDefault = false,
                noAutoVideoSwitch = true
            )
            return
        }
        val activity = ContextHelper.unwrapActivity<BaseActivity>(context)

        val bundle = Bundle().apply {
            putParcelable(IntentData.playerData, playerData)
            putBoolean(IntentData.alreadyStarted, alreadyStarted)
        }
        activity.supportFragmentManager.commitNow {
            replace<PlayerFragment>(R.id.container, args = bundle)
        }
    }

    /**
     * Open a large, zoomable image preview
     */
    fun openImagePreview(context: Context, url: String) {
        val intent = Intent(context, ZoomableImageActivity::class.java)
        intent.putExtra(IntentData.bitmapUrl, url)
        context.startActivity(intent)
    }

    /**
     * Needed due to different MainActivity Aliases because of the app icons
     */
    fun restartMainActivity(context: Context) {
        // kill player notification
        context.getSystemService<NotificationManager>()!!.cancelAll()
        // start a new Intent of the app
        val pm = context.packageManager
        val intent = pm.getLaunchIntentForPackage(context.packageName)
        intent?.flags = Intent.FLAG_ACTIVITY_CLEAR_TASK
        context.startActivity(intent)
        // kill the old application
        Process.killProcess(Process.myPid())
    }
}
