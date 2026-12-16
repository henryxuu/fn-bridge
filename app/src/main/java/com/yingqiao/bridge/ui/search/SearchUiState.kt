package com.yingqiao.bridge.ui.search

import com.yingqiao.bridge.domain.model.MediaItem

data class SearchUiState(
    val query: String = "",
    val loading: Boolean = false,
    val searched: Boolean = false,
    val results: List<MediaItem> = emptyList(),
    val error: String = "",
)

sealed interface SearchEvent {
    data class QueryChanged(val value: String) : SearchEvent
    data object Submit : SearchEvent
    data object Clear : SearchEvent
}
