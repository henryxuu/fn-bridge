package com.yingqiao.bridge.domain.usecase

/** A switch of track or quality reopens the same timeline, even in the end credits. */
internal fun playbackStartMs(requestedMs: Long, durationSec: Int, replacing: Boolean): Long {
    val position = requestedMs.coerceAtLeast(0L)
    if (durationSec <= 0) return position
    val duration = durationSec * 1000L
    // Credits and post-credit scenes are still part of the movie.
    if (!replacing && position >= duration) return 0
    return position.coerceAtMost((duration - 500L).coerceAtLeast(0L))
}
