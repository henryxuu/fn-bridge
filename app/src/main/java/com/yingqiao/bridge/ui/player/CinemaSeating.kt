package com.yingqiao.bridge.ui.player

import com.yingqiao.bridge.domain.model.CinemaLayout
import com.yingqiao.bridge.ui.player.CinemaGeometry.Vertex
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** Three raked tiers share one upholstery atlas and the two existing draws. Depth is in metres. */
internal object CinemaSeating {
    private const val PITCH = .80f
    private const val RUN = 1.18f
    private const val DROP = .36f
    private const val EYE_TO_FIRST = 1.66f
    private const val CREST_DROP = 1.19f

    fun placement(layout: CinemaLayout, near: Boolean): CinemaPlacement {
        val row = if (near) 0 else 1
        // Leave the steps fixed at ordinary sizes. Only lower the whole bank together
        // when an enlarged or lowered picture extends into the seats' sight line.
        val clearance = (-tan(layout.lowerAngle) - .42f).coerceAtLeast(0f) * 5.65f
        return CinemaPlacement(0f, -CREST_DROP - row * DROP - clearance, -EYE_TO_FIRST - row * RUN)
    }

    fun bank(near: Boolean) = CinemaGeometry().apply {
        if (near) tier(0, 0) else {
            tier(1, 0)
            tier(2, 1)
        }
    }

    private fun CinemaGeometry.tier(row: Int, offset: Int) {
        val count = if (row == 1) 4 else 5
        val y = -offset * DROP
        val z = -offset * RUN
        fun block(first: Float, seats: Int) {
            for (i in 0 until seats) {
                val x = first + i * PITCH
                upholstery(x, y, z, back)
                upholstery(x, y, z, headrest)
                upholstery(x, y, z, cushion)
            }
            for (i in 0..seats) upholstery(first + (i - .5f) * PITCH, y, z, arm)
        }
        block(-(count - 1) * PITCH / 2, count)
        block(3.28f, 3)
        block(-3.28f - 2 * PITCH, 3)
        for (side in listOf(-1f, 1f)) {
            // Two low carpeted treads per tier, with recessed amber markers along the nosings.
            val x = side * 2.44f
            for (step in 0..1) {
                val top = y - 1.08f - step * DROP / 2
                val lip = z + .12f - step * RUN / 2
                val bottom = top - DROP / 2
                strip(x, .415f, top, lip, top, lip - RUN / 2, .025f)
                val riser = lip - RUN / 2
                strip(x, .415f, bottom, riser, top, riser, .08f)
                strip(x, .185f, top + .003f, riser + .024f, top + .003f, riser + .065f, .71f)
            }
        }
    }

    // Carpet and light use the last tile in the atlas.
    private fun CinemaGeometry.strip(x: Float, half: Float, y0: Float, z0: Float, y1: Float, z1: Float, t: Float) {
        val u = SeatTrim.STEP.u(t)
        val start = vertices.size
        vertices.add(Vertex(x - half, y0, z0, u, 0f))
        vertices.add(Vertex(x + half, y0, z0, u, 1f))
        vertices.add(Vertex(x - half, y1, z1, u, 0f))
        vertices.add(Vertex(x + half, y1, z1, u, 1f))
        quad(start, start + 1, start + 2, start + 3)
    }

    /** Closed side profiles, swept left to right. Positive Z is the viewer's side. */
    private class Section(val trim: SeatTrim, val halfWidth: Float, val taper: Float,
        val lowerSides: Float, val profile: FloatArray) {
        val midZ = profile.indices.filter { it % 2 == 1 }.map { profile[it] }.average().toFloat()
    }

    private val back = Section(SeatTrim.BACK, .334f, .42f, .083f, floatArrayOf(
        -.95f, -.10f,   -.59f, -.078f,  -.30f, -.005f,  -.16f, .010f,
        -.093f, .003f,  -.062f, -.050f, -.063f, -.120f, -.097f, -.175f,
        -.39f, -.228f,  -.95f, -.274f,
    ))
    private val headrest = Section(SeatTrim.HEAD, .296f, .39f, .057f, floatArrayOf(
        -.203f, -.045f, -.194f, .027f, -.160f, .052f, -.068f, .064f,
        -.018f, .042f,  .000f, -.009f, -.004f, -.108f, -.028f, -.157f,
        -.096f, -.190f, -.202f, -.165f,
    ))
    private val cushion = Section(SeatTrim.PAD, .329f, .16f, .036f, floatArrayOf(
        -.754f, -.175f, -.595f, -.175f, -.564f, -.336f, -.586f, -.675f,
        -.625f, -.731f, -.735f, -.714f,
    ))
    private val arm = Section(SeatTrim.ARM, .057f, .08f, .022f, floatArrayOf(
        -.92f, -.047f, -.468f, -.018f, -.406f, -.042f, -.376f, -.094f,
        -.365f, -.556f, -.382f, -.628f, -.452f, -.650f, -.920f, -.496f,
    ))

    private val wide = floatArrayOf(-1f, -.90f, -.68f, 0f, .68f, .90f, 1f)
    private val narrow = floatArrayOf(-1f, -.78f, 0f, .78f, 1f)

    private fun CinemaGeometry.upholstery(x: Float, y: Float, z: Float, shape: Section) {
        val arc = .026f * x * x
        val yaw = .052f * x
        val s = sin(yaw)
        val c = cos(yaw)
        val across = if (shape === back || shape === headrest) wide else narrow
        val n = shape.profile.size / 2
        var previous = -1
        for ((column, t) in across.withIndex()) {
            val start = vertices.size
            val edge = t * t * t * t
            val bevel = edge * edge
            val localX = shape.halfWidth * t
            for (i in 0 until n) {
                val py = shape.profile[2 * i]
                val pz = shape.profile[2 * i + 1]
                // Compress both edges of the extrusion to round the shoulders and side bolsters.
                val localZ = pz + (shape.midZ - pz) * shape.taper * bevel
                val localY = py - edge * shape.lowerSides
                vertices.add(Vertex(
                    x + localX * c + localZ * s,
                    y + localY - arc * .48f,
                    z - arc - localX * s + localZ * c,
                    shape.trim.u(i.toFloat() / (n - 1)), (t + 1f) * .5f,
                ))
            }
            if (previous >= 0) {
                for (i in 0 until n) {
                    val j = (i + 1) % n
                    quad(previous + i, start + i, previous + j, start + j)
                }
            }
            previous = start
            if (column == 0 || column == across.lastIndex) {
                // Cap both sides. Use an inward point to avoid a crease across the curved profile.
                val centre = vertices.size
                var cx = 0f
                var cy = 0f
                var cz = 0f
                for (i in 0 until n) {
                    cx += vertices[start + i].x
                    cy += vertices[start + i].y
                    cz += vertices[start + i].z
                }
                vertices.add(Vertex(cx / n, cy / n, cz / n, shape.trim.u(.10f), (t + 1f) * .5f))
                for (i in 0 until n) {
                    val a = start + i
                    val b = start + (i + 1) % n
                    indices.add(centre)
                    indices.add(if (column == 0) a else b)
                    indices.add(if (column == 0) b else a)
                }
            }
        }
    }

    private fun CinemaGeometry.quad(a: Int, b: Int, c: Int, d: Int) {
        indices.add(a); indices.add(b); indices.add(c)
        indices.add(c); indices.add(b); indices.add(d)
    }
}
