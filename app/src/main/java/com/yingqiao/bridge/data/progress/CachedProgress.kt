package com.yingqiao.bridge.data.progress

import com.yingqiao.bridge.data.download.DownloadEntry
import com.yingqiao.bridge.data.download.DownloadManager
import com.yingqiao.bridge.data.download.DownloadStatus
import com.yingqiao.bridge.data.download.OfflineMedia
import com.yingqiao.bridge.domain.model.AccountConfig
import com.yingqiao.bridge.platform.AppGraph
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

internal data class ResumeTarget(val mark: Bookmark, val cacheId: String?)

internal class CachedProgress(
    directory: File,
    private val downloads: DownloadManager,
    private val account: () -> AccountConfig? = AppGraph::currentAccount,
    private val remote: () -> ProgressRemote? = { SessionProgress.current() },
    private val playing: () -> String? = { AppGraph.playerController.state.value.plan?.itemGuid },
) {
    val book = ProgressBook(directory)
    val writer = Dispatchers.IO.limitedParallelism(1)
    private fun cache(key: ProgressKey) = downloads.entries.value.firstOrNull {
        it.id == key.id && it.mediaGuid == key.item && it.sourceId == key.file && it.status == DownloadStatus.DONE
    }

    private val sync = ProgressSync(book, { cache(it) != null }) { key, seconds ->
        val entry = cache(key)
        if (entry != null && entry.positionSec != seconds) downloads.savePosition(key.id, seconds)
    }

    private fun mark(entry: DownloadEntry): Bookmark {
        val key = ProgressKey.from(entry)
        return book.get(key) ?: Bookmark(key, entry.positionSec,
            runCatching { JSONObject(entry.metadata).optInt("duration") }.getOrDefault(0).coerceAtLeast(0))
    }

    /** Network changes update the library only. Never seek or replace the active player here. */
    suspend fun refresh(account: AccountConfig, ids: Set<String>, pendingOnly: Boolean = false) {
        val service = remote() ?: return
        val pending = book.list().filter { it.pending && it.key.belongsTo(account) }
        val cached = if (pendingOnly) emptyList() else downloads.entries.value.filter {
            it.id in ids && it.status == DownloadStatus.DONE && it.belongsTo(account.cacheServer, account.cacheUser)
        }.map(::mark)
        for (record in (pending + cached).distinctBy { it.key }) {
            currentCoroutineContext().ensureActive()
            if (!service.active(record.key)) break
            // A paused player still owns its original baseline. Do not silently
            // rebase it on a second device's seek until the viewer leaves it.
            val activeId = OfflineMedia.PREFIX + record.key.id
            if (!record.pending && playing() == activeId) continue
            sync.reconcile(record, service, canPull = { playing() != activeId })
        }
    }

    /** Called in order by the player's single local writer, including the final stop report. */
    fun remember(id: String, position: Int, duration: Int, ended: Boolean): Bookmark? {
        val entry = downloads.entries.value.firstOrNull { it.id == id && it.status == DownloadStatus.DONE }
            ?: return null
        val key = ProgressKey.from(entry)
        sync.remember(key, position, duration, ended, previousPosition = entry.positionSec)
        return book.get(key)?.takeIf { it.pending }
    }

    suspend fun upload(mark: Bookmark) {
        if (book.get(mark.key) == mark) sync.reconcile(mark, remote())
    }

    fun saveFallback(id: String, seconds: Int) = downloads.savePosition(id, seconds)

    /** Also matches a deleted copy with a pending position when opening its online detail. */
    fun target(item: String, file: String): ResumeTarget? {
        val owner = account() ?: return null
        val explicit = item.startsWith(OfflineMedia.PREFIX)
        val id = item.removePrefix(OfflineMedia.PREFIX)
        val available = downloads.entries.value.filter {
            it.status == DownloadStatus.DONE && it.belongsTo(owner.cacheServer, owner.cacheUser) &&
                (if (explicit) it.id == id else it.mediaGuid == item && (file.isBlank() || it.sourceId == file))
        }
        val entry = available.singleOrNull()
        if (entry != null && (explicit || OfflineMedia.ready(entry, downloads))) {
            return ResumeTarget(mark(entry), entry.id)
        }
        if (explicit || available.size > 1) return null
        // A missing or damaged copy still has the same unsent history as a deleted one.
        val pending = book.list().singleOrNull {
            it.pending && it.base != null && it.key.item == item &&
                (file.isBlank() || it.key.file == file) && (entry == null || it.key.id == entry.id) &&
                it.key.belongsTo(owner)
        } ?: return null
        return ResumeTarget(pending, null)
    }

    suspend fun resume(target: ResumeTarget, choose: suspend (ResumeConflict) -> Boolean): Int {
        val service = remote()
        var result = withContext(Dispatchers.IO) {
            // Unreachable NAS with Wi-Fi still connected must not block local playback.
            withTimeoutOrNull(3500) { sync.reconcile(target.mark, service) }
                ?: ResumeResult(book.get(target.mark.key)?.local ?: target.mark.local)
        }
        while (true) {
            val conflict = result.conflict
            if (conflict == null) {
                if (target.cacheId == null && (!result.verified || book.get(target.mark.key)?.pending == true)) {
                    // Protect a deleted copy's unsynced history from the normal online reporter.
                    error("暂时无法核对这份文件的续播位置，已保留观看进度，请稍后重试")
                }
                return result.seconds
            }
            val takeLocal = choose(conflict)
            result = withContext(Dispatchers.IO) {
                sync.reconcile(conflict.mark, service, conflict, takeLocal)
            }
        }
    }
}
