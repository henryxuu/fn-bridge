package com.yingqiao.bridge.data.remote

import com.yingqiao.bridge.data.download.Segment
import com.yingqiao.bridge.data.download.TransferGate
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

internal class BypassWindow : IOException("临时预读不可用")
private class NetworkTimeout : IOException("网络中断，请重新播放")
private class BadMedia : IOException("片源或范围已变化")

/** The prefix is a read-only hint. Its length is the published, written byte count. */
internal class SavedPrefix(val file: File, val size: Long, val validator: String)
internal data class WindowInfo(
    val label: String, val ahead: Long, val limit: Long,
    val averageBps: Long, val receivedBps: Long, val needsNetwork: Boolean,
) {
    val aheadMs: Long get() = if (averageBps > 0) ahead * 8000L / averageBps else 0L
}

/** Only count time inside network reads, including time to first byte. Never measure a disk hit
 * or a full prefetch window sitting idle as available bandwidth. All calls run under the window lock. */
internal class RangeMeter {
    private var key = ""
    private var epoch = -1L
    private var since = 0L
    private var elapsed = 0L
    private var bytes = 0L
    private var speed = 0.0
    private var lastRead = 0L

    fun begin(source: String, network: Long, now: Long) {
        if (source != key || epoch != network || now - lastRead > 15_000_000_000L) {
            clear()
            key = source
            epoch = network
        }
        since = now
    }

    fun clear() {
        speed = 0.0
        elapsed = 0L
        bytes = 0L
        lastRead = 0L
    }

    fun sample(n: Int, now: Long) {
        bytes += n
        elapsed += (now - since).coerceAtLeast(0L)
        lastRead = now
        since = now
        if (elapsed < 1_000_000_000L) return
        val bps = bytes * 8e9 / elapsed
        speed = if (speed == 0.0) bps else 0.7 * speed + 0.3 * bps
        elapsed = 0L
        bytes = 0L
    }

    fun rate(now: Long, network: Long) =
        if (network == epoch && now - lastRead < 15_000_000_000L) speed.toLong() else 0L
}

/**
 * A single progressive stream. One writer issues finite ranges and publishes bytes immediately.
 * Media3 can reopen or seek repeatedly. A session owns its file until the player is released.
 */
internal class PlaybackWindow(
    directory: File,
    val total: Long,
    duration: Int,
    client: OkHttpClient,
    private val route: () -> Segment,
    private val prefix: () -> SavedPrefix? = { null },
    private val space: () -> Long = { directory.usableSpace },
    private val aheadLimit: Long = lookAhead(total, duration),
    private val chunkSize: Long = 4 * MIB,
    private val traffic: TransferGate = TransferGate(),
) : Closeable {
    companion object {
        const val MIB = 1024L * 1024
        // About 90 s at average bitrate. Reserve up to 1/3 more for short backward seeks.
        fun lookAhead(total: Long, seconds: Int): Long {
            val desired = if (seconds > 0) (total.toDouble() / seconds * 90).toLong() else 128 * MIB
            return desired.coerceIn(32 * MIB, 384 * MIB).coerceAtMost(total)
        }
    }

    private val meter = RangeMeter()
    private val mediaRate = if (duration > 0) (total.toDouble() * 8 / duration).toLong() else 0L
    private val capacity = minOf(total, aheadLimit + aheadLimit / 3)
    private val lock = Object()
    private var start = 0L
    private var end = 0L
    private var head = 0L
    private var generation = 0L
    private var active: Call? = null
    private var closed = false
    private var failed: IOException? = null
    private var line = "准备预读"
    private var validator: String? = null
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()
    private val disk: RandomAccessFile
    private val worker: Thread

    init {
        require(total > 0 && aheadLimit in 1..384*MIB && chunkSize > 0)
        if (space() < capacity + 1024*MIB) throw BypassWindow()
        // Unlink before the first byte. Linux reclaims everything on close, including process death.
        val temp = File.createTempFile("fn-window-", ".tmp", directory)
        try {
            disk = RandomAccessFile(temp, "rw")
            if (!temp.delete()) {
                disk.close()
                throw BypassWindow()
            }
        } finally { if (temp.exists()) temp.delete() }
        worker = thread(name = "FN-ReadAhead", isDaemon = true) { pump() }
    }

    private var requested = false
    private data class Fetch(val epoch: Long, val offset: Long, val count: Long)

    fun info(): WindowInfo = synchronized(lock) {
        val state = traffic.state.value
        WindowInfo(line, end - head, capacity, mediaRate, meter.rate(System.nanoTime(), state.epoch),
            active != null && state.online && end < total)
    }

    fun readAt(position: Long, dst: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (position == total) return -1
        if (position !in 0 until total) throw EOFException()
        synchronized(lock) {
            if (closed) throw InterruptedIOException()
            if (position !in start..end) {
                generation++
                meter.clear()
                active?.cancel()
                start = position
                end = position
            }
            requested = true
            head = position
            lock.notifyAll()
            while (position == end && !closed) {
                failed?.let { throw it }
                try { lock.wait() } catch (_: InterruptedException) { throw InterruptedIOException() }
            }
            if (closed || position !in start until end) throw InterruptedIOException()
            val slot = position % capacity
            val n = minOf(length.toLong(), end-position, capacity-slot).toInt()
            try {
                disk.seek(slot)
                disk.readFully(dst, offset, n)
            } catch (_: IOException) { throw BypassWindow() }
            head += n
            lock.notifyAll()
            return n
        }
    }

    private fun next(): Fetch? {
        synchronized(lock) {
            while (!closed) {
                val room = aheadLimit - (end - head)
                val n = minOf(total - end, chunkSize, aheadLimit)
                if (requested && n > 0 && room >= n) return Fetch(generation, end, n)
                lock.wait()
            }
            return null
        }
    }

    private fun append(f: Fetch, data: ByteArray, count: Int, network: Boolean = false) {
        synchronized(lock) {
            if (closed || generation != f.epoch) throw InterruptedIOException()
            if (network) meter.sample(count, System.nanoTime())
            val slot = end % capacity
            val first = minOf(count.toLong(), capacity-slot).toInt()
            try {
                disk.seek(slot)
                disk.write(data, 0, first)
                if (count > first) {
                    disk.seek(0)
                    disk.write(data, first, count-first)
                }
            } catch (_: IOException) { throw BypassWindow() }
            end += count
            start = maxOf(start, end-capacity)
            lock.notifyAll()
        }
    }

    private fun pump() {
        val buf = ByteArray(128 * 1024)
        var errors = 0
        try {
            while (true) {
                val job = next() ?: return
                if (space() < 1024*MIB) throw BypassWindow()
                val epoch = traffic.state.value.epoch
                try {
                    if (!fromLocal(job, buf)) fromNetwork(job, buf, epoch)
                    errors = 0
                } catch (e: IOException) {
                    synchronized(lock) {
                        if (closed) return
                        if (generation == job.epoch) {
                            if (e is BadMedia || e is NetworkTimeout || e is BypassWindow || e is javax.net.ssl.SSLException) throw e
                            if (traffic.state.value.epoch != epoch) {
                                errors = 0
                                return@synchronized
                            }
                            if (end > job.offset) errors = 0
                            // A disconnect can outlast several fast retries. Let playable bytes
                            // drain before failing a consumer, with bounded backoff throughout.
                            if (++errors > 6 && end <= head) throw e
                            line = "等待网络"
                            val until = System.nanoTime() + minOf(4_000_000_000L,
                                200_000_000L shl minOf(errors-1, 5))
                            while (!closed && generation == job.epoch) {
                                val left = until - System.nanoTime()
                                if (left <= 0) break
                                lock.wait(maxOf(1L, left / 1_000_000))
                            }
                        } else errors = 0
                    }
                }
            }
        } catch (e: Exception) {
            synchronized(lock) {
                if (!closed) {
                    failed = e as? IOException ?: IOException("临时预读中断", e)
                    lock.notifyAll()
                }
            }
        }
    }

    private fun fromLocal(f: Fetch, buf: ByteArray): Boolean {
        val copy = prefix() ?: return false
        if (copy.size <= f.offset || copy.size > total || (validator != null && validator != copy.validator)) return false
        val src = try { RandomAccessFile(copy.file, "r") } catch (_: IOException) { return false }
        src.use {
            if (it.length() < copy.size) return false
            it.seek(f.offset)
            synchronized(lock) {
                if (closed || generation != f.epoch) throw InterruptedIOException()
                meter.clear()
                line = "本机下载"
                validator = copy.validator
            }
            var left = minOf(f.count, copy.size-f.offset)
            while (left > 0) {
                val n = it.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                if (n <= 0) throw EOFException()
                append(f, buf, n)
                left -= n
            }
        }
        return true
    }

    private fun fromNetwork(f: Fetch, buf: ByteArray, epoch: Long) {
        if (!traffic.state.value.online) {
            // Already buffered bytes stay playable. Wait for reconnection without hitting the server.
            synchronized(lock) {
                line = "等待网络恢复"
                val deadline = System.nanoTime() + 120_000_000_000L
                while (!closed && generation == f.epoch && !traffic.state.value.online) {
                    if (System.nanoTime() >= deadline) throw NetworkTimeout()
                    lock.wait(500L)
                }
                if (closed || generation != f.epoch) throw InterruptedIOException()
                return
            }
        }
        val source = route()
        val request = Request.Builder().url(source.url).apply {
            source.headers.forEach { (k, v) -> header(k, v) }
            header("Accept-Encoding", "identity")
            header("Range", "bytes=${f.offset}-${f.offset + f.count - 1}")
            validator?.takeIf { it.isNotBlank() }?.let { header("If-Range", it) }
        }.build()
        val call = source.newCall(http, request)
        synchronized(lock) {
            if (closed || generation != f.epoch) throw InterruptedIOException()
            if (!traffic.begin(call, epoch, playback = true)) return
            active = call
            line = source.label
            meter.begin(source.label, epoch, System.nanoTime())
        }
        try {
            call.execute().use { res ->
                if (res.code == 200 && !validator.isNullOrBlank()) throw BadMedia()
                if (res.code != 206) {
                    if (source.onFailure != null) throw IOException("直连暂不可用")
                    if (res.code == 200 && f.offset == 0L) throw BypassWindow()
                    if (res.code in 500..599 || res.code == 408 || res.code == 429) throw IOException("稍后重试")
                    throw BadMedia()
                }
                val body = res.body ?: throw BadMedia()
                val mime = body.contentType()?.toString().orEmpty().lowercase()
                val range = Regex("""bytes (\d+)-(\d+)/(\d+)""").matchEntire(res.header("Content-Range").orEmpty())
                    ?.groupValues ?: throw BadMedia()
                val last = range[2].toLongOrNull() ?: throw BadMedia()
                if (range[1].toLongOrNull() != f.offset || range[3].toLongOrNull() != total ||
                    last !in f.offset until (f.offset+f.count) || mime.startsWith("text/") ||
                    "json" in mime || "mpegurl" in mime) throw BadMedia()
                var left = last + 1 - f.offset
                if (body.contentLength() >= 0 && body.contentLength() != left) throw BadMedia()
                val tag = res.header("ETag")?.takeUnless { it.startsWith("W/") } ?: res.header("Last-Modified").orEmpty()
                synchronized(lock) {
                    if (closed || generation != f.epoch) throw InterruptedIOException()
                    if (validator != null && validator != tag) throw BadMedia()
                    validator = tag
                }
                val input = body.byteStream()
                while (left > 0) {
                    val read = input.read(buf, 0, minOf(left,buf.size.toLong()).toInt())
                    if (read <= 0) throw EOFException()
                    append(f, buf, read, network = true)
                    left -= read
                }
            }
        } catch (e: IOException) {
            if (source.onFailure == null || e is BypassWindow || e is BadMedia || call.isCanceled()) throw e
            source.onFailure.invoke()
            throw IOException("重新选择播放线路")
        } finally {
            traffic.end(call)
            synchronized(lock) { active = null }
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            active?.cancel()
            lock.notifyAll()
            runCatching { disk.close() }
        }
        worker.interrupt()
    }
}
