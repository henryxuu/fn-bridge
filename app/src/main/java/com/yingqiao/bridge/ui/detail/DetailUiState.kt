package com.yingqiao.bridge.ui.detail

import com.yingqiao.bridge.domain.model.Credit
import com.yingqiao.bridge.domain.model.Episode
import com.yingqiao.bridge.domain.model.MediaItem
import com.yingqiao.bridge.domain.model.MediaSourceOption
import com.yingqiao.bridge.domain.model.Season

data class DetailUiState(
    val loading: Boolean = true,
    val episodesLoading: Boolean = false,
    val sourcesLoading: Boolean = false,
    val item: MediaItem? = null,
    val seasons: List<Season> = emptyList(),
    val episodes: List<Episode> = emptyList(),
    val selectedSeasonIndex: Int = 0,
    val seasonCredits: List<Credit> = emptyList(),
    val sources: List<MediaSourceOption> = emptyList(),
    val selectedSourceIndex: Int = 0,
    val sourcesTargetGuid: String = "",
    val isFavorite: Boolean = false,
    val isWatched: Boolean = false,
    val error: String = "",
    val actionMessage: String = "",
) {
    val visibleCredits: List<Credit>
        get() = seasonCredits.ifEmpty { item?.credits.orEmpty() }

    internal fun withResumePosition(seconds: Int?): DetailUiState {
        val current = item ?: return this
        if (seconds == null || isWatched || current.watchedTs == seconds) return this
        return copy(item = current.copy(watchedTs = seconds))
    }

    // A cached position is a display hint. Resume from this session or a fresh
    // server plan unless the viewer is replaying an already watched movie.
    internal fun onlineStartSeconds(targetGuid: String): Int? =
        if (item?.guid == targetGuid && isWatched) 0 else null

    internal fun selectingSeason(index: Int): DetailUiState = copy(
        selectedSeasonIndex = index, episodesLoading = true, episodes = emptyList(), seasonCredits = emptyList(),
        sourcesLoading = false, sources = emptyList(), sourcesTargetGuid = "", selectedSourceIndex = 0, error = "",
    )

    internal fun withSeasonCredits(seasonGuid: String, people: List<Credit>): DetailUiState =
        if (seasonGuid.isNotBlank() && seasons.getOrNull(selectedSeasonIndex)?.guid == seasonGuid)
            copy(seasonCredits = people)
        else this

    val selectedSource: MediaSourceOption?
        get() = sources.getOrNull(selectedSourceIndex) ?: sources.firstOrNull()
}

sealed interface DetailEvent {
    data object Refresh : DetailEvent
    data class SelectSeason(val index: Int) : DetailEvent
    data class SelectSource(val index: Int) : DetailEvent
    data object ToggleFavorite : DetailEvent
    data object ToggleWatched : DetailEvent
    data class Play(val itemGuid: String, val sourceIndex: Int = -1) : DetailEvent
}
