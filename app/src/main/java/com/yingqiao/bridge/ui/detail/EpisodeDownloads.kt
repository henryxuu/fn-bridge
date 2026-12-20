package com.yingqiao.bridge.ui.detail

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pico.spatial.ui.design.Text
import com.yingqiao.bridge.data.download.*
import com.yingqiao.bridge.data.repository.MediaSourceCatalog
import com.yingqiao.bridge.domain.model.*
import com.yingqiao.bridge.platform.AppGraph
import com.yingqiao.bridge.ui.common.*
import com.yingqiao.bridge.ui.download.SubtitleChoices
import com.yingqiao.bridge.ui.download.OfflineHint
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import com.yingqiao.bridge.ui.theme.BrowseColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Selection is local to the visible season. Resolve only selected episodes, with bounded fan-out. */
@Composable
internal fun EpisodeDownloads(
    show: MediaItem,
    state: DetailUiState,
    onBack: () -> Unit,
    onSeason: (Int) -> Unit,
    retry: () -> Unit,
) {
    val season = state.seasons.getOrNull(state.selectedSeasonIndex)
    val entries by AppGraph.downloadManager.entries.collectAsStateWithLifecycle()
    val byEpisode = remember(entries) { entries.filter(OfflineMedia::owned).groupBy { it.mediaGuid } }
    val episodes = remember(state.episodes, season, show) {
        state.episodes.mapNotNull { show.episodeItem(season, it) }.distinctBy { it.guid }
    }
    Column(Modifier.fillMaxSize()) {
        ScreenTitle("选集缓存", subtitle = show.tvTitle.ifBlank { show.title }, onBack = onBack)
        if (state.seasons.isNotEmpty()) {
            LazyRow(contentPadding = PaddingValues(horizontal = PageHorizontalPadding),
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                itemsIndexed(state.seasons, key = { _, s -> s.guid }) { i, s ->
                    DetailChip(s.title.ifBlank { if (s.seasonNumber == 0) "特别篇" else "第 ${s.seasonNumber} 季" },
                        i == state.selectedSeasonIndex, { if (i != state.selectedSeasonIndex) onSeason(i) })
                }
            }
        }
        when {
            state.loading || state.episodesLoading -> LoadingState()
            state.error.isNotBlank() -> ErrorState(state.error, retry)
            episodes.isEmpty() -> ErrorState("这一季暂无可缓存的剧集", retry)
            else -> key(show.guid, season?.guid, AppGraph.posters?.namespace) {
                EpisodePicker(episodes, byEpisode, state, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun EpisodePicker(
    episodes: List<MediaItem>, saved: Map<String, List<DownloadEntry>>,
    state: DetailUiState, modifier: Modifier,
) {
    val manager = AppGraph.downloadManager
    val scope = rememberCoroutineScope()
    val requests = remember { Semaphore(3) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    val picks = remember { mutableStateMapOf<String, DownloadEntry>() }
    val selectedItems = episodes.filter { it.guid in selected }
    val batch = EpisodeBatch(selectedItems, picks, saved)
    val pending = batch.pending
    val blocked = batch.blocked
    fun select(next: Set<String>) {
        if (busy) return
        picks.keys.toList().filterNot { it in next }.forEach { picks.remove(it) }
        selected = next
        notice = ""
    }
    Row(modifier.fillMaxWidth().padding(horizontal = PageHorizontalPadding, vertical = 22.dp),
        horizontalArrangement = Arrangement.spacedBy(32.dp)) {
        Column(Modifier.weight(1.4f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(15.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                DetailChip("全选未缓存", false, {
                    select(episodes.filter { saved[it.guid].isNullOrEmpty() }.map { it.guid }.toSet())
                })
                if (selected.isNotEmpty()) DetailChip("清空选择", false, { select(emptySet()) })
            }
            LazyVerticalGrid(GridCells.Adaptive(158.dp), Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(episodes, key = { it.guid }) { item ->
                    val status = saved[item.guid].orEmpty().cacheBadge()
                    val label = if (item.episodeNumber > 0) "第 ${item.episodeNumber} 集" else item.title
                    val checked = item.guid in selected
                    DetailChip(listOf(label, status).filter { it.isNotBlank() }.joinToString("  ·  "), checked,
                        { select(if (checked) selected - item.guid else selected + item.guid) }, Modifier.fillMaxWidth())
                }
            }
        }
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (selectedItems.isEmpty()) {
                Text(notice.ifBlank { "选择要缓存的集数" }, color = BrowseColors.textPrimary, fontSize = 20.sp)
                Text("支持多选，确认前可逐集更换片源", color = BrowseColors.textSecondary, fontSize = 16.sp)
                return@Column
            }
            Text("已选 ${selectedItems.size} 集", color = BrowseColors.textPrimary,
                fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(20.dp)) {
                selectedItems.forEach { item ->
                    key(item.guid) {
                        EpisodeOptions(item, state, saved[item.guid].orEmpty(), requests, busy,
                            onPick = { choice ->
                                if (choice == null) picks.remove(item.guid) else picks[item.guid] = choice
                            })
                    }
                }
            }
            if (blocked.isNotEmpty()) {
                Text("无法缓存 ${blocked.size} 集 · " + blocked.joinToString("、") { it.first.episodeLabel },
                    color = BrowseColors.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp)
            }
            if (batch.ready) {
                val drafts = pending.map { it.second }
                val total = runCatching { batchBytes(drafts) }.getOrDefault(Long.MAX_VALUE)
                val free = manager.availableForPlayback(manager.freeBytes)
                Text("可下载 ${drafts.size} 集 · ${formatFileSize(total)}   ·   可用 ${formatFileSize(free).ifBlank { "0 B" }}",
                    color = BrowseColors.textPrimary, fontWeight = FontWeight.Medium, fontSize = 17.sp)
                if (!fitsBatch(drafts, free)) {
                    Text("空间不足，请减少集数或清理下载", color = BrowseColors.danger, fontSize = 16.sp)
                } else if (busy) {
                    Text("正在加入下载…", color = BrowseColors.textSecondary)
                } else {
                    DetailChip("确认下载 ${pending.size} 集", true, {
                        // A click can arrive before Compose has rebuilt the previous confirmation.
                        if (!busy && batch.stillSelected(selected, picks)) {
                            busy = true
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) { OfflineMedia.startBatch(pending) }
                                    selected = blocked.map { it.first.guid }.toSet()
                                    pending.forEach { picks.remove(it.first.guid) }
                                    notice = "已加入下载 · ${pending.size} 集"
                                } catch (cancel: CancellationException) { throw cancel }
                                catch (_: Exception) { notice = "无法加入下载，请核对空间和已有任务后重试" }
                                finally { busy = false }
                            }
                        }
                    })
                }
            } else if (blocked.size == selectedItems.size) {
                Text("可下载 0 集 · 0 B，请改选片源或取消选择", color = BrowseColors.textSecondary, fontSize = 15.sp)
            } else {
                Text("请确认每集的可用片源", color = BrowseColors.textSecondary, fontSize = 15.sp)
            }
            if (notice.isNotEmpty()) Text(notice, color = BrowseColors.textSecondary, fontSize = 15.sp)
        }
    }
}

@Composable
private fun EpisodeOptions(
    item: MediaItem, state: DetailUiState, saved: List<DownloadEntry>, requests: Semaphore, busy: Boolean,
    onPick: (DownloadEntry?) -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(listOf(item.episodeLabel, item.title.takeUnless { it in item.episodeLabel }.orEmpty())
            .filter { it.isNotBlank() }.joinToString("   "), maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = BrowseColors.textPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        var attempt by remember { mutableIntStateOf(0) }
        val sources by produceState<List<MediaSourceOption>?>(null, item.guid, attempt) {
            value = null
            val cached = state.sources.takeIf { attempt == 0 && state.sourcesTargetGuid == item.guid && it.isNotEmpty() }
            val options = cached ?: requests.withPermit {
                withContext(Dispatchers.IO) { AppGraph.mediaRepository.streamSources(item.guid) }
            }
            value = options.filter { it.cacheable() }.distinctBy { it.mediaGuid }
        }
        val options = sources
        if (options == null) {
            Text("正在读取片源…", color = BrowseColors.textSecondary)
            return@Column
        }
        if (options.isEmpty()) {
            Text("没有可用原文件，可重试或取消选择本集", color = BrowseColors.textSecondary)
            DetailChip("重试", false, { attempt++ })
            return@Column
        }
        var index by remember(options) { mutableIntStateOf(MediaSourceCatalog.pickDefaultSourceIndex(options)) }
        options.forEachIndexed { i, source ->
            val size = formatFileSize(source.fileSize)
            val label = source.label.ifBlank { source.resolutionType }.ifBlank { "原画" } + "  ·  " + size
            if (options.size == 1) Text(label, color = BrowseColors.textSecondary, fontSize = 16.sp)
            else DetailChip(label, i == index, {
                if (!busy && i != index) {
                    onPick(null)
                    index = i
                }
            }, Modifier.fillMaxWidth())
        }
        val source = options[index]
        val draft = remember(item, source) { OfflineMedia.entry(item, source) } ?: return@Column
        val existing = saved.find { it.id == draft.id }
        var subs by remember(draft.id) { mutableStateOf(draft.sidecarIds) }
        LaunchedEffect(draft, subs, existing != null) {
            onPick(if (existing == null) draft.copy(sidecarIds = subs) else null)
        }
        Text(source.fileName.substringAfterLast('/'), color = BrowseColors.textSecondary,
            maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
        if (existing != null) {
            Text("本版本${listOf(existing).cacheBadge()}，请在下载页管理或取消选择本集", color = BrowseColors.textSecondary)
        } else {
            OfflineHint(source.offlineNotice, options.any { it.mediaGuid != source.mediaGuid &&
                it.offlineNotice?.blocksDownload != true })
            if (!draft.downloadBlocked) key(draft.id) {
                SubtitleChoices(source.subtitles, subs) {
                    if (!busy && subs != it) {
                        onPick(null)
                        subs = it
                    }
                }
            }
        }
    }
}
