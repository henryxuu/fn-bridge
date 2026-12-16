package com.yingqiao.bridge.data.download

import java.util.Locale
import kotlin.math.ceil

internal data class TransferRate(val id: String, val line: String, val speed: Double, val remaining: Long) {
    fun description(): String {
        if (speed <= 0) return "$line  ·  正在测速"
        val rate = if (speed >= 1_000_000) String.format(Locale.ROOT, "%.1f MB/s", speed / 1_000_000)
            else "${(speed / 1000).toInt().coerceAtLeast(1)} KB/s"
        val seconds = ceil(remaining / speed).toLong()
        val eta = when {
            seconds >= 3600 -> "${seconds/3600} 小时 ${seconds%3600/60} 分钟"
            seconds >= 60 -> "${seconds/60} 分钟"
            else -> "${seconds.coerceAtLeast(1)} 秒"
        }
        return "$line  ·  $rate  ·  约剩 $eta"
    }
}

/** A new connection never inherits the previous link's throughput or pre-resume bytes. */
internal class SpeedWindow {
    private var at = 0L
    private var reportedAt = 0L
    private var initial = 0L
    var speed = 0.0
        private set
    fun reset(now: Long, offset: Long) {
        reportedAt = now
        at = now
        initial = offset
        speed = 0.0
    }
    // Fast LAN ranges may take less than one UI tick. Carry the clock across range boundaries.
    fun reportDue(now: Long, offset: Long): Boolean {
        if (now - reportedAt < 600_000_000L) return false
        reportedAt = now
        sample(now, offset)
        return true
    }
    fun sample(now: Long, offset: Long) {
        if (offset < initial) { reset(now, offset); return }
        if (now - at < 1_000_000_000L) return
        val instant = (offset - initial) * 1e9 / (now - at)
        speed = if (speed <= 0) instant else speed * 0.75 + instant * 0.25
        at = now
        initial = offset
    }
}
