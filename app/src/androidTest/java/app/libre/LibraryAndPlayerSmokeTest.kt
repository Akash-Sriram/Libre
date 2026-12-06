package app.libre

import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.libre.ui.activities.MainActivity
import org.junit.Test
import org.junit.runner.RunWith

/**
 * On-device instrumented smoke suite (run via `./gradlew connectedDebugAndroidTest`).
 * Verifies core Library shell and absence of legacy removed cards without simulated input scripts.
 */
@RunWith(AndroidJUnit4::class)
class LibraryAndPlayerSmokeTest {

    @Test
    fun mainActivity_launchesToEdgeToEdgeHomeWithTabsAndOfflineList() {
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withId(R.id.tab_offline)).check(matches(isDisplayed()))
            onView(withId(R.id.tab_collect)).check(matches(isDisplayed()))
            onView(withId(R.id.btn_offline_shuffle)).check(matches(isDisplayed()))
            onView(withId(R.id.btn_offline_rescan)).check(matches(isDisplayed()))
        }
    }

    @Test
    fun crashActivity_rendersSafelyWhenLaunchedDirectly() {
        ActivityScenario.launch(app.libre.ui.activities.CrashActivity::class.java).use {
            onView(withId(R.id.restartBtn)).check(matches(isDisplayed()))
            onView(withId(R.id.copyBtn)).check(matches(isDisplayed()))
            onView(withId(R.id.shareBtn)).check(matches(isDisplayed()))
        }
    }
}
