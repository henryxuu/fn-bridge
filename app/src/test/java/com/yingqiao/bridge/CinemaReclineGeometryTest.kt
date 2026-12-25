package com.yingqiao.bridge

import com.yingqiao.bridge.domain.model.CinemaLayout
import com.yingqiao.bridge.ui.player.CinemaDock
import com.yingqiao.bridge.ui.player.CinemaPose
import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class CinemaReclineGeometryTest {
    private val deg = (PI / 180).toFloat()
    private val seated = CinemaPose(.2f, 1.1f, -.4f, 179f * deg)

    private fun read(pose: CinemaPose, roll: Float = 0f, heading: Float? = null): CinemaPose {
        val q = pose.orientation()
        val c = cos(roll / 2)
        val s = sin(roll / 2)
        return checkNotNull(CinemaPose.fromHead(pose.x, pose.y, pose.z,
            q[0]*c + q[1]*s, q[1]*c - q[0]*s, q[2]*c + q[3]*s, q[3]*c - q[2]*s, heading))
    }

    @Test fun seatedDeadZoneKeepsThePreviousHorizontalFrame() {
        for (pitch in listOf(-15, -8, 0, 12, 15)) {
            assertEquals(seated, seated.copy(pitch = pitch * deg).forViewing())
        }
        for (pitch in listOf(-45, -16, 16, 45, 75, 90)) {
            val eye = seated.copy(pitch = pitch * deg)
            assertEquals(eye, eye.forViewing())
        }
    }

    @Test fun tiltedViewDropsHeadRollAndKeepsItsWorldOrigin() {
        for (pitch in listOf(-60, -20, 30, 55, 80, 87, 94)) {
            val eye = seated.copy(pitch = pitch * deg)
            for (roll in listOf(-30, 0, 20)) {
                val centered = read(eye, roll * deg).forViewing()
                assertEquals(eye, centered.copy(yaw = eye.yaw, pitch = eye.pitch))
                assertArrayEquals(eye.orientation(), centered.orientation(), 1e-5f)
            }
        }
    }

    @Test fun headRightKeepsTheScreenUprightAcrossBothPoles() {
        for (yaw in listOf(-179, -55, 0, 61, 179)) for (sign in listOf(-1, 1)) {
            var previous: CinemaPose? = null
            for (i in 860..940) {
                val eye = seated.copy(yaw = yaw * deg, pitch = i * .1f * sign * deg)
                val measured = read(eye)
                assertArrayEquals(eye.orientation(), measured.orientation(), 1e-5f)
                previous?.let { assertTrue(it.near(measured)) }
                previous = measured
            }
        }
    }

    @Test fun rolledHeadCrossesTheZenithWithoutTwistingAnEstablishedHeading() {
        var heading: Float? = null
        for (pitch in listOf(88.27f, 88.29f, 90f, 91.71f, 91.73f)) {
            val target = seated.copy(pitch = pitch * deg)
            val pose = read(target, 20f * deg, heading)
            assertArrayEquals(target.orientation(), pose.orientation(), 1e-5f)
            heading = pose.yaw
        }
    }

    @Test fun settlingRequiresBothHeadingAndPitchButSightLineUsesTheActualRay() {
        val reclined = seated.copy(pitch = 89f * deg)
        assertTrue(reclined.near(reclined.copy(yaw = -179f * deg)))
        assertFalse(reclined.near(reclined.copy(pitch = 85f * deg)))
        assertFalse(reclined.near(reclined.copy(y = reclined.y + .05f)))
        val turned = reclined.copy(yaw = -1f * deg)
        assertFalse(reclined.near(turned))
        assertEquals(2f * deg, reclined.angleTo(turned), 1e-5f)
        assertEquals(89f * deg, seated.angleTo(reclined), 1e-5f)
    }

    // Extract local +Y independently from the actual quaternion sent to the Stage.
    private fun up(q: FloatArray) = floatArrayOf(
        2*(q[0]*q[1] - q[2]*q[3]), 1 - 2*(q[0]*q[0] + q[2]*q[2]), 2*(q[1]*q[2] + q[0]*q[3]),
    )

    @Test fun bothSidesKeepTheAuditoriumUpAxisAndCaptionGapEvenAtTheZenith() {
        for (pitch in listOf(-40, 0, 45, 75, 89, 90, 91)) for (left in listOf(true, false)) {
            val eye = seated.copy(pitch = pitch * deg)
            val dock = CinemaDock.place(eye, left)
            val lookingAtDock = read(dock)
            assertArrayEquals(up(eye.orientation()), up(dock.orientation()), 1e-5f)
            assertEquals(27.5f * deg, eye.angleTo(lookingAtDock), 1e-5f)
            assertEquals(55f * deg, CinemaDock.place(eye, !left).angleTo(dock), 1e-5f)
            assertEquals(left, CinemaDock.isLeft(eye, dock))
            assertFalse(CinemaDock.outOfReach(eye, dock))
            assertFalse(CinemaDock.outOfReach(lookingAtDock, dock))
            assertEquals(dock, CinemaDock.summon(eye, lookingAtDock, !left))
            for (scale in listOf(.0007f, .0008f, .00096f)) {
                val halfWidth = atan2(CinemaDock.widthDp(scale) * scale / 2, CinemaDock.distance(scale))
                val captionEdge = atan2(CinemaDock.CAPTION_WIDTH_DP * scale / 2, CinemaLayout.CAPTION_DISTANCE)
                assertTrue(eye.angleTo(lookingAtDock) - halfWidth >= captionEdge + deg - 1e-5f)
                val edge = read(eye.turnLocal((27.5f * deg + halfWidth) * if (left) 1f else -1f))
                assertEquals(0f, eye.elevationOf(edge), 1e-5f)
                assertFalse(CinemaDock.outOfReach(edge, dock))
            }
        }
    }

    @Test fun wakingFromAnotherPositionOrAfterSittingUpOnlyRecallsTheRemote() {
        val eye = seated.copy(pitch = 90f * deg)
        val moved = eye.copy(x = eye.x + .8f, pitch = 85f * deg)
        assertEquals(CinemaDock.place(eye.copy(x = moved.x), true), CinemaDock.summon(eye, moved, true))
        assertEquals(seated, CinemaDock.summon(eye, seated, true))
        assertEquals(eye, CinemaDock.summon(seated, eye, false))
        assertEquals(90f * deg, eye.pitch, 0f)
    }
}
