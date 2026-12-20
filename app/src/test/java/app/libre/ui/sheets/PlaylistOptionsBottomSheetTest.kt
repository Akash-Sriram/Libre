package app.libre.ui.sheets

import android.os.Bundle
import androidx.core.view.isVisible
import app.libre.api.PlaylistsHelper
import app.libre.constants.IntentData
import app.libre.databinding.SheetPlaylistOptionsBinding
import app.libre.enums.PlaylistType
import app.libre.ui.base.BaseActivity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
class PlaylistOptionsBottomSheetTest {

    private fun showSheetAndGetBinding(
        playlistId: String,
        playlistName: String,
        playlistType: PlaylistType
    ): SheetPlaylistOptionsBinding {
        val activity = Robolectric.buildActivity(BaseActivity::class.java).setup().get()
        val sheet = PlaylistOptionsBottomSheet().apply {
            arguments = Bundle().apply {
                putString(IntentData.playlistId, playlistId)
                putString(IntentData.playlistName, playlistName)
                putSerializable(IntentData.playlistType, playlistType)
            }
        }
        sheet.show(activity.supportFragmentManager, "test_sheet")
        activity.supportFragmentManager.executePendingTransactions()
        ShadowLooper.idleMainLooper()
        return SheetPlaylistOptionsBinding.bind(sheet.requireView())
    }

    @Test
    fun offlineSongsVirtualPlaylist_hidesDestructiveAndOnlineOnlyActions() {
        val binding = showSheetAndGetBinding(
            playlistId = PlaylistsHelper.OFFLINE_PLAYLIST_ID,
            playlistName = "Offline Songs",
            playlistType = PlaylistType.LOCAL
        )

        assertTrue(binding.actionAddToQueue.isVisible)
        assertTrue(binding.actionPlayBackground.isVisible)

        assertFalse(binding.actionCleanDuplicates.isVisible)
        assertFalse(binding.actionRename.isVisible)
        assertFalse(binding.actionExport.isVisible)
        assertFalse(binding.actionDelete.isVisible)
        assertFalse(binding.actionShare.isVisible)
        assertFalse(binding.actionClone.isVisible)
        assertFalse(binding.actionBookmark.isVisible)
    }

    @Test
    fun localPlaylist_showsLocalManagementActionsAndHidesPublicActions() {
        val binding = showSheetAndGetBinding(
            playlistId = "42",
            playlistName = "Favorites",
            playlistType = PlaylistType.LOCAL
        )

        assertTrue(binding.actionCleanDuplicates.isVisible)
        assertTrue(binding.actionRename.isVisible)
        assertTrue(binding.actionExport.isVisible)
        assertTrue(binding.actionDelete.isVisible)

        assertFalse(binding.actionShare.isVisible)
        assertFalse(binding.actionClone.isVisible)
        assertFalse(binding.actionBookmark.isVisible)
    }

    @Test
    fun publicPlaylist_showsOnlineActionsAndHidesLocalDestructiveActions() {
        val binding = showSheetAndGetBinding(
            playlistId = "PL123456",
            playlistName = "Top Charts",
            playlistType = PlaylistType.PUBLIC
        )

        assertTrue(binding.actionShare.isVisible)
        assertTrue(binding.actionClone.isVisible)
        assertTrue(binding.actionBookmark.isVisible)

        assertFalse(binding.actionCleanDuplicates.isVisible)
        assertFalse(binding.actionRename.isVisible)
        assertFalse(binding.actionExport.isVisible)
        assertFalse(binding.actionDelete.isVisible)
    }
}
