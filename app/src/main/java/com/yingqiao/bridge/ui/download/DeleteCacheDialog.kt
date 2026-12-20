package com.yingqiao.bridge.ui.download

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.dialog
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.yingqiao.bridge.data.download.DownloadEntry
import com.yingqiao.bridge.data.download.OfflineMedia
import com.yingqiao.bridge.platform.AppGraph
import com.yingqiao.bridge.ui.common.formatFileSize
import com.yingqiao.bridge.ui.theme.BrowseColors
import com.yingqiao.bridge.ui.theme.menuSurface
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Keep a fixed selection while the underlying download list changes. */
@Composable
internal fun DeleteCacheDialog(
    entries: List<DownloadEntry>,
    onCancel: () -> Unit,
    onResult: (failed: Int) -> Unit,
) {
    if (entries.isEmpty()) return
    val book = AppGraph.cachedProgress.book
    val pending by book.pending.collectAsState()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val dismiss = { if (!busy) onCancel() }
    if (LocalOnBackPressedDispatcherOwner.current != null) BackHandler { dismiss() }
    Box(Modifier.fillMaxSize().semantics { dialog() }, contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxSize().background(BrowseColors.scrim).clickable(enabled = !busy, onClick = dismiss))
        Column(
            Modifier.padding(24.dp).widthIn(max = 510.dp).fillMaxWidth().menuSurface()
                .clickable(enabled = false) {}.padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(if (entries.size == 1) "删除本机缓存？" else "删除 ${entries.size} 项本机缓存？",
                color = BrowseColors.textPrimary, fontSize = 23.sp, fontWeight = FontWeight.SemiBold)
            Column(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 210.dp)
                .verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                entries.forEach { entry ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(entry.title, color = BrowseColors.textPrimary, fontSize = 18.sp,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (entry.fileName.isNotBlank()) Text(entry.fileName, color = BrowseColors.textSecondary,
                            fontSize = 14.sp, lineHeight = 20.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            val size = formatFileSize(entries.sumOf { it.bytesDone }).ifBlank { "0 B" }
            Text("预计释放 $size。仅删除所选版本的本机文件和字幕，NAS 原片不受影响。",
                color = BrowseColors.textSecondary, fontSize = 16.sp, lineHeight = 24.sp)
            if (entries.any { it.id in pending }) {
                Text("未同步的观看进度将保留，联网后自动同步。",
                    color = BrowseColors.textSecondary, fontSize = 16.sp, lineHeight = 24.sp)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                DialogAction("取消", Modifier.weight(1f), false, !busy, dismiss)
                DialogAction(if (busy) "正在删除…" else "确认删除", Modifier.weight(1f), true, !busy) {
                    if (busy) return@DialogAction
                    busy = true
                    scope.launch {
                        val failed = withContext(AppGraph.cachedProgress.writer) {
                            entries.count { entry ->
                                runCatching {
                                    check(OfflineMedia.owned(entry))
                                    AppGraph.downloadManager.delete(entry)
                                    book.removeIfSynced(com.yingqiao.bridge.data.progress.ProgressKey.from(entry))
                                }.isFailure
                            }
                        }
                        onResult(failed)
                    }
                }
            }
        }
    }
}

@Composable
private fun DialogAction(label: String, modifier: Modifier, destructive: Boolean, enabled: Boolean, action: () -> Unit) {
    Box(modifier.height(52.dp).clip(RoundedCornerShape(26.dp))
        .background(if (destructive) BrowseColors.danger.copy(alpha = 0.14f) else BrowseColors.surfaceControl)
        .spatialHoverEffect().clickable(enabled = enabled, role = Role.Button, onClick = action),
        contentAlignment = Alignment.Center) {
        Text(label, color = if (destructive) BrowseColors.danger else BrowseColors.textPrimary,
            fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    }
}
