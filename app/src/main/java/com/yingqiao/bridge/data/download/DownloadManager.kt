package com.yingqiao.bridge.data.download

import com.yingqiao.bridge.data.remote.FntvApi
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap

internal class IncompatibleOriginal : IllegalStateException("此片源与当前头显不兼容，无法离线缓存。")

internal class Segment(
    val url: String, val headers: Map<String, String>, val label: String,
    val localClient: OkHttpClient? = null, val onFailure: (() -> Unit)? = null,
) {
    fun newCall(fallback: OkHttpClient, request: Request): Call =
        (localClient ?: fallback).newCall(request)
}
internal class TransferTarget(val entry: DownloadEntry, val url: String, val headers: Map<String,String>,
                              val select: (() -> Segment)? = null)

/** A single writer per queue. Resolve each source immediately before it gets a slot. */
class DownloadManager(
    private val store: DownloadStore,
    client: OkHttpClient,
    private val offlineWaitMs: Long = 30 * 60_000L,
) {
    private val client = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val jobs = ConcurrentHashMap<String, Job>()
    private val repairing = ConcurrentHashMap.newKeySet<String>()
    private val calls = ConcurrentHashMap<String, Call>()
    internal val traffic = TransferGate()
    private class DeferredTransfer : CancellationException()
    private val slot = Semaphore(1)
    private val _entries = MutableStateFlow(store.recover())
    val entries = _entries.asStateFlow()
    private val _rate = MutableStateFlow<TransferRate?>(null)
    internal val rate = _rate.asStateFlow()
    val freeBytes get() = store.rootDir.usableSpace

    internal fun availableForPlayback(free: Long): Long =
        entries.value.fold(free.coerceAtLeast(0L)) { available, e ->
            if (e.status != DownloadStatus.QUEUED && e.status != DownloadStatus.DOWNLOADING) available
            else ((available - (e.bytesTotal - e.bytesDone).coerceAtLeast(0)).coerceAtLeast(0) -
                e.sidecarIds.size.toLong() * MAX_SUBTITLE_BYTES).coerceAtLeast(0)
        }

    internal fun start(entry: DownloadEntry, url: String, headers: Map<String, String> = emptyMap()) =
        enqueue(entry, {}) { TransferTarget(it, url, headers) }

    @Synchronized
    internal fun enqueue(
        entry: DownloadEntry,
        promote: () -> Unit,
        resolve: suspend (DownloadEntry) -> TransferTarget,
    ) {
        require(!entry.downloadBlocked && entry.storageVersion == 2 && entry.bytesTotal > 0)
        if (jobs.containsKey(entry.id) || store.complete(entry)) return
        // A profile recovery can race the user cancelling a previously deferred task.
        if (entry.resumePending && store.find(entry.id)?.resumePending != true) return
        check(!store.fileFor(entry).exists()) { "本地文件不完整，请删除后重新缓存" }
        val queued = entry.copy(status = DownloadStatus.QUEUED, bytesDone = store.resumeOffset(entry),
            resumePending = false, message = "")
        publish(queued)
        try {
            promote()
        } catch (e: Exception) {
            publish(queued.copy(status = DownloadStatus.PAUSED, resumePending = entry.resumePending,
                message = "后台服务未能启动，请在窗口内点继续"))
            return
        }
        schedule(queued, resolve)
    }

    /** Preflight every item before persisting a single batch or starting the foreground service. */
    @Synchronized
    internal fun enqueueBatch(
        entries: List<DownloadEntry>, promote: () -> Unit,
        resolve: suspend (DownloadEntry) -> TransferTarget,
    ) {
        require(entries.isNotEmpty() && entries.distinctBy { it.mediaGuid }.size == entries.size)
        require(entries.none { it.downloadBlocked })
        val now = System.currentTimeMillis()
        val queue = entries.mapIndexed { i, entry ->
            check(entry.storageVersion == 2 && entry.sourceId.isNotBlank() && !jobs.containsKey(entry.id))
            check(!store.fileFor(entry).exists() && !store.partFor(entry).exists())
            entry.copy(status = DownloadStatus.QUEUED, bytesDone = 0L, updatedAt = now + i,
                resumePending = false, message = "")
        }
        check(fitsBatch(queue, availableForPlayback(freeBytes))) { "空间不足，请减少集数或清理下载" }
        store.addBatch(queue)
        _entries.value = store.list()
        try {
            promote()
        } catch (e: Exception) {
            queue.forEach { publish(it.copy(status = DownloadStatus.PAUSED, message = "请在下载页继续")) }
            return
        }
        queue.forEach { schedule(it, resolve) }
    }

    private fun schedule(queued: DownloadEntry, resolve: suspend (DownloadEntry) -> TransferTarget) {
        val entry = queued
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                slot.withPermit {
                    val target = prepare(queued, resolve) ?: return@withPermit
                    ensureActive()
                    try { transfer(target) } finally { _rate.value = null }
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (blocked: IncompatibleOriginal) {
                ensureActive()
                publish(queued.copy(status = DownloadStatus.FAILED, message = blocked.message.orEmpty()))
            }
            catch (_: Exception) {
                ensureActive()
                publish(queued.copy(status = DownloadStatus.FAILED, message = "无法读取片源，请检查连接或重新登录"))
            }
        }
        jobs[entry.id] = job
        job.invokeOnCompletion { cause ->
            synchronized(this) {
                jobs.remove(entry.id, job)
                calls.remove(entry.id)
                val latest = store.find(entry.id) ?: return@synchronized
                if (latest.status in listOf(DownloadStatus.QUEUED, DownloadStatus.DOWNLOADING)) {
                    publish(latest.copy(bytesDone = store.resumeOffset(latest),
                        status = if (cause is CancellationException) DownloadStatus.PAUSED else DownloadStatus.FAILED,
                        resumePending = cause is DeferredTransfer,
                        message = if (cause is CancellationException) "" else "连接中断，可继续下载"))
                }
            }
        }
        job.start()
    }

    // A missing network and playback priority are not failed requests. Keep the writer and
    // queue order, but close the old socket and wait without polling or consuming retries.
    private suspend fun awaitPermit(entry: DownloadEntry): TransferGate.State {
        currentCoroutineContext().ensureActive()
        var state = traffic.state.value
        if (state.allowed) return state
        _rate.value = null
        while (!state.allowed) {
            publish(entry.copy(message = state.message))
            state = if (!state.online) {
                withTimeoutOrNull(offlineWaitMs) { traffic.state.first { it.online } } ?: run {
                    // Let the service stop after one outage, independent of queue length.
                    if (!traffic.state.value.online) {
                        deferAll()
                        throw DeferredTransfer()
                    }
                    traffic.state.value
                }
            } else traffic.state.first { it.allowed || !it.online }
        }
        publish(entry.copy(message = ""))
        return state
    }

    private suspend fun retryDelay(state: TransferGate.State, ms: Long) {
        withTimeoutOrNull(ms) { traffic.state.first { it != state } }
    }

    private suspend fun prepare(entry: DownloadEntry, resolve: suspend (DownloadEntry) -> TransferTarget): TransferTarget? {
        var failures = 0
        while (true) {
            val before = awaitPermit(entry)
            try { return resolve(entry) }
            catch (_: java.io.IOException) {
                currentCoroutineContext().ensureActive()
                if (before != traffic.state.value) {
                    failures = 0
                    continue
                }
                if (failures == 3) break
                publish(entry.copy(message = "等待片源连接 · ${failures+1}/3"))
                retryDelay(before, 1000L shl failures++)
            }
        }
        publish(entry.copy(status = DownloadStatus.PAUSED, resumePending = true,
            message = "网络中断，已保留进度，可重新连接后继续"))
        return null
    }

    private suspend fun transfer(source: TransferTarget) {
        val original = source.entry
        val meter = SpeedWindow()
        var lastUrl = ""
        var lastLocalClient: OkHttpClient? = null
        var entry = original.copy(status = DownloadStatus.DOWNLOADING)
        val file = store.partFor(entry)
        val target = store.fileFor(entry)
        val total = entry.bytesTotal
        var offset = store.resumeOffset(entry)
        var reason = "连接中断，可继续下载"
        try {
            publish(entry)
            require(offset <= total)
            val buffer = ByteArray(256 * 1024)
            var failures = 0
            var lastNetwork = -1L
            while (offset < total) {
                val permit = awaitPermit(entry.copy(bytesDone = offset))
                if (lastNetwork != permit.epoch) {
                    lastNetwork = permit.epoch
                    failures = 0
                    lastUrl = ""
                }
                if (freeBytes - 256L * 1024 * 1024 < total - offset) {
                    reason = "空间不足，请留出至少 256 MB 余量"
                    error(reason)
                }
                val segment = source.select?.invoke() ?: Segment(source.url, source.headers, "直连")
                val changing = lastUrl != segment.url || lastLocalClient !== segment.localClient
                // Some fnOS ranges carry neither a strong ETag nor Last-Modified. Validate an
                // overlap before appending across a network, client or source change.
                val comparePrefix = changing && entry.validator.isBlank() &&
                    (segment.localClient != null || lastLocalClient != null || offset >= 65536L)
                val begin = if (comparePrefix) (offset - 65536L).coerceAtLeast(0L) else offset
                val requestEnd = minOf(begin + 16L * 1024 * 1024, total)
                if (changing) {
                    lastUrl = segment.url
                    lastLocalClient = segment.localClient
                    meter.reset(System.nanoTime(), offset)
                    _rate.value = TransferRate(entry.id, segment.label, 0.0, total-offset)
                }
                val request = Request.Builder().url(segment.url).apply {
                    segment.headers.forEach { (k,v) -> header(k,v) }
                    header("Accept-Encoding", "identity")
                    header("Range", "bytes=$begin-${requestEnd - 1}")
                    if (offset > 0 && entry.validator.isNotBlank()) header("If-Range", entry.validator)
                }.build()
                val call = segment.newCall(client, request)
                if (!traffic.begin(call, permit.epoch, playback = false)) {
                    lastUrl = ""
                    _rate.value = null
                    continue
                }
                calls[entry.id] = call
                try {
                    currentCoroutineContext().ensureActive()
                    call.execute().use { res ->
                        if (segment.onFailure != null && res.code != 206 && (segment.localClient != null || res.code != 200 || offset != 0L))
                            throw java.io.IOException("direct media unavailable")
                        if (res.code in setOf(408, 429, 500, 502, 503, 504)) {
                            reason = "服务器暂时不可用，可继续下载"
                            throw java.io.IOException("temporary response")
                        }
                        if (res.code != 200 && res.code != 206) {
                            reason = "服务器返回 HTTP ${res.code}，请检查连接与读取权限"
                            error(reason)
                        }
                        reason = "片源或长度已变化，请删除后重新缓存"
                        val body = checkNotNull(res.body)
                        val mime = body.contentType()?.toString().orEmpty().lowercase()
                        check(!mime.startsWith("text/") && "json" !in mime && "mpegurl" !in mime)
                        val validator = res.header("ETag")?.takeUnless { it.startsWith("W/") }
                            ?: res.header("Last-Modified").orEmpty()
                        if (offset > 0 && entry.validator.isNotEmpty()) check(entry.validator == validator)
                        val end = if (res.code == 206) {
                            val range = requireNotNull(Regex("""bytes (\d+)-(\d+)/(\d+)""")
                                .matchEntire(res.header("Content-Range").orEmpty()))
                            val (first, last, size) = range.destructured
                            check(first.toLong() == begin && size.toLong() == total && last.toLong() in offset until requestEnd)
                            last.toLong() + 1
                        } else {
                            check(offset == 0L && body.contentLength() == total)
                            // Without Range support, yielding this socket would strand the partial file.
                            traffic.keepUntilNetworkChange(call)
                            total
                        }
                        check(body.contentLength() == -1L || body.contentLength() == end - begin)
                        val input = body.byteStream()
                        if (begin < offset) {
                            val local = ByteArray((offset - begin).toInt())
                            RandomAccessFile(file, "r").use { prior ->
                                prior.seek(begin)
                                prior.readFully(local)
                            }
                            val remote = ByteArray(local.size)
                            java.io.DataInputStream(input).readFully(remote)
                            check(local.contentEquals(remote))
                            currentCoroutineContext().ensureActive()
                        }
                        reason = "传输中断，可继续下载"
                        entry = entry.copy(validator = validator, bytesDone = offset)
                        publish(entry)
                        RandomAccessFile(file, "rw").use { out ->
                            out.setLength(offset)
                            out.seek(offset)
                            input.use {
                                while (offset < end) {
                                    currentCoroutineContext().ensureActive()
                                    val n = input.read(buffer, 0, minOf(buffer.size.toLong(), end-offset).toInt())
                                    if (n <= 0) throw java.io.EOFException()
                                    out.write(buffer, 0, n)
                                    offset += n
                                    if (meter.reportDue(System.nanoTime(), offset)) {
                                        _rate.value = TransferRate(entry.id, segment.label, meter.speed, total-offset)
                                        publish(entry.copy(bytesDone = offset))
                                    }
                                }
                            }
                        }
                    }
                    failures = 0
                } catch (io: java.io.IOException) {
                    currentCoroutineContext().ensureActive()
                    lastUrl = ""
                    _rate.value = null
                    offset = store.resumeOffset(entry)
                    if (call.isCanceled() || permit.epoch != traffic.state.value.epoch) {
                        publish(entry.copy(bytesDone = offset))
                        continue
                    }
                    if (segment.onFailure != null && io !is java.io.FileNotFoundException) {
                        segment.onFailure.invoke()
                        if (++failures <= 9) continue
                    }
                    if (io is javax.net.ssl.SSLException || io is java.io.FileNotFoundException) throw io
                    if (++failures > 9) {
                        publish(entry.copy(status = DownloadStatus.PAUSED, bytesDone = store.resumeOffset(entry),
                            message = "网络中断，可手动继续或在下次启动时恢复", resumePending = true))
                        return
                    }
                    publish(entry.copy(bytesDone = offset, message = "连接中断，等待恢复 · $failures/9"))
                    retryDelay(permit, minOf(60000L, 1000L shl (failures - 1)))
                } finally {
                    traffic.end(call)
                    calls.remove(entry.id, call)
                }
            }
            currentCoroutineContext().ensureActive()
            reason = "缓存文件校验失败"
            check(file.length() == total && !target.exists() && file.renameTo(target) && store.complete(entry))
            publish(entry.copy(bytesDone = total, status = DownloadStatus.DONE))
        } catch (cancel: CancellationException) { throw cancel }
        catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            publish(entry.copy(status = DownloadStatus.FAILED, bytesDone = store.resumeOffset(entry), message = reason))
        }
    }

    @Synchronized fun pause(id: String) {
        store.find(id)?.takeIf { it.resumePending }?.let { publish(it.copy(resumePending = false, message = "")) }
        jobs[id]?.cancel()
        calls[id]?.cancel()
    }
    @Synchronized internal fun deferAll() {
        jobs.values.toList().forEach { it.cancel(DeferredTransfer()) }
        calls.values.forEach { it.cancel() }
    }
    @Synchronized fun pauseAll() {
        (jobs.keys.toList() + entries.value.filter { it.resumePending }.map { it.id }).distinct().forEach(::pause)
    }

    /** Repair is never a media transfer. Don't hold the queue lock during a request or parsing. */
    internal suspend fun repairSubtitles(
        expected: DownloadEntry,
        connected: () -> Boolean,
        list: suspend () -> FntvApi.StreamList,
        fetch: suspend (String) -> String?,
    ): SubtitleRepair {
        if (!repairing.add(expected.id)) return SubtitleRepair.BUSY
        try {
            var current = matchingCopy(expected) ?: return SubtitleRepair.UNAVAILABLE
            val missing = store.sidecars.missing(current)
            if (missing.isEmpty()) return SubtitleRepair.COMPLETE
            if (!connected()) return SubtitleRepair.OFFLINE
            val streams = list()
            if (streams.downloadFile(current) == null) return SubtitleRepair.UNAVAILABLE
            val candidates = streams.subtitleStreams.filter { it.guid in missing }
                .groupBy { it.guid }.values.mapNotNull { it.singleOrNull() }
                .filter { it.mediaGuid == current.sourceId || (it.mediaGuid.isBlank() && streams.singleFile) }
                .downloadableText()
            for (track in candidates) {
                currentCoroutineContext().ensureActive()
                if (!connected()) return SubtitleRepair.OFFLINE
                current = matchingCopy(current) ?: return SubtitleRepair.UNAVAILABLE
                val bytes = if (store.sidecars.exists(current, track.guid)) null
                    else store.sidecars.fetchText(track.guid, fetch) ?: continue
                currentCoroutineContext().ensureActive()
                // Deletion, a new download and a position update can all race the request.
                synchronized(this) {
                    val latest = matchingCopy(current) ?: return SubtitleRepair.UNAVAILABLE
                    if (!connected()) return SubtitleRepair.OFFLINE
                    val merged = latest.withSidecar(track)
                    if (bytes != null && !store.sidecars.write(merged, track.guid, bytes)) return SubtitleRepair.FAILED
                    current = merged.copy(updatedAt = maxOf(latest.updatedAt + 1, System.currentTimeMillis()))
                    store.upsert(current)
                    _entries.value = store.list()
                }
            }
            return when {
                store.sidecars.missing(current).isEmpty() -> SubtitleRepair.COMPLETE
                candidates.size < missing.size -> SubtitleRepair.UNAVAILABLE
                else -> SubtitleRepair.FAILED
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: java.io.IOException) {
            return SubtitleRepair.OFFLINE
        } catch (_: Exception) {
            return SubtitleRepair.FAILED
        } finally {
            repairing.remove(expected.id)
        }
    }

    private fun matchingCopy(expected: DownloadEntry): DownloadEntry? =
        store.find(expected.id)?.takeIf { current ->
            current.copy(positionSec = expected.positionSec, positionUpdated = expected.positionUpdated) == expected &&
                localFileOrNull(current) != null
        }

    @Synchronized internal fun delete(expected: DownloadEntry) {
        val current = checkNotNull(store.find(expected.id))
        check(current.storageVersion == 2 && current.sourceId.isNotBlank())
        check(current.status != DownloadStatus.DOWNLOADING && current.status != DownloadStatus.QUEUED &&
            !jobs.containsKey(current.id)) { "请先暂停下载" }
        // Playback can update position while the prompt is open, but a replacement file must be reconfirmed.
        check(current.copy(positionSec = expected.positionSec, positionUpdated = expected.positionUpdated) == expected) { "缓存已变化，请重新选择" }
        store.remove(current.id)
        _entries.value = store.list()
    }
    @Synchronized private fun publish(entry: DownloadEntry) {
        store.upsert(entry.copy(updatedAt = System.currentTimeMillis()))
        _entries.value = store.list()
    }
    @Synchronized fun savePosition(id: String, seconds: Int) {
        store.savePosition(id, seconds)
        _entries.value = store.list()
    }
    fun localFileOrNull(entry: DownloadEntry): File? = store.fileFor(entry).takeIf {
        entry.storageVersion == 2 && entry.status == DownloadStatus.DONE && store.complete(entry)
    }
}
