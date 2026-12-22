package com.yingqiao.bridge.ui.player.stereo2d3d

/** GL-thread policy. Wall time excludes seeks, pauses, buffering and detached surfaces. */
internal class AmbientLoadGuard {
    enum class Level(val periodMs: Long) { NORMAL(125), REDUCED(250), STOPPED(0) }
    var level = Level.NORMAL
        private set
    var reason = "start"
        private set
    var changes = 0
        private set
    var locked = false
        private set
    var totalBusy = 0
        private set
    var totalLate = 0
        private set
    var totalLong = 0
        private set
    private var lastStop = -60_001L
    private var window = -1L
    private var previous = -1L
    private var badWindows = 0
    private var goodMs = 0L
    private var due = 0
    private var busy = 0
    private var late = 0
    private var slow = 0
    private var samples = 0
    private var costs = 0
    private var wallStalls = 0
    private var noClock = 0
    private var peakSubmit = 0L
    private var peakCopy = 0L
    private var peakWall = 0L
    private var serial = 0L
    private var lastWindow = ""
    private var lastPressure = ""
    fun counters() = "window=$lastWindow pressure=$lastPressure"
    private var longGaps = 0
    private var replaced = 0

    fun discontinuity() {
        previous = -1
        window = -1
        goodMs = 0
        badWindows = 0
        clearWindow()
    }

    fun opportunity(full: Boolean) {
        due++
        if (full) { busy++; totalBusy++ }
    }

    fun readback(ageMs: Long, dropped: Boolean) {
        samples++
        if (ageMs > 125) { late++; totalLate++ }
        if (dropped) replaced++
    }

    // One vote per completed PBO. Fence latency and the time between the two
    // callbacks are not work performed by this thread. A long driver stall is
    // still pressure in its own right, even when the render thread was asleep.
    fun cost(submitCpu: Long, copyCpu: Long, submitWall: Long, copyWall: Long) {
        costs++
        val wall = submitWall + copyWall
        peakWall = maxOf(peakWall, wall)
        if (submitCpu < 0 || copyCpu < 0) {
            noClock++
            // Conservative fallback for runtimes without a per-thread clock.
            if (wall > 1_000_000L) slow++
        } else {
            peakSubmit = maxOf(peakSubmit, submitCpu)
            peakCopy = maxOf(peakCopy, copyCpu)
            if (submitCpu + copyCpu > 1_000_000L) slow++
        }
        if (wall > 8_000_000L) wallStalls++
    }

    fun stop(now: Long, cause: String) {
        if (level == Level.STOPPED) {
            // Every new starvation restarts the stable period, even with no GL work.
            discontinuity()
            return
        }
        locked = now - lastStop < 60_000L
        lastStop = now
        change(Level.STOPPED, cause)
    }

    // Call once per new frame. Missing metrics are not treated as a positive pressure signal.
    fun frame(now: Long, periodMs: Float, playing: Boolean, warm: Boolean, hot: Boolean) {
        if (hot) {
            stop(now, "thermal")
            discontinuity()
            return
        }
        if (!playing || locked) {
            if (window >= 0) discontinuity()
            return
        }
        if (window < 0) window = now
        if (previous >= 0 && periodMs > 0 && now - previous > 2 * periodMs) {
            longGaps++
            totalLong++
        }
        previous = now
        val elapsed = now - window
        if (elapsed < 2000) return
        // Count values above the budget instead of sorting or allocating a percentile window.
        val cause = when {
            warm -> "thermal"
            longGaps >= 2 -> "frames"
            due >= 8 && busy * 5 >= due -> "slots"
            due >= 8 && samples > 0 && late * 20 > samples -> "readback"
            due >= 8 && costs >= 8 && wallStalls * 20 > costs -> "stall"
            due >= 8 && costs >= 8 && slow * 20 > costs -> "submit"
            replaced >= 2 -> "worker"
            else -> null
        }
        // Retain the most recent bad window even after a recovery or a lock.
        // Fields: serial, due, paired, slow CPU, long wall time, fallback clock,
        // max submit CPU / copy CPU / combined wall us, long frames, late, busy, replaced.
        serial++
        lastWindow = "$serial/$due/$costs/$slow/$wallStalls/$noClock/" +
            "${peakSubmit/1000}/${peakCopy/1000}/${peakWall/1000}/$longGaps/$late/$busy/$replaced"
        if (cause != null) lastPressure = "$cause/$lastWindow"
        val stable = cause == null && longGaps == 0 && elapsed < 3000
        goodMs = if (stable) goodMs + elapsed else 0
        badWindows = if (cause != null) badWindows + 1 else 0
        clearWindow()
        window = now
        if (cause != null && badWindows >= 2) {
            when (level) {
                Level.NORMAL -> change(Level.REDUCED, cause)
                Level.REDUCED -> stop(now, cause)
                Level.STOPPED -> Unit
            }
        } else if (goodMs >= 20_000 && level != Level.NORMAL) {
            change(if (level == Level.STOPPED) Level.REDUCED else Level.NORMAL, "stable")
        }
    }

    private fun clearWindow() {
        due = 0
        busy = 0
        late = 0
        slow = 0
        costs = 0
        wallStalls = 0
        noClock = 0
        peakSubmit = 0L
        peakCopy = 0L
        peakWall = 0L
        samples = 0
        longGaps = 0
        replaced = 0
    }

    private fun change(next: Level, why: String) {
        level = next
        reason = why
        changes++
        discontinuity()
    }
}
