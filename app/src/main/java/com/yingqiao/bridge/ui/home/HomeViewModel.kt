package com.yingqiao.bridge.ui.home

import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.yingqiao.bridge.data.repository.MediaRepository
import com.yingqiao.bridge.data.repository.PosterRequest
import com.yingqiao.bridge.R
import com.yingqiao.bridge.domain.usecase.loadAdditions
import com.yingqiao.bridge.platform.AppGraph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class HomeViewModel(
    private val repository: MediaRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state.asStateFlow()
    private var loadJob: Job? = null

    init {
        val account = AppGraph.currentAccount()
        Log.d(TAG, "init signedIn=${account != null} api=${AppGraph.authRepository.currentApi() != null}")
        _state.value = HomeUiState(
            account = HomeAccount(
                accountName = account?.displayName.orEmpty().ifBlank { account?.account.orEmpty() },
                serverName = account?.serverName.orEmpty(),
                serverHost = account?.domain.orEmpty(),
            ),
        )
        if (AppGraph.canConnect()) load()
        else _state.value = _state.value.copy(
            error = "当前离线，可在离线缓存中观看已缓存的影片",
            historyError = AppGraph.appContext.getString(R.string.home_history_error),
        )
    }

    fun dispatch(event: HomeEvent) {
        when (event) {
            HomeEvent.Refresh -> load(refresh = true)
            HomeEvent.Logout -> {
                loadJob?.cancel()
                viewModelScope.launch(Dispatchers.IO) { AppGraph.authRepository.logout() }
            }
            else -> Unit
        }
    }

    fun load(refresh: Boolean = false) {
        if (_state.value.loading && !refresh) return
        loadJob?.cancel()
        Log.d(TAG, "load start refresh=$refresh api=${AppGraph.authRepository.currentApi() != null}")
        _state.update { it.copy(loading = true, refreshing = refresh, error = "", historyError = "", additionsError = "") }
        val posters = AppGraph.posters
        loadJob = viewModelScope.launch {
            val started = SystemClock.elapsedRealtime()
            fun warm(requests: List<PosterRequest>) {
                if (posters == null || requests.isEmpty()) return
                launch(Dispatchers.Default) {
                    val before = SystemClock.elapsedRealtime()
                    posters.prefetch(requests, firstScreen = true)
                    if (AppGraph.debugBuild) {
                        val now = SystemClock.elapsedRealtime()
                        val ready = requests.count { posters.cached(it) != null }
                        Log.i(TAG, "preload ready=$ready/${requests.size} images=${now - before}ms fromLoad=${now - started}ms")
                    }
                }
            }

            var timedOut = false
            suspend fun <T> fetch(name: String, block: suspend () -> List<T>): List<T>? {
                return try {
                    withTimeoutOrNull(25_000) { withContext(Dispatchers.IO) { block() } }
                        .also { if (it == null) timedOut = true }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    Log.w(TAG, "$name failed", error)
                    null
                }
            }

            // History and libraries can each start painting while the other request is pending.
            val history = launch loadHistory@{
                val items = fetch("continueWatching") {
                    // Start decoding as soon as the response arrives, even if the UI is busy.
                    repository.continueWatching().also { warm(it.firstImages()) }
                }
                _state.update { current ->
                    current.copy(
                        continueWatching = items ?: current.continueWatching,
                        historyError = if (items == null) AppGraph.appContext.getString(R.string.home_history_error) else "",
                    )
                }
                if (refresh && items != null && posters === AppGraph.posters) {
                    val owner = AppGraph.currentAccount() ?: return@loadHistory
                    val recentIds = items.map { it.guid }.toSet()
                    viewModelScope.launch(Dispatchers.IO) {
                        val ids = AppGraph.downloadManager.entries.value.filter { it.mediaGuid in recentIds }
                        AppGraph.cachedProgress.refresh(owner, ids.map { it.id }.toSet())
                    }
                }
            }
            val libraries = fetch("libraries", repository::libraries)
            if (libraries != null) _state.update { it.copy(libraries = libraries) }
            val additions = libraries?.let {
                withContext(Dispatchers.IO) { loadAdditions(it, repository::additions) }
            }
            _state.update { current ->
                current.copy(
                    additions = additions ?: current.additions,
                    additionsError = if (additions == null) AppGraph.appContext.getString(R.string.home_additions_error) else "",
                )
            }
            history.join()
            val state = _state.value
            if (AppGraph.debugBuild) Log.i(TAG, "load fetched continue=${state.continueWatching.size} " +
                "libraries=${state.libraries.size} additions=${state.additions.size}")
            _state.update { current ->
                current.copy(
                    loading = false,
                    refreshing = false,
                    error = when {
                        current.libraries.isNotEmpty() -> ""
                        timedOut -> AppGraph.appContext.getString(R.string.vm_home_timeout)
                        else -> AppGraph.appContext.getString(R.string.vm_home_no_library)
                    },
                )
            }
        }
    }

    companion object {
        private const val TAG = "HomeViewModel"
        val Factory: ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return HomeViewModel(AppGraph.mediaRepository) as T
            }
        }
    }
}
