package app.libre.ui.fragments

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.core.view.isVisible
import androidx.media3.session.MediaLibraryService
import androidx.test.core.app.ApplicationProvider
import app.libre.R
import app.libre.api.PlaylistsHelper
import app.libre.constants.IntentData
import app.libre.constants.PreferenceKeys
import app.libre.helpers.PreferenceHelper
import app.libre.databinding.FragmentAudioPlayerBinding
import app.libre.databinding.FragmentLibraryBinding
import app.libre.databinding.FragmentPlaylistBinding
import app.libre.enums.PlaylistType
import app.libre.services.OnlinePlayerService
import app.libre.ui.activities.MainActivity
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
class OfflinePlaylistAndUiPolishTest {

    private var service: OnlinePlayerService? = null

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        PreferenceHelper.initialize(app)
        PreferenceHelper.putBoolean(PreferenceKeys.ONBOARDING_COMPLETED, true)
        val controller = Robolectric.buildService(OnlinePlayerService::class.java).create()
        service = controller.get()
        val intent = Intent(MediaLibraryService.SERVICE_INTERFACE).apply {
            setClass(app, OnlinePlayerService::class.java)
        }
        shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, OnlinePlayerService::class.java),
            service!!.onBind(intent)
        )
    }

    @After
    fun tearDown() {
        service?.onDestroy()
        service = null
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun libraryHeaderButtons_meetMinimum48dpTouchTarget() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        ShadowLooper.idleMainLooper()

        val navHost = activity.supportFragmentManager.findFragmentById(R.id.fragment)
        val homeFragment = navHost?.childFragmentManager?.fragments
            ?.filterIsInstance<HomeHostFragment>()
            ?.firstOrNull()
        assertNotNull(homeFragment)

        val density = activity.resources.displayMetrics.density
        val min48Px = (48 * density).toInt()
        val homeBinding = app.libre.databinding.FragmentHomeHostBinding.bind(homeFragment!!.requireView())
        assertEquals(0, activity.resources.getIdentifier("btn_home_search", "id", activity.packageName))
        assertTrue(homeBinding.btnHomeSettings.layoutParams.width >= (44 * density).toInt())

        homeFragment.selectTab(1, animate = false)
        ShadowLooper.idleMainLooper()

        val libraryFragment = homeFragment.childFragmentManager.fragments
            .filterIsInstance<LibraryFragment>()
            .firstOrNull()
        assertNotNull(libraryFragment)

        val binding = FragmentLibraryBinding.bind(libraryFragment!!.requireView())
        assertTrue(binding.btnCreatePlaylist.layoutParams.width >= min48Px)
        assertTrue(binding.btnCreatePlaylist.layoutParams.height >= min48Px)
        assertTrue(binding.sortTV.layoutParams.width >= min48Px)
        assertTrue(binding.sortTV.layoutParams.height >= min48Px)
    }

    @Test
    fun audioPlayerFragment_inOfflineMode_hidesVideoAndSeekClutterAndHasMiniProgress() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val fragment = AudioPlayerFragment().apply {
            arguments = Bundle().apply {
                putBoolean(IntentData.offlinePlayer, true)
                putBoolean(IntentData.minimizeByDefault, false)
                putBoolean(IntentData.noAutoVideoSwitch, true)
            }
        }
        activity.supportFragmentManager.beginTransaction()
            .replace(R.id.container, fragment)
            .commitNow()
        ShadowLooper.idleMainLooper()

        val binding = FragmentAudioPlayerBinding.bind(fragment.requireView())
        assertFalse(binding.openVideo.isVisible)
        assertTrue(binding.rewindBTN.isVisible)
        assertTrue(binding.forwardBTN.isVisible)
        assertTrue(binding.prev.isVisible)
        assertTrue(binding.playPause.isVisible)
        assertTrue(binding.next.isVisible)
        assertNotNull(binding.miniPlayerProgress)
        assertEquals(0, binding.miniPlayerProgress.progress)
        assertNotNull(binding.playbackSourceBadge)
        val miniControlsLp = binding.miniPlayerControls.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
        assertEquals(0, miniControlsLp.width)
        val progressLp = binding.miniPlayerProgress.layoutParams as android.view.ViewGroup.MarginLayoutParams
        assertTrue(progressLp.marginStart > 0 && progressLp.marginEnd > 0)
    }

    @Test
    fun playlistFragment_showsInlineFilterPillWithoutDuplicateOfflinePivotChips() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val fragment = PlaylistFragment().apply {
            arguments = Bundle().apply {
                putString("playlistId", "test_local_playlist")
                putSerializable("playlistType", PlaylistType.LOCAL)
            }
        }
        activity.supportFragmentManager.beginTransaction()
            .replace(R.id.container, fragment)
            .commitNow()
        ShadowLooper.idleMainLooper()

        val binding = FragmentPlaylistBinding.bind(fragment.requireView())
        assertTrue(binding.playlistFilterRow.isVisible)
        assertTrue(binding.playlistFilterInput.isVisible)
        assertEquals(0, activity.resources.getIdentifier("offlinePivotContainer", "id", activity.packageName))
        assertEquals(0, activity.resources.getIdentifier("action_search", "id", activity.packageName))
        assertEquals(0, activity.resources.getIdentifier("action_recognize_music", "id", activity.packageName))
    }

    @Test
    fun homeHostAndSearchSuggestions_keepEditTextFocusAndLiveFilter() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        ShadowLooper.idleMainLooper()

        val navHost = activity.supportFragmentManager.findFragmentById(R.id.fragment)!!
        val homeFragment = navHost.childFragmentManager.fragments
            .filterIsInstance<HomeHostFragment>()
            .first()
        val homeBinding = app.libre.databinding.FragmentHomeHostBinding.bind(homeFragment.requireView())

        // Tab 0 (Offline): clicking top-right btnOfflineSearch opens localFilterRow and focuses localFilterInput
        val offlineFragment = homeFragment.childFragmentManager.fragments
            .filterIsInstance<OfflineFragment>()
            .first()
        val offlineBinding = app.libre.databinding.FragmentOfflineBinding.bind(offlineFragment.requireView())
        offlineBinding.btnOfflineSearch.performClick()
        ShadowLooper.idleMainLooper()
        assertTrue(homeBinding.localFilterRow.isVisible)
        assertTrue(homeBinding.localFilterInput.hasFocus())

        homeBinding.localFilterInput.setText("thaandavam")
        ShadowLooper.idleMainLooper()
        assertTrue(homeBinding.localFilterInput.hasFocus())

        assertEquals(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS, offlineBinding.offlineRecView.descendantFocusability)
        assertFalse(homeBinding.homePager.isFocusable)

        // First clear button click clears text and keeps input focused
        homeBinding.btnClearLocalFilter.performClick()
        ShadowLooper.idleMainLooper()
        assertEquals("", homeBinding.localFilterInput.text?.toString().orEmpty())
        assertTrue(homeBinding.localFilterRow.isVisible)
        assertTrue(homeBinding.localFilterInput.hasFocus())

        // Second clear button click collapses localFilterRow
        homeBinding.btnClearLocalFilter.performClick()
        ShadowLooper.idleMainLooper()
        assertFalse(homeBinding.localFilterRow.isVisible)

        // Tab 1 (Collect): clicking Search FAB opens online SearchSuggestionsFragment directly
        homeFragment.selectTab(1, animate = false)
        ShadowLooper.idleMainLooper()
        val libraryFrag = homeFragment.childFragmentManager.fragments
            .filterIsInstance<LibraryFragment>()
            .first()
        val libraryBinding = FragmentLibraryBinding.bind(libraryFrag.requireView())
        libraryBinding.btnCollectSearch.performClick()
        ShadowLooper.idleMainLooper()

        val searchFrag = navHost.childFragmentManager.fragments
            .filterIsInstance<SearchSuggestionsFragment>()
            .first()
        val searchBinding = app.libre.databinding.FragmentSearchSuggestionsBinding.bind(searchFrag.requireView())
        assertEquals(
            android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS,
            searchBinding.suggestionsRecycler.descendantFocusability
        )
        searchBinding.searchInput.setText("ilayaraja")
        ShadowLooper.idleMainLooper()
        assertTrue(searchBinding.searchInput.hasFocus())
    }

    @Test
    fun `home always starts on offline with lower nav controls and jiosaavn bare pid detection`() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        ShadowLooper.idleMainLooper()

        val navHost = activity.supportFragmentManager.findFragmentById(R.id.fragment)!!
        val homeFragment = navHost.childFragmentManager.fragments
            .filterIsInstance<HomeHostFragment>()
            .first()
        val homeBinding = app.libre.databinding.FragmentHomeHostBinding.bind(homeFragment.requireView())

        assertEquals(0, homeFragment.activeTabIndex)
        assertEquals(0, homeBinding.homePager.currentItem)
        assertTrue(homeBinding.homeBottomBar.isVisible)
        assertTrue(homeBinding.tabOffline.isVisible)
        assertTrue(homeBinding.tabCollect.isVisible)
        assertTrue(homeBinding.btnHomeSettings.isVisible)

        assertTrue(app.libre.helpers.JioSaavnHelper.isJioSaavn("w8OO7R3o"))
        assertTrue(app.libre.helpers.JioSaavnHelper.isJioSaavn("x2z_VPDG"))
        assertTrue(app.libre.helpers.JioSaavnHelper.isJioSaavn("jsa_song_x2z_VPDG"))
        assertFalse(app.libre.helpers.JioSaavnHelper.isJioSaavn("dQw4w9WgXcQ"))
        assertFalse(app.libre.helpers.JioSaavnHelper.isJioSaavn("/storage/emulated/0/Music/song.m4a"))
    }
}
