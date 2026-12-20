package app.libre.crash

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.libre.helpers.PreferenceHelper
import app.libre.util.ExceptionHandler
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CrashManagerTest {

    private lateinit var context: Context

    private class ForegroundServiceStartNotAllowedException(msg: String) : IllegalStateException(msg)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        PreferenceHelper.initialize(context)
        CrashManager.init(context)
        CrashManager.clearAllReports()
    }

    @After
    fun tearDown() {
        CrashManager.clearAllReports()
    }

    @Test
    fun isIgnoredException_filtersOkHttpDispatcherAndForegroundServiceRejection() {
        val okHttpThread = Thread("OkHttp Dispatcher")
        assertTrue(CrashManager.isIgnoredException(RuntimeException("socket closed"), okHttpThread))

        val normalThread = Thread("main")
        val fgsException = ForegroundServiceStartNotAllowedException("startForegroundService not allowed")
        assertTrue(CrashManager.isIgnoredException(fgsException, normalThread))

        val wrappedFgs = RuntimeException("wrapper", fgsException)
        assertTrue(CrashManager.isIgnoredException(wrappedFgs, normalThread))

        assertFalse(CrashManager.isIgnoredException(IllegalStateException("real bug"), normalThread))
        assertFalse(CrashManager.isIgnoredException(NullPointerException("boom"), normalThread))
    }

    @Test
    fun handleUncaughtException_ignoredException_persistsNonFatalWithoutLaunchingCrashActivity() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val okHttpThread = Thread("OkHttp Dispatcher")

        CrashManager.handleUncaughtException(okHttpThread, IllegalStateException("benign header parse"))

        val latest = CrashManager.getLatestReport()
        assertNotNull(latest)
        assertFalse(latest!!.isFatal)
        assertEquals("OkHttp Dispatcher", latest.threadName)
        assertEquals("benign header parse", latest.message)

        val launchedIntent = shadowOf(app).nextStartedActivity
        assertNull("Ignored exceptions must not open CrashActivity", launchedIntent)
    }

    @Test
    fun exceptionHandler_recordsLegacyLogAndDelegatesIgnoredException() {
        val handler = ExceptionHandler(null)
        val okHttpThread = Thread("OkHttp Dispatcher")

        handler.uncaughtException(okHttpThread, IllegalArgumentException("bad frame"))

        val legacyLog = PreferenceHelper.getErrorLog()
        assertTrue(legacyLog.contains("IllegalArgumentException"))
        assertTrue(legacyLog.contains("bad frame"))
        assertNotNull(CrashManager.getLatestReport())
    }

    @Test
    fun saveReports_trimsOldReportsAboveLimitAndIgnoresCorruptFiles() {
        val okHttpThread = Thread("OkHttp Dispatcher")
        repeat(14) { idx ->
            CrashManager.handleUncaughtException(okHttpThread, RuntimeException("err-$idx"))
            Thread.sleep(5)
        }

        val crashDir = File(context.filesDir, "crash_logs")
        File(crashDir, "corrupt_report.json").writeText("{not valid json")
        File(crashDir, "ignored.txt").writeText("ignore me")

        val reports = CrashManager.getAllReports()
        assertEquals(10, reports.size)
        assertEquals("err-13", CrashManager.getLatestReport()?.message)

        CrashManager.clearAllReports()
        assertTrue(CrashManager.getAllReports().isEmpty())
        assertNull(CrashManager.getLatestReport())
    }
}
