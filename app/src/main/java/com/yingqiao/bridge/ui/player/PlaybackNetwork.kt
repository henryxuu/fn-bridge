package com.yingqiao.bridge.ui.player

import com.yingqiao.bridge.domain.model.PlaybackQualityOption
import com.yingqiao.bridge.data.remote.WindowInfo

/** The decoder's queue is exact, prefetch seconds are estimated using the whole file.
 * Use separate low/high marks so the queue does not oscillate around one threshold. */
internal object PlaybackNetwork {
    fun bufferMs(decoderMs: Long, window: WindowInfo?, speed: Float): Long =
        ((decoderMs.coerceAtLeast(0L) + (window?.aheadMs ?: 0L)) / speed.coerceIn(0.5f, 2f).toDouble()).toLong()

    fun priority(previous: Boolean, fetching: Boolean, bufferMs: Long): Boolean =
        fetching && bufferMs < if (previous) 18_000L else 6_000L

    fun isTier(option: PlaybackQualityOption): Boolean =
        !option.isOriginal && option.id.startsWith("tx_") && option.directLinkUrl == null &&
            option.bitrate > 0L && option.resolution.isNotBlank()

    fun lowerTier(options: List<PlaybackQualityOption>, window: WindowInfo, speed: Float): PlaybackQualityOption? {
        val budget = (window.receivedBps * 0.75 / speed.coerceIn(0.5f, 2f)).toLong()
        return options.filter { isTier(it) && it.bitrate <= budget && it.bitrate < window.averageBps }
            .maxByOrNull { it.bitrate }
    }
}

/** Only a user-enabled, continuously bandwidth-starved original can request a lower server tier. */
internal class WeakLink {
    private var weakSince: Long? = null
    private var lastPoll: Long? = null

    fun reset() {
        weakSince = null
        lastPoll = null
    }

    fun sustained(now: Long, enabled: Boolean, bufferMs: Long, window: WindowInfo?, speed: Float): Boolean {
        if (!enabled || window == null || !window.needsNetwork || window.receivedBps <= 0 ||
            bufferMs >= 6_000L || window.receivedBps >= window.averageBps * speed.toDouble() * 0.9) {
            reset()
            return false
        }
        if (lastPoll?.let { now - it > 1500L } != false) weakSince = now
        lastPoll = now
        return now - (weakSince ?: now) >= 20_000L
    }
}
