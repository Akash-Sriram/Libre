package app.libre.services

import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.IBinder
import androidx.core.content.getSystemService
import app.libre.enums.NotificationId
import app.libre.helpers.BackgroundHelper

class OnClearFromRecentService : Service() {
    private var nManager: NotificationManager? = null

    override fun onBind(p0: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        nManager = getSystemService<NotificationManager>()
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (OnlinePlayerService.isServiceRunning && OnlinePlayerService.isActivelyPlayingAudio) {
            stopSelf()
            return
        }
        BackgroundHelper.stopBackgroundPlay(this)
        nManager?.cancel(NotificationId.PLAYER_PLAYBACK.id)
        stopSelf()
    }
}
