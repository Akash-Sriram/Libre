package app.libre.helpers

import android.content.Context
import app.libre.api.JsonHelper
import app.libre.api.obj.StreamItem
import app.libre.extensions.toID
import app.libre.util.PlayingQueue
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File

@Serializable
data class PersistedPlaybackState(
    val streams: List<StreamItem>,
    val currentVideoId: String,
    val positionMs: Long = 0L,
    val isOffline: Boolean = false
)

/**
 * Persists the active [PlayingQueue] and playback position across app restarts
 * so reopening Libre restores the mini-player in a paused state.
 */
object QueuePersistenceHelper {
    private const val STATE_FILE_NAME = "last_playback_state.json"
    private const val MAX_PERSISTED_ITEMS = 250

    fun saveState(
        context: Context,
        currentVideoId: String,
        positionMs: Long,
        isOffline: Boolean
    ) {
        val snapshot = PlayingQueue.getStreams()
        if (snapshot.isEmpty() || currentVideoId.isBlank()) return

        runCatching {
            val trimmed = if (snapshot.size > MAX_PERSISTED_ITEMS) {
                val curIdx = PlayingQueue.currentIndex().coerceIn(0, snapshot.lastIndex)
                val start = (curIdx - 50).coerceAtLeast(0)
                val end = (start + MAX_PERSISTED_ITEMS).coerceAtMost(snapshot.size)
                snapshot.subList(start, end)
            } else {
                snapshot
            }
            val payload = PersistedPlaybackState(
                streams = trimmed,
                currentVideoId = currentVideoId.toID(),
                positionMs = positionMs.coerceAtLeast(0L),
                isOffline = isOffline
            )
            val target = File(context.filesDir, STATE_FILE_NAME)
            val tmp = File(context.filesDir, "$STATE_FILE_NAME.tmp")
            tmp.writeText(JsonHelper.json.encodeToString(payload))
            if (!tmp.renameTo(target)) {
                target.writeText(tmp.readText())
                tmp.delete()
            }
        }
    }

    fun loadState(context: Context): PersistedPlaybackState? {
        val file = File(context.filesDir, STATE_FILE_NAME)
        if (!file.exists()) return null
        return runCatching {
            val state = JsonHelper.json.decodeFromString<PersistedPlaybackState>(file.readText())
            if (state.streams.isEmpty() || state.currentVideoId.isBlank()) null else state
        }.getOrNull()
    }

    fun clearState(context: Context) {
        runCatching {
            File(context.filesDir, STATE_FILE_NAME).delete()
            File(context.filesDir, "$STATE_FILE_NAME.tmp").delete()
        }
    }
}
