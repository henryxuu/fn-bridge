package com.yingqiao.bridge

import com.yingqiao.bridge.ui.player.computeCinemaSurfaceSize
import com.yingqiao.bridge.ui.player.computeVrDirectSurfaceSize
import org.junit.Assert.assertEquals
import org.junit.Test

class CinemaSurfaceSizeTest {
    @Test
    fun native4kRemainsLossless3840x2160() {
        val (w, h) = computeCinemaSurfaceSize(
            sourceWidth = 3840,
            sourceHeight = 2160,
        )
        assertEquals(3840, w)
        assertEquals(2160, h)
    }

    @Test
    fun wideCinema4kPreservesExactAspectWithoutDownscale() {
        val (w, h) = computeCinemaSurfaceSize(
            sourceWidth = 3840,
            sourceHeight = 1608,
        )
        assertEquals(3840, w)
        assertEquals(1608, h)
    }

    @Test
    fun hdKeepsNativeDimensions() {
        assertEquals(1920 to 1080, computeCinemaSurfaceSize(1920, 1080))
        assertEquals(1280 to 720, computeCinemaSurfaceSize(1280, 720))
    }

    @Test
    fun dci4kFullSbs4kAnd8kRemainLossless() {
        assertEquals(
            4096 to 2160,
            computeCinemaSurfaceSize(4096, 2160),
        )
        assertEquals(
            7680 to 2160,
            computeCinemaSurfaceSize(7680, 2160),
        )
        assertEquals(
            3840 to 4320,
            computeCinemaSurfaceSize(3840, 4320),
        )
        assertEquals(
            7680 to 4320,
            computeCinemaSurfaceSize(7680, 4320),
        )
    }

    @Test
    fun vrDirectSurfaceSizePreservesFull8k() {
        assertEquals(8192 to 4096, computeVrDirectSurfaceSize(8192, 4096))
        assertEquals(7680 to 3840, computeVrDirectSurfaceSize(7680, 3840))
        assertEquals(4096 to 2048, computeVrDirectSurfaceSize(4096, 2048))
    }
}
