package com.yingqiao.bridge.ui.home

import androidx.annotation.StringRes
import androidx.compose.runtime.produceState
import com.yingqiao.bridge.data.download.DownloadEntry
import com.yingqiao.bridge.data.download.episodeItem
import com.yingqiao.bridge.data.download.OfflineMedia
import com.yingqiao.bridge.data.download.DownloadStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.unit.Dp
import com.yingqiao.bridge.ui.home.components.ShelfGap
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.yingqiao.bridge.R
import com.yingqiao.bridge.domain.model.MediaLibrary
import com.yingqiao.bridge.domain.model.MediaType
import com.yingqiao.bridge.domain.model.PlayListItem
import com.yingqiao.bridge.platform.AppGraph
import com.yingqiao.bridge.ui.common.BACKDROP_WIDTH
import com.yingqiao.bridge.ui.common.EmptyState
import com.yingqiao.bridge.ui.common.ErrorState
import com.yingqiao.bridge.ui.common.Glyph
import com.yingqiao.bridge.ui.common.Glyphs
import com.yingqiao.bridge.ui.common.LoadingState
import com.yingqiao.bridge.ui.common.PrimaryAction
import com.yingqiao.bridge.ui.common.PageHorizontalPadding
import com.yingqiao.bridge.ui.common.PosterImage
import com.yingqiao.bridge.ui.common.formatDuration
import com.yingqiao.bridge.ui.common.progressFraction
import com.yingqiao.bridge.ui.home.components.HomeHeader
import com.yingqiao.bridge.ui.home.components.HomeShelf
import com.yingqiao.bridge.ui.library.LibraryEvent
import com.yingqiao.bridge.ui.library.LibraryScreen
import com.yingqiao.bridge.ui.library.LibraryViewModel
import com.yingqiao.bridge.ui.search.SearchEvent
import com.yingqiao.bridge.ui.search.SearchScreen
import com.yingqiao.bridge.ui.search.SearchViewModel
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import com.yingqiao.bridge.ui.common.LocalSavedMovies
import com.yingqiao.bridge.ui.common.artworkHover
import com.yingqiao.bridge.ui.library.components.LibraryTool
import com.yingqiao.bridge.ui.library.components.SortMenu
import com.yingqiao.bridge.ui.search.LibrarySearchField
import com.yingqiao.bridge.ui.theme.BrowseColors
import com.yingqiao.bridge.ui.theme.AppColors

enum class HomeTab(@StringRes val labelRes: Int) {
    RECOMMENDED(R.string.home_tab_recommended),
    LIBRARY(R.string.library_title),
    DOWNLOADS(R.string.offline_downloads),
}

internal val PillContainerShape = RoundedCornerShape(50)
private val HeroShape = RoundedCornerShape(22.dp)
private val HeroScrim = Brush.horizontalGradient(
    listOf(Color(0xDF0B0F16), Color(0x790B0F16), Color(0x110B0F16)),
)

/** Bottom fade so the hero melts into the canvas instead of ending on a hard edge. */
private val HeroBottomScrim = Brush.verticalGradient(
    0.45f to Color.Transparent,
    1f to Color(0xAA05070A),
)
@Composable
fun HomeRoute(
    selectedTab: HomeTab,
    onTabSelected: (HomeTab) -> Unit,
    selectedLibraryGuid: String,
    onSelectLibrary: (String) -> Unit,
    onOpenDetail: (String) -> Unit,
    onOpenDirectory: (String, String, String) -> Unit,
    onPlayContinue: (String, Int?, Int, String) -> Unit,
    onLogout: () -> Unit,
    onDemo: () -> Unit,
) {
    val viewModel: HomeViewModel = viewModel(
        key = "home-${AppGraph.posters?.namespace}",
        factory = HomeViewModel.Factory,
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) {
        if (state.error.isNotBlank() && AppGraph.canConnect()) viewModel.dispatch(HomeEvent.Refresh)
    }
    val entries by AppGraph.downloadManager.entries.collectAsStateWithLifecycle()
    val candidates = entries.filter { it.status == DownloadStatus.DONE && OfflineMedia.owned(it) }
    val catalog = AppGraph.posters?.catalog
    val remoteFiles = state.continueWatching.associate { it.guid to it.fileGuid }
    val local by produceState(emptyList<Pair<DownloadEntry, PlayListItem>>(), catalog, candidates, remoteFiles) {
        value = withContext(Dispatchers.IO) {
            val available = candidates.filter { OfflineMedia.ready(it, AppGraph.downloadManager) }
            available.map { it.mediaGuid }.distinct().mapNotNull { guid ->
                val file = remoteFiles[guid].orEmpty()
                val copy = (if (file.isNotBlank()) available.singleOrNull { it.mediaGuid == guid && it.sourceId == file }
                    else OfflineMedia.preferred(available, guid)) ?: return@mapNotNull null
                val saved = catalog?.get(guid) ?: copy.episodeItem()
                val duration = org.json.JSONObject(copy.metadata).optInt("duration")
                copy to PlayListItem(guid, saved?.title?.ifBlank { copy.title } ?: copy.title,
                    type = saved?.type ?: MediaType.UNKNOWN, tvTitle = saved?.tvTitle.orEmpty(),
                    parentGuid = saved?.parentGuid.orEmpty(), seasonNumber = saved?.seasonNumber ?: 0,
                    episodeNumber = saved?.episodeNumber ?: 0, poster = saved?.poster.orEmpty(),
                    stillPath = saved?.stillPath.orEmpty(), tsSec = copy.positionSec, fileGuid = copy.sourceId,
                    durationSec = duration.takeIf { it > 0 } ?: saved?.durationSec ?: 0,
                    overview = saved?.overview.orEmpty())
            }.sortedByDescending { it.first.positionUpdated }
        }
    }
    val recent = local.filter { (e, item) -> e in candidates && item.hasResumePosition() }.map { it.second }
    val finished = local.filter { (e, _) -> e in candidates && e.positionUpdated > 0 && e.positionSec == 0 }
        .map { it.first.mediaGuid }.toSet()
    HomeScreen(
        saved = local.filter { it.first in candidates }.map { it.first.mediaGuid }.toSet(),
        state = state.withLocalHistory(recent, finished),
        selectedTab = selectedTab,
        onTabSelected = onTabSelected,
        selectedLibraryGuid = selectedLibraryGuid,
        onSelectLibrary = onSelectLibrary,
        onRefresh = { viewModel.dispatch(HomeEvent.Refresh) },
        onLogout = { viewModel.dispatch(HomeEvent.Logout); onLogout() },
        onDemo = onDemo,
        onOpenDetail = onOpenDetail,
        onOpenDirectory = onOpenDirectory,
        onPlayContinue = { item ->
            val copy = local.firstOrNull { (e, _) -> e.mediaGuid == item.guid && e in candidates &&
                (item.fileGuid.isBlank() || item.fileGuid == e.sourceId) }?.first
            if (copy != null) onPlayContinue(OfflineMedia.PREFIX + copy.id, null, 0, copy.sourceId)
            else onPlayContinue(item.guid, null, -1, item.fileGuid)
        },
    )
}

@Composable
fun HomeScreen(
    saved: Set<String>,
    state: HomeUiState,
    selectedTab: HomeTab,
    onTabSelected: (HomeTab) -> Unit,
    selectedLibraryGuid: String,
    onSelectLibrary: (String) -> Unit,
    onRefresh: () -> Unit,
    onLogout: () -> Unit,
    onDemo: () -> Unit,
    onOpenDetail: (String) -> Unit,
    onOpenDirectory: (String, String, String) -> Unit,
    onPlayContinue: (PlayListItem) -> Unit,
) {
    val recommendedListState = rememberLazyListState()
    var showAbout by remember { mutableStateOf(false) }
    var searching by rememberSaveable { mutableStateOf(false) }
    val pages = rememberSaveableStateHolder()
    val libraries = state.libraries
    val active = libraries.firstOrNull { it.guid == selectedLibraryGuid } ?: libraries.firstOrNull()
    val inLibrary = selectedTab == HomeTab.LIBRARY
    val namespace = AppGraph.posters?.namespace
    val library = if (inLibrary && active != null) {
        LaunchedEffect(active.guid) {
            if (selectedLibraryGuid != active.guid) onSelectLibrary(active.guid)
        }
        viewModel<LibraryViewModel>(
            key = "home-library-$namespace-${active.guid}",
            factory = LibraryViewModel.factory(active.guid, active.title),
        )
    } else null
    val libraryState = library?.state?.collectAsStateWithLifecycle()?.value
    val search: SearchViewModel = viewModel(key = "search-$namespace", factory = SearchViewModel.Factory)
    val results by search.state.collectAsStateWithLifecycle()
    fun cancelSearch() {
        searching = false
        search.dispatch(SearchEvent.Clear)
    }
    fun selectTab(tab: HomeTab) {
        if (searching) cancelSearch()
        onTabSelected(tab)
    }
    val showSearch = inLibrary && searching
    CompositionLocalProvider(LocalSavedMovies provides saved) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                HomeHeader(
                    selectedTab = selectedTab,
                    onTabSelected = ::selectTab,
                    refreshing = state.refreshing,
                    account = state.account,
                    onRefresh = {
                        onRefresh()
                        library?.dispatch(LibraryEvent.Refresh)
                    },
                    onLogout = { cancelSearch(); onLogout() },
                    onShowAbout = { showAbout = true },
                    onDemo = onDemo,
                    selector = if (!inLibrary || active == null || libraries.size < 2) null else ({
                        LibrarySelector(libraries, active.guid, onSelectLibrary)
                    }),
                    search = if (!showSearch) null else ({
                        LibrarySearchField(results.query,
                            onQueryChange = { search.dispatch(SearchEvent.QueryChanged(it)) },
                            onSubmit = { search.dispatch(SearchEvent.Submit) },
                            onCancel = ::cancelSearch)
                    }),
                    actions = {
                        if (inLibrary) {
                            LibraryTool(R.drawable.ic_yq_search, "搜索") { searching = true }
                            if (library != null && libraryState != null) SortMenu(
                                libraryState.sortColumn, libraryState.sortType,
                                { library.dispatch(LibraryEvent.SortBy(it)) },
                                { library.dispatch(LibraryEvent.ToggleOrder) },
                                { library.dispatch(LibraryEvent.Refresh) },
                            )
                        }
                    },
                )
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when {
                        selectedTab == HomeTab.RECOMMENDED -> pages.SaveableStateProvider("shelves") {
                            RecommendedTab(
                                state, recommendedListState, onRefresh, onOpenDetail, onPlayContinue,
                                onOpenLibrary = { selectTab(HomeTab.LIBRARY) },
                            )
                        }
                        selectedTab == HomeTab.DOWNLOADS -> pages.SaveableStateProvider("downloads") {
                            com.yingqiao.bridge.ui.download.DownloadsScreen(onOpenDetail)
                        }
                        showSearch && results.query.isNotBlank() -> {
                            SearchScreen(results, { search.dispatch(SearchEvent.Submit) }, onOpenDetail)
                        }
                        library != null && libraryState != null && active != null -> {
                            // A separate holder per collection keeps the previous scroll offset
                            // while a search, a detail or another collection occupies the window.
                            pages.SaveableStateProvider("collection-" + active.guid) {
                                LibraryScreen(
                                    state = libraryState, embedded = true,
                                    onRefresh = { library.dispatch(LibraryEvent.Refresh) },
                                    onPrevious = { library.dispatch(LibraryEvent.PreviousPage) },
                                    onNext = { library.dispatch(LibraryEvent.NextPage) },
                                    onSort = { library.dispatch(LibraryEvent.SortBy(it)) },
                                    onToggleOrder = { library.dispatch(LibraryEvent.ToggleOrder) },
                                    onOpenItem = { item ->
                                        if (item.type == MediaType.DIRECTORY) {
                                            onOpenDirectory(item.guid, item.title, item.ancestorGuid)
                                        } else onOpenDetail(item.guid)
                                    },
                                )
                            }
                        }
                        state.loading -> LoadingState(stringResource(R.string.home_library_loading))
                        state.error.isNotBlank() ->
                            com.yingqiao.bridge.ui.download.CachedLibrary(onOpenDetail, onRefresh)
                        else -> EmptyState(stringResource(R.string.state_library_empty),
                            stringResource(R.string.state_open_in_browser_hint))
                    }
                }
            }
            if (showAbout) com.yingqiao.bridge.ui.about.AboutOverlay(onDismiss = { showAbout = false })
        }
    }
}

@Composable
private fun RecommendedTab(
    state: HomeUiState,
    listState: LazyListState,
    onRefresh: () -> Unit,
    onOpenDetail: (String) -> Unit,
    onPlayContinue: (PlayListItem) -> Unit,
    onOpenLibrary: () -> Unit,
) {
    val history = state.continueWatching
    val additions = state.additions
    if (history.isEmpty() && additions.isEmpty()) {
        when {
            state.loading -> LoadingState(stringResource(R.string.state_connecting))
            state.historyError.isNotBlank() -> ErrorState(state.historyError, onRetry = onRefresh)
            state.additionsError.isNotBlank() -> ErrorState(state.additionsError, onRetry = onRefresh)
            else -> Column(
                Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(stringResource(R.string.home_browse_empty), color = BrowseColors.textPrimary,
                    fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                PrimaryAction(stringResource(R.string.home_open_library), onOpenLibrary)
            }
        }
        return
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val columns = when {
            maxWidth >= 1050.dp -> 4
            maxWidth >= 760.dp -> 3
            else -> 2
        }
        val cardWidth = (maxWidth - PageHorizontalPadding * 2 - ShelfGap * (columns - 1)) / columns
        // Reserve room for the heading, caption and margins. Short windows can still scroll.
        val heroHeight = (maxHeight - cardWidth * (9f / 16f) - 182.dp).coerceIn(304.dp, 424.dp)
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(bottom = 32.dp),
        ) {
            if (history.isNotEmpty()) {
                item(key = "hero", contentType = "hero") {
                    RecentPlayback(history, heroHeight, onPlayContinue, onOpenDetail)
                }
            }
            if (additions.isNotEmpty()) {
                item(key = "added", contentType = "added") {
                    HomeShelf(additions, cardWidth, onOpenDetail)
                }
            }
        }
    }
}

@Composable
private fun RecentPlayback(
    history: List<PlayListItem>,
    height: Dp,
    onPlay: (PlayListItem) -> Unit,
    onOpenDetail: (String) -> Unit,
) {
    val pager = rememberPagerState { history.size }
    val scope = rememberCoroutineScope()
    Box(Modifier.fillMaxWidth().padding(horizontal = PageHorizontalPadding).padding(top = 8.dp)
        .height(height).clip(HeroShape)) {
        HorizontalPager(
            state = pager, modifier = Modifier.fillMaxSize(), pageSpacing = 16.dp,
        ) { index ->
            val item = history[index]
            HeroBanner(
                item = item,
                onPlay = { onPlay(item) },
                onOpenDetail = {
                    val id = if (item.type == MediaType.EPISODE && item.parentGuid.isNotBlank()) {
                        item.parentGuid
                    } else item.guid
                    onOpenDetail(id)
                },
            )
        }
        if (history.size > 1) {
            val page = pager.currentPage.coerceIn(history.indices)
            val visible = pageDots(page, history.size)
            Row(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 27.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                for (i in visible) {
                    val edge = (i == visible.first && i > 0) || (i == visible.last && i < history.lastIndex)
                    val size = when {
                        i == page -> 10.dp
                        edge -> 5.dp
                        else -> 8.dp
                    }
                    Box(Modifier.size(size).background(Color.White.copy(alpha = if (i == page) 1f else 0.48f), CircleShape))
                }
            }
            Row(
                Modifier.align(Alignment.BottomEnd).padding(end = 36.dp, bottom = 32.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                for (step in listOf(-1, 1)) {
                    val target = page + step
                    val enabled = target in history.indices
                    Box(
                        Modifier.size(54.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.32f))
                            .spatialHoverEffect().clickable(enabled = enabled, role = Role.Button) {
                                scope.launch { pager.animateScrollToPage(target) }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Glyph(Glyphs.Back,
                            contentDescription = if (step < 0) "上一条播放记录" else "下一条播放记录",
                            modifier = if (step < 0) Modifier else Modifier.rotate(180f),
                            size = 23.dp, color = Color.White.copy(alpha = if (enabled) 1f else 0.36f))
                    }
                }
            }
        }
    }
}

@Composable
private fun LibrarySelector(
    libraries: List<MediaLibrary>,
    selectedGuid: String,
    onSelect: (String) -> Unit,
) {
    val row = rememberLazyListState()
    val activeIndex = libraries.indexOfFirst { it.guid == selectedGuid }
    LaunchedEffect(activeIndex, libraries) {
        if (activeIndex >= 0 && row.layoutInfo.visibleItemsInfo.none { it.index == activeIndex }) {
            row.scrollToItem(activeIndex)
        }
    }
    LazyRow(
        state = row,
        modifier = Modifier.clip(PillContainerShape).background(BrowseColors.surfaceControl),
        contentPadding = PaddingValues(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items(libraries, key = { it.guid }) { library ->
            val selected = library.guid == selectedGuid
            Box(
                Modifier.height(46.dp).clip(PillContainerShape)
                    .background(if (selected) BrowseColors.glassStrong else Color.Transparent)
                    .spatialHoverEffect()
                    .selectable(selected = selected, role = Role.Tab) { onSelect(library.guid) }
                    .padding(horizontal = 20.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(library.title.ifBlank { stringResource(R.string.library_title) },
                    color = if (selected) BrowseColors.textPrimary else BrowseColors.textSecondary,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    fontSize = 17.sp, maxLines = 1)
            }
        }
    }
}

@Composable
private fun HeroBanner(
    item: PlayListItem,
    onPlay: () -> Unit,
    onOpenDetail: () -> Unit,
) {
    val backdrop = item.thumbnail
    val progress = progressFraction(item.tsSec * 1000L, item.durationSec * 1000L)
    val seasonFormat = stringResource(R.string.detail_season_number)
    val episodeFormat = stringResource(R.string.detail_episode_number)
    val movieFallback = stringResource(R.string.home_media_movie)
    Box(
        Modifier
            .fillMaxSize()
            .clip(HeroShape)
            .artworkHover()
            .clickable(onClick = onOpenDetail),
    ) {
        PosterImage(
            path = backdrop,
            title = item.title,
            modifier = Modifier.fillMaxSize().drawWithContent {
                drawContent()
                drawRect(HeroScrim)
                drawRect(HeroBottomScrim)
            },
            showTitleFallback = false,
            targetWidthPx = BACKDROP_WIDTH,
            landscapeFallback = item.poster,
        )
        Row(
            Modifier
                .fillMaxSize()
                .padding(horizontal = 44.dp, vertical = 38.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(26.dp),
        ) {
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.Bottom,
            ) {
                val remaining = if (item.durationSec > item.tsSec)
                    "  ·  还剩 " + formatDuration(item.durationSec - item.tsSec) else ""
                Text(stringResource(R.string.home_recently_played) + remaining, color = Color.White.copy(alpha = 0.88f),
                    fontSize = 17.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(12.dp))
                Text(
                    text = item.tvTitle.ifBlank { item.title },
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 44.sp,
                    lineHeight = 52.sp,
                    letterSpacing = (-0.6).sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = if (item.type == MediaType.EPISODE) {
                        listOf(
                            item.title,
                            item.seasonNumber.takeIf { it > 0 }?.let { seasonFormat.format(it) }.orEmpty(),
                            item.episodeNumber.takeIf { it > 0 }?.let { episodeFormat.format(it) }.orEmpty(),
                        ).filter { it.isNotBlank() }.joinToString(" · ")
                    } else {
                        item.ancestorName.ifBlank { movieFallback }
                    },
                    color = Color.White.copy(alpha = 0.76f),
                    fontSize = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(22.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = onPlay,
                        size = ButtonDefaults.Regular,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color.White,
                            // Match the detail-screen CTA: white fill, near-black ink.
                            contentColor = AppColors.background,
                        ),
                        leadingIcon = {
                            Glyph(Glyphs.Play, null, size = 17.dp, color = AppColors.background)
                        },
                    ) {
                        Text(
                            stringResource(R.string.home_btn_resume),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Button(onClick = onOpenDetail, size = ButtonDefaults.Regular,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0x36FFFFFF), contentColor = Color.White)) {
                        Text("详情", fontSize = 16.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
        // Bottom progress indicator across the hero
        if (progress > 0f) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(Color.White.copy(alpha = 0.20f)),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(progress)
                        .height(3.dp)
                        .background(AppColors.brandBlue),
                )
            }
        }
    }
}
