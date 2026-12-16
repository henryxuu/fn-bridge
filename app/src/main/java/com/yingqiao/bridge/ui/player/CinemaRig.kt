package com.yingqiao.bridge.ui.player

import android.util.Log
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.hmd.HMDTrackingProvider
import kotlinx.coroutines.delay

/** Independent, world-fixed reference frames for the hall and its controls. */
internal class CinemaRig(private val visit: CinemaVisit) {
    val root = Entity()
    val eye = Entity()
    val controls = Entity()
    private val tracker = HMDTrackingProvider()
    private var tracking = false
    private var fixed: CinemaPose? = null
    val hasPlacement get() = fixed != null
    private var dock: CinemaPose? = null

    init {
        for (child in listOf(eye, controls)) {
            child.components.set(TransformComponent())
            child.enabled = false
            root.addChild(child)
        }
    }

    fun start() {
        if (tracking) return
        runCatching { tracker.start() }.onSuccess { tracking = true }
            .onFailure { Log.w(TAG, "Head tracking unavailable", it) }
    }

    fun stop() {
        if (tracking) runCatching { tracker.stop() }
        tracking = false
    }

    private fun head(): CinemaPose? {
        if (!tracking) return null
        val pose = tracker.latestData.hmdPose
        val p = pose.position
        val q = pose.rotation
        return CinemaPose.fromHead(p.x, p.y, p.z, q.x, q.y, q.z, q.w, fixed?.yaw)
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

    /** Sample only on explicit events. Do not drive the scene or Compose from the tracking stream. */
    suspend fun center(request: Int): Boolean {
        // A source or episode switch briefly unmounts the video. Rebuild the new
        // entities at the last confirmed pose instead of sampling the user's menu gaze.
        val previousEye = visit.eye
        if (previousEye != null && visit.centeredRequest == request) {
            position(previousEye)
            return true
        }
        var previous: CinemaPose? = null
        var stable = 0
        for (step in 0 until 60) {
            delay(20)
            val sample = head() ?: continue
            stable = if (previous?.near(sample) == true) stable + 1 else 0
            previous = sample
            if (stable >= 3) {
                val level = sample.level
                position(level)
                visit.eye = level
                visit.centeredRequest = request
                Log.i(TAG, "centered horizontal=true pitch=0 roll=0 samples=${step+1}")
                return true
            }
        }
        Log.w(TAG, "No stable horizontal pose; previous placement retained")
        return false
    }

    private fun position(level: CinemaPose) {
        setFrame(eye, level)
        fixed = level
        placeDock(CinemaDock.place(level, visit.left))
    }

    fun recall(onlyIfLost: Boolean = false): Boolean {
        val reference = fixed ?: return false
        val sample = head() ?: reference
        val old = dock
        if (onlyIfLost && old != null && !CinemaDock.outOfReach(sample, old)) return false
        placeDock(CinemaDock.summon(reference, sample, visit.left))
        return true
    }

    fun switchSide() {
        val reference = fixed ?: return
        // A lost remote can have been temporarily recalled on the opposite side.
        val current = dock ?: return
        val origin = current.copy(yaw = reference.yaw)
        visit.left = current.yaw < reference.yaw
        placeDock(CinemaDock.place(origin, visit.left))
    }

    private fun placeDock(next: CinemaPose) {
        setFrame(controls, next)
        dock = next
    }

    fun dispose() {
        stop()
        controls.destroy()
        eye.destroy()
        root.destroy()
    }

    companion object { private const val TAG = "FnCinema" }
}
