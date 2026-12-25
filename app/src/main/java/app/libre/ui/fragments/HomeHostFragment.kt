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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.viewpager.widget.ViewPager
import kotlinx.coroutines.launch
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
        activeTabIndex = 0
    }

    private var bottomBarLayoutListener: View.OnLayoutChangeListener? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        _binding = FragmentHomeHostBinding.bind(view)
        super.onViewCreated(view, savedInstanceState)

        val applySystemInsets = { insets: androidx.core.graphics.Insets? ->
            val b = _binding
            if (b != null && insets != null) {
                b.homeHeader.updatePadding(top = insets.top + 4f.dpToPx())
                b.homeBottomBar.updatePadding(bottom = insets.bottom)
            }
        }
        commonPlayerViewModel.systemBarInsets.observe(viewLifecycleOwner) { applySystemInsets(it) }
        applySystemInsets(commonPlayerViewModel.systemBarInsets.value)

        val listener = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val h = v.height
            if (h > 0 && commonPlayerViewModel.bottomNavOffsetPx.value != h) {
                v.post {
                    if (_binding != null && commonPlayerViewModel.bottomNavOffsetPx.value != h) {
                        commonPlayerViewModel.bottomNavOffsetPx.value = h
                    }
                }
            }
        }
        bottomBarLayoutListener = listener
        binding.homeBottomBar.addOnLayoutChangeListener(listener)
        if (binding.homeBottomBar.height > 0) {
            commonPlayerViewModel.bottomNavOffsetPx.value = binding.homeBottomBar.height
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

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.libre.helpers.OfflineNavigationBridge.pendingTarget.collect { target ->
                    if (target != null && activeTabIndex != 0) {
                        selectTab(0, animate = false)
                    }
                }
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

    fun toggleOfflineFilter() {
        val b = _binding ?: return
        if (b.localFilterRow.isVisible) {
            closeLocalFilter()
        } else {
            openLocalFilter()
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
        applyTabPill(b.tabOffline, 1f - clamped)
        applyTabPill(b.tabCollect, clamped)
    }

    private fun applyTabPill(tab: com.google.android.material.button.MaterialButton, activeFraction: Float) {
        val activeBg = com.google.android.material.color.MaterialColors.getColor(
            tab,
            com.google.android.material.R.attr.colorSecondaryContainer
        )
        val activeFg = com.google.android.material.color.MaterialColors.getColor(
            tab,
            com.google.android.material.R.attr.colorOnSecondaryContainer
        )
        val inactiveFg = com.google.android.material.color.MaterialColors.getColor(
            tab,
            com.google.android.material.R.attr.colorOnSurfaceVariant
        )
        val bgAlpha = (activeFraction * android.graphics.Color.alpha(activeBg)).toInt().coerceIn(0, 255)
        val pillColor = android.graphics.Color.argb(
            bgAlpha,
            android.graphics.Color.red(activeBg),
            android.graphics.Color.green(activeBg),
            android.graphics.Color.blue(activeBg)
        )
        val fgColor = com.google.android.material.color.MaterialColors.layer(inactiveFg, activeFg, activeFraction)
        tab.backgroundTintList = android.content.res.ColorStateList.valueOf(pillColor)
        tab.setTextColor(fgColor)
        tab.iconTint = android.content.res.ColorStateList.valueOf(fgColor)
        tab.alpha = 1f
    }

    private fun closeLocalFilter() {
        val b = _binding ?: return
        b.localFilterInput.setText("")
        playlistViewModel.setQuery(null)
        b.localFilterRow.isGone = true
        b.localFilterInput.clearFocus()
        hideLocalFilterKeyboard()
    }

    override fun onResume() {
        super.onResume()
        val height = _binding?.homeBottomBar?.height ?: 0
        if (height > 0 && commonPlayerViewModel.bottomNavOffsetPx.value != height) {
            commonPlayerViewModel.bottomNavOffsetPx.value = height
        }
    }

    override fun onDestroyView() {
        bottomBarLayoutListener?.let { _binding?.homeBottomBar?.removeOnLayoutChangeListener(it) }
        bottomBarLayoutListener = null
        commonPlayerViewModel.bottomNavOffsetPx.value = 0
        super.onDestroyView()
        _binding = null
    }
}
