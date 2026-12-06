package app.libre.ui.activities

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.libre.R
import app.libre.crash.CrashManager
import app.libre.crash.CrashReport
import app.libre.databinding.ActivityCrashBinding
import app.libre.helpers.PreferenceHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class CrashActivityTest {

    private lateinit var context: Context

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
    fun rendersValidCrashReportAndSupportsCopyShareRestart() {
        val report = CrashReport.fromThrowable(
            IllegalStateException("Player state corrupted"),
            Thread("main"),
            isFatal = true
        )
        val intent = Intent(context, CrashActivity::class.java).apply {
            putExtra(CrashActivity.EXTRA_CRASH_REPORT_JSON, CrashReport.toJson(report))
        }

        val controller = Robolectric.buildActivity(CrashActivity::class.java, intent).setup()
        val activity = controller.get()
        val root = (activity.findViewById<android.view.ViewGroup>(android.R.id.content)).getChildAt(0)
        val binding = ActivityCrashBinding.bind(root)

        assertEquals("Player state corrupted", binding.crashSubtitle.text.toString())
        assertTrue(binding.stackTraceText.text.toString().contains("IllegalStateException"))
        assertTrue(binding.deviceInfoText.text.toString().contains("Thread: main"))

        // Copy button writes formatted markdown to clipboard
        binding.copyBtn.performClick()
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val copied = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        assertTrue(copied.contains("Player state corrupted"))

        // Share button fires ACTION_CHOOSER wrapping ACTION_SEND
        binding.shareBtn.performClick()
        val shareIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(shareIntent)
        assertEquals(Intent.ACTION_CHOOSER, shareIntent.action)

        // Restart button navigates to MainActivity cleanly and finishes CrashActivity
        binding.restartBtn.performClick()
        val restartIntent = shadowOf(activity).nextStartedActivity
        assertNotNull(restartIntent)
        assertEquals(MainActivity::class.java.name, restartIntent.component?.className)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun malformedJsonOrEmptyReport_doesNotCrashCrashActivity() {
        val malformedIntent = Intent(context, CrashActivity::class.java).apply {
            putExtra(CrashActivity.EXTRA_CRASH_REPORT_JSON, "{broken_json::")
        }

        val activity = Robolectric.buildActivity(CrashActivity::class.java, malformedIntent)
            .setup()
            .get()
        val root = (activity.findViewById<android.view.ViewGroup>(android.R.id.content)).getChildAt(0)
        val binding = ActivityCrashBinding.bind(root)

        assertEquals(activity.getString(R.string.no_crash_logs), binding.crashSubtitle.text.toString())
        assertEquals("", binding.stackTraceText.text.toString())

        // Clicking copy/share with empty text must still be safe
        binding.copyBtn.performClick()
        binding.shareBtn.performClick()
    }
}
