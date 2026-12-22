package com.yingqiao.bridge.ui.player

import kotlin.math.abs
import kotlin.math.roundToLong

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

/** One pinch owns the timeline until release. The dwell timer measures horizontal
 * motion only. Once in fine mode, neither the movie length nor a long drag can
 * accelerate the gesture back to full scale. */
internal class WindowSeekGesture(
    private val startMs: Long,
    private val durationMs: Long,
    private val widthDp: Float,
    private val downDp: Float,
    downTimeMs: Long,
    private val fineSeek: Boolean = true,
) {
    companion object {
        const val HANDLE_DP = 64
        private const val SLOP_DP = 3f
        private const val HOLD_MS = 300L
        private const val FINE_MS_PER_DP = 100.0
    }

    private val scale = durationMs.toDouble() / widthDp
    private val handle = abs(downDp - startMs / scale) <= HANDLE_DP / 2
    private var anchorDp = downDp
    private var lastDp = downDp
    private var steadySinceMs = downTimeMs

    var targetMs = if (handle) startMs else absolute(downDp)
        private set
    var fineAnchorMs: Long? = if (fineSeek && handle) startMs else null
        private set

    private fun absolute(xDp: Float) = (xDp * scale).roundToLong().coerceIn(0L, durationMs)

    fun remainingMs(nowMs: Long): Long? =
        if (fineSeek && fineAnchorMs == null) (steadySinceMs + HOLD_MS - nowMs).coerceAtLeast(0L) else null

    fun lockIfReady(nowMs: Long) {
        if (remainingMs(nowMs) == 0L) {
            anchorDp = lastDp
            fineAnchorMs = targetMs
        }
    }

    fun move(xDp: Float, nowMs: Long) {
        // The first motion after a still hold can race the timer on a busy UI thread.
        lockIfReady(nowMs)
        lastDp = xDp
        val anchor = fineAnchorMs
        if (anchor != null) {
            val delta = xDp - anchorDp
            targetMs = if (abs(delta) <= SLOP_DP) anchor else
                (anchor + delta * minOf(scale, FINE_MS_PER_DP)).roundToLong().coerceIn(0L, durationMs)
        } else if (handle) {
            targetMs = (startMs + (xDp - downDp) * scale).roundToLong().coerceIn(0L, durationMs)
        } else {
            // Compare against the start of the dwell, not the preceding frame.
            // Slow drags must not lock just because every individual step is small.
            // Hold the preview steady too: a 2 dp tremor can span half a minute.
            val edge = (xDp <= 0f && targetMs > 0) || (xDp >= widthDp && targetMs < durationMs)
            if (edge || abs(xDp - anchorDp) > SLOP_DP) {
                anchorDp = xDp
                steadySinceMs = nowMs
                targetMs = absolute(xDp)
            }
        }
    }

    // Never recompute the target from the lifting finger's coordinates.
    fun commit(durationNowMs: Long): Long? =
        targetMs.coerceAtMost(durationNowMs).takeIf { it != startMs }
}
