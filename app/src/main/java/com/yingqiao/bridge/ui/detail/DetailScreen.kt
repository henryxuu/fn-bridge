package com.yingqiao.bridge.ui.detail

import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.yingqiao.bridge.platform.AppGraph
import com.yingqiao.bridge.data.download.*
import com.yingqiao.bridge.data.local.OfflineCatalog
import androidx.compose.runtime.produceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.yingqiao.bridge.ui.download.DownloadAction
import com.yingqiao.bridge.ui.download.DeleteCacheDialog
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pico.spatial.ui.design.CircularProgressIndicator
import com.pico.spatial.ui.design.IconButton
import com.pico.spatial.ui.design.IconButtonDefaults
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.yingqiao.bridge.R
import com.yingqiao.bridge.data.repository.LocalDemo
import com.yingqiao.bridge.ui.common.BrandMark
import com.yingqiao.bridge.ui.common.formatDuration
import com.yingqiao.bridge.domain.model.MediaItem
import com.yingqiao.bridge.domain.model.MediaSourceOption
import com.yingqiao.bridge.domain.model.MediaType
import com.yingqiao.bridge.ui.common.BACKDROP_WIDTH
import com.yingqiao.bridge.ui.common.ErrorState
import com.yingqiao.bridge.ui.common.Glyph
import com.yingqiao.bridge.ui.common.Glyphs
import com.yingqiao.bridge.ui.common.LoadingState
import com.yingqiao.bridge.ui.common.PageHorizontalPadding
import com.yingqiao.bridge.ui.common.PosterImage
import com.yingqiao.bridge.ui.common.PrimaryAction
import com.yingqiao.bridge.ui.common.ScreenTitle
import com.yingqiao.bridge.ui.common.audioSummary
import com.yingqiao.bridge.ui.common.formatBitrate
import com.yingqiao.bridge.ui.common.formatDurationLong
import com.yingqiao.bridge.ui.common.formatFileSize
import com.yingqiao.bridge.ui.common.formatRating
import com.yingqiao.bridge.ui.common.formatYear
import com.yingqiao.bridge.ui.common.languageName
import com.yingqiao.bridge.ui.detail.components.EpisodeCard
import com.yingqiao.bridge.ui.theme.BrowseColors

/** Full-bleed backdrop height; artwork is the hero of this screen. */
private val HeroHeight = 560.dp

/** Sections are separated by air, never by 1dp rules. */
private val SectionGap = 32.dp

private val HeroPosterShape = RoundedCornerShape(14.dp)
private val InfoCardShape = RoundedCornerShape(16.dp)
private val ChipShape = RoundedCornerShape(50)

// Keep the entire text and action column inside the high-contrast part of the gradient.
// This also covers wrapped titles, expanded descriptions and inline download options.
private const val HeroContentFraction = 0.64f

@Composable
private fun CachedDetail(
    key: String, onBack: () -> Unit, onPlay: (String, Int, Int) -> Unit,
) {
    val entries by AppGraph.downloadManager.entries.collectAsStateWithLifecycle()
    val saved = entries.find { OfflineMedia.PREFIX + it.id == key && OfflineMedia.owned(it) }
    // The database update can be observed before the deletion coroutine returns.
    if (saved == null && key.startsWith(OfflineMedia.PREFIX)) {
        androidx.compose.runtime.LaunchedEffect(key) { onBack() }
        return
    }
    val id = saved?.mediaGuid ?: key.removePrefix(OfflineCatalog.INFO)
    val catalog = AppGraph.posters?.catalog ?: return
    val revision by catalog.revision.collectAsStateWithLifecycle()
    val done = saved?.takeIf { it.status == DownloadStatus.DONE }
    val failed = saved?.takeIf { it.status == DownloadStatus.FAILED }?.message?.takeIf { it.isNotBlank() }
    val state by produceState(DetailUiState(), key, done, revision, failed) {
        value = withContext(Dispatchers.IO) {
            val item = catalog.get(id) ?: saved?.episodeItem() ?: saved?.let { MediaItem(it.mediaGuid, it.title) }
            val opened = done?.let { runCatching { OfflineMedia.plan(key, null, null, false) } }
            val plan = opened?.getOrNull()
            val v = plan?.videoTracks?.firstOrNull()
            val source = if (v != null) MediaSourceOption(
                index = 0, mediaGuid = done.sourceId, label = "离线原画", fileSize = done.bytesTotal,
                fileName = done.fileName, width = v.width, height = v.height, bitDepth = v.bitDepth,
                codecName = v.codecName, resolutionType = v.resolutionType, colorRangeType = v.colorRangeType,
                dvProfile = v.dvProfile, audio = plan.audioTracks, subtitles = plan.subtitleTracks,
            ) else null
            DetailUiState(loading = false, item = item?.copy(watchedTs = done?.positionSec ?: 0,
                durationSec = v?.durationSec?.takeIf { it > 0 } ?: item.durationSec),
                sources = listOfNotNull(source),
                actionMessage = when {
                    done != null && source == null ->
                        (opened?.exceptionOrNull() as? OfflineOpenException)?.reason ?: OFFLINE_UNAVAILABLE
                    failed != null -> failed
                    saved != null && done == null -> "下载尚未完成，请返回离线缓存管理"
                    done == null -> "仅保存了影片资料，联网下载后可离线播放"
                    done.sidecarIds.size > source?.subtitles.orEmpty().count { it.isExternal } -> "有外挂字幕未保存，原片仍可离线播放"
                    else -> ""
                }, error = if (item == null) "本机资料不存在" else "")
        }
    }
    DetailScreen(draft = null, local = done?.takeIf { state.selectedSource != null }, state = state,
        readOnly = true, onBack = onBack, onRetry = onBack, onSelectSeason = {}, onSelectSource = {},
        onToggleFavorite = {}, onToggleWatched = {}, onOpenEpisode = {},
        onPlayFirst = { if (done != null && state.selectedSource != null) onPlay(key, done.positionSec, 0) })
}

@Composable
fun DetailRoute(
    guid: String,
    onBack: () -> Unit,
    onOpenDetail: (String) -> Unit,
    onPlay: (String, Int?, Int, String) -> Unit,
) {
    if (guid.startsWith(OfflineMedia.PREFIX) || guid.startsWith(OfflineCatalog.INFO)) {
        CachedDetail(guid, onBack) { key, start, index -> onPlay(key, start, index, "") }
        return
    }
    val viewModel: DetailViewModel = viewModel(
        key = "detail-${com.yingqiao.bridge.platform.AppGraph.posters?.namespace}-$guid",
        factory = DetailViewModel.factory(guid),
    )
    val detail by viewModel.state.collectAsStateWithLifecycle()
    // The detail ViewModel can outlive the player. Update the visible position on
    // return without reloading the whole page or resetting the selected source.
    val file = detail.selectedSource?.mediaGuid.orEmpty()
    val positionOnReturn = remember(viewModel, file) { AppGraph.playerController.recentOnlinePosition(guid, file) }
    val state = detail.withResumePosition(positionOnReturn)
    val entries by AppGraph.downloadManager.entries.collectAsStateWithLifecycle()
    val draft = remember(state.item, state.selectedSource, state.sourcesTargetGuid) {
        state.item?.takeIf { it.guid == state.sourcesTargetGuid }?.let { item ->
            state.selectedSource?.let { OfflineMedia.entry(item, it) }
        }
    }
    val local = entries.firstOrNull { it.id == draft?.id && it.status == DownloadStatus.DONE && OfflineMedia.owned(it) }
    DetailScreen(
        draft = draft, local = local, state = if (local == null) state else state.copy(
            item = state.item?.copy(watchedTs = local.positionSec),
        ), readOnly = false,
        onBack = onBack,
        onRetry = { viewModel.dispatch(DetailEvent.Refresh) },
        onSelectSeason = { viewModel.dispatch(DetailEvent.SelectSeason(it)) },
        onSelectSource = { viewModel.dispatch(DetailEvent.SelectSource(it)) },
        onToggleFavorite = { viewModel.dispatch(DetailEvent.ToggleFavorite) },
        onToggleWatched = { viewModel.dispatch(DetailEvent.ToggleWatched) },
        onOpenEpisode = onOpenDetail,
        onPlayFirst = {
            viewModel.firstPlayableGuid()?.let { targetGuid ->
                if (local != null && local.mediaGuid == targetGuid) {
                    onPlay(OfflineMedia.PREFIX + local.id, local.positionSec, 0, "")
                } else {
                    val source = state.selectedSource?.takeIf { state.sourcesTargetGuid == targetGuid }
                    onPlay(targetGuid, state.onlineStartSeconds(targetGuid), source?.index ?: -1, source?.mediaGuid.orEmpty())
                }
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DetailScreen(
    draft: DownloadEntry?, local: DownloadEntry?, readOnly: Boolean,
    state: DetailUiState,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onSelectSeason: (Int) -> Unit,
    onSelectSource: (Int) -> Unit,
    onToggleFavorite: () -> Unit,
    onToggleWatched: () -> Unit,
    onOpenEpisode: (String) -> Unit,
    onPlayFirst: () -> Unit,
) {
    val item = state.item
    if (item == null) {
        // No artwork to lead with yet, so keep the plain title bar for the
        // loading / error states (and with it the only back affordance).
        Column(Modifier.fillMaxSize()) {
            ScreenTitle(
                title = stringResource(R.string.detail_title),
                onBack = onBack,
            )
            when {
                state.loading -> LoadingState()
                state.error.isNotBlank() -> ErrorState(state.error, onRetry)
                else -> ErrorState(stringResource(R.string.detail_not_found), onRetry)
            }
        }
        return
    }
    var picking by remember(item.guid) { mutableStateOf(false) }
    if (picking && !readOnly) {
        EpisodeDownloads(item, state, onBack = { picking = false }, onSeason = onSelectSeason, retry = onRetry)
        return
    }
    var pendingDelete by remember(item.guid) { mutableStateOf<DownloadEntry?>(null) }
    var deletionFailed by remember(item.guid, local?.id) { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val episodeColumns = remember(maxWidth) {
            val contentWidth = (maxWidth - PageHorizontalPadding * 2).value
            (contentWidth / 248f).toInt().coerceIn(2, 6)
        }
        val episodeRows = remember(state.episodes, episodeColumns) {
            state.episodes.chunked(episodeColumns)
        }
        val multiSeason = state.seasons.size > 1
        val onlySeason = state.seasons.singleOrNull()?.let { season ->
            if (season.seasonNumber > 0) stringResource(R.string.detail_season_number, season.seasonNumber)
            else season.title.ifBlank { "特别篇" }
        }
        val credits = state.visibleCredits
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 56.dp),
        ) {
            item(key = "hero", contentType = "hero") {
                DetailHero(
                    draft = draft, local = local, readOnly = readOnly,
                    item = item,
                    isFavorite = state.isFavorite,
                    sources = state.sources,
                    selectedSourceIndex = state.selectedSourceIndex,
                    actionMessage = state.actionMessage,
                    onBack = onBack,
                    onPlayFirst = onPlayFirst,
                    onDelete = { pendingDelete = it },
                    onCacheEpisodes = { picking = true },
                    deletionFailed = deletionFailed,
                    onToggleFavorite = onToggleFavorite,
                    onSelectSource = onSelectSource,
                )
            }

            if (multiSeason) {
                item(key = "seasons") {
                    Spacer(Modifier.height(16.dp))
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = PageHorizontalPadding),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        itemsIndexed(state.seasons, key = { _, s -> s.guid }) { index, season ->
                            val seasonFallback =
                                stringResource(R.string.detail_season_number, season.seasonNumber)
                            DetailChip(
                                label = season.title.ifBlank { seasonFallback },
                                selected = index == state.selectedSeasonIndex,
                                onClick = { onSelectSeason(index) },
                            )
                        }
                    }
                }
            }

            if (credits.isNotEmpty()) {
                val castKey = state.seasons.getOrNull(state.selectedSeasonIndex)?.guid ?: item.guid
                item(key = "cast-$castKey", contentType = "cast") {
                    val imageWidth = if (multiSeason) 110.dp else 126.dp
                    val imageHeight = if (multiSeason) 130.dp else 150.dp
                    Row(Modifier.padding(horizontal = PageHorizontalPadding,
                        vertical = if (multiSeason) 12.dp else 18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(if (item.creditsFromParent) "剧集演职人员" else "演职人员",
                            fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = BrowseColors.textPrimary)
                        if (onlySeason != null) Text(onlySeason, color = BrowseColors.textSecondary, fontSize = 15.sp)
                    }
                    LazyRow(contentPadding = PaddingValues(horizontal = PageHorizontalPadding),
                        horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        items(credits) { credit ->
                            Column(Modifier.width(imageWidth), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                PosterImage(credit.photo, credit.name, Modifier.width(imageWidth).height(imageHeight)
                                    .clip(RoundedCornerShape(18.dp)), targetWidthPx = 240)
                                Text(credit.name, color = BrowseColors.textPrimary, fontSize = 15.sp,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (credit.role.isNotBlank()) Text(credit.role, color = BrowseColors.textSecondary,
                                    fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }

            val selectedSource = state.selectedSource
            if (selectedSource != null &&
                item.type != MediaType.TV &&
                item.type != MediaType.SEASON
            ) {
                item(key = "file-info") {
                    Spacer(Modifier.height(SectionGap))
                    DetailFileInfoCard(
                        source = selectedSource,
                        totalSources = state.sources.size,
                        imdbId = item.imdbId, isWatched = state.isWatched, onToggleWatched = if (readOnly) null else onToggleWatched,
                    )
                }
            }

            if (state.episodesLoading) {
                item(key = "episodes-loading") {
                    Spacer(Modifier.height(SectionGap))
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = PageHorizontalPadding),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator()
                        Text(
                            stringResource(R.string.detail_episodes_loading),
                            color = BrowseColors.textSecondary,
                            fontSize = 14.sp,
                        )
                    }
                }
            } else if (episodeRows.isNotEmpty()) {
                item(key = "episodes-title") {
                    Spacer(Modifier.height(SectionGap))
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(
                                start = PageHorizontalPadding,
                                end = PageHorizontalPadding,
                                bottom = 16.dp,
                            ),
                        verticalAlignment = Alignment.Bottom,
                    ) {
                        Text(
                            text = stringResource(R.string.detail_episodes_heading),
                            color = BrowseColors.textPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 24.sp,
                            letterSpacing = (-0.2).sp,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = listOfNotNull(onlySeason?.takeIf { credits.isEmpty() },
                                stringResource(R.string.detail_episodes_count, state.episodes.size)).joinToString(" · "),
                            color = BrowseColors.textSecondary,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(bottom = 3.dp),
                        )
                    }
                }
                items(
                    items = episodeRows,
                    key = { row -> row.first().guid },
                ) { row ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                start = PageHorizontalPadding,
                                end = PageHorizontalPadding,
                                bottom = 16.dp,
                            ),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        row.forEach { episode ->
                            EpisodeCard(
                                episode = episode,
                                modifier = Modifier.weight(1f),
                            ) { onOpenEpisode(episode.guid) }
                        }
                        repeat(episodeColumns - row.size) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }

        }
        pendingDelete?.let { entry ->
            DeleteCacheDialog(listOf(entry), onCancel = { pendingDelete = null }) { failed ->
                pendingDelete = null
                deletionFailed = failed > 0
            }
        }
    }
}

/** A single built-in title reuses the normal details and playback surfaces, never a NAS repository. */
@Composable
internal fun DemoDetail(demo: LocalDemo, onPlay: (Int) -> Unit, onTheme: () -> Unit, onExit: () -> Unit) {
    val position = demo.positionSec
    val movie = MediaItem(
        LocalDemo.ID, LocalDemo.TITLE, type = MediaType.VIDEO,
        durationSec = LocalDemo.DURATION, watchedTs = position, releaseDate = "2026",
        genres = listOf("科幻短片", "循环演示"), resolutions = listOf("720p　·　双音轨　·　中文字幕"),
        overview = "沿着光环，靠近黑洞的暗影。试试暂停后切换音轨，或跳到 01:01 查看第 5 段字幕。",
    )
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = PageHorizontalPadding, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                BrandMark(compact = true)
                Text("本机演示", color = BrowseColors.textSecondary, fontSize = 18.sp)
                Spacer(Modifier.weight(1f))
                DetailChip(if (BrowseColors.light) "切换深色外观" else "切换浅色外观", false, onTheme)
                DetailChip("退出演示", false, onExit)
            }
        }
        item {
            DetailHero(onDelete = {}, onCacheEpisodes = {}, deletionFailed = false,
                draft = null, local = null, readOnly = true, item = movie, isFavorite = false,
                sources = emptyList(), selectedSourceIndex = 0, actionMessage = "",
                onBack = onExit, onPlayFirst = { onPlay(position) }, onToggleFavorite = {},
                onSelectSource = {}, bundledArtwork = R.drawable.halo_still, onRestart = { onPlay(0) })
        }
        item {
            Text("演示仅播放内置短片，进度不会同步到片库。退出演示后清除本次进度。",
                modifier = Modifier.padding(horizontal = PageHorizontalPadding, vertical = 24.dp),
                fontSize = 16.sp, color = BrowseColors.textSecondary)
        }
    }
}

/**
 * Full-bleed 560dp still with the poster, title, meta line, overview and the
 * primary actions composed over its lower half.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailHero(
    onDelete: (DownloadEntry) -> Unit,
    onCacheEpisodes: () -> Unit,
    deletionFailed: Boolean,
    draft: DownloadEntry?, local: DownloadEntry?, readOnly: Boolean,
    item: MediaItem,
    isFavorite: Boolean,
    sources: List<MediaSourceOption>,
    selectedSourceIndex: Int,
    actionMessage: String,
    onBack: () -> Unit,
    onPlayFirst: () -> Unit,
    onToggleFavorite: () -> Unit,
    onSelectSource: (Int) -> Unit,
    bundledArtwork: Int? = null,
    onRestart: (() -> Unit)? = null,
) {
    val episodeCountFormat = stringResource(R.string.detail_episode_count_short)
    val seasonFormat = stringResource(R.string.detail_season_number)
    val episodeFormat = stringResource(R.string.detail_episode_number)
    // Year / duration / rating / genre as one quiet line, never as chips.
    val source = sources.getOrNull(selectedSourceIndex)
    var expanded by remember(item.guid) { mutableStateOf(false) }
    val metaText = remember(item, episodeCountFormat) {
        listOfNotNull(
            formatYear(item.releaseDate).takeIf { it.isNotBlank() },
            formatDurationLong(item.durationSec).takeIf { it.isNotBlank() },
            formatRating(item.voteAverage).takeIf { it.isNotBlank() }?.let { "★ $it" },
            item.contentRating.takeIf { it.isNotBlank() },
            item.genres.joinToString(" / ").ifBlank { item.ancestorCategory }.takeIf { it.isNotBlank() },
            item.countries.joinToString(" / ").takeIf { it.isNotBlank() },
            item.localNumberOfEpisodes.takeIf { it > 0 }?.let { episodeCountFormat.format(it) },
        ).joinToString(" · ")
    }
    val episodeMeta = remember(item.type, item.tvTitle, item.seasonNumber, item.episodeNumber) {
        if (item.type != MediaType.EPISODE) {
            ""
        } else {
            listOfNotNull(
                item.tvTitle.takeIf { it.isNotBlank() },
                item.seasonNumber.takeIf { it > 0 }?.let { seasonFormat.format(it) },
                item.episodeNumber.takeIf { it > 0 }?.let { episodeFormat.format(it) },
            ).joinToString(" · ")
        }
    }
    val overviewFallback = stringResource(R.string.detail_overview_empty)
    val showVersionSelector = sources.size > 1 &&
        item.type != MediaType.TV &&
        item.type != MediaType.SEASON

    val colors = BrowseColors
    val textScrim = remember(colors, bundledArtwork) {
        if (bundledArtwork != null) Brush.horizontalGradient(
            0.36f to colors.surface.copy(alpha = 1f),
            0.48f to colors.surface.copy(alpha = 0.86f),
            0.68f to colors.surface.copy(alpha = 0f),
        ) else Brush.horizontalGradient(
            0f to colors.surface.copy(alpha = 1f),
            HeroContentFraction to colors.surface,
            1f to colors.surface.copy(alpha = 0f),
        )
    }
    val bottomScrim = remember(colors) {
        Brush.verticalGradient(
            0.45f to colors.surface.copy(alpha = 0f),
            1f to colors.surface.copy(alpha = 1f),
        )
    }
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = HeroHeight),
    ) {
        val backdrop = Modifier.matchParentSize().drawWithContent {
            drawContent()
            drawRect(textScrim)
            drawRect(bottomScrim)
        }
        if (bundledArtwork != null) {
            Box(backdrop) {
                Image(painterResource(bundledArtwork), null,
                    Modifier.fillMaxHeight().fillMaxWidth(0.66f).align(Alignment.CenterEnd),
                    contentScale = ContentScale.Crop)
            }
        } else {
            PosterImage(
                path = item.stillPath.ifBlank { item.poster }, title = item.title, modifier = backdrop,
                contentScale = ContentScale.Crop, showTitleFallback = false, targetWidthPx = BACKDROP_WIDTH,
            )
        }
        IconButton(
            onClick = onBack,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = PageHorizontalPadding, top = 24.dp),
            size = IconButtonDefaults.Regular,
            colors = IconButtonDefaults.iconButtonColors(
                containerColor = colors.glassStrong,
                contentColor = colors.textPrimary,
            ),
        ) {
            Glyph(Glyphs.Back, "返回", size = 22.dp, color = colors.textPrimary)
        }
        Row(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth(if (bundledArtwork == null) HeroContentFraction else 0.49f)
                .padding(
                    start = PageHorizontalPadding,
                    end = PageHorizontalPadding,
                    top = 96.dp, bottom = 32.dp,
                ),
            verticalAlignment = Alignment.Bottom,
        ) {
            if (bundledArtwork == null) {
                PosterImage(path = item.poster, title = item.title,
                    modifier = Modifier.width(200.dp).height(300.dp).clip(HeroPosterShape))
                Spacer(Modifier.width(32.dp))
            }
            Column(Modifier.weight(1f)) {
                if (episodeMeta.isNotBlank()) {
                    Text(
                        text = episodeMeta,
                        color = colors.textSecondary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(6.dp))
                }
                Text(
                    text = item.title,
                    color = colors.textPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 40.sp,
                    lineHeight = 46.sp,
                    letterSpacing = (-0.5).sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val original = item.originalTitle.ifBlank { item.tvTitle }
                if (original.isNotBlank() && original != item.title && item.type != MediaType.EPISODE) {
                    Text(original, color = colors.textSecondary, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (metaText.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = metaText,
                        color = colors.textSecondary,
                        fontSize = 14.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val badges = listOfNotNull(
                    source?.resolutionType?.ifBlank { null } ?: item.resolutions.firstOrNull(),
                    source?.colorRangeType?.takeIf { it.isNotBlank() },
                    if (source?.audio?.any { languageName(it.language) == "中文" || "国语" in it.title } == true) "中文音频" else null,
                    if (source?.subtitles?.any { languageName(it.language) == "中文" || "中" in it.title } == true) "中文字幕" else null,
                    if (item.watchedTs in 1 until item.durationSec && !item.watched) "剩余 " + formatDurationLong(item.durationSec - item.watchedTs) else null
                )
                if (badges.isNotEmpty()) Text(badges.joinToString("   ·   "), color = colors.textPrimary,
                    fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
                Spacer(Modifier.height(14.dp))
                Text(
                    text = item.overview.ifBlank { overviewFallback },
                    color = colors.textSecondary,
                    fontSize = 15.sp,
                    lineHeight = 24.sp,
                    maxLines = if (expanded) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (bundledArtwork == null && item.overview.isNotBlank()) {
                    Text(if (expanded) "收起简介" else "完整简介", fontSize = 15.sp, color = colors.textPrimary,
                        modifier = Modifier.clip(ChipShape).spatialHoverEffect().clickable { expanded = !expanded }
                            .padding(horizontal = 10.dp, vertical = 12.dp))
                }
                Spacer(Modifier.height(10.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (!readOnly || local != null || bundledArtwork != null) PrimaryAction(
                        label = when {
                            onRestart != null && item.watchedTs > 0 -> "继续播放  " + formatDuration(item.watchedTs)
                            local != null && local.positionSec > 0 -> "继续播放  " + formatDuration(local.positionSec)
                            local != null -> "离线播放"
                            !item.watched && item.watchedTs > 0 -> "继续播放"
                            else -> stringResource(R.string.detail_btn_play)
                        },
                        onClick = onPlayFirst,
                        leading = { Glyph(Glyphs.Play, null, size = 17.dp, color = colors.onAccent) },
                    )
                    if (onRestart != null && item.watchedTs > 0) DetailChip("从头播放", false, onRestart)
                    if (!readOnly) DetailChip(
                        label = if (isFavorite) {
                            stringResource(R.string.detail_btn_favorited)
                        } else {
                            stringResource(R.string.detail_btn_favorite)
                        },
                        selected = isFavorite,
                        onClick = onToggleFavorite,
                    )
                    if (!readOnly && item.type.cacheKind == CacheKind.EPISODES) {
                        DetailChip("选集缓存", false, onCacheEpisodes)
                    } else if (local != null) DetailChip("删除缓存", false, { onDelete(local) })
                    else if (draft != null && source != null) DownloadAction(draft, source,
                        alternative = sources.any { it.mediaGuid != source.mediaGuid && it.cacheable() &&
                            it.offlineNotice?.blocksDownload != true })
                }
                if (deletionFailed) Text("缓存删除失败，请重新选择后再试", color = colors.danger,
                    fontSize = 15.sp, modifier = Modifier.padding(top = 12.dp))
                if (showVersionSelector) {
                    Spacer(Modifier.height(14.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        sources.forEachIndexed { index, source ->
                            DetailChip(
                                label = source.label,
                                selected = index == selectedSourceIndex,
                                onClick = { onSelectSource(index) },
                            )
                        }
                    }
                }
                if (actionMessage.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text(actionMessage, color = if (readOnly) colors.textSecondary else colors.success, fontSize = 15.sp)
                }
            }
        }
    }
}

/** Use a solid selection in light mode and a silver outline in dark mode. */
@Composable
internal fun DetailChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier
            .clip(ChipShape)
            .background(
                when {
                    BrowseColors.light && selected -> BrowseColors.brandBlue
                    BrowseColors.light -> BrowseColors.surfaceControl
                    selected -> BrowseColors.brandBlue.copy(alpha = 0.18f)
                    else -> BrowseColors.glassStrong
                },
            )
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) BrowseColors.brandBlue else BrowseColors.border,
                shape = ChipShape,
            )
            .spatialHoverEffect()
            .clickable(onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        leading?.invoke()
        Text(
            text = label,
            color = if (selected && BrowseColors.light) BrowseColors.onAccent else if (selected) BrowseColors.textPrimary else BrowseColors.textSecondary,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DetailFileInfoCard(
    source: MediaSourceOption,
    totalSources: Int,
    imdbId: String, isWatched: Boolean, onToggleWatched: (() -> Unit)?,
) {
    var open by remember(source.mediaGuid) { mutableStateOf(false) }
    val dolbyVisionFormat = stringResource(R.string.detail_dolby_vision)
    val specText = listOfNotNull(
        if (source.width > 0 && source.height > 0) "${source.width}×${source.height}" else null,
        source.codecName.uppercase().takeIf { it.isNotBlank() },
        source.dvProfile.takeIf { it > 0 }?.let { dolbyVisionFormat.format(it) },
        source.colorRangeType.takeIf { it.isNotBlank() && source.dvProfile == 0 },
        source.bitDepth.takeIf { it > 0 }?.let { "$it bit" },
        formatBitrate(source.bitrate).takeIf { it.isNotBlank() },
    ).joinToString(" · ")

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = PageHorizontalPadding)
            .clip(InfoCardShape)
            .background(BrowseColors.surface)
            .padding(horizontal = 24.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val summary = listOf(specText, formatFileSize(source.fileSize), audioSummary(source.audio))
                .filter { it.isNotBlank() }
            Text(summary.joinToString("  ·  ").ifBlank { "文件信息" }, modifier = Modifier.weight(1f),
                color = BrowseColors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            DetailChip(if (open) "收起" else "文件与音字幕", false, { open = !open })
        }
        if (open) {
            if (totalSources > 1) InfoLine("片源", "${source.index + 1} / $totalSources")
            InfoLine("文件", source.filePath.ifBlank { source.fileName })
            InfoLine("创建日期", dateText(source.created))
            InfoLine("添加日期", dateText(source.added))
            InfoLine("IMDb", imdbId)
            source.audio.forEachIndexed { i, t ->
                InfoLine("音轨 ${i + 1}", listOf(languageName(t.language), t.title, t.codecName.uppercase(),
                    t.layout.ifBlank { if (t.channels > 0) "${t.channels} 声道" else "" },
                    if (t.sampleRate > 0) "${t.sampleRate} Hz" else "", if (t.isDefault) "默认" else "")
                    .filter { it.isNotBlank() }.distinct().joinToString(" · "))
            }
            source.subtitles.forEachIndexed { i, t ->
                InfoLine("字幕 ${i + 1}", listOf(languageName(t.language), t.title, t.format.uppercase(),
                    if (t.isExternal) "外挂" else "内嵌").filter { it.isNotBlank() }.distinct().joinToString(" · "))
            }
            if (onToggleWatched != null) DetailChip(if (isWatched) stringResource(R.string.detail_btn_watched) else stringResource(R.string.detail_btn_mark_watched),
                isWatched, onToggleWatched)
        }
        if (!source.canPlay && source.playError.isNotBlank()) Text(source.playError, color = BrowseColors.danger, fontSize = 14.sp)
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    if (value.isBlank()) return
    Row(Modifier.fillMaxWidth()) {
        Text(label, Modifier.width(96.dp), color = BrowseColors.textSecondary, fontSize = 15.sp)
        Text(value, Modifier.weight(1f), color = BrowseColors.textPrimary, fontSize = 15.sp)
    }
}

private fun dateText(value: Long): String = if (value <= 0) "" else
    java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA)
        .format(java.util.Date(if (value < 10_000_000_000L) value * 1000L else value))
