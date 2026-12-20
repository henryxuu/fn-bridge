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
    private data class Report(val seconds: Int, val time: Long, val write: Job, val file: String)
    private val reports = mutableMapOf<Pair<String?, String>, Report>()

    private fun Report.isCurrent(now: Long) = !write.isCompleted || now - time < 15_000L

    fun recentPosition(guid: String, file: String = ""): Int? =
        reports[session() to guid]?.takeIf { (file.isBlank() || file == it.file) && it.isCurrent(nowMs()) }?.seconds

    fun submit(guid: String, seconds: Int, file: String = "", send: suspend () -> Unit): Job {
        val now = nowMs()
        reports.entries.removeAll { !it.value.isCurrent(now) }
        val owner = session()
        val key = owner to guid
        val previous = reports[key]?.write
        val write = scope.launch {
            previous?.join()
            if (owner == session()) send()
        }
        reports[key] = Report(seconds, now, write, file)
        return write
    }
}
