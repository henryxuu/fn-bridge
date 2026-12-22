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

        // A thin apron just below the screen. Keep the peak close to the lip, above
        // the seat crests. The same static mesh flattens when its Z scale is tiny.
        fun pool(side: Float) = CinemaGeometry().apply {
            val arc = CinemaLayout(1f, 1f, 1f, 0f, curved = true)
            grid(16, 2) { u, v ->
                val t = .5f + .5f * (1.225f * u - .225f)
                val x = side * arc.screenX(t) / arc.screenX(1f)
                val z = arc.screenZ(t) / arc.rise
                val drop = when (v) { 0f -> 1f; .5f -> .115f; else -> 0f }
                Vertex(x, -drop, z, u, v)
            }
        }

        // One draw per side. The two faces share a continuous falloff texture across
        // the proscenium corner, extending towards the audience along the side wall.
        fun wallSpill(side: Float) = CinemaGeometry().apply {
            // The 0.5 UV peak is just outside the projected picture, not at the corner.
            grid(2) { u, v ->
                val x = when (u) { 0f -> -1f; .5f -> -.92f; else -> 0f }
                Vertex(side * x, v - .5f, 0f, min(u, .82f), v)
            }
            grid(1) { u, v -> Vertex(0f, v - .5f, u, .82f + .18f * u, v, -side, 0f) }
        }

        fun seats(row: Int) = CinemaSeating.bank(near = row == 0)
    }
}

internal enum class CinemaPart(val lightLayer: Boolean = false) {
    WALLS, CEILING, BACK_ROW, FRONT_ROW,
    LEFT_POOL(true), RIGHT_POOL(true), LEFT_SPILL(true), RIGHT_SPILL(true),
}

internal data class CinemaPlacement(
    val x: Float, val y: Float, val z: Float, val width: Float = 1f, val depth: Float = 1f,
    val height: Float = 1f,
)

/** Positions are relative to the captured eye, with negative Z looking into the room. */
internal fun CinemaLayout.placement(
    part: CinemaPart,
    room: CinemaRoom = CinemaRoom.PRIVATE,
    reduced: Boolean = false,
): CinemaPlacement {
    return when (part) {
        CinemaPart.WALLS, CinemaPart.CEILING -> CinemaPlacement(0f, 0f, -distance)
        CinemaPart.FRONT_ROW, CinemaPart.BACK_ROW ->
            CinemaSeating.placement(this, near = part == CinemaPart.BACK_ROW)
        CinemaPart.LEFT_POOL, CinemaPart.RIGHT_POOL -> {
            val span = if (reduced) .85f else 1f
            val coverage = (if (room == CinemaRoom.DARK) .76f else 1f) * span
            val extent = min(min(height * .22f, 1.12f), bottom + 4.93f) * coverage
            CinemaPlacement(0f, bottom - .032f, -distance + .006f,
                width = screenX(1f) * span, depth = rise.coerceAtLeast(.001f) * span * span, height = extent)
        }
        CinemaPart.LEFT_SPILL, CinemaPart.RIGHT_SPILL -> {
            val side = if (part == CinemaPart.LEFT_SPILL) -1f else 1f
            // Inset the additive layer from both walls. At 120% curved / front row
            // the picture can conceal the whole front wall. Start along the side in
            // that case, outside the projected picture for both eyes.
            val wallX = 7.98f
            val edgeSlope = (screenX(1f) + .04f) / (distance - rise)
            val cornerDistance = min(distance + .53f, (wallX - .18f) / edgeSlope)
            val front = (wallX - cornerDistance * edgeSlope).coerceIn(.18f, 5.8f)
            val extent = min(height * 1.22f, 2f * min(center + 4.95f, 7.06f - center))
            CinemaPlacement(side * wallX, center, -cornerDistance, front, 2.65f, extent)
        }
    }
}

internal fun CinemaPart.mesh() = when (this) {
    CinemaPart.WALLS -> CinemaGeometry.walls()
    CinemaPart.CEILING -> CinemaGeometry.ceiling()
    CinemaPart.BACK_ROW -> CinemaGeometry.seats(0)
    CinemaPart.FRONT_ROW -> CinemaGeometry.seats(1)
    CinemaPart.LEFT_POOL -> CinemaGeometry.pool(-1f)
    CinemaPart.RIGHT_POOL -> CinemaGeometry.pool(1f)
    CinemaPart.LEFT_SPILL -> CinemaGeometry.wallSpill(-1f)
    CinemaPart.RIGHT_SPILL -> CinemaGeometry.wallSpill(1f)
}

internal fun CinemaPart.visible(room: CinemaRoom, light: Boolean): Boolean = when (this) {
    CinemaPart.LEFT_POOL, CinemaPart.RIGHT_POOL -> light
    CinemaPart.LEFT_SPILL, CinemaPart.RIGHT_SPILL -> light && room == CinemaRoom.PRIVATE
    else -> room == CinemaRoom.PRIVATE
}
