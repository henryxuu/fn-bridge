package com.yingqiao.bridge.ui.library

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.Text
import com.yingqiao.bridge.domain.model.MediaItem
import com.yingqiao.bridge.domain.model.MediaType
import com.yingqiao.bridge.ui.common.EmptyState
import com.yingqiao.bridge.ui.common.ErrorState
import com.yingqiao.bridge.ui.common.LoadingState
import com.yingqiao.bridge.ui.common.MediaPosterCard
import com.yingqiao.bridge.ui.common.PageHorizontalPadding
import com.yingqiao.bridge.ui.common.ScreenTitle
import com.yingqiao.bridge.ui.library.components.SortMenu
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.saveable.rememberSaveable
import com.yingqiao.bridge.R
import com.yingqiao.bridge.ui.theme.BrowseColors

/** Pill radius (50% of the control height) for the glass pagination buttons. */
private val PillShape = RoundedCornerShape(50)

/** One grid rhythm for the catalogue, search, saved media and offline metadata. */
internal val PosterColumns = GridCells.Fixed(5)

@Composable
fun LibraryRoute(
    guid: String,
    title: String,
    ancestorGuid: String = "",
    isFolder: Boolean = false,
    onBack: () -> Unit,
    onOpenDetail: (String) -> Unit,
    onOpenLibrary: (String, String, String) -> Unit,
) {
    val viewModel: LibraryViewModel = viewModel(
        key = "library-${com.yingqiao.bridge.platform.AppGraph.posters?.namespace}-$guid",
        factory = LibraryViewModel.factory(guid, title, ancestorGuid, isFolder),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    LibraryScreen(
        state = state,
        onBack = onBack,
        onRefresh = { viewModel.dispatch(LibraryEvent.Refresh) },
        onPrevious = { viewModel.dispatch(LibraryEvent.PreviousPage) },
        onNext = { viewModel.dispatch(LibraryEvent.NextPage) },
        onSort = { viewModel.dispatch(LibraryEvent.SortBy(it)) },
        onToggleOrder = { viewModel.dispatch(LibraryEvent.ToggleOrder) },
        onOpenItem = { item ->
            if (item.type == MediaType.DIRECTORY) {
                onOpenLibrary(
                    item.guid,
                    item.title,
                    item.ancestorGuid.ifBlank { ancestorGuid.ifBlank { guid } },
                )
            } else {
                onOpenDetail(item.guid)
            }
        },
    )
}

@Composable
fun LibraryScreen(
    state: LibraryUiState,
    onBack: (() -> Unit)? = null,
    embedded: Boolean = false,
    onRefresh: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onSort: (String) -> Unit,
    onToggleOrder: () -> Unit,
    onOpenItem: (MediaItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val countLine = if (state.total > 0) {
        stringResource(R.string.library_page_summary, state.total, state.page, state.pageCount)
    } else {
        ""
    }
    val libraryTitleFallback = stringResource(R.string.library_title)
    val grid = rememberSaveable(state.guid, state.page, state.sortColumn, state.sortType, saver = LazyGridState.Saver) {
        LazyGridState()
    }
    Column(modifier.fillMaxSize()) {
        if (!embedded) {
            ScreenTitle(
                title = state.title.ifBlank { libraryTitleFallback },
                subtitle = countLine,
                onBack = onBack,
            ) {
                SortMenu(state.sortColumn, state.sortType, onSort, onToggleOrder, onRefresh)
            }
        }
        when {
            state.loading -> LoadingState()
            state.error.isNotBlank() -> ErrorState(state.error, onRetry = onRefresh)
            state.items.isEmpty() -> EmptyState(
                stringResource(R.string.state_no_content),
                stringResource(R.string.state_open_in_browser_hint),
            )
            else -> {
                LazyVerticalGrid(
                    columns = PosterColumns,
                    state = grid,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(
                        start = PageHorizontalPadding,
                        end = PageHorizontalPadding,
                        bottom = 8.dp,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalArrangement = Arrangement.spacedBy(28.dp),
                ) {
                    items(state.items, key = { it.guid }) { item ->
                        MediaPosterCard(
                            item = item,
                            onClick = { onOpenItem(item) },
                            modifier = Modifier.fillMaxWidth(),
                            posterHeight = null,
                        )
                    }
                }
                if (state.pageCount > 1) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(
                                start = PageHorizontalPadding,
                                end = PageHorizontalPadding,
                                top = 12.dp,
                                bottom = 14.dp,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(22.dp, Alignment.CenterHorizontally),
                    ) {
                        PageButton(
                            stringResource(R.string.library_btn_prev_page),
                            state.hasPrevious,
                            onPrevious,
                        )
                        Text(
                            text = countLine,
                            color = BrowseColors.textSecondary,
                            fontSize = 15.sp,
                        )
                        PageButton(
                            stringResource(R.string.library_btn_next_page),
                            state.hasNext,
                            onNext,
                        )
                    }
                }
            }
        }
    }
}

/** Plain glass pill used by the page stepper — no fills, no saturated colour. */
@Composable
private fun PageButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.border(1.dp, BrowseColors.border, PillShape),
        enabled = enabled,
        size = ButtonDefaults.Small,
        shape = PillShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = BrowseColors.surfaceControl,
            contentColor = BrowseColors.textPrimary,
        ),
    ) {
        Text(label, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}
