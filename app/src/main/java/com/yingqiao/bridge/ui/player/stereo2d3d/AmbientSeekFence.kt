package com.yingqiao.bridge.ui.player.stereo2d3d

import kotlin.math.abs

/**
 * An output queued before a seek may arrive after the request. A paused seek may only
 * produce one new image. Accept that image by its actual codec release timestamp, not
 * by comparing a media position with System.nanoTime() or by observing STATE_READY.
 */
internal class AmbientSeekFence {
    @Volatile private var requested = 0L
    @Volatile private var accepted = 0L
    private var reset = 0L
    private val releases = LongArray(8)
    private val media = LongArray(8)
    private var size = 0
    private var write = 0
    val pending get() = accepted != requested

    @Synchronized fun request() {
        requested++
        size = 0
        write = 0
    }

    @Synchronized fun codecReset() {
        reset = requested
        size = 0
        write = 0
    }

    fun releasing(ptsUs: Long, releaseNs: Long) {
        if (!pending) return
        synchronized(this) {
            if (reset != requested) return
            releases[write] = releaseNs
            media[write] = ptsUs * 1000L
            size = minOf(releases.size, size + 1)
            write = (write + 1) % releases.size
        }
    }

    fun accept(textureNs: Long): Boolean {
        if (!pending) return true
        synchronized(this) {
            if (reset != requested || textureNs <= 0L) return false
            for (i in 0 until size) {
                if (abs(textureNs - releases[i]) < 1_000_000L || textureNs == media[i]) {
                    accepted = requested
                    return true
                }
            }
        }
        return false
    }
}
