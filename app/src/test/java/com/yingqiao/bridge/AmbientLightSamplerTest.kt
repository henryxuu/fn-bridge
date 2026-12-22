package com.yingqiao.bridge

import com.yingqiao.bridge.domain.model.StereoMode
import com.yingqiao.bridge.ui.player.stereo2d3d.AmbientLightSampler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AmbientLightSamplerTest {
    private fun frame(color: (Int, Int) -> Int): ByteArray {
        val pixels = ByteArray(32 * 18 * 4)
        for (y in 0 until 18) {
            for (x in 0 until 32) {
                val rgb = color(x, y)
                val i = (y * 32 + x) * 4
                pixels[i] = (rgb shr 16).toByte()
                pixels[i + 1] = (rgb shr 8).toByte()
                pixels[i + 2] = rgb.toByte()
                pixels[i + 3] = 0xff.toByte()
            }
        }
        return pixels
    }

    @Test
    fun leftAndRightColorsFollowEachEyeEvenWithBlackBars() {
        for (layout in listOf(StereoMode.MONO, StereoMode.SIDE_BY_SIDE)) {
            val eyeWidth = if (layout == StereoMode.MONO) 32 else 16
            val sample = AmbientLightSampler(32, 18).sample(frame { x, y ->
                when {
                    y !in 3..14 -> 0
                    x % eyeWidth < eyeWidth / 2 -> 0xff0000
                    else -> 0x0000ff
                }
            }, layout)
            assertTrue(sample.left.r > 4f * sample.left.b)
            assertTrue(sample.right.b > 4f * sample.right.r)
            assertEquals(sample.left.r, sample.right.b, 0.001f)
        }
    }

    @Test
    fun ouReadbackStartsAtBottomAndPreservesEdgeColors() {
        val sampler = AmbientLightSampler(32, 18)
        val sample = sampler.sample(frame { _, y ->
            if (y % 9 < 4) 0x00ff00 else 0xff0000
        }, StereoMode.TOP_AND_DOWN)
        assertTrue(sample.bottom.g > 3f * sample.bottom.r)
        assertTrue(sample.top.r > 3f * sample.top.g)
    }

    @Test
    fun smoothsFlashesButClearsAnActualBlackFrameImmediately() {
        val sampler = AmbientLightSampler(32, 18)
        val black = frame { _, _ -> 0 }
        val white = frame { _, _ -> 0xffffff }
        fun next(pixels: ByteArray, time: Long) =
            sampler.sample(pixels, StereoMode.MONO, time, false).bottom.peak
        assertEquals(0f, next(black, 0), 0f)
        val flash = next(white, 125)
        assertTrue(flash > 0f && flash < next(white, 250))
        assertEquals(0f, next(black, 375), 0f)
    }

    @Test
    fun warmRegionMovesBetweenZonesAndLeavesCoolBackgroundBehind() {
        fun scene(left: Boolean) = frame { x, y ->
            val start = if (left) 0 else 24
            if (x in start until start + 8 && y >= 12) 0xff7700 else 0x001144
        }
        val sampler = AmbientLightSampler(32, 18)
        val first = sampler.sample(scene(true), StereoMode.MONO, 0, false)
        assertEquals(4, first.topZones.size)
        assertEquals(3, first.leftZones.size)
        assertTrue(first.leftZones.first().r > first.leftZones.last().r + 0.5f)
        assertTrue(first.topZones.first().r > first.topZones.last().r + 0.5f)
        assertTrue(first.topZones.last().b > first.topZones.last().r)
        val second = sampler.sample(scene(false), StereoMode.MONO, 125, false)
        assertTrue(second.topZones.last().r > 0.5f)
        assertTrue(second.topZones.first().r < 0.1f)
        assertTrue(second.rightZones.first().r > second.rightZones.last().r + 0.4f)
        assertTrue(first.topZones.first().r > 0.5f) // snapshots remain immutable
    }

    @Test
    fun bothEyesHaveOneDisplayedHotspotWithoutASeam() {
        for (layout in listOf(StereoMode.MONO, StereoMode.SIDE_BY_SIDE, StereoMode.TOP_AND_DOWN)) {
            val w = if (layout == StereoMode.SIDE_BY_SIDE) 16 else 32
            val h = if (layout == StereoMode.TOP_AND_DOWN) 9 else 18
            val picture = frame { x, y ->
                if (x % w >= 3 * w / 4 && y % h < h / 3) 0xff5500 else 0
            }
            val sample = AmbientLightSampler(32, 18).sample(picture, layout)
            assertTrue(sample.bottomZones.last().r > 0.7f)
            assertEquals(0f, sample.bottomZones[0].peak, 0f)
            assertEquals(0f, sample.bottomZones[1].peak, 0f)
            assertTrue(sample.rightZones.last().r > sample.rightZones.first().r + 0.5f)
        }
    }

    @Test
    fun bottomTextAndAnIsolatedWhitePointDoNotLightBlackBars() {
        val picture = frame { x, y ->
            if ((x in 7..24 && y in 2..3) || (x == 0 && y == 17)) 0xffffff else 0
        }
        val sample = AmbientLightSampler(32, 18).sample(picture, StereoMode.MONO)
        assertTrue((sample.leftZones + sample.rightZones + sample.topZones + sample.bottomZones)
            .all { it.peak == 0f })
    }

    @Test
    fun pausedFrameUsesBothPictureEdgesThroughRaisedBarsNoiseAndSubtitles() {
        // 2.39:1 inside a 16:9 frame occupies roughly 13–14 of the 18 sampled rows.
        val sampler = AmbientLightSampler(32, 18)
        val reference = sampler.sample(frame { _, _ -> 0x996633 }, StereoMode.MONO)
        for (rows in 2..3) for (gray in listOf(0, 8, 12, 16, 20)) {
            sampler.reset()
            val letterbox = frame { x, y ->
                when {
                    y in rows until 18 - rows -> 0x996633
                    y == rows - 1 && x in 7..24 -> 0xffffff
                    y >= 18 - rows && x in 1..2 -> 0x2288ee
                    else -> gray * 0x010101
                }
            }
            val sample = sampler.sample(letterbox, StereoMode.MONO, 0, false)
            for (zone in sample.topZones + sample.bottomZones) {
                assertEquals(reference.top.r, zone.r, 0.001f)
                assertEquals(reference.top.b, zone.b, 0.001f)
            }
        }
    }

    @Test
    fun nearBlackMatteDoesNotLightUpOrSwallowDarkChromaticPicture() {
        val sampler = AmbientLightSampler(32, 18)
        val matte = frame { x, y -> if (y == 2 && x in 7..22) 0xffffff else 0x101010 }
        assertEquals(0f, sampler.sample(matte, StereoMode.MONO, 0, false).bottom.peak, 0f)
        val blueNight = frame { _, _ -> 0x050d17 }
        assertTrue(sampler.sample(blueNight, StereoMode.MONO, 1000, false).top.b > 0.08f)
        val sky = frame { _, y -> if (y in 2..15) 0x747474 else 0x050d17 }
        sampler.reset()
        repeat(6) { n ->
            val sample = sampler.sample(sky, StereoMode.MONO, n * 125L, false)
            assertTrue(sample.top.r < 0.40f)
        }
    }

    @Test
    fun pillarboxAndReturnedFullFrameFollowActualContent() {
        val sampler = AmbientLightSampler(32, 18)
        val narrow = frame { x, _ -> if (x in 4..27) 0x777777 else 0x111111 }
        assertEquals(0x77 / 255f, sampler.sample(narrow, StereoMode.MONO, 0, false).left.r, 0.001f)
        val full = frame { x, _ -> if (x < 4) 0xff2200 else 0x777777 }
        assertTrue(sampler.sample(full, StereoMode.MONO, 125, false).left.r > 0.70f)
    }

    @Test
    fun oneContinuousResponsePerZonePreservesHueTrajectory() {
        val sampler = AmbientLightSampler(32, 18)
        fun color(rgb: Int, t: Long) = sampler.sample(frame { _, _ -> rgb }, StereoMode.MONO, t, false).top
        color(0xff0000, 0)
        val mixed = color(0x0000ff, 125)
        assertTrue(mixed.r > 0f && mixed.b > 0f)
        assertEquals(1f, mixed.r + mixed.b, 0.001f)
        fun afterDrop(rgb: Int): Float {
            sampler.reset()
            color(0xcccccc, 0)
            return color(rgb, 125).r
        }
        // These neighbouring colours used to fall on opposite sides of a 0.35 drop.
        assertEquals(afterDrop(0x727272), afterDrop(0x737373), 0.01f)
    }

    @Test
    fun weakBoundaryNeedsPersistenceButWiderPictureAppearsImmediately() {
        val sampler = AmbientLightSampler(32, 18)
        val letterbox = frame { _, y ->
            when (y) {
                3, 14 -> 0x222222
                in 4..13 -> 0x888888
                else -> 0
            }
        }
        fun topAt(time: Long) = sampler.sample(letterbox, StereoMode.MONO, time, false).top.r
        val first = topAt(0)
        assertEquals(first, topAt(125), 0.0001f)
        assertTrue(topAt(250) > first + 0.05f)
        val expanded = frame { _, y -> if (y > 14) 0xff3300 else 0 }
        assertTrue(sampler.sample(expanded, StereoMode.MONO, 375, false).top.r > 0.6f)
    }

    @Test
    fun smoothingUsesElapsedTimeAndResetsOnSeekOrLayoutChange() {
        val black = frame { _, _ -> 0 }
        val gray = frame { _, _ -> 0x777777 }
        fun rise(vararg times: Long): Float {
            val sampler = AmbientLightSampler(32, 18)
            sampler.sample(black, StereoMode.MONO, 0, false)
            return times.map { sampler.sample(gray, StereoMode.MONO, it, false).left.r }.last()
        }
        assertEquals(rise(120), rise(40, 80, 120), 0.0001f)
        val sampler = AmbientLightSampler(32, 18)
        val blue = frame { _, _ -> 0x0000ff }
        sampler.sample(blue, StereoMode.MONO, 0, false)
        assertEquals(0f, sampler.sample(frame { _, _ -> 0xff0000 }, StereoMode.SIDE_BY_SIDE, 1, false).left.b, 0f)
        sampler.reset()
        assertEquals(0f, sampler.sample(blue, StereoMode.SIDE_BY_SIDE, 2, false).left.r, 0f)
    }

    @Test
    fun reducedWorkKeepsLeftAndRightPoolsSeparateAndPreservesZoneCount() {
        val picture = frame { x, y -> if (x > 20 && y < 7) 0xff8800 else 0 }
        val sample = AmbientLightSampler(32, 18).sample(picture, StereoMode.MONO, 0, true)
        assertTrue(sample.reduced)
        assertEquals(4, sample.bottomZones.size)
        assertEquals(3, sample.leftZones.size)
        assertEquals(sample.bottomZones[2], sample.bottomZones[3])
        assertTrue(sample.bottomZones[3].r > 0.5f)
        assertEquals(0f, sample.bottomZones[0].peak, 0f)
        assertEquals(0f, sample.left.peak, 0f)
    }
}
