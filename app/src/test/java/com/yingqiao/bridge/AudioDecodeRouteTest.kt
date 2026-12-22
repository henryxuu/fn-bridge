package com.yingqiao.bridge

import com.yingqiao.bridge.ui.player.stereo2d3d.AudioStreamKey
import com.yingqiao.bridge.ui.player.stereo2d3d.SurroundGuard
import com.yingqiao.bridge.ui.player.stereo2d3d.SurroundVisit
import com.yingqiao.bridge.ui.player.stereo2d3d.supportsSurroundDecode
import org.junit.Assert.*
import org.junit.Test

class AudioDecodeRouteTest {
    private val track = AudioStreamKey("2", "audio/vnd.dts", "en", 8, 48_000)

    @Test fun keepsOriginalRendererForAlternativeVideoAndStreamPaths() {
        for (mask in 0..15) {
            assertEquals(mask == 0, supportsSurroundDecode(
                mask and 1 != 0, mask and 2 != 0, mask and 4 != 0, mask and 8 != 0,
            ))
        }
    }

    @Test fun oneRecoveryPerActualTrackAndFileVisit() {
        val visit = SurroundVisit()
        val first = checkNotNull(visit.resolve(track))
        val next = track.copy(id = "3")
        assertNull(visit.retryOnce(SurroundGuard()))
        assertEquals(track, visit.retryOnce(first))
        assertNull(visit.retryOnce(first))
        assertNull(visit.resolve(track))
        assertFalse(visit.isLegacy(next))
        assertNotSame(first, visit.resolve(next))
        assertNotNull(SurroundVisit().resolve(track))
    }

    @Test fun noHdReprobeWhenRecreatingDecoderWithinVisit() {
        val visit = SurroundVisit()
        val first = checkNotNull(visit.resolve(track))
        assertFalse(first.hdPolicy.tryExtension(false))
        first.discontinuity()
        val replacement = checkNotNull(visit.resolve(track.copy()))
        assertSame(first, replacement)
        assertFalse(replacement.hdPolicy.tryExtension(true))
        assertTrue(checkNotNull(visit.resolve(track.copy(id = "3"))).hdPolicy.tryExtension(true))
    }
}
