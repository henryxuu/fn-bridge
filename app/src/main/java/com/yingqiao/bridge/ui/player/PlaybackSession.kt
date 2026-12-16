package com.yingqiao.bridge.ui.player

/** Distinguish the viewer's choice from temporary lifecycle interruptions. */
internal class PlaybackIntent {
    private var requested = false
    private var interrupted = false
    val shouldPlay get() = requested && !interrupted

    fun open(replacing: Boolean) {
        if (!replacing) requested = true
    }
    fun play() { requested = true }
    fun pause() { requested = false }
    fun background() { interrupted = true }
    fun foreground(): Boolean {
        val resume = interrupted && requested
        interrupted = false
        return resume
    }
    fun reset() {
        requested = false
        interrupted = false
    }
}

/** A switch of track or quality reopens the same timeline, even in the end credits. */
internal fun playbackStartMs(requestedMs: Long, durationSec: Int, replacing: Boolean): Long {
    val position = requestedMs.coerceAtLeast(0L)
    if (durationSec <= 0) return position
    val duration = durationSec * 1000L
    val credits = maxOf(30_000L, duration / 20).coerceAtMost(duration / 4)
    if (!replacing && position >= duration - credits) return 0
    return position.coerceAtMost((duration - 500L).coerceAtLeast(0L))
}

/** Keep the newest drag visible until the decoder arrives. Use monotonic time. */
internal class PlaybackSeek {
    private var serial = 0L
    private var deadline = 0L
    private var target = -1L
    val pending get() = target >= 0
    fun begin(positionMs: Long, now: Long): Long {
        target = positionMs
        deadline = now + 5_000L
        return ++serial
    }
    fun reset() { target = -1L }
    fun complete(request: Long): Boolean {
        if (!pending || serial != request) return false
        reset()
        return true
    }
    fun position(rawMs: Long, now: Long): Long {
        if (pending && (now >= deadline || (rawMs >= 0 && kotlin.math.abs(rawMs - target) <= 250L))) reset()
        return if (pending) target else rawMs.coerceAtLeast(0L)
    }
}

/** The old GPU layer and the spatial caption panel must never render the same cue. */
internal fun useSpatialCaptions(directVr: Boolean, nativeStereo: Boolean, hasGpu: Boolean): Boolean =
    directVr || nativeStereo || !hasGpu

/** The first few dp on the handle absorb pinch jitter. For long movies, small
 * moves give sub-second steps, then blend back to the full timeline. A tap
 * anywhere else on the track still jumps directly to the touched time. */
internal class WindowSeekGesture(
    private val startMs: Long,
    private val durationMs: Long,
    private val widthDp: Float,
    private val downDp: Float,
) {
    private val startX = startMs.toDouble() / durationMs * widthDp
    val handle = kotlin.math.abs(downDp - startX) <= 18.0

    fun preview(xDp: Float): Long {
        val dx = xDp - downDp
        val distance = kotlin.math.abs(dx).toDouble()
        val target = if (handle) {
            if (distance <= 3.0) return startMs
            val normal = durationMs / widthDp.toDouble()
            val fine = minOf(normal, 500.0)
            val t = ((distance - 28.0) / 64.0).coerceIn(0.0, 1.0)
            val blend = t * t * (3 - 2 * t)
            val delta = (distance - 3) * fine * (1 - blend) + distance * normal * blend
            startMs + if (dx < 0) -delta else delta
        } else {
            durationMs.toDouble() * (if (distance <= 3.0) downDp else xDp) / widthDp
        }
        return kotlin.math.round(target).toLong().coerceIn(0L, durationMs)
    }
}
