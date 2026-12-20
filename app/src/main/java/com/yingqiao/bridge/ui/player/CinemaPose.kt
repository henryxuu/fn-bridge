package com.yingqiao.bridge.ui.player

import com.yingqiao.bridge.domain.model.CinemaLayout
import kotlin.math.*

/** Stage coordinates. Only this visit owns the eye position and heading. */
internal data class CinemaPose(
    val x: Float, val y: Float, val z: Float, val yaw: Float, val pitch: Float = 0f,
) {
    val level get() = copy(pitch = 0f)

    fun near(other: CinemaPose): Boolean {
        val dx = x - other.x
        val dy = y - other.y
        val dz = z - other.z
        return dx*dx + dy*dy + dz*dz < .04f*.04f && cos(yaw - other.yaw) >= .99905f
    }

    /** No roll. Local -Z is forward. Yaw about world up, then local pitch. */
    fun orientation(): FloatArray {
        val sy = sin(yaw * .5f)
        val cy = cos(yaw * .5f)
        val sp = sin(pitch * .5f)
        val cp = cos(pitch * .5f)
        return floatArrayOf(cy * sp, sy * cp, -sy * sp, cy * cp)
    }

    companion object {
        fun fromHead(
            x: Float, y: Float, z: Float,
            qx: Float, qy: Float, qz: Float, qw: Float, lastYaw: Float?,
        ): CinemaPose? {
            // The provider returns the zero/default pose before its first sample.
            if (!x.isFinite() || !y.isFinite() || !z.isFinite() || y !in .10f..3.5f) return null
            val norm = qx*qx + qy*qy + qz*qz + qw*qw
            if (!norm.isFinite() || norm !in .8f..1.2f) return null
            val k = 2f / norm
            val fx = -k * (qx*qz + qw*qy)
            val fy = k * (qw*qx - qy*qz)
            val fz = k * (qx*qx + qy*qy) - 1f
            val horizontal = hypot(fx, fz)
            // Close to vertical, projecting forward becomes ill-conditioned.
            val heading = if (horizontal > .16f) atan2(-fx, -fz)
                else lastYaw ?: atan2(k * (qw*qy - qx*qz), 1f - k * (qy*qy + qz*qz))
            return CinemaPose(x, y, z, heading, atan2(fy, horizontal))
        }
    }
}

/** The dock and its menu share a fixed frame, independent of the selected seat and screen. */
internal object CinemaDock {
    const val RADIUS = 1.34f
    // Keep the entire transport row in the Stage texture's visible area.
    const val HEIGHT_DP = 704
    const val CAPTION_WIDTH_DP = 1080
    private const val DEGREE = (PI / 180).toFloat()
    private const val AZIMUTH = 27.5f * DEGREE
    private const val MAX_EDGE = 36f * DEGREE

    // Leave room for both eyes in the straight-ahead view. The outermost
    // action was cropped on the simulator at a 45° edge, even when selectable.
    private fun halfAngle(metresPerDp: Float): Float {
        val captionEdge = atan2(CAPTION_WIDTH_DP * metresPerDp / 2, CinemaLayout.CAPTION_DISTANCE)
        return (AZIMUTH - captionEdge - DEGREE).coerceIn(6f * DEGREE, MAX_EDGE - AZIMUTH)
    }

    fun widthDp(metresPerDp: Float): Int {
        if (!metresPerDp.isFinite() || metresPerDp <= 0f) return 480
        return (2 * RADIUS * tan(halfAngle(metresPerDp)) / metresPerDp).toInt().coerceIn(480, 840)
    }

    /** Keep compact buttons at their usual dp size on displays with a larger physical dp. */
    fun distance(metresPerDp: Float): Float {
        if (!metresPerDp.isFinite() || metresPerDp <= 0f) return RADIUS
        return max(RADIUS, 240f * metresPerDp / tan(halfAngle(metresPerDp)))
    }

    fun place(eye: CinemaPose, left: Boolean): CinemaPose =
        eye.level.copy(yaw = eye.yaw + if (left) AZIMUTH else -AZIMUTH)

    // Evaluate the actual centre of the control, including the chosen side. Looking
    // straight at the film or turning towards the control are both normal operation.
    private fun moved(head: CinemaPose, fixed: CinemaPose) =
        hypot(head.x - fixed.x, head.z - fixed.z) > .50f || abs(head.y - fixed.y) > .4f

    fun outOfReach(head: CinemaPose, fixed: CinemaPose): Boolean =
        cos(head.yaw - fixed.yaw) < .74f || abs(head.pitch - fixed.pitch) > .52f || moved(head, fixed)

    fun summon(eye: CinemaPose, head: CinemaPose, left: Boolean): CinemaPose {
        // A change of seat in the real room must not put the remote over the movie.
        val origin = if (moved(head, eye)) head.copy(yaw = eye.yaw) else eye
        val normal = place(origin, left)
        if (!outOfReach(head, normal)) return normal
        // A deliberate tap while looking off to the other side can recover the
        // remote there. When turned right around, put it within the current view.
        val other = place(origin, !left)
        return if (!outOfReach(head, other)) other else head
    }
}

/** Lives only inside one Stage. Do not serialize tracking coordinates or retain scene entities. */
internal class CinemaVisit {
    var eye: CinemaPose? = null
    var left = false
    var centeredRequest: Int? = null
}
