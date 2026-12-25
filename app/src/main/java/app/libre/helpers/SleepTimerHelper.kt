package app.libre.helpers

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Shared sleep-timer controller for audio/offline playback.
 */
object SleepTimerHelper {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var timerJob: Job? = null

    private val _remainingMinutes = MutableStateFlow<Int?>(null)
    val remainingMinutes: StateFlow<Int?> = _remainingMinutes

    fun startTimer(context: Context, minutes: Int, onExpire: () -> Unit) {
        timerJob?.cancel()
        if (minutes <= 0) {
            _remainingMinutes.value = null
            return
        }
        val appCtx = context.applicationContext
        _remainingMinutes.value = minutes
        timerJob = scope.launch {
            for (rem in minutes downTo 1) {
                _remainingMinutes.value = rem
                delay(60_000L)
            }
            _remainingMinutes.value = null
            onExpire()
            android.widget.Toast.makeText(appCtx, "Sleep timer finished", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    fun cancel() {
        timerJob?.cancel()
        timerJob = null
        _remainingMinutes.value = null
    }
}
