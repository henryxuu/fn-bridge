package com.yingqiao.bridge.ui.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pico.spatial.ui.platform.SpatialContainerRecenterListener
import com.pico.spatial.ui.platform.SpatialContainerRecenterManager
import kotlin.math.abs

internal data class CenterRequest(val app: Int, val system: Int)

/** One Stage visit, including gaps without a player. Never persist tracking data or scene entities. */
internal class CinemaVisit(initialAppRequest: Int) {
    private var system by mutableIntStateOf(0)
    private var handled = request(initialAppRequest)
    val tracking by lazy { CinemaTracking() }
    data class Placement(val request: CenterRequest, val pose: CinemaPose)
    var placement by mutableStateOf<Placement?>(null)
        private set
    val eye get() = placement?.pose
    var failed by mutableStateOf<CenterRequest?>(null)
    var left = false
    var hintShown = false

    fun canSuggestRecenter(previousDisplays: Int) = !hintShown && previousDisplays < 3

    fun request(app: Int) = CenterRequest(app, system)

    fun subscribe(manager: SpatialContainerRecenterManager): () -> Unit {
        val listener = object : SpatialContainerRecenterListener {
            override fun onRecenter() { system++ }
        }
        manager.register(listener)
        return { manager.unregister(listener) }
    }

    fun needsPlacement(request: CenterRequest) = eye == null || request != handled

    // A system calibration may deliver several apparently stable frames in the old reference.
    fun settleMs(request: CenterRequest) = when {
        request.system != handled.system -> 1000L
        request.app != handled.app -> 300L
        else -> 0L
    }

    /** Opening stays level. Only an explicit recenter can tilt an already placed room. */
    fun finish(request: CenterRequest, sample: CinemaPose?): CinemaPose? {
        if (request.system != system || !needsPlacement(request)) return null
        val pose = if (request == handled) sample?.level else sample?.forViewing()
        handled = request // a timeout must not be silently retried during an episode switch
        failed = if (pose == null) request else null
        if (pose != null) placement = Placement(request, pose)
        return pose
    }
}

/** Compare against the start of a stable interval, so a slow sweep never counts as a hold. */
internal class StableHead(private val settleMs: Long) {
    private var anchor: CinemaPose? = null
    private var since = 0L
    private var last = 0L

    fun accept(elapsed: Long, sample: CinemaPose?): CinemaPose? {
        if (elapsed < settleMs) return null
        if (sample == null || elapsed - last > 100 || anchor?.near(sample) != true) {
            anchor = sample
            since = elapsed
        }
        last = elapsed
        return sample?.takeIf { elapsed - since >= 120 }
    }
}

/** Low-rate observation only. The hint has no authority to change the screen or controls. */
internal class CinemaHintTrigger {
    private var start: CinemaPose? = null
    private var since = 0L
    private var last = 0L

    fun ready(now: Long, sample: CinemaPose?, screen: CinemaPose): Boolean {
        if (sample == null || !offScreen(sample, screen)) {
            start = null
            return false
        }
        // Allow natural drift while settling onto a pillow. Do not trigger mid-sweep.
        if (now - last > 400 || start?.let { it.angleTo(sample) < .26f } != true) {
            start = sample
            since = now
        }
        last = now
        return now - since >= 1400
    }

    // Reserve the introduction for looking up away from the movie, or sitting back up.
    // Looking around the room or down at the remote must not spend the visit's only hint.
    fun offScreen(head: CinemaPose, screen: CinemaPose): Boolean {
        val up = screen.elevationOf(head)
        return (head.pitch >= .52f && (up > .52f || head.angleTo(screen) > 1.05f)) ||
            (screen.pitch >= .52f && abs(head.pitch) <= .26f && up < -.52f)
    }
}
