package app.libre.ui.fragments

import android.content.Context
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
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import app.libre.R
import app.libre.constants.IntentData
import app.libre.databinding.FragmentSearchSuggestionsBinding
import app.libre.db.DatabaseHolder
import app.libre.extensions.dpToPx
import app.libre.ui.activities.MainActivity
import app.libre.ui.adapters.SearchSuggestionsAdapter
import app.libre.ui.extensions.animatePaddingBottom
import app.libre.ui.models.CommonPlayerViewModel
import app.libre.ui.models.SearchViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class SearchSuggestionsFragment : Fragment(R.layout.fragment_search_suggestions) {
    private var _binding: FragmentSearchSuggestionsBinding? = null
    private val binding get() = _binding!!
    private val viewModel: SearchViewModel by activityViewModels()
    private val commonPlayerViewModel: CommonPlayerViewModel by activityViewModels()
    private val mainActivity get() = activity as MainActivity

    private val suggestionsAdapter = SearchSuggestionsAdapter(
        onRootClickListener = { suggestion ->
            mainActivity.submitOnlineSearch(suggestion)
        },
        onArrowClickListener = { suggestion ->
            _binding?.searchInput?.apply {
                setText(suggestion)
                setSelection(suggestion.length)
                requestFocus()
            }
        },
        onSearchHistoryItemDeleted = { historyItem ->
            lifecycleScope.launch(Dispatchers.IO) {
                DatabaseHolder.Database.searchHistoryDao().delete(historyItem)
            }
        }
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        viewModel.setQuery(arguments?.getString(IntentData.query))
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        _binding = FragmentSearchSuggestionsBinding.bind(view)
        super.onViewCreated(view, savedInstanceState)

        commonPlayerViewModel.systemBarInsets.observe(viewLifecycleOwner) { insets ->
            if (insets != null) {
                binding.searchHeader.updatePadding(top = insets.top + 8f.dpToPx())
                val isMini = commonPlayerViewModel.isMiniPlayerVisible.value == true
                binding.suggestionsRecycler.animatePaddingBottom(
                    if (isMini) (84f.dpToPx() + insets.bottom) else (16f.dpToPx() + insets.bottom)
                )
            }
        }
        commonPlayerViewModel.systemBarInsets.value?.let { insets ->
            binding.searchHeader.updatePadding(top = insets.top + 8f.dpToPx())
        }

        val initialQuery = arguments?.getString(IntentData.query).orEmpty()
        if (initialQuery.isNotEmpty()) {
            binding.searchInput.setText(initialQuery)
            binding.searchInput.setSelection(initialQuery.length)
            binding.btnClearSearch.isVisible = true
        }

        binding.btnSearchBack.setOnClickListener {
            hideKeyboard()
            findNavController().popBackStack()
        }

        binding.btnClearSearch.setOnClickListener {
            binding.searchInput.setText("")
            viewModel.setQuery(null)
            focusSearchInput()
        }

        binding.searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val text = s?.toString().orEmpty()
                binding.btnClearSearch.isVisible = text.isNotEmpty()
                viewModel.setQuery(text.ifBlank { null })
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })

        binding.searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                val q = binding.searchInput.text?.toString()?.trim().orEmpty()
                if (q.isNotEmpty()) {
                    hideKeyboard()
                    mainActivity.submitOnlineSearch(q)
                }
                true
            } else {
                false
            }
        }

        binding.suggestionsRecycler.itemAnimator = null
        binding.suggestionsRecycler.adapter = suggestionsAdapter

        var lastScrolledQuery: String? = null
        lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.searchSuggestions.collectLatest { result ->
                        val activeQuery = _binding?.searchInput?.text?.toString()
                        val shouldResetScroll = activeQuery != lastScrolledQuery
                        if (shouldResetScroll) lastScrolledQuery = activeQuery
                        suggestionsAdapter.submitSearchSuggestions(
                            result.historyList,
                            result.suggestionList
                        ) {
                            if (shouldResetScroll) {
                                (_binding?.suggestionsRecycler?.layoutManager as? androidx.recyclerview.widget.LinearLayoutManager)
                                    ?.scrollToPositionWithOffset(0, 0)
                            }
                        }
                    }
                }

                launch {
                    viewModel.shouldShowEmptyHistoryMessage.collectLatest {
                        toggleEmptyHistoryMessageVisibility(it)
                    }
                }
            }
        }

        focusSearchInput()
    }

    override fun onResume() {
        super.onResume()
        focusSearchInput()
    }

    private fun focusSearchInput() {
        val input = _binding?.searchInput ?: return
        input.post {
            val active = _binding?.searchInput ?: return@post
            if (!active.hasFocus()) {
                active.requestFocus()
            }
            val imm = context?.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(active, 0)
        }
    }

    private fun hideKeyboard() {
        val input = _binding?.searchInput ?: return
        input.clearFocus()
        val imm = context?.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(input.windowToken, 0)
    }

    private fun toggleEmptyHistoryMessageVisibility(show: Boolean) {
        _binding?.historyEmpty?.isVisible = show
        _binding?.suggestionsRecycler?.isGone = show
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
