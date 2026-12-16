package com.yingqiao.bridge

import com.yingqiao.bridge.domain.model.CinemaSeat
import com.yingqiao.bridge.domain.model.CinemaSettings
import com.yingqiao.bridge.ui.player.CinemaFinish
import com.yingqiao.bridge.ui.player.CinemaPart
import com.yingqiao.bridge.ui.player.SeatTrim
import com.yingqiao.bridge.ui.player.mesh
import com.yingqiao.bridge.ui.player.placement
import kotlin.math.abs
import kotlin.math.tan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CinemaSeatGeometryTest {
    private val tiers = listOf(CinemaPart.BACK_ROW, CinemaPart.FRONT_ROW)

    @Test fun upholsteredPartsAreClosedSolidsWithConsistentWinding() {
        // A flat sheet cannot pass: every oriented edge needs exactly one opposite edge.
        val counts = IntArray(SeatTrim.entries.size)
        for (part in tiers) {
            val mesh = part.mesh()
            assertTrue(mesh.vertices.all { it.u in 0f..1f && it.v in 0f..1f })
            val edgeSet = HashSet<Pair<Int, Int>>()
            val vertices = Array(SeatTrim.entries.size) { HashSet<Int>() }
            val faces = IntArray(SeatTrim.entries.size)
            for ((a, b, c) in mesh.indices.chunked(3)) {
                val tile = (mesh.vertices[a].u * SeatTrim.entries.size).toInt()
                if (tile == SeatTrim.STEP.ordinal) continue
                faces[tile]++
                for ((i, j) in listOf(a to b, b to c, c to a)) {
                    assertEquals(tile, (mesh.vertices[j].u * SeatTrim.entries.size).toInt())
                    vertices[tile].add(i)
                    assertTrue(i != j && edgeSet.add(i to j))
                }
            }
            for ((i, j) in edgeSet) assertTrue((j to i) in edgeSet)
            // V − E + F = 2 for each closed cushion; every edge joins two triangles.
            for (tile in counts.indices) counts[tile] += (vertices[tile].size - faces[tile] / 2) / 2
        }
        assertEquals(32, counts[SeatTrim.HEAD.ordinal])
        assertEquals(32, counts[SeatTrim.BACK.ordinal])
        assertEquals(32, counts[SeatTrim.PAD.ordinal])
        assertEquals(41, counts[SeatTrim.ARM.ordinal])
    }

    @Test fun completeBanksClearEvenTheLowestCurvedCorners() {
        val banks = tiers.associateWith { it.mesh().vertices }
        for (seat in CinemaSeat.entries) for (width in 80..120 step 5) for (height in -3..15 step 3)
            for (curve in listOf(false, true)) for (ratio in listOf(9f / 16, 4f / 3, 16f / 9, 2.39f)) {
                val layout = CinemaSettings(seat = seat, widthPercent = width, elevation = height, curved = curve)
                    .layout(ratio)
                val slope = tan(layout.lowerAngle)
                for ((part, vertices) in banks) {
                    val base = layout.placement(part)
                    assertTrue(vertices.all { v ->
                        val depth = -(base.z + v.z)
                        depth > 0f && base.y + v.y < depth * slope - .01f
                    })
                }
            }
    }

    @Test fun elevationDoesNotRaiseWallsOrBringTheCeilingIntoThePicture() {
        val highest = CinemaSettings(seat = CinemaSeat.BACK, widthPercent = 120, elevation = 15, curved = true)
        val low = highest.copy(elevation = -3).layout(16f / 9)
        val high = highest.layout(16f / 9)
        for (part in listOf(CinemaPart.WALLS, CinemaPart.CEILING)) {
            val base = high.placement(part)
            assertEquals(base, low.placement(part))
            assertTrue(part.mesh().vertices.all {
                it.z < 0f || abs(it.x) > high.width / 2 || it.y > high.center + high.height / 2
            })
        }
    }

    @Test fun trimAndCupWellsRemainVisibleWithoutBrightGlare() {
        val atlas = CinemaFinish.VELVET
        val pixels = atlas.pixels()
        fun red(trim: SeatTrim, t: Float): Int {
            val pixel = pixels[atlas.width * (atlas.height / 2) + (trim.u(t) * atlas.width).toInt()]
            return (pixel shr 16) and 255
        }
        assertTrue(red(SeatTrim.HEAD, .56f) > red(SeatTrim.HEAD, .32f) + 15)
        assertTrue(red(SeatTrim.ARM, .535f) < red(SeatTrim.ARM, .48f))
        assertTrue(pixels.all { it ushr 24 == 255 && (it shr 16 and 255) <= 140 })
    }
}
