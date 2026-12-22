package com.yingqiao.bridge

import com.yingqiao.bridge.ui.player.stereo2d3d.DtsContinuity
import com.yingqiao.bridge.ui.player.stereo2d3d.SurroundMixer
import com.yingqiao.bridge.ui.player.stereo2d3d.SurroundPreview
import com.yingqiao.bridge.ui.player.stereo2d3d.SurroundPreview.Route
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class SurroundMixerTest {
    @Test fun firstMissingOrInvalidExtensionLocksOnlyThisStream() {
        val session = DtsContinuity(true)
        repeat(1000) {
            assertTrue(session.tryExtension(true))
            assertTrue(session.acceptHd(1, 512, 512))
        }
        assertFalse(session.tryExtension(false))
        repeat(50) { assertFalse(session.tryExtension(it % 2 == 0)) }
        assertFalse(DtsContinuity(false).tryExtension(true))
        assertFalse(DtsContinuity(true).apply { tryExtension(false) }.tryExtension(true))
        val wrong = DtsContinuity(true)
        assertFalse(wrong.acceptHd(2, 512, 512))
        assertFalse(wrong.tryExtension(true))
        assertFalse(DtsContinuity(true).acceptHd(1, 256, 512))
        assertFalse(DtsContinuity(true).acceptHd(1, 0, 0))
        assertTrue(DtsContinuity(true).acceptHd(1, 1024, 1024))
    }

    @Test fun sourceAndFrameMustAgree() {
        val hd = SurroundPreview.Presentation(true, true, "7.1")
        assertTrue(hd.accepts(1))
        assertFalse(hd.accepts(2))
        assertFalse(hd.copy(cinema = false).accepts(1))
        assertFalse(hd.copy(enabled = false).accepts(1))
        assertFalse(hd.copy(layout = "5.1.2").accepts(1))
        assertFalse(hd.copy(layout = null).accepts(1))
        assertTrue(hd.copy(layout = "5.1(side)").accepts(2))
        assertFalse(hd.copy(layout = "5.1(side)").accepts(3))
    }

    private fun output(mixer: SurroundMixer, layout: Int, route: Route, frames: Int,
                       value: (frame: Int, index: Int) -> Int): ShortArray {
        val channels = if (layout == 1 || layout == 4) 8 else 6
        val input = ByteBuffer.allocate(frames * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(frames) { f -> repeat(channels) { i -> input.putShort(value(f, i).toShort()) } }
        val out = ByteBuffer.allocate(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        input.flip()
        mixer.mix(input, out, layout, route)
        assertFalse(input.hasRemaining())
        assertEquals(frames * 4, out.position())
        out.flip()
        return ShortArray(frames * 2).also { out.asShortBuffer().get(it) }
    }

    @Test fun unconfirmedEightChannelLayoutNeverUsesDirectionalProcessing() {
        assertFalse(SurroundPreview.Presentation(true, true, "7.1").accepts(4))
        val mixer = SurroundMixer()
        fun mix(layout: Int, route: Route) = output(mixer, layout, route, 1600) { f, i ->
            if (f % 200 == 0 && i == 6) 7000 else 0
        }
        val ordinary = mix(4, Route.UNKNOWN)
        for (route in listOf(Route.HEADPHONES, Route.SPEAKER)) {
            assertFalse(ordinary.contentEquals(mix(1, route)))
            assertArrayEquals(ordinary, mix(4, route))
        }
    }

    @Test fun fixedStereoAndPeakBoundSurviveFormatAndRouteChanges() {
        val mixer = SurroundMixer()
        for (layout in listOf(1, 2, 1, 3)) for (route in Route.entries) {
            val data = output(mixer, layout, route, 1733) { frame, _ ->
                if (frame % 10 < 5) 32767 else -32768
            }
            assertTrue(data.any { it.toInt() != 0 })
            assertTrue(data.all { abs(it.toInt()) <= 29200 })
            assertTrue(data.indices.step(2).all { data[it] == data[it + 1] })
        }
    }

    @Test fun sideAndBackProduceDifferentStereoOnlyInPreviewAndSeekClearsHistory() {
        val mixer = SurroundMixer()
        fun pulse(route: Route, channel: Int): ShortArray {
            mixer.reset()
            return output(mixer, 1, route, 1200) { f, i -> if (f == 1000 && i == channel) 5000 else 0 }
        }
        assertArrayEquals(pulse(Route.UNKNOWN, 4), pulse(Route.UNKNOWN, 6))
        for (route in listOf(Route.HEADPHONES, Route.SPEAKER)) {
            assertFalse(pulse(route, 4).contentEquals(pulse(route, 6)))
            output(mixer, 1, route, 512) { _, _ -> 8000 }
            mixer.reset()
            assertTrue(output(mixer, 1, route, 512) { _, _ -> 0 }.all { it.toInt() == 0 })
        }
    }
}
