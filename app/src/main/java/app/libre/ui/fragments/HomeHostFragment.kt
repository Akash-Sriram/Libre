@file:Suppress("DEPRECATION")

package app.libre.ui.fragments

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentPagerAdapter
import androidx.fragment.app.activityViewModels
import androidx.viewpager.widget.ViewPager
import app.libre.R
import app.libre.databinding.FragmentHomeHostBinding
import app.libre.extensions.dpToPx
import app.libre.ui.activities.MainActivity
import app.libre.ui.activities.SettingsActivity
import app.libre.ui.models.CommonPlayerViewModel
import app.libre.ui.models.PlaylistViewModel

/**
 * Edge-to-edge swipeable shell hosting Tab 0 ([OfflineFragment]) and Tab 1 ([LibraryFragment])
 * without legacy ActionBar or BottomNavigationView chrome.
 */
class HomeHostFragment : Fragment(R.layout.fragment_home_host) {

    private var _binding: FragmentHomeHostBinding? = null
    private val binding get() = _binding!!

    private val commonPlayerViewModel: CommonPlayerViewModel by activityViewModels()
    private val playlistViewModel: PlaylistViewModel by activityViewModels()

    var activeTabIndex: Int = 0
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        activeTabIndex = savedInstanceState?.getInt(KEY_ACTIVE_TAB, 0) ?: 0
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_ACTIVE_TAB, activeTabIndex)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        _binding = FragmentHomeHostBinding.bind(view)
        super.onViewCreated(view, savedInstanceState)

        commonPlayerViewModel.systemBarInsets.observe(viewLifecycleOwner) { insets ->
            if (insets != null) {
                binding.homeHeader.updatePadding(top = insets.top + 8f.dpToPx())
            }
        }
        commonPlayerViewModel.systemBarInsets.value?.let { insets ->
            binding.homeHeader.updatePadding(top = insets.top + 8f.dpToPx())
        }

        binding.homePager.isFocusable = false
        binding.homePager.isFocusableInTouchMode = false
        binding.homePager.adapter = object : FragmentPagerAdapter(
            childFragmentManager,
            BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT
        ) {
            override fun getCount(): Int = 2
            override fun getItem(position: Int): Fragment =
                if (position == 0) OfflineFragment() else LibraryFragment()
        }
        binding.homePager.offscreenPageLimit = 1
        binding.homePager.setCurrentItem(activeTabIndex, false)
        updateTabAlphas(activeTabIndex.toFloat())

        binding.homePager.addOnPageChangeListener(object : ViewPager.SimpleOnPageChangeListener() {
            override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
                updateTabAlphas(position + positionOffset)
            }

            override fun onPageSelected(position: Int) {
                activeTabIndex = position
                updateTabAlphas(position.toFloat())
                updateLocalFilterHint()
                if (_binding?.localFilterRow?.isVisible == true) {
                    closeLocalFilter()
                }
            }
        })

        binding.tabOffline.setOnClickListener { selectTab(0, animate = true) }
        binding.tabCollect.setOnClickListener { selectTab(1, animate = true) }

        binding.btnHomeSettings.setOnClickListener {
            startActivity(Intent(requireContext(), SettingsActivity::class.java))
        }

        binding.btnHomeRecognize.setOnClickListener {
            (activity as? MainActivity)?.triggerTrackRecognition()
        }

        binding.btnHomeSearch.setOnClickListener {
            if (binding.localFilterRow.isVisible) {
                closeLocalFilter()
            } else {
                openLocalFilter()
            }
        }

        binding.btnClearLocalFilter.setOnClickListener {
            val currentText = binding.localFilterInput.text?.toString().orEmpty()
            if (currentText.isNotEmpty()) {
                binding.localFilterInput.setText("")
                playlistViewModel.setQuery(null)
                focusLocalFilterInput()
            } else {
                closeLocalFilter()
            }
        }

        binding.localFilterInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                hideLocalFilterKeyboard()
                true
            } else {
                false
            }
        }

        binding.localFilterInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                playlistViewModel.setQuery(s?.toString())
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (_binding != null && binding.localFilterRow.isVisible) {
                        closeLocalFilter()
                    } else if (activeTabIndex == 1) {
                        selectTab(0, animate = true)
                    } else {
                        isEnabled = false
                        requireActivity().onBackPressedDispatcher.onBackPressed()
                        isEnabled = true
                    }
                }
            }
        )
    }

    fun selectTab(index: Int, animate: Boolean = true) {
        val target = index.coerceIn(0, 1)
        activeTabIndex = target
        val b = _binding ?: return
        b.homePager.setCurrentItem(target, animate)
        updateTabAlphas(target.toFloat())
        updateLocalFilterHint()
        if (b.localFilterRow.isVisible) {
            closeLocalFilter()
        }
    }

    private fun openLocalFilter() {
        val b = _binding ?: return
        updateLocalFilterHint()
        b.localFilterRow.isVisible = true
        focusLocalFilterInput()
    }

    private fun updateLocalFilterHint() {
        val b = _binding ?: return
        b.localFilterInput.setHint(
            if (activeTabIndex == 0) R.string.offline_filter_hint else R.string.collect_filter_hint
        )
    }

    private fun focusLocalFilterInput() {
        val input = _binding?.localFilterInput ?: return
        input.post {
            val active = _binding?.localFilterInput ?: return@post
            if (!active.hasFocus()) {
                active.requestFocus()
            }
            val imm = context?.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(active, 0)
        }
    }

    private fun hideLocalFilterKeyboard() {
        val input = _binding?.localFilterInput ?: return
        val imm = context?.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(input.windowToken, 0)
    }

    private fun updateTabAlphas(progress: Float) {
        val b = _binding ?: return
        val clamped = progress.coerceIn(0f, 1f)
        b.tabOffline.alpha = 1f - clamped * 0.64f
        b.tabCollect.alpha = 0.36f + clamped * 0.64f
    }

    private fun closeLocalFilter() {
        val b = _binding ?: return
        b.localFilterInput.setText("")
        playlistViewModel.setQuery(null)
        b.localFilterRow.isGone = true
        b.localFilterInput.clearFocus()
        hideLocalFilterKeyboard()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val KEY_ACTIVE_TAB = "active_tab"
    }
}
