package app.libre.helpers

import app.libre.db.DatabaseHolder
import app.libre.db.obj.LocalPlayStats
import app.libre.extensions.toID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Records local playback counts and timestamps and publishes change notifications
 * so the Offline Home screen refreshes Recent & Most Played shelves automatically.
 */
object LocalPlayStatsHelper {
    private const val DEDUP_WINDOW_MS = 2_500L
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _statsVersion = MutableStateFlow(0L)
    val statsVersion: StateFlow<Long> = _statsVersion

    @Volatile
    private var lastRecordedKey: String? = null

    @Volatile
    private var lastRecordedAtMs: Long = 0L

    fun normalizeKey(rawIdOrPath: String): String {
        val trimmed = rawIdOrPath.trim()
        if (trimmed.isEmpty()) return ""
        return trimmed.toID().ifBlank { trimmed }
    }

    fun recordPlayAsync(
        rawIdOrPath: String?,
        nowMs: Long = System.currentTimeMillis(),
        listenMs: Long = 0L
    ) {
        val key = normalizeKey(rawIdOrPath.orEmpty())
        if (key.isEmpty()) return

        synchronized(this) {
            if (key == lastRecordedKey && (nowMs - lastRecordedAtMs) in 0 until DEDUP_WINDOW_MS) {
                return
            }
            lastRecordedKey = key
            lastRecordedAtMs = nowMs
        }

        ioScope.launch {
            runCatching {
                DatabaseHolder.Database.localPlayStatsDao().recordPlay(key, nowMs, listenMs)
                ListeningHabitHelper.recordEvent(key, nowMs, listenMs)
                _statsVersion.value = _statsVersion.value + 1L
            }
        }
    }

    fun recordSkipAsync(
        rawIdOrPath: String?,
        listenMs: Long = 0L,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val key = normalizeKey(rawIdOrPath.orEmpty())
        if (key.isEmpty()) return

        ioScope.launch {
            runCatching {
                DatabaseHolder.Database.localPlayStatsDao().recordSkip(key, nowMs, listenMs)
                _statsVersion.value = _statsVersion.value + 1L
            }
        }
    }

    suspend fun toggleFavorite(rawIdOrPath: String?): Boolean = withContext(Dispatchers.IO) {
        val key = normalizeKey(rawIdOrPath.orEmpty())
        if (key.isEmpty()) return@withContext false
        runCatching {
            val next = DatabaseHolder.Database.localPlayStatsDao().toggleFavorite(key)
            _statsVersion.value = _statsVersion.value + 1L
            next
        }.getOrDefault(false)
    }

    suspend fun isFavorite(rawIdOrPath: String?): Boolean = withContext(Dispatchers.IO) {
        val key = normalizeKey(rawIdOrPath.orEmpty())
        if (key.isEmpty()) return@withContext false
        runCatching {
            DatabaseHolder.Database.localPlayStatsDao().getByKey(key)?.isFavorite ?: false
        }.getOrDefault(false)
    }

    suspend fun loadPlayStatsMap(): Map<String, LocalPlayStats> = withContext(Dispatchers.IO) {
        runCatching {
            DatabaseHolder.Database.localPlayStatsDao().getAll().associateBy { it.trackKey }
        }.getOrDefault(emptyMap())
    }
}
