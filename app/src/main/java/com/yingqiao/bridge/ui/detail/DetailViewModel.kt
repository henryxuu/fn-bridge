package com.yingqiao.bridge.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.yingqiao.bridge.data.repository.MediaRepository
import com.yingqiao.bridge.data.repository.MediaSourceCatalog
import com.yingqiao.bridge.domain.model.MediaType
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

class DetailViewModel(
    private val repository: MediaRepository,
    private val guid: String,
) : ViewModel() {
    private val _state = MutableStateFlow(DetailUiState())
    val state: StateFlow<DetailUiState> = _state.asStateFlow()
    private var loadJob: Job? = null
    private var seasonJob: Job? = null
    private var sourceJob: Job? = null

    init {
        load()
    }

    fun dispatch(event: DetailEvent) {
        when (event) {
            DetailEvent.Refresh -> load()
            is DetailEvent.SelectSeason -> selectSeason(event.index)
            is DetailEvent.SelectSource -> selectSource(event.index)
            DetailEvent.ToggleFavorite -> toggleFavorite()
            DetailEvent.ToggleWatched -> toggleWatched()
            is DetailEvent.Play -> Unit
        }
    }

    private fun load() {
        loadJob?.cancel()
        seasonJob?.cancel()
        sourceJob?.cancel()
        _state.value = _state.value.copy(
            loading = true, episodesLoading = false, sourcesLoading = false,
            episodes = emptyList(), seasons = emptyList(), selectedSeasonIndex = 0, seasonCredits = emptyList(),
            error = "",
            sources = emptyList(),
            selectedSourceIndex = 0,
            sourcesTargetGuid = "",
        )
        loadJob = viewModelScope.launch {
            try {
                val item = withContext(Dispatchers.IO) { repository.detail(guid) }
                if (item == null) {
                    _state.value = _state.value.copy(loading = false, error = AppGraph.appContext.getString(R.string.vm_detail_not_found))
                    return@launch
                }
                _state.value = _state.value.copy(
                    loading = false,
                    item = item,
                    isFavorite = item.isFavorite,
                    isWatched = item.watched,
                    error = "",
                )
                when (item.type) {
                    MediaType.TV -> loadSeasons(item.guid)
                    MediaType.SEASON -> loadEpisodes(item.guid)
                    else -> loadSources(item.guid)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Throwable) {
                _state.value = _state.value.copy(
                    loading = false,
                    error = error.message ?: AppGraph.appContext.getString(R.string.vm_detail_load_failed),
                )
            }
        }
    }

    private suspend fun loadSeasons(tvGuid: String) {
        try {
            val seasons = withContext(Dispatchers.IO) { repository.seasons(tvGuid) }
            _state.value = _state.value.copy(seasons = seasons)
            if (seasons.isNotEmpty()) {
                val preferred = seasons.indexOfFirst { it.seasonNumber == _state.value.item?.seasonNumber }
                    .let { if (it >= 0) it else 0 }
                selectSeason(preferred)
            } else {
                // Some libraries expose episodes directly without a season row.
                loadEpisodes(tvGuid)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            _state.value = _state.value.copy(error = error.message ?: AppGraph.appContext.getString(R.string.vm_detail_season_failed))
        }
    }

    private fun selectSeason(index: Int) {
        val season = _state.value.seasons.getOrNull(index) ?: return
        seasonJob?.cancel()
        sourceJob?.cancel()
        _state.value = _state.value.selectingSeason(index)
        seasonJob = viewModelScope.launch {
            // A season can have cast even if the series has none. Fetch alongside
            // episode rows and cancel both requests together on a season switch.
            launch cast@{
                val people = try {
                    withContext(Dispatchers.IO) { repository.seasonCredits(season.guid) }
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { return@cast }
                _state.value = _state.value.withSeasonCredits(season.guid, people)
            }
            try {
                val episodes = withContext(Dispatchers.IO) { repository.episodes(season.guid) }
                _state.value = _state.value.copy(
                    episodesLoading = false,
                    episodes = episodes,
                    error = "",
                )
                episodes.firstOrNull()?.guid?.let { loadSources(it) }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Throwable) {
                _state.value = _state.value.copy(
                    episodesLoading = false,
                    error = error.message ?: AppGraph.appContext.getString(R.string.vm_detail_episodes_failed),
                )
            }
        }
    }

    private suspend fun loadEpisodes(seasonGuid: String) {
        _state.value = _state.value.copy(episodesLoading = true)
        try {
            val episodes = withContext(Dispatchers.IO) { repository.episodes(seasonGuid) }
            _state.value = _state.value.copy(episodesLoading = false, episodes = episodes)
            episodes.firstOrNull()?.guid?.let { loadSources(it) }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            _state.value = _state.value.copy(episodesLoading = false, error = error.message ?: AppGraph.appContext.getString(R.string.vm_detail_episodes_failed))
        }
    }

    private fun toggleFavorite() {
        val item = _state.value.item ?: return
        val target = !_state.value.isFavorite
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { repository.setFavorite(item.guid, target) }.getOrDefault(false)
            }
            if (ok) {
                _state.value = _state.value.copy(
                    isFavorite = target,
                    actionMessage = if (target) AppGraph.appContext.getString(R.string.vm_detail_favorite_added) else AppGraph.appContext.getString(R.string.vm_detail_favorite_removed),
                )
            }
        }
    }

    private fun toggleWatched() {
        val item = _state.value.item ?: return
        val target = !_state.value.isWatched
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { repository.setWatched(item.guid, target) }.getOrDefault(false)
            }
            if (ok) {
                _state.value = _state.value.copy(
                    isWatched = target,
                    actionMessage = if (target) AppGraph.appContext.getString(R.string.vm_detail_watched_marked) else AppGraph.appContext.getString(R.string.vm_detail_watched_unmarked),
                )
            }
        }
    }

    private fun loadSources(targetGuid: String) {
        if (targetGuid.isBlank()) return
        sourceJob?.cancel()
        _state.value = _state.value.copy(sourcesLoading = true, sourcesTargetGuid = targetGuid,
            sources = emptyList(), selectedSourceIndex = 0)
        sourceJob = viewModelScope.launch {
            val sources = withContext(Dispatchers.IO) {
                runCatching { repository.streamSources(targetGuid) }.getOrDefault(emptyList())
            }
            if (_state.value.sourcesTargetGuid != targetGuid) return@launch
            val defaultIndex = MediaSourceCatalog.pickDefaultSourceIndex(sources)
            _state.value = _state.value.copy(
                sourcesLoading = false,
                sources = sources,
                selectedSourceIndex = defaultIndex,
            )
        }
    }

    private fun selectSource(index: Int) {
        val current = _state.value
        if (index !in current.sources.indices) return
        _state.value = current.copy(selectedSourceIndex = index)
    }

    fun firstPlayableGuid(): String? {
        val state = _state.value
        val item = state.item ?: return null
        return when (item.type) {
            MediaType.TV, MediaType.SEASON -> state.episodes.firstOrNull()?.guid
            else -> item.guid
        }
    }

    fun firstPlayableSourceIndex(targetGuid: String): Int {
        val current = _state.value
        return if (current.sourcesTargetGuid == targetGuid && current.sources.isNotEmpty()) {
            current.selectedSourceIndex.coerceIn(0, current.sources.lastIndex)
        } else {
            -1
        }
    }

    companion object {
        fun factory(guid: String): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return DetailViewModel(AppGraph.mediaRepository, guid) as T
            }
        }
    }
}
