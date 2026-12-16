package com.yingqiao.bridge.ui.search

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.TextField
import com.pico.spatial.ui.design.TextFieldDefaults
import com.yingqiao.bridge.ui.common.EmptyState
import com.yingqiao.bridge.ui.common.ErrorState
import com.yingqiao.bridge.ui.common.Glyph
import com.yingqiao.bridge.ui.common.GlyphAction
import com.yingqiao.bridge.ui.common.Glyphs
import com.yingqiao.bridge.ui.common.LoadingState
import com.yingqiao.bridge.ui.common.MediaPosterCard
import com.yingqiao.bridge.ui.common.PageHorizontalPadding
import com.yingqiao.bridge.R
import com.yingqiao.bridge.ui.theme.BrowseColors

private val SearchFieldShape = RoundedCornerShape(28.dp)

/** Shared by server search and the explicitly local, playable-only search. */
@Composable
internal fun LibrarySearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onCancel: () -> Unit,
    offline: Boolean = false,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        val focused = remember { mutableStateOf(false) }
        TextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.weight(1f).onFocusChanged { focused.value = it.hasFocus }
                .border(1.dp, if (focused.value) BrowseColors.brandBlue else BrowseColors.border, SearchFieldShape),
            placeholder = {
                Text(if (offline) "搜索本机可播放的影片或剧集" else "搜索所有媒体库",
                    color = BrowseColors.textSecondary, fontSize = 17.sp)
            },
            leadingContent = { Glyph(Glyphs.Search, null, size = 22.dp, color = BrowseColors.textSecondary) },
            trailingContent = {
                if (query.isNotEmpty()) GlyphAction(Glyphs.Close, "清空搜索", { onQueryChange("") },
                    size = 20, tint = BrowseColors.textSecondary)
            },
            clearable = false,
            textStyle = TextStyle(fontSize = 18.sp, color = BrowseColors.textPrimary),
            singleLine = true,
            cornerRadius = 28.dp,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
            colors = TextFieldDefaults.textFieldColors(
                textColor = BrowseColors.textPrimary,
                backgroundColor = BrowseColors.surfaceControl,
                focusedColor = BrowseColors.surfaceSubtle,
                placeholderColor = BrowseColors.textSecondary,
            ),
        )
        Spacer(Modifier.width(14.dp))
        Button(onClick = onCancel, size = ButtonDefaults.Regular,
            colors = ButtonDefaults.buttonColors(
                containerColor = BrowseColors.surfaceControl, contentColor = BrowseColors.textPrimary,
            )) {
            Text("取消", fontSize = 17.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
internal fun SearchScreen(
    state: SearchUiState,
    onSubmit: () -> Unit,
    onOpenDetail: (String) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        when {
            state.loading -> LoadingState(stringResource(R.string.search_loading))
            state.error.isNotBlank() -> ErrorState(state.error, onRetry = onSubmit)
            state.searched && state.results.isEmpty() -> EmptyState(
                stringResource(R.string.search_empty),
                stringResource(R.string.state_search_hint),
            )
            state.results.isNotEmpty() -> {
                Text(
                    text = stringResource(R.string.search_results_count, state.results.size),
                    color = BrowseColors.textSecondary,
                    fontSize = 15.sp,
                    modifier = Modifier.padding(
                        start = PageHorizontalPadding,
                        end = PageHorizontalPadding,
                        top = 2.dp,
                        bottom = 12.dp,
                    ),
                )
                LazyVerticalGrid(
                    columns = com.yingqiao.bridge.ui.library.PosterColumns,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(
                        start = PageHorizontalPadding,
                        end = PageHorizontalPadding,
                        bottom = 32.dp,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalArrangement = Arrangement.spacedBy(28.dp),
                ) {
                    items(state.results, key = { it.guid }) { item ->
                        MediaPosterCard(
                            item = item,
                            onClick = { onOpenDetail(item.guid) },
                            modifier = Modifier.fillMaxWidth(),
                            posterHeight = null,
                        )
                    }
                }
            }
            else -> EmptyState(
                stringResource(R.string.search_idle_title),
                stringResource(R.string.search_idle_hint),
            )
        }
    }
}
