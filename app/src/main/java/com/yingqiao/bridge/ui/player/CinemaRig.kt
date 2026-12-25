package com.yingqiao.bridge.ui.player

import android.os.SystemClock
import android.util.Log
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.DataProvider
import com.pico.spatial.tracking.hmd.HMDTrackingData
import com.pico.spatial.tracking.hmd.HMDTrackingProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withTimeoutOrNull

/** Owned by the Stage, so a player rebuild cannot interrupt a calibration in flight. */
internal class CinemaTracking {
    private val tracker = HMDTrackingProvider()
    var active = false
        private set

    fun start() {
        if (active) return
        runCatching { tracker.start() }.onSuccess { active = true }
            .onFailure { Log.w("FnCinema", "Head tracking unavailable", it) }
    }

    fun stop() {
        if (active) runCatching { tracker.stop() }
        active = false
    }

    fun head(): CinemaPose? = if (active) tracker.latestData.toPose() else null

    private fun HMDTrackingData.toPose(lastYaw: Float? = null): CinemaPose? {
        if (tracker.state != DataProvider.State.STARTED) return null
        val pose = hmdPose
        val p = pose.position
        val q = pose.rotation
        return CinemaPose.fromHead(p.x, p.y, p.z, q.x, q.y, q.z, q.w, lastYaw)
    }

    suspend fun capture(settle: Long): CinemaPose? {
        val stable = StableHead(settle)
        val start = SystemClock.elapsedRealtime()
        // Each event gets a fresh reference. At the zenith prefer a heading from this
        // sampling interval to a right axis that could still include headset roll.
        var heading: Float? = null
        return withTimeoutOrNull(settle + 1400) {
            tracker.dataFlow.mapNotNull {
                val pose = it.toPose(heading)
                heading = pose?.yaw
                stable.accept(SystemClock.elapsedRealtime() - start, pose)
            }.first()
        }
    }
}

/** Independent, world-fixed reference frames for the hall and its controls. */
internal class CinemaRig(private val visit: CinemaVisit) {
    val root = Entity()
    val eye = Entity()
    val controls = Entity()
    private var fixed: CinemaPose? = null
    private var dock: CinemaPose? = null
    private var hint: CinemaHint? = null

    init {
        for (child in listOf(eye, controls)) {
            child.components.set(TransformComponent())
            child.enabled = false
            root.addChild(child)
        }
    }

    // HMD poses are Stage-relative. Both nodes are parented under the SpatialView's root.
    private fun setFrame(node: Entity, pose: CinemaPose) {
        val q = pose.orientation()
        val position = root.convertPositionFrom(Vector3(pose.x, pose.y, pose.z), null)
        val rotation = root.convertRotationFrom(Quat(q[0], q[1], q[2], q[3]), null)
        node.components[TransformComponent::class.java]?.apply {
            setPosition(position)
            setQuaternion(rotation)
        }
        node.enabled = true
    }

    fun position(pose: CinemaPose) {
        setFrame(eye, pose)
        fixed = pose
        placeDock(CinemaDock.place(pose, visit.left))
    }

    suspend fun suggestRecenter(request: CenterRequest, elevation: Int, history: CinemaHintHistory) {
        if (!visit.canSuggestRecenter(history.count)) return
        val trigger = CinemaHintTrigger()
        val frame = visit.eye ?: return
        val screen = frame.copy(pitch = frame.pitch + Math.toRadians(elevation.toDouble()).toFloat())
        while (visit.tracking.active) {
            delay(100)
            if (visit.needsPlacement(request)) return
            val sample = visit.tracking.head()?.takeUnless { head ->
                // The dock can have been deliberately summoned far away from the movie.
                dock?.let { head.angleTo(it) < .38f } == true
            }
            if (!trigger.ready(SystemClock.elapsedRealtime(), sample, screen) || sample == null) continue
            val prompt = CinemaHint()
            hint = prompt
            try {
                // No input collider. The notice is fixed where the viewer looked, never camera-locked.
                val node = prompt.create(root, screen.elevationOf(sample) >= 0f)
                setFrame(node, sample)
                visit.hintShown = true
                Log.i(TAG, "recenter hint shown")
                repeat(20) { tick ->
                    delay(200)
                    val head = visit.tracking.head() ?: return
                    if (visit.needsPlacement(request) || !trigger.offScreen(head, screen) ||
                        sample.angleTo(head) > .35f) return
                    // A brief flash interrupted by closing the scene should not use a display.
                    if (tick == 4) history.recordDisplay()
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                Log.w(TAG, "Recenter hint unavailable", error)
            } finally {
                prompt.close()
                hint = null
            }
            return
        }
    }

    fun recall(onlyIfLost: Boolean = false): Boolean {
        val reference = fixed ?: return false
        val sample = visit.tracking.head() ?: reference
        val old = dock
        if (onlyIfLost && old != null && !CinemaDock.outOfReach(sample, old)) return false
        placeDock(CinemaDock.summon(reference, sample, visit.left))
        return true
    }

    fun switchSide() {
        val reference = fixed ?: return
        // A lost remote can have been temporarily recalled on the opposite side.
        val current = dock ?: return
        val origin = reference.copy(x = current.x, y = current.y, z = current.z)
        visit.left = !CinemaDock.isLeft(reference, current)
        placeDock(CinemaDock.place(origin, visit.left))
    }

    private fun placeDock(next: CinemaPose) {
        setFrame(controls, next)
        dock = next
    }

    fun dispose() {
        hint?.close()
        controls.destroy()
        eye.destroy()
        root.destroy()
    }

    companion object { private const val TAG = "FnCinema" }
}
