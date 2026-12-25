package app.libre.helpers

import android.content.Context
import app.libre.api.JsonHelper
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.util.Calendar

@Serializable
data class PlayHabitEvent(
    val tsMs: Long,
    val key: String,
    val listenMs: Long = 0L
)

data class HabitSummary(
    val playsLast7Days: Int,
    val playsLast30Days: Int,
    val streakDays: Int,
    val peakTimeOfDay: String?,
    val morningPlays: Int,
    val afternoonPlays: Int,
    val eveningPlays: Int,
    val nightPlays: Int
)

/**
 * Lightweight local play-timestamp log (90-day rolling window, max 5,000 events)
 * used to compute time-of-day listening habits, weekly/monthly volume, and daily streaks.
 */
object ListeningHabitHelper {
    private const val DIR_NAME = "diagnostics"
    private const val FILE_NAME = "listening_history.json"
    private const val MAX_AGE_MS = 90L * 24 * 60 * 60 * 1000
    private const val MAX_EVENTS = 5000

    @Volatile
    private var appContext: Context? = null
    private val lock = Any()

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun historyFile(ctx: Context): File {
        val dir = File(ctx.filesDir, DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return File(dir, FILE_NAME)
    }

    fun recordEvent(key: String, tsMs: Long, listenMs: Long) {
        val ctx = appContext ?: return
        synchronized(lock) {
            runCatching {
                val file = historyFile(ctx)
                val existing = loadEventsLocked(file)
                val cutoff = tsMs - MAX_AGE_MS
                val pruned = existing.filter { it.tsMs >= cutoff }
                    .let { if (it.size >= MAX_EVENTS) it.takeLast(MAX_EVENTS - 1) else it }
                val updated = pruned + PlayHabitEvent(tsMs = tsMs, key = key, listenMs = listenMs)
                file.writeText(JsonHelper.json.encodeToString(updated))
            }
        }
    }

    fun computeHabitSummary(nowMs: Long = System.currentTimeMillis()): HabitSummary {
        val ctx = appContext
        val events = if (ctx == null) {
            emptyList()
        } else {
            synchronized(lock) { loadEventsLocked(historyFile(ctx)) }
        }
        if (events.isEmpty()) {
            return HabitSummary(0, 0, 0, null, 0, 0, 0, 0)
        }

        val weekCutoff = nowMs - 7L * 24 * 60 * 60 * 1000
        val monthCutoff = nowMs - 30L * 24 * 60 * 60 * 1000
        var plays7d = 0
        var plays30d = 0
        var morning = 0
        var afternoon = 0
        var evening = 0
        var night = 0
        val activeDays = HashSet<Long>()
        val cal = Calendar.getInstance()

        for (ev in events) {
            if (ev.tsMs >= weekCutoff) plays7d++
            if (ev.tsMs >= monthCutoff) plays30d++
            cal.timeInMillis = ev.tsMs
            when (cal.get(Calendar.HOUR_OF_DAY)) {
                in 5..11 -> morning++
                in 12..16 -> afternoon++
                in 17..20 -> evening++
                else -> night++
            }
            activeDays.add(dayEpoch(cal))
        }

        val peak = listOf(
            "Morning (5–12)" to morning,
            "Afternoon (12–17)" to afternoon,
            "Evening (17–21)" to evening,
            "Night (21–5)" to night
        ).maxByOrNull { it.second }?.takeIf { it.second > 0 }?.first

        cal.timeInMillis = nowMs
        val today = dayEpoch(cal)
        var cursor = if (today in activeDays) today else today - 1L
        var streak = 0
        while (cursor in activeDays) {
            streak++
            cursor -= 1L
        }

        return HabitSummary(
            playsLast7Days = plays7d,
            playsLast30Days = plays30d,
            streakDays = streak,
            peakTimeOfDay = peak,
            morningPlays = morning,
            afternoonPlays = afternoon,
            eveningPlays = evening,
            nightPlays = night
        )
    }

    private fun dayEpoch(cal: Calendar): Long {
        val y = cal.get(Calendar.YEAR)
        val d = cal.get(Calendar.DAY_OF_YEAR)
        return y.toLong() * 400L + d.toLong()
    }

    private fun loadEventsLocked(file: File): List<PlayHabitEvent> {
        if (!file.exists()) return emptyList()
        return runCatching {
            JsonHelper.json.decodeFromString<List<PlayHabitEvent>>(file.readText())
        }.getOrDefault(emptyList())
    }
}
