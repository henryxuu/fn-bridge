package com.yingqiao.bridge.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.yingqiao.bridge.data.repository.MediaRepository
import com.yingqiao.bridge.R
import com.yingqiao.bridge.platform.AppGraph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SearchViewModel(
    private val repository: MediaRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(SearchUiState())
    val state: StateFlow<SearchUiState> = _state.asStateFlow()
    private var searchJob: Job? = null

    fun dispatch(event: SearchEvent) {
        when (event) {
            is SearchEvent.QueryChanged -> {
                if (event.value == _state.value.query) return
                searchJob?.cancel()
                _state.value = SearchUiState(query = event.value)
                if (event.value.isNotBlank()) search(debounce = true)
            }
            SearchEvent.Submit -> search()
            SearchEvent.Clear -> {
                searchJob?.cancel()
                _state.value = SearchUiState()
            }
        }
    }

    private fun search(debounce: Boolean = false) {
        val query = _state.value.query.trim()
        if (query.isBlank()) return
        searchJob?.cancel()
        _state.value = _state.value.copy(loading = true, searched = true, error = "")
        searchJob = viewModelScope.launch {
            if (debounce) kotlinx.coroutines.delay(330)
            try {
                val results = withContext(Dispatchers.IO) { repository.search(query).filter { it.guid.isNotBlank() }.distinctBy { it.guid } }
                _state.value = _state.value.copy(loading = false, results = results, error = "")
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Throwable) {
                _state.value = _state.value.copy(
                    loading = false,
                    results = emptyList(),
                    error = error.message ?: AppGraph.appContext.getString(R.string.vm_search_failed),
                )
            }
        }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return SearchViewModel(AppGraph.mediaRepository) as T
            }
        }
    }
}
