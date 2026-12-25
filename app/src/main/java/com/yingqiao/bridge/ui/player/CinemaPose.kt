package com.yingqiao.bridge.ui.player

import com.yingqiao.bridge.domain.model.CinemaLayout
import kotlin.math.*

private const val DEGREE = (PI / 180).toFloat()

/** Stage coordinates. Only this visit owns the eye position and heading. */
internal data class CinemaPose(
    val x: Float, val y: Float, val z: Float, val yaw: Float, val pitch: Float = 0f,
    // Only the dock has an additional turn about the auditorium's local up axis.
    private val localYaw: Float = 0f,
) {
    val level get() = copy(pitch = 0f)

    fun forViewing(): CinemaPose = if (abs(pitch) <= 15f * DEGREE) level else this

    fun turnLocal(angle: Float): CinemaPose =
        if (pitch == 0f) copy(yaw = yaw + angle) else copy(localYaw = angle)

    fun angleTo(other: CinemaPose): Float = acos(forwardDot(other).coerceIn(-1f, 1f))

    // Elevation above the tilted cinema's horizon, even when looking at a side panel.
    fun elevationOf(other: CinemaPose): Float {
        val up = copy(pitch = pitch + 90f * DEGREE, localYaw = 0f)
        return asin(up.forwardDot(other).coerceIn(-1f, 1f))
    }

    // First express the other ray in this frame's horizontal basis, then undo the tilt.
    private fun forwardDot(other: CinemaPose): Float {
        val delta = other.yaw - yaw
        val side = sin(other.localYaw)
        val flat = cos(other.pitch) * cos(other.localYaw)
        val left = sin(delta) * flat + cos(delta) * side
        val front = cos(delta) * flat - sin(delta) * side
        val up = sin(other.pitch) * cos(other.localYaw)
        return cos(localYaw) * (cos(pitch) * front + sin(pitch) * up) + sin(localYaw) * left
    }

    fun near(other: CinemaPose): Boolean {
        val dx = x - other.x
        val dy = y - other.y
        val dz = z - other.z
        return dx*dx + dy*dy + dz*dz < .04f*.04f &&
            cos(yaw - other.yaw) >= .99905f && forwardDot(other) >= .99905f
    }

    /** Local -Z is forward. Yaw × pitch × dock turn. No HMD roll. */
    fun orientation(): FloatArray {
        val sum = (yaw + localYaw) * .5f
        val diff = (yaw - localYaw) * .5f
        val sp = sin(pitch * .5f)
        val cp = cos(pitch * .5f)
        return floatArrayOf(cos(diff) * sp, sin(sum) * cp, -sin(diff) * sp, cos(sum) * cp)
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
            // Crossing the zenith reverses projected forward. Keep a signed pitch
            // beyond 90° rather than flipping the entire auditorium by 180°.
            val pastPole = abs(fy) > .7071f && 1f - k * (qx*qx + qz*qz) < 0f
            val heading = when {
                // At a pole the headset's right axis still has a reliable horizontal projection.
                horizontal < .03f -> lastYaw ?: atan2(k * (qw*qy - qx*qz), 1f - k * (qy*qy + qz*qz))
                pastPole -> atan2(fx, fz)
                else -> atan2(-fx, -fz)
            }
            return CinemaPose(x, y, z, heading, atan2(fy, if (pastPole) -horizontal else horizontal))
        }
    }
}

/** The dock and its menu share a fixed frame, independent of the selected seat and screen. */
internal object CinemaDock {
    const val RADIUS = 1.34f
    // Keep the entire transport row in the Stage texture's visible area.
    const val HEIGHT_DP = 704
    const val CAPTION_WIDTH_DP = 1080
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
        eye.turnLocal(if (left) AZIMUTH else -AZIMUTH)

    fun isLeft(eye: CinemaPose, current: CinemaPose): Boolean =
        current.angleTo(place(eye, true)) < current.angleTo(place(eye, false))

    // Evaluate the actual centre of the control, including the chosen side. Looking
    // straight at the film or turning towards the control are both normal operation.
    private fun moved(head: CinemaPose, fixed: CinemaPose) =
        hypot(head.x - fixed.x, head.z - fixed.z) > .50f || abs(head.y - fixed.y) > .4f

    fun outOfReach(head: CinemaPose, fixed: CinemaPose): Boolean =
        moved(head, fixed) || head.angleTo(fixed) > acos(.74f) || abs(fixed.elevationOf(head)) > .52f

    fun summon(eye: CinemaPose, head: CinemaPose, left: Boolean): CinemaPose {
        // A change of seat in the real room must not put the remote over the movie.
        val origin = if (moved(head, eye)) eye.copy(x = head.x, y = head.y, z = head.z) else eye
        val normal = place(origin, left)
        if (!outOfReach(head, normal)) return normal
        // A deliberate tap while looking off to the other side can recover the
        // remote there. When turned right around, put it within the current view.
        val other = place(origin, !left)
        return if (!outOfReach(head, other)) other else head
    }
}
