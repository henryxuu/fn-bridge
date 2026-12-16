package com.yingqiao.bridge.ui.home.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.SnapPosition
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Text
import com.yingqiao.bridge.R
import com.yingqiao.bridge.data.repository.PosterRequest
import com.yingqiao.bridge.domain.model.MediaItem
import com.yingqiao.bridge.platform.AppGraph
import com.yingqiao.bridge.ui.common.PageHorizontalPadding
import com.yingqiao.bridge.ui.common.PosterImage
import com.yingqiao.bridge.ui.common.STILL_WIDTH
import com.yingqiao.bridge.ui.common.artworkHover
import com.yingqiao.bridge.ui.home.landscape
import com.yingqiao.bridge.ui.theme.BrowseColors
import kotlinx.coroutines.flow.collectLatest

internal val ShelfGap = 24.dp
private val StillShape = RoundedCornerShape(18.dp)

@Composable
internal fun HomeShelf(
    films: List<MediaItem>,
    cardWidth: Dp,
    onOpenDetail: (String) -> Unit,
) {
    val state = rememberLazyListState()
    val loader = AppGraph.posters
    if (loader != null) {
        LaunchedEffect(loader, state, films) {
            snapshotFlow { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index }.collectLatest { last ->
                if (last == null) return@collectLatest
                val ahead = (last + 1 until minOf(films.size, last + 3)).map {
                    PosterRequest(loader.backdrops.resolve(films[it]), STILL_WIDTH)
                }
                loader.prefetch(ahead)
            }
        }
    }
    // A page scroll moves exactly one viewport. Include both half-gaps in each slot so
    // four slots still align after a controller or accessibility "scroll right" action.
    val inset = ShelfGap / 2
    Column(Modifier.fillMaxWidth().padding(horizontal = PageHorizontalPadding - inset)) {
        Text(
            text = stringResource(R.string.home_recently_added),
            modifier = Modifier.padding(start = inset, top = 26.dp, bottom = 20.dp),
            fontWeight = FontWeight.SemiBold, fontSize = 28.sp, lineHeight = 36.sp,
            color = BrowseColors.textPrimary,
        )
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            state = state,
            flingBehavior = rememberSnapFlingBehavior(state, SnapPosition.Start),
        ) {
            items(films, key = { it.guid }) { film ->
                val path by produceState(loader?.backdrops?.known(film).orEmpty(), loader, film) {
                    value = loader?.backdrops?.resolve(film) ?: film.landscape
                }
                Column(
                    Modifier.width(cardWidth + ShelfGap).padding(horizontal = inset).artworkHover()
                        .clickable(role = Role.Button) { onOpenDetail(film.guid) },
                ) {
                    PosterImage(
                        path = path,
                        title = film.title,
                        modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(StillShape),
                        targetWidthPx = STILL_WIDTH,
                        landscapeFallback = film.poster,
                        showTitleFallback = false,
                    )
                    Text(
                        text = film.title,
                        modifier = Modifier.padding(top = 14.dp, start = 5.dp, end = 5.dp),
                        fontWeight = FontWeight.Medium, fontSize = 22.sp, lineHeight = 30.sp,
                        color = BrowseColors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
