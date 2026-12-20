package com.yingqiao.bridge.domain.usecase

/** A switch of track or quality reopens the same timeline, even in the end credits. */
internal fun playbackStartMs(requestedMs: Long, durationSec: Int, replacing: Boolean): Long {
    val position = requestedMs.coerceAtLeast(0L)
    if (durationSec <= 0) return position
    val duration = durationSec * 1000L
    val credits = maxOf(30_000L, duration / 20).coerceAtMost(duration / 4)
    if (!replacing && position >= duration - credits) return 0
    return position.coerceAtMost((duration - 500L).coerceAtLeast(0L))
}
