package com.yingqiao.bridge.ui.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Accessed on the player thread. A fast A → B → A can happen before the NAS
 * commits the first update. Only writes for the same account and item wait
 * for each other, so a slow report never delays opening the next stream.
 */
internal class OnlinePlaybackReports(
    private val scope: CoroutineScope,
    private val nowMs: () -> Long,
    private val session: () -> String?,
) {
    private data class Report(val seconds: Int, val time: Long, val write: Job)
    private class ItemReports {
        val byFile = mutableMapOf<String, Report>()
        var lastWrite: Job? = null
    }
    private val reports = mutableMapOf<Pair<String?, String>, ItemReports>()

    private fun Report.isCurrent(now: Long) = !write.isCompleted || now - time < 15_000L

    fun recentPosition(guid: String, file: String = ""): Int? =
        reports[session() to guid]?.byFile?.get(file)?.takeIf { it.isCurrent(nowMs()) }?.seconds

    // Snapshot on the player thread. Only the repository knows which file a
    // recent card or episode without an explicit file ID will actually open.
    fun recentPositions(guid: String): Map<String, Int> {
        val item = reports[session() to guid] ?: return emptyMap()
        val now = nowMs()
        return item.byFile.filterValues { it.isCurrent(now) }.mapValues { it.value.seconds }
    }

    fun submit(guid: String, seconds: Int, file: String = "", send: suspend () -> Unit): Job {
        val now = nowMs()
        reports.values.removeAll { item ->
            item.byFile.values.removeAll { !it.isCurrent(now) }
            item.byFile.isEmpty()
        }
        val owner = session()
        val item = reports.getOrPut(owner to guid) { ItemReports() }
        val previous = item.lastWrite
        val write = scope.launch {
            previous?.join()
            if (owner == session()) send()
        }
        item.lastWrite = write
        item.byFile[file] = Report(seconds, now, write)
        return write
    }
}
