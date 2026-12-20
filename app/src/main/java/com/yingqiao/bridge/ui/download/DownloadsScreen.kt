package com.yingqiao.bridge.ui.download

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import com.yingqiao.bridge.domain.model.MediaType
import com.yingqiao.bridge.domain.model.MediaSourceOption
import com.yingqiao.bridge.domain.model.OfflineNotice
import androidx.compose.ui.res.stringResource
import com.yingqiao.bridge.domain.model.SubtitleTrack
import com.yingqiao.bridge.ui.library.PosterColumns
import com.yingqiao.bridge.data.local.OfflineCatalog
import com.yingqiao.bridge.domain.model.MediaItem
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import com.yingqiao.bridge.ui.library.components.LibraryTool
import com.yingqiao.bridge.ui.search.LibrarySearchField
import com.yingqiao.bridge.R
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pico.spatial.ui.design.Text
import com.yingqiao.bridge.data.download.*
import com.yingqiao.bridge.platform.AppGraph
import com.yingqiao.bridge.ui.common.*
import com.yingqiao.bridge.ui.detail.DetailChip
import com.yingqiao.bridge.ui.theme.BrowseColors
import kotlinx.coroutines.*

private val DownloadEntry.active get() = status == DownloadStatus.QUEUED || status == DownloadStatus.DOWNLOADING

@Composable
internal fun SubtitleChoices(
    tracks: List<SubtitleTrack>, selected: List<String>, onChange: (List<String>) -> Unit,
) {
    val options = remember(tracks) { tracks.downloadableText() }
    val embedded = tracks.count { !it.isExternal }
    val omitted = tracks.count { it.isExternal } > options.size
    val label = if (embedded > 0) "内嵌字幕 $embedded 条随原片保存" else "片源未列出内嵌字幕"
    Text(if (omitted) "$label · 仅支持外挂文本字幕" else label,
        color = BrowseColors.textSecondary, fontSize = 14.sp)
    if (options.isEmpty()) return
    var show by remember(options) { mutableStateOf(false) }
    DetailChip("外挂字幕  ${selected.size} / ${options.size}  ·  " + if (show) "收起" else "选择",
        false, { show = !show })
    if (show) {
        if (options.size > MAX_SIDECARS) Text("每集最多选择 $MAX_SIDECARS 条", color = BrowseColors.textSecondary, fontSize = 14.sp)
        options.forEachIndexed { i, t ->
            val chosen = t.guid in selected
            val name = t.title.ifBlank { t.language }.ifBlank { "字幕 ${i + 1}" }
            DetailChip("$name  ·  ${t.format.uppercase()}", chosen, {
                if (chosen) onChange(selected - t.guid)
                else if (selected.size < MAX_SIDECARS) onChange(selected + t.guid)
            })
        }
    }
}

@Composable
internal fun OfflineHint(notice: OfflineNotice?, alternative: Boolean = false) {
    val message = when (notice) {
        null -> return
        OfflineNotice.NO_VIDEO_PATH, OfflineNotice.NO_AUDIO_PATH -> {
            val reason = if (notice == OfflineNotice.NO_VIDEO_PATH) "本机无法解码该文件的视频轨。"
                else "本机无法解码该文件中的任何音轨。"
            Text("此片源与当前头显不兼容，无法离线缓存。", color = BrowseColors.textPrimary, fontSize = 15.sp,
                fontWeight = FontWeight.Medium)
            Text(reason + if (alternative) "可改选其他片源。" else "", color = BrowseColors.textSecondary, fontSize = 14.sp)
            return
        }
        OfflineNotice.VIDEO_DECODER -> R.string.offline_video_decoder
        OfflineNotice.VIDEO_SIZE -> R.string.offline_video_size
        OfflineNotice.VIDEO_PROFILE -> R.string.offline_video_profile
        OfflineNotice.AUDIO_DECODER -> R.string.offline_audio_decoder
        OfflineNotice.UNKNOWN_VIDEO -> R.string.offline_unknown_video
        OfflineNotice.UNKNOWN_AUDIO -> R.string.offline_unknown_audio
        OfflineNotice.UNKNOWN_CONTAINER -> R.string.offline_unknown_container
        OfflineNotice.UNKNOWN_DEVICE -> R.string.offline_unknown_device
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (notice.risk) {
            Text(stringResource(R.string.offline_warning), color = BrowseColors.warning,
                fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
        Text(stringResource(message), color = BrowseColors.textSecondary, fontSize = 14.sp)
    }
}

@Composable
internal fun DownloadAction(entry: DownloadEntry, source: MediaSourceOption, alternative: Boolean) {
    var confirm by remember(entry.mediaGuid) { mutableStateOf(false) }
    var subs by remember(entry.id) { mutableStateOf(entry.sidecarIds) }
    val mgr = AppGraph.downloadManager
    val entries by mgr.entries.collectAsStateWithLifecycle()
    val saved = entries.find { it.id == entry.id }
    if (saved != null && (!entry.downloadBlocked || saved.active || saved.status == DownloadStatus.DONE)) {
        if (saved.status != DownloadStatus.DONE) TransferButton(saved)
        else Text("已离线", color = BrowseColors.textSecondary, fontSize = 15.sp)
    } else if (!confirm) {
        DetailChip("离线缓存", false, { confirm = true })
    } else {
        val free = mgr.availableForPlayback(mgr.freeBytes)
        val choice = entry.copy(sidecarIds = subs)
        val label = listOf(source.label, source.resolutionType).filter { it.isNotBlank() }
            .distinct().joinToString(" · ").ifBlank { "所选片源" }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("$label   ·   原画 ${formatFileSize(entry.bytesTotal)}   ·   可用 ${formatFileSize(free).ifBlank { "0 B" }}",
                color = BrowseColors.textPrimary, fontSize = 15.sp)
            Text(entry.fileName, color = BrowseColors.textSecondary, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (entry.bytesTotal > 15L * 1024 * 1024 * 1024) {
                Text("该版本超过 15 GB，请确认存储空间和网络流量", color = BrowseColors.textPrimary, fontSize = 15.sp)
            }
            OfflineHint(source.offlineNotice, alternative)
            if (!entry.downloadBlocked) key(entry.id) { SubtitleChoices(source.subtitles, subs) { subs = it } }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!fitsBatch(listOf(choice), free)) Text("存储空间不足", color = BrowseColors.danger)
                else if (!entry.downloadBlocked) key(entry.id) { TransferButton(choice, true) }
                DetailChip("取消", false, { confirm = false })
            }
        }
    }
}

@Composable
private fun TransferButton(e: DownloadEntry, fresh: Boolean = false) {
    val scope = rememberCoroutineScope()
    var busy by remember(e.id) { mutableStateOf(false) }
    var error by remember(e.id) { mutableStateOf(false) }
    Column {
        val label = when {
            busy -> "正在连接…"
            fresh -> "确认下载"
            e.status == DownloadStatus.QUEUED -> "暂停排队"
            e.active -> "暂停  ${(e.fraction * 100).toInt().coerceAtMost(99)}%"
            else -> "继续下载"
        }
        DetailChip(label, fresh, {
            if (e.active && !fresh) AppGraph.downloadManager.pause(e.id)
            else if (!busy) scope.launch {
                busy = true
                error = false
                try {
                    withContext(Dispatchers.IO) {
                        OfflineMedia.start(e)
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { error = true }
                finally { busy = false }
            }
        })
        if (error) Text("无法连接或片源有变，请检查后重试", color = BrowseColors.danger, fontSize = 13.sp)
    }
}

@Composable
internal fun OfflineHome(
    onOpen: (String) -> Unit, connecting: Boolean, onBusy: (Boolean) -> Unit, onDemo: () -> Unit, reconnect: () -> Unit,
) {
    var catalog by rememberSaveable { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    // Never remove a destructive confirmation or a secondary page underneath the user.
    DisposableEffect(catalog, editing) {
        onBusy(catalog || editing)
        onDispose { onBusy(false) }
    }
    Column(Modifier.fillMaxSize().padding(top = 32.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        if (catalog) {
            Row(Modifier.fillMaxWidth().padding(horizontal = PageHorizontalPadding),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                DetailChip("返回离线媒体库", false, { catalog = false })
            }
            CachedLibrary(onOpen, retry = null)
        } else {
            DownloadsScreen(onOpen, offline = true, onEditing = { editing = it }, offlineActions = {
                if (!editing && !connecting) DetailChip("本机演示", false, onDemo)
                DetailChip("本机资料", false, { catalog = true })
                DetailChip(if (connecting) "正在连接…" else "恢复联网", false, reconnect)
            })
        }
    }
}

@Composable
internal fun DownloadsScreen(
    onOpenDetail: (String) -> Unit, offline: Boolean = false,
    onEditing: (Boolean) -> Unit = {}, offlineActions: @Composable () -> Unit = {},
) {
    val manager = AppGraph.downloadManager
    val all by manager.entries.collectAsStateWithLifecycle()
    // A grid cell leaves composition when scrolled out of view. Keep requests on the downloads page.
    val transferState by manager.traffic.state.collectAsStateWithLifecycle()
    val repairScope = rememberCoroutineScope()
    val repairs = remember { mutableStateMapOf<String, SubtitleRepair>() }
    LaunchedEffect(transferState.epoch) {
        repairs.filterValues { it != SubtitleRepair.BUSY }.keys.forEach { repairs.remove(it) }
    }
    fun repair(entry: DownloadEntry) {
        if (repairs[entry.id] == SubtitleRepair.BUSY) return
        repairs[entry.id] = SubtitleRepair.BUSY
        repairScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { OfflineMedia.repairSubtitles(entry) }
                if (result != SubtitleRepair.COMPLETE) repairs[entry.id] = result
            } finally {
                if (repairs[entry.id] == SubtitleRepair.BUSY) repairs.remove(entry.id)
            }
        }
    }
    val owned = all.filter(OfflineMedia::owned)
    val verified by produceState<List<DownloadEntry>?>(null, owned, offline) {
        if (offline) value = withContext(Dispatchers.IO) {
            owned.filter { OfflineMedia.ready(it, manager) }.sortedByDescending { it.positionUpdated }
        }
    }
    if (offline && verified == null) { LoadingState(); return }
    val list = if (offline) verified.orEmpty().filter { it in owned }
        else owned.sortedWith(compareByDescending<DownloadEntry> { it.active }.thenBy { it.title })
    val active = owned.any { it.active }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var searchSeason by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmOffline by remember(active) { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(setOf<String>()) }
    var managing by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf(emptyList<DownloadEntry>()) }
    var failed by remember { mutableStateOf(0) }
    fun reset() { deleting = emptySet(); managing = false; pending = emptyList() }
    LaunchedEffect(managing, searching) { onEditing(managing || searching) }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(horizontal = PageHorizontalPadding), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (offline && searching) {
                LibrarySearchField(query, onQueryChange = { query = it; searchSeason = null },
                    onSubmit = {}, offline = true, onCancel = {
                        query = ""
                        searchSeason = null
                        searching = false
                    })
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(if (offline) "离线媒体库" else "我的下载", color = BrowseColors.textPrimary, fontWeight = FontWeight.Bold, fontSize = 26.sp)
                        Text(if (offline) "${list.size} 项可播放" else "已用 ${formatFileSize(owned.sumOf { it.bytesDone }).ifBlank { "0 B" }}   ·   可用 ${formatFileSize(manager.freeBytes).ifBlank { "0 B" }}",
                            color = BrowseColors.textSecondary, fontSize = 15.sp)
                    }
                    if (offline && !managing) {
                        if (list.isNotEmpty()) LibraryTool(R.drawable.ic_yq_search, "搜索") { searching = true }
                        offlineActions()
                    }
                    if (!managing && !offline) {
                        if (confirmOffline) DetailChip("取消", false, { confirmOffline = false })
                        DetailChip(if (confirmOffline) "暂停下载并离线" else "离线模式", false, {
                            if (active && !confirmOffline) confirmOffline = true else AppGraph.enterOffline()
                        })
                    }
                    if (deleting.isNotEmpty()) DetailChip("删除选中项", false, {
                        pending = list.filter { it.id in deleting && !it.active }
                    })
                    if (managing) DetailChip("取消", false, { reset() })
                    else if (list.any { !it.active }) DetailChip("管理", false, { managing = true })
                }
            }
            if (offline && owned.size > list.size) Text("另有 ${owned.size - list.size} 项暂不可播放，恢复联网后可在「我的下载」中查看",
                color = BrowseColors.textSecondary, fontSize = 15.sp)
            if (active && !offline) {
                val rate by manager.rate.collectAsStateWithLifecycle()
                val current = owned.firstOrNull { it.status == DownloadStatus.DOWNLOADING }
                    ?: owned.firstOrNull { it.active && it.message.isNotBlank() }
                val transfer = rate?.takeIf { it.id == current?.id }?.description()
                    ?: current?.message?.ifBlank { null } ?: "正在准备下载"
                Text(if (current?.message.isNullOrBlank()) "后台下载中   ·   $transfer" else transfer, color = BrowseColors.textPrimary, fontSize = 16.sp)
            }
            if (failed > 0) Text("有 ${failed} 项未能删除，请重新选择后再试", color = BrowseColors.danger)
            if (list.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(if (offline) "暂无可播放影片，恢复联网后可在详情页下载" else "在影片详情中选择「离线缓存」，下载后即可离线观看", color = BrowseColors.textSecondary, fontSize = 18.sp)
            }
            val catalog = AppGraph.posters?.catalog ?: return@Column
            val revision by catalog.revision.collectAsStateWithLifecycle()
            val ids = list.map { it.mediaGuid }.distinct()
            val metadata by produceState(emptyMap<String, MediaItem?>(), catalog, ids, revision) {
                value = withContext(Dispatchers.IO) { ids.associateWith { id -> catalog.get(id) ?: list.firstOrNull { it.mediaGuid == id }?.episodeItem() } }
            }
            var filter by rememberSaveable { mutableStateOf("") }
            var openSeason by rememberSaveable { mutableStateOf<String?>(null) }
            val categories = if (offline) metadata.values.mapNotNull { it?.offlineCategory }.distinct() else emptyList()
            val activeFilter = filter.takeIf { categories.size > 1 && it in categories }.orEmpty()
            val filtered = when {
                offline && searching -> searchOfflineCopies(list, metadata, query)
                activeFilter.isEmpty() -> list
                else -> list.filter { metadata[it.mediaGuid]?.offlineCategory == activeFilter }
            }
            val seasons = offlineSeasons(filtered.filter { it.status == DownloadStatus.DONE }, metadata)
            val expanded = (if (searching) searchSeason else openSeason)?.let { seasons[it] }
            if (expanded != null) {
                val first = metadata[expanded.first().mediaGuid]
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    if (!managing) DetailChip("返回", false, { if (searching) searchSeason = null else openSeason = null })
                    Text(first?.tvTitle.orEmpty().ifBlank { first?.parentTitle.orEmpty() },
                        fontSize = 19.sp, color = BrowseColors.textPrimary)
                }
            } else if (categories.size > 1 && !managing && !searching) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    item { DetailChip("全部", activeFilter.isEmpty(), { filter = ""; openSeason = null }) }
                    items(categories) { category ->
                        DetailChip(category, activeFilter == category, { filter = category; openSeason = null })
                    }
                }
            }
            // Management always operates on individual files, never on collapsed seasons.
            val collapse = !managing && expanded == null && seasons.isNotEmpty()
            val shown = expanded ?: if (!collapse) filtered else filtered.distinctBy {
                val season = metadata[it.mediaGuid]?.seasonKey
                if (it.status == DownloadStatus.DONE && season != null && season in seasons) "season:$season" else "file:${it.id}"
            }
            val versions = list.groupingBy { it.mediaGuid }.eachCount()
            val browseGrid = rememberLazyGridState()
            val resultGrid = rememberSaveable(query, saver = LazyGridState.Saver) { LazyGridState() }
            val episodeGrid = rememberLazyGridState()
            if (searching && shown.isEmpty() && list.isNotEmpty()) {
                Text("本机没有匹配的影片或剧集", color = BrowseColors.textSecondary, fontSize = 18.sp)
            }
            LazyVerticalGrid(columns = PosterColumns, modifier = Modifier.weight(1f),
                state = when {
                    expanded != null -> episodeGrid
                    searching -> resultGrid
                    else -> browseGrid
                },
                horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(28.dp),
                contentPadding = PaddingValues(bottom = 32.dp)) {
                items(shown, key = { it.id }) { e ->
                    val selected = e.id in deleting
                    val status = when {
                        managing && selected -> "✓ 已选择"
                        managing && !e.active -> "选择"
                        e.status == DownloadStatus.DONE -> "已离线"
                        e.status == DownloadStatus.DOWNLOADING -> "下载中  ${(e.fraction * 100).toInt().coerceAtMost(99)}%"
                        e.status == DownloadStatus.PAUSED -> "已暂停"
                        e.status == DownloadStatus.QUEUED -> "等待下载"
                        else -> "已中断"
                    }
                    val movie = metadata[e.mediaGuid] ?: MediaItem(e.mediaGuid, e.title)
                    val group = if (collapse && e.status == DownloadStatus.DONE) movie.seasonKey?.let { seasons[it] } else null
                    if (group != null) {
                        val label = if (movie.seasonNumber > 0) "第 ${movie.seasonNumber} 季" else "已离线"
                        val count = group.distinctBy { it.mediaGuid }.size
                        MediaPosterCard(movie.copy(type = MediaType.SEASON, releaseDate = "", voteAverage = "",
                            title = movie.tvTitle.ifBlank { movie.parentTitle }.ifBlank { movie.title }),
                            modifier = Modifier.fillMaxWidth(), posterHeight = null,
                            offlineLabel = "$label · $count 集", onClick = {
                                if (searching) searchSeason = movie.seasonKey else openSeason = movie.seasonKey
                            })
                        return@items
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        key(revision) {
                            MediaPosterCard(item = movie, modifier = Modifier.fillMaxWidth(), posterHeight = null,
                                offlineLabel = if (versions[e.mediaGuid] == 1) status else "$status · ${formatFileSize(e.bytesTotal)}",
                                onClick = {
                                    if (managing) {
                                        if (pending.isEmpty() && !e.active) deleting = if (selected) deleting - e.id else deleting + e.id
                                    } else onOpenDetail(OfflineMedia.PREFIX + e.id)
                                })
                        }
                        if (e.status == DownloadStatus.DONE && e.sidecarIds.isNotEmpty()) {
                            SubtitleRepairAction(e, offline || !transferState.online, managing, repairs[e.id]) { repair(e) }
                        }
                        if (e.status != DownloadStatus.DONE && !managing) {
                            Box(Modifier.fillMaxWidth().height(4.dp).background(BrowseColors.glassStrong)) {
                                Box(Modifier.fillMaxWidth(e.fraction).fillMaxHeight().background(BrowseColors.brandBlue))
                            }
                            Text("${formatFileSize(e.bytesDone).ifBlank { "0 B" }} / ${formatFileSize(e.bytesTotal)}",
                                color = BrowseColors.textSecondary, fontSize = 13.sp)
                            if (e.message.isNotBlank()) Text(e.message, color = BrowseColors.textSecondary, fontSize = 13.sp)
                            TransferButton(e)
                        }
                    }
                }
            }
        }
        DeleteCacheDialog(pending, onCancel = { pending = emptyList() }) { count ->
            failed = count
            reset()
        }
    }
}

@Composable
private fun SubtitleRepairAction(
    entry: DownloadEntry, offline: Boolean, managing: Boolean, result: SubtitleRepair?, onRetry: () -> Unit,
) {
    val missing by produceState(false, entry.id, entry.updatedAt, entry.metadata) {
        value = withContext(Dispatchers.IO) { AppGraph.downloadStore.sidecars.missing(entry).isNotEmpty() }
    }
    if (!missing) return
    Text("有外挂字幕未保存", color = BrowseColors.textSecondary, fontSize = 14.sp)
    if (managing) return
    if (offline) {
        Text(SubtitleRepair.OFFLINE.message, color = BrowseColors.textSecondary, fontSize = 14.sp)
        return
    }
    result?.message?.takeIf { it.isNotEmpty() }?.let {
        Text(it, color = BrowseColors.textSecondary, fontSize = 14.sp)
    }
    if (result != SubtitleRepair.BUSY) DetailChip("补下字幕", false, onRetry)
}

@Composable
internal fun CachedLibrary(onOpen: (String) -> Unit, retry: (() -> Unit)?) {
    val catalog = AppGraph.posters?.catalog ?: return
    val revision by catalog.revision.collectAsStateWithLifecycle()
    val recent by produceState<List<MediaItem>?>(null, catalog, revision) {
        value = withContext(Dispatchers.IO) { catalog.recent() }
    }
    val all by AppGraph.downloadManager.entries.collectAsStateWithLifecycle()
    val completed = all.filter { OfflineMedia.owned(it) && it.status == DownloadStatus.DONE }
    val playable by produceState(emptyMap<String, DownloadEntry>(), completed) {
        value = withContext(Dispatchers.IO) {
            completed.filter { OfflineMedia.ready(it, AppGraph.downloadManager) }
                .sortedBy { it.positionUpdated }.associateBy { it.mediaGuid }
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = PageHorizontalPadding)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("离线浏览   ·   本机保存的影片资料", Modifier.weight(1f), color = BrowseColors.textSecondary, fontSize = 16.sp)
            if (retry != null) DetailChip("重新连接", false, retry)
        }
        val movies = recent
        if (movies == null) LoadingState()
        else if (movies.isEmpty()) Text("还没有本机资料，联网浏览片库后会自动保存", color = BrowseColors.textSecondary)
        else LazyVerticalGrid(columns = PosterColumns, modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(28.dp),
            contentPadding = PaddingValues(bottom = 32.dp)) {
            items(movies, key = { it.guid }) { movie ->
                val e = playable[movie.guid]
                MediaPosterCard(movie, onClick = {
                    onOpen(if (e != null) OfflineMedia.PREFIX + e.id else OfflineCatalog.INFO + movie.guid)
                }, modifier = Modifier.fillMaxWidth(), posterHeight = null,
                    offlineLabel = if (e != null) "已离线" else "仅资料")
            }
        }
    }
}
