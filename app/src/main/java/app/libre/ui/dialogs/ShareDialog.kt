package app.libre.ui.dialogs

import android.app.Dialog
import android.content.Intent
import android.os.Bundle
import androidx.core.view.isVisible
import androidx.core.widget.addTextChangedListener
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import app.libre.R
import app.libre.constants.IntentData
import app.libre.databinding.DialogShareBinding
import app.libre.enums.ShareObjectType
import app.libre.extensions.parcelable
import app.libre.extensions.serializable
import app.libre.extensions.toID
import app.libre.helpers.ClipboardHelper
import app.libre.helpers.PreferenceHelper
import app.libre.obj.ShareData
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ShareDialog : DialogFragment() {
    private lateinit var id: String
    private lateinit var shareObjectType: ShareObjectType
    private lateinit var shareData: ShareData
    private var shareBinding: DialogShareBinding? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        arguments?.let {
            id = it.getString(IntentData.id)!!
            shareObjectType = it.serializable(IntentData.shareObjectType)!!
            shareData = it.parcelable(IntentData.shareData)!!
        }
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val shareableTitle = shareData.currentChannel
            ?: shareData.currentVideo
            ?: shareData.currentPlaylist.orEmpty()

        val binding = DialogShareBinding.inflate(layoutInflater)
        shareBinding = binding
        
        val isYouTubeVideo = shareObjectType == ShareObjectType.VIDEO && !app.libre.helpers.JioSaavnHelper.isJioSaavn(id, false)
        if (isYouTubeVideo) {
            binding.shareHostGroup.isVisible = true
            val cleanYtId = id.toID()
            val isYtmSource = shareData.source == "ytm" ||
                id.contains("music.youtube.com") ||
                id.contains("/album/") ||
                cleanYtId.startsWith("OLAK") ||
                cleanYtId.startsWith("MPRE")
            if (isYtmSource) {
                binding.radioYtMusic.isChecked = true
            } else {
                binding.radioYoutube.isChecked = true
            }

            binding.shareHostGroup.setOnCheckedChangeListener { _, _ ->
                binding.linkPreview.text = generateLinkText(binding)

        if (app.libre.helpers.JioSaavnHelper.isJioSaavn(id, false)) {
            val effectiveId = if (id.startsWith("/")) {
                app.libre.helpers.LocalAudioMatcher.getVideoId(id) ?: id
            } else {
                id
            }
            lifecycleScope.launch {
                val resolved = app.libre.helpers.JioSaavnHelper.resolveShareUrl(effectiveId, shareObjectType)
                if (shareBinding === binding) {
                    binding.linkPreview.text = resolved
                }
            }
        }
            }
        } else {
            binding.shareHostGroup.isVisible = false
        }

        if (shareObjectType == ShareObjectType.VIDEO) {
            binding.timeStampSwitchLayout.isVisible = true
            binding.timeCodeSwitch.isChecked = PreferenceHelper.getBoolean(
                "share_with_time_code",
                false
            )
            binding.timeCodeSwitch.setOnCheckedChangeListener { _, isChecked ->
                binding.timeStampInputLayout.isVisible = isChecked
                PreferenceHelper.putBoolean("share_with_time_code", isChecked)
                binding.linkPreview.text = generateLinkText(binding)

        if (app.libre.helpers.JioSaavnHelper.isJioSaavn(id, false)) {
            val effectiveId = if (id.startsWith("/")) {
                app.libre.helpers.LocalAudioMatcher.getVideoId(id) ?: id
            } else {
                id
            }
            lifecycleScope.launch {
                val resolved = app.libre.helpers.JioSaavnHelper.resolveShareUrl(effectiveId, shareObjectType)
                if (shareBinding === binding) {
                    binding.linkPreview.text = resolved
                }
            }
        }
            }
            binding.timeStamp.addTextChangedListener {
                binding.linkPreview.text = generateLinkText(binding)

        if (app.libre.helpers.JioSaavnHelper.isJioSaavn(id, false)) {
            val effectiveId = if (id.startsWith("/")) {
                app.libre.helpers.LocalAudioMatcher.getVideoId(id) ?: id
            } else {
                id
            }
            lifecycleScope.launch {
                val resolved = app.libre.helpers.JioSaavnHelper.resolveShareUrl(effectiveId, shareObjectType)
                if (shareBinding === binding) {
                    binding.linkPreview.text = resolved
                }
            }
        }
            }
            val timeStamp = shareData.currentPosition ?: 0L
            binding.timeStamp.setText((timeStamp).toString())
            if (binding.timeCodeSwitch.isChecked) {
                binding.timeStampInputLayout.isVisible = true
            }
        }

        binding.copyLink.setOnClickListener {
            ClipboardHelper.save(requireContext(), text = binding.linkPreview.text.toString())
        }

        binding.linkPreview.text = generateLinkText(binding)

        if (app.libre.helpers.JioSaavnHelper.isJioSaavn(id, false)) {
            val effectiveId = if (id.startsWith("/")) {
                app.libre.helpers.LocalAudioMatcher.getVideoId(id) ?: id
            } else {
                id
            }
            lifecycleScope.launch {
                val resolved = app.libre.helpers.JioSaavnHelper.resolveShareUrl(effectiveId, shareObjectType)
                if (shareBinding === binding) {
                    binding.linkPreview.text = resolved
                }
            }
        }

        return MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.share))
            .setView(binding.root)
            .setPositiveButton(R.string.share) { _, _ ->
                val intent = Intent(Intent.ACTION_SEND)
                    .putExtra(Intent.EXTRA_TEXT, binding.linkPreview.text.toString())
                    .putExtra(Intent.EXTRA_SUBJECT, shareableTitle)
                    .setType("text/plain")
                val shareIntent = Intent.createChooser(intent, getString(R.string.shareTo))
                requireContext().startActivity(shareIntent)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun generateLinkText(
        binding: DialogShareBinding
    ): String {
        val effectiveId = if (id.startsWith("/")) {
            app.libre.helpers.LocalAudioMatcher.getVideoId(id) ?: id
        } else {
            id
        }

        val isJioSaavn = app.libre.helpers.JioSaavnHelper.isJioSaavn(effectiveId, false)
        if (isJioSaavn) {
            return app.libre.helpers.JioSaavnHelper.buildShareUrl(effectiveId, shareObjectType)
        }

        val cleanYtId = effectiveId.toID()
        if (cleanYtId.startsWith("/")) {
            return ""
        }
        val isMusicPlaylist = cleanYtId.startsWith("OLAK") || cleanYtId.startsWith("MPRE")
        val isMusicTrack = binding.radioYtMusic.isChecked
        val host = if (isMusicPlaylist || isMusicTrack) YOUTUBE_MUSIC_URL else YOUTUBE_FRONTEND_URL
        val url = when (shareObjectType) {
            ShareObjectType.VIDEO -> {
                val queryParams = mutableListOf<String>()
                if (binding.timeCodeSwitch.isChecked) {
                    queryParams += "t=${binding.timeStamp.text}"
                }
                val baseUrl = if (isMusicTrack) "$YOUTUBE_MUSIC_URL/watch?v=$cleanYtId" else "$YOUTUBE_SHORT_URL/$cleanYtId"

                if (queryParams.isEmpty()) baseUrl
                else baseUrl + (if (baseUrl.contains("?")) "&" else "?") + queryParams.joinToString("&")
            }

            ShareObjectType.PLAYLIST -> "$host/playlist?list=$cleanYtId"
            else -> "$host/channel/$cleanYtId"
        }

        return url
    }

    override fun onDestroyView() {
        super.onDestroyView()
        shareBinding = null
    }

    companion object {
        const val YOUTUBE_FRONTEND_URL = "https://www.youtube.com"
        const val YOUTUBE_MUSIC_URL = "https://music.youtube.com"
        const val YOUTUBE_SHORT_URL = "https://youtu.be"
    }
}
