package com.yingqiao.bridge.ui.player

import com.yingqiao.bridge.domain.model.CinemaLayout
import com.yingqiao.bridge.domain.model.CinemaRoom
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Static indexed surfaces. Stage units are metres. Each material group draws as a single mesh. */
internal class CinemaGeometry {
    data class Vertex(val x: Float, val y: Float, val z: Float, val u: Float, val v: Float,
        val nx: Float = 0f, val nz: Float = 1f)

    val vertices = ArrayList<Vertex>()
    val indices = ArrayList<Int>()

    private inline fun grid(nx: Int, ny: Int = 1, vertex: (Float, Float) -> Vertex) {
        val start = vertices.size
        for (j in 0..ny) for (i in 0..nx) {
            vertices.add(vertex(i.toFloat() / nx, j.toFloat() / ny))
            if (i == nx || j == ny) continue
            val a = start + j * (nx + 1) + i
            val c = a + nx + 1
            indices.add(a); indices.add(a + 1); indices.add(c)
            indices.add(c); indices.add(a + 1); indices.add(c + 1)
        }
    }

    companion object {
        // Tallest supported screen top is 10.4 tan(15°) + 8.1 / 2 = 6.84 m.
        private const val CEILING_Y = 7.12f

        /** Same bottom-up UV convention as the Stage's existing video domes, front normal +Z. */
        fun screen() = CinemaGeometry().apply {
            val unit = CinemaLayout(1f, 1f, 1f, 0f, curved = true)
            grid(64) { u, v ->
                val angle = (u * 2f - 1f) * unit.halfArc
                Vertex(unit.screenX(u), v - .5f, unit.screenZ(u), u, v, -sin(angle), cos(angle))
            }
        }

        // The proscenium, side panels, soffit and seating have real binocular depth.
        // Keep the entire 120% screen and its curved edges in front of the wall.
        fun walls() = CinemaGeometry().apply {
            grid(1) { u, v -> Vertex((u - .5f) * 16f, v * (CEILING_Y + 5f) - 5f, -.55f, u, v) }
            for (side in listOf(-1f, 1f)) {
                grid(1) { u, v -> Vertex(side * 8f, v * (CEILING_Y + 5f) - 5f, u * 15.6f - .55f, u, v) }
            }
        }

        fun ceiling() = CinemaGeometry().apply {
            grid(1) { u, v -> Vertex((u - .5f) * 16f, CEILING_Y, v * 15.6f - .55f, u, v) }
            // The recessed pelmet belongs to the front wall. Its downlights remain
            // visible from the middle seat, behind even the most elevated picture.
            grid(1) { u, v ->
                Vertex((u - .5f) * 16f, 4.91f + .09f * v, -.55f + v * .43f, u, .48f + v * .04f)
            }
            grid(1) { u, v ->
                Vertex((u - .5f) * 16f, 5f + .15f * v, -.12f, u, .03f + v * .02f)
            }
            grid(1) { u, v ->
                Vertex((u - .5f) * 16f, 5.15f + v * .68f, -.12f - v * .43f, u, .28f + v * .1f)
            }
        }

        fun pool() = CinemaGeometry().apply {
            grid(1) { u, v -> Vertex(u - .5f, 0f, v - .5f, u, v) }
        }

        fun seats(row: Int) = CinemaSeating.bank(near = row == 0)
    }
}

internal enum class CinemaPart { WALLS, CEILING, BACK_ROW, FRONT_ROW, LEFT_POOL, RIGHT_POOL }

internal data class CinemaPlacement(
    val x: Float, val y: Float, val z: Float, val width: Float = 1f, val depth: Float = 1f,
)

/** Positions are relative to the captured eye, with negative Z looking into the room. */
internal fun CinemaLayout.placement(part: CinemaPart): CinemaPlacement {
    return when (part) {
        CinemaPart.WALLS, CinemaPart.CEILING -> CinemaPlacement(0f, 0f, -distance)
        CinemaPart.FRONT_ROW, CinemaPart.BACK_ROW ->
            CinemaSeating.placement(this, near = part == CinemaPart.BACK_ROW)
        CinemaPart.LEFT_POOL, CinemaPart.RIGHT_POOL -> {
            val sign = if (part == CinemaPart.LEFT_POOL) -1f else 1f
            CinemaPlacement(sign * width * .20f, min(-.4f, bottom - .22f), -distance + 1.32f,
                min(10f, width * .91f), 3.6f)
        }
    }
}

internal fun CinemaPart.mesh() = when (this) {
    CinemaPart.WALLS -> CinemaGeometry.walls()
    CinemaPart.CEILING -> CinemaGeometry.ceiling()
    CinemaPart.BACK_ROW -> CinemaGeometry.seats(0)
    CinemaPart.FRONT_ROW -> CinemaGeometry.seats(1)
    CinemaPart.LEFT_POOL, CinemaPart.RIGHT_POOL -> CinemaGeometry.pool()
}

internal fun CinemaPart.visible(room: CinemaRoom, light: Boolean): Boolean = when (this) {
    CinemaPart.LEFT_POOL, CinemaPart.RIGHT_POOL -> light
    else -> room == CinemaRoom.PRIVATE
}
