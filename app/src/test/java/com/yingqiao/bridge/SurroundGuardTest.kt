package com.yingqiao.bridge

import androidx.media3.common.C
import com.yingqiao.bridge.ui.player.stereo2d3d.SurroundGuard
import com.yingqiao.bridge.ui.player.stereo2d3d.SurroundMixer
import com.yingqiao.bridge.ui.player.stereo2d3d.SurroundPreview.Route
import com.yingqiao.bridge.ui.player.stereo2d3d.TrueHdOutputGap
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class SurroundGuardTest {
    @Test fun trueHdNoPcmIsBoundedEvenWithoutTimestampsAndResetsAfterSync() {
        val gap = TrueHdOutputGap()
        assertTrue(gap.canSkip(1_000_000))
        assertTrue(gap.canSkip(1_499_999))
        assertFalse(gap.canSkip(1_500_000))
        gap.reset()
        assertTrue(gap.canSkip(25_000_000))
        gap.reset()
        repeat(511) { assertTrue(gap.canSkip(C.TIME_UNSET)) }
        assertFalse(gap.canSkip(C.TIME_UNSET))
        gap.reset()
        repeat(511) { assertTrue(gap.canSkip(0)) }
        assertFalse(gap.canSkip(0))
    }

    @Test fun missingExtensionIsStickyAcrossSeekAndDecoderReplacementOnlyForThatTrack() {
        val first = SurroundGuard()
        assertTrue(first.hdPolicy.tryExtension(true))
        assertFalse(first.hdPolicy.acceptHd(1, 256, 512))
        first.discontinuity()
        assertTrue(first.coreLocked)
        assertFalse(first.hdPolicy.tryExtension(true))
        val other = SurroundGuard()
        assertFalse(other.coreLocked)
        assertTrue(other.hdPolicy.tryExtension(true))
        assertTrue(other.hdPolicy.acceptHd(1, 512, 512))
        assertFalse(first.effectLocked)
    }

    private fun input(): ByteBuffer = ByteBuffer.allocate(16 * 1024).order(ByteOrder.LITTLE_ENDIAN).apply {
        repeat(1024 * 8) { putShort(((it * 47) % 12_000 - 6_000).toShort()) }
        flip()
    }

    private fun output() = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN)

    @Test fun successfulOutputMatchesTheOriginalMixerThroughRouteChangesAndFadeOut() {
        val reference = SurroundMixer()
        val mixer = SurroundMixer()
        val guard = SurroundGuard()
        for (route in listOf(Route.SPEAKER, Route.SPEAKER, Route.UNKNOWN, Route.HEADPHONES, Route.SPEAKER)) {
            val actual = output()
            val expected = output()
            val buffer = input()
            reference.mix(input(), expected, 1, route)
            assertEquals(route, guard.mixSafely(buffer, actual, route, { fail("Unexpected reset") }) {
                mixer.mix(buffer, actual, 1, it)
            })
            assertArrayEquals(expected.array(), actual.array())
            assertEquals(expected.position(), actual.position())
            assertEquals(0, buffer.remaining())
        }
        assertFalse(guard.effectLocked)
    }

    @Test fun filterFailureDiscardsPartialOutputAndReplaysTheSamePcmOnce() {
        val guard = SurroundGuard()
        val source = input()
        val actual = output()
        val mixer = SurroundMixer()
        var attempts = 0
        val target = guard.mixSafely(source, actual, Route.SPEAKER, { mixer.reset() }) { route ->
            attempts++
            if (route != Route.UNKNOWN) {
                source.position(16)
                actual.putInt(17)
                throw IllegalStateException("Injected DSP failure")
            }
            mixer.mix(source, actual, 1, route)
        }
        val expected = output()
        SurroundMixer().mix(input(), expected, 1, Route.UNKNOWN)
        assertEquals(2, attempts)
        assertEquals(Route.UNKNOWN, target)
        assertEquals(4096, actual.position())
        assertArrayEquals(expected.array(), actual.array())
        guard.discontinuity()
        assertTrue(guard.effectLocked)
        assertFalse(guard.coreLocked)
        assertEquals(Route.UNKNOWN, guard.mixSafely(input(), output(), Route.HEADPHONES, {}) {})
    }

    @Test fun unapprovedSourceTemporarilySuppressesOnlyTheEffect() {
        val guard = SurroundGuard()
        guard.allowEffect = false
        assertEquals(Route.UNKNOWN, guard.mixSafely(input(), output(), Route.SPEAKER, {}) {})
        guard.allowEffect = true
        assertEquals(Route.SPEAKER, guard.mixSafely(input(), output(), Route.SPEAKER, {}) {})
        assertFalse(guard.effectLocked)
    }

    // 480 frames at 48 kHz give 10 ms at 1x. No sleeps, so slow test hosts cannot alter this.
    private fun SurroundGuard.window(mixMs: Long = 7, decodeMs: Long = 4, packets: Int = 100) {
        repeat(packets) {
            coreTime(decodeMs * 1_000_000)
            mixed(mixMs * 1_000_000, 480, true)
        }
    }

    @Test fun effectRequiresSustainedMixerPressureAndRepeatedUnderrunsAfterLightsStop() {
        val guard = SurroundGuard()
        guard.onUnderrun(0, false)
        guard.window()
        guard.window()
        guard.onUnderrun(2_000, true)
        assertFalse(guard.effectLocked)
        guard.window()
        guard.onUnderrun(3_000, true)
        assertFalse(guard.effectLocked)
        guard.window()
        guard.onUnderrun(4_000, true)
        assertEquals("budget", guard.effectFailure)
        assertFalse(guard.coreLocked)
        guard.discontinuity()
        assertTrue(guard.effectLocked)
    }

    @Test fun decodeCostOnlyAndStaleSignalsNeverMuteTheEffect() {
        val guard = SurroundGuard()
        guard.onUnderrun(0, true)
        repeat(3) { guard.window(mixMs = 1, decodeMs = 15) }
        guard.onUnderrun(3000, true)
        assertFalse(guard.effectLocked)
        repeat(2) { guard.window() }
        guard.discontinuity()
        guard.onUnderrun(5000, true)
        assertFalse(guard.effectLocked)
        repeat(2) { guard.window() }
        guard.onUnderrun(16000, true)
        assertFalse(guard.effectLocked)
        repeat(2) { guard.window() }
        guard.mixed(12_000_000, 480, false)
        guard.onUnderrun(18000, true)
        assertFalse(guard.effectLocked)
    }

    @Test fun speedScalesWorkBudgetAndDiagnosticsReportBothDecodeCosts() {
        val guard = SurroundGuard()
        repeat(100) {
            guard.coreTime(800_000L)
            guard.hdTime(200_000L)
            guard.mixed((it + 1L) * 1000L, 480, true)
        }
        assertTrue(guard.diagnostics().contains("coreUs=100/800/800/800 hdUs=100/200/200/200"))
        assertTrue(guard.diagnostics().contains("mixUs=100/95/99/100"))
        assertTrue(guard.diagnostics().contains("loadPermille=100/109/109/110"))
        guard.discontinuity()
        guard.speed = 2f
        guard.onUnderrun(500, true)
        repeat(2) { guard.window(mixMs = 4, decodeMs = 2, packets = 200) }
        guard.onUnderrun(2500, true)
        assertTrue(guard.effectLocked)
    }
}
