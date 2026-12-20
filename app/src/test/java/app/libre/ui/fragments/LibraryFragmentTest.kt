package app.libre.ui.fragments

import android.view.View
import androidx.core.view.isVisible
import app.libre.R
import app.libre.api.PlaylistsHelper
import app.libre.databinding.FragmentHomeHostBinding
import app.libre.databinding.FragmentLibraryBinding
import app.libre.databinding.FragmentOfflineBinding
import app.libre.helpers.CollectTargetHelper
import app.libre.helpers.LocalAudioMatcher
import app.libre.ui.activities.MainActivity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
class LibraryFragmentTest {

    @Before
    fun setUp() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        app.libre.helpers.PreferenceHelper.initialize(ctx)
        app.libre.helpers.PreferenceHelper.putBoolean(app.libre.constants.PreferenceKeys.ONBOARDING_COMPLETED, true)
        LocalAudioMatcher.clearForTesting()
        CollectTargetHelper.setTargetPlaylist(null, null)
    }

    @After
    fun tearDown() {
        LocalAudioMatcher.clearForTesting()
        CollectTargetHelper.setTargetPlaylist(null, null)
    }

    @Test
    fun mainActivity_startsEdgeToEdgeHomeWithoutToolbarOrBottomNavAndSwitchesTabs() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        ShadowLooper.idleMainLooper()

        // No 2014 bottom navigation or clunky top appBar on Home
        val bottomNavId = activity.resources.getIdentifier("bottom_nav", "id", activity.packageName)
        assertEquals(0, bottomNavId)
        val appBarLayout = activity.findViewById<View>(R.id.appBarLayout)
        assertEquals(View.GONE, appBarLayout.visibility)

        val navHost = activity.supportFragmentManager.findFragmentById(R.id.fragment)
        val homeFragment = navHost?.childFragmentManager?.fragments
            ?.filterIsInstance<HomeHostFragment>()
            ?.firstOrNull()
        assertNotNull("HomeHostFragment should be the start destination", homeFragment)

        val homeBinding = FragmentHomeHostBinding.bind(homeFragment!!.requireView())
        assertTrue(homeBinding.tabOffline.isVisible)
        assertTrue(homeBinding.tabCollect.isVisible)
        assertEquals(0, homeFragment.activeTabIndex)
        assertEquals(2, homeBinding.homePager.adapter?.count)

        val offlineFragment = homeFragment.childFragmentManager.fragments
            .filterIsInstance<OfflineFragment>()
            .firstOrNull()
        assertNotNull(offlineFragment)
        val offlineBinding = FragmentOfflineBinding.bind(offlineFragment!!.requireView())
        assertTrue(offlineBinding.chipOfflineHome.isChecked)
        assertTrue(offlineBinding.chipOfflineLibrary.isVisible)
        assertTrue(offlineBinding.btnOfflineSearch is com.google.android.material.floatingactionbutton.FloatingActionButton)
        assertTrue(offlineBinding.btnOfflineShuffle is com.google.android.material.floatingactionbutton.FloatingActionButton)
        assertEquals(
            android.view.Gravity.BOTTOM or android.view.Gravity.END,
            (offlineBinding.offlineFabStack.layoutParams as android.widget.FrameLayout.LayoutParams).gravity
        )
        assertEquals(0, activity.resources.getIdentifier("btn_offline_sort", "id", activity.packageName))
        assertEquals(0, activity.resources.getIdentifier("chip_offline_recent", "id", activity.packageName))
        assertEquals(0, activity.resources.getIdentifier("chip_offline_local_only", "id", activity.packageName))

        // Switch to Tab 1 (Collect) via pager
        homeFragment.selectTab(1, animate = false)
        ShadowLooper.idleMainLooper()
        assertEquals(1, homeFragment.activeTabIndex)
        assertEquals(1, homeBinding.homePager.currentItem)

        val collectFragment = homeFragment.childFragmentManager.fragments
            .filterIsInstance<LibraryFragment>()
            .firstOrNull()
        assertNotNull(collectFragment)
        val collectBinding = FragmentLibraryBinding.bind(collectFragment!!.requireView())
        assertEquals(0, activity.resources.getIdentifier("collect_search_bar", "id", activity.packageName))
        assertEquals(0, activity.resources.getIdentifier("chip_collect_target", "id", activity.packageName))
        assertTrue(collectBinding.btnCollectSearch.isVisible)
        assertEquals(0, activity.resources.getIdentifier("btn_global_shuffle", "id", activity.packageName))
        assertEquals(0, activity.resources.getIdentifier("chip_source_local", "id", activity.packageName))
        assertNotNull(collectBinding.btnCreatePlaylist)
        assertNotNull(collectBinding.sortTV)

        val legacyCardId = activity.resources.getIdentifier("card_offline_music", "id", activity.packageName)
        assertEquals(0, legacyCardId)
    }

    @Test
    fun searchSuggestionsFragment_focusesNativeSearchInputAndHidesLegacyAppBar() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        ShadowLooper.idleMainLooper()

        activity.navController.navigate(R.id.openSearch)
        ShadowLooper.idleMainLooper()

        assertEquals(View.GONE, activity.findViewById<View>(R.id.appBarLayout).visibility)
        val navHost = activity.supportFragmentManager.findFragmentById(R.id.fragment)
        val searchFrag = navHost?.childFragmentManager?.fragments
            ?.filterIsInstance<SearchSuggestionsFragment>()
            ?.firstOrNull()
        assertNotNull(searchFrag)
        val binding = app.libre.databinding.FragmentSearchSuggestionsBinding.bind(searchFrag!!.requireView())
        assertTrue("Search input EditText must hold focus immediately", binding.searchInput.isFocused)
    }

    @Test
    fun playlistsHelper_excludesVirtualOfflineEntryAndKeepsOnlyUserPlaylists() = runTest {
        LocalAudioMatcher.clearForTesting()
        LocalAudioMatcher.registerTitleMatch("songA", "/storage/emulated/0/Music/Songs/a.mp3")
        val playlists = PlaylistsHelper.getPlaylists()
        assertFalse(playlists.any { it.id == PlaylistsHelper.OFFLINE_PLAYLIST_ID })
    }
}
