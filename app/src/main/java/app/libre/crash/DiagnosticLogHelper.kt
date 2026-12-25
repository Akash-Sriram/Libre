package app.libre.crash

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lightweight rotating diagnostic ring-buffer logger for capturing playback freezes,
 * unexpected pauses, AudioFocus losses, MediaController disconnects, and system kills.
 */
object DiagnosticLogHelper {
    private const val DIR_NAME = "diagnostics"
    private const val FILE_NAME = "libre_diag.log"
    private const val MAX_BYTES = 256 * 1024L
    private const val TRIM_BYTES = 128 * 1024

    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val timeFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    }

    @Volatile
    private var appContext: Context? = null
    private val lock = Any()

    fun init(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        ioScope.launch {
            recordRecentProcessExits(ctx)
        }
    }

    fun log(category: String, message: String) {
        val ctx = appContext ?: return
        val ts = timeFormat.get()?.format(Date()).orEmpty()
        val line = "$ts [$category] $message\n"
        ioScope.launch {
            appendLine(ctx, line)
        }
    }

    fun logSync(category: String, message: String) {
        val ctx = appContext ?: return
        val ts = timeFormat.get()?.format(Date()).orEmpty()
        appendLine(ctx, "$ts [$category] $message\n")
    }

    private fun getLogFile(context: Context): File {
        val dir = File(context.filesDir, DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return File(dir, FILE_NAME)
    }

    private fun appendLine(context: Context, line: String) {
        synchronized(lock) {
            runCatching {
                val file = getLogFile(context)
                if (file.exists() && file.length() > MAX_BYTES) {
                    val bytes = file.readBytes()
                    val start = (bytes.size - TRIM_BYTES).coerceAtLeast(0)
                    file.writeBytes(bytes.copyOfRange(start, bytes.size))
                }
                file.appendText(line)
            }
        }
    }

    private fun recordRecentProcessExits(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
            val exits = am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
            val prefs = context.getSharedPreferences("libre_diag_meta", Context.MODE_PRIVATE)
            val lastTs = prefs.getLong("last_exit_ts", 0L)
            var newestTs = lastTs
            for (info in exits.reversed()) {
                if (info.timestamp > lastTs) {
                    if (info.timestamp > newestTs) newestTs = info.timestamp
                    val tsStr = timeFormat.get()?.format(Date(info.timestamp)).orEmpty()
                    appendLine(
                        context,
                        "$tsStr [SYS_EXIT] reason=${info.reason} (${reasonName(info.reason)}) desc=${info.description} importance=${info.importance}\n"
                    )
                }
            }
            if (newestTs > lastTs) {
                prefs.edit().putLong("last_exit_ts", newestTs).apply()
            }
        }
    }

    private fun reasonName(reason: Int): String = when (reason) {
        1 -> "EXIT_SELF"
        2 -> "SIGNALED"
        3 -> "LOW_MEMORY"
        4 -> "CRASH"
        5 -> "CRASH_NATIVE"
        6 -> "ANR"
        7 -> "INITIALIZATION_FAILURE"
        8 -> "PERMISSION_CHANGE"
        9 -> "EXCESSIVE_RESOURCE_USAGE"
        10 -> "USER_REQUESTED"
        11 -> "USER_STOPPED"
        12 -> "DEPENDENCY_DIED"
        13 -> "OTHER"
        else -> "UNKNOWN"
    }

    fun readReport(context: Context): String {
        val appCtx = context.applicationContext
        val file = getLogFile(appCtx)
        val rawEvents = synchronized(lock) {
            if (file.exists()) file.readLines().takeLast(250) else emptyList()
        }
        val pkgInfo = runCatching {
            appCtx.packageManager.getPackageInfo(appCtx.packageName, 0)
        }.getOrNull()
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
        val maxMb = rt.maxMemory() / (1024 * 1024)
        val crashes = runCatching { CrashManager.getAllReports().take(3) }.getOrDefault(emptyList())

        return buildString {
            appendLine(
                """{"env":{"pkg":"${appCtx.packageName}","ver":"${pkgInfo?.versionName ?: "?"}","sdk":${Build.VERSION.SDK_INT},"model":"${Build.MODEL}","abi":"${Build.SUPPORTED_ABIS.firstOrNull().orEmpty()}","memMb":"$usedMb/$maxMb","svcRunning":${app.libre.services.OnlinePlayerService.isServiceRunning},"queueSize":${app.libre.util.PlayingQueue.size()},"shuffled":${app.libre.util.PlayingQueue.isShuffled},"offlineMode":${app.libre.util.PlayingQueue.queueMode}}}"""
            )
            if (crashes.isNotEmpty()) {
                appendLine("# crashes (${crashes.size})")
                crashes.forEach { c ->
                    appendLine(CrashReport.toJson(c))
                }
            }
            appendLine("# events (${rawEvents.size})")
            rawEvents.forEach { appendLine(it) }
        }.takeLast(32_000)
    }

    fun clear(context: Context) {
        synchronized(lock) {
            runCatching { getLogFile(context.applicationContext).delete() }
        }
    }
}
