package com.yingqiao.bridge

import com.yingqiao.bridge.ui.player.stereo2d3d.VirtualSurroundDsp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualSurroundDspTest {
    // Return one impulse response per ear. The DSP must overwrite the previous frame.
    private fun impulse(channels: Int, channel: Int, speakers: Boolean, rate: Int = 48_000): Array<FloatArray> {
        val dsp = VirtualSurroundDsp(rate, channels)
        val samples = FloatArray(channels)
        val output = FloatArray(2) { Float.NaN }
        val ears = Array(2) { FloatArray(512) }
        samples[channel] = 1f
        for (i in ears[0].indices) {
            dsp.render(samples, speakers, output)
            ears[0][i] = output[0]
            ears[1][i] = output[1]
            samples[channel] = 0f
        }
        return ears
    }

    private fun FloatArray.magnitude(hz: Int): Double {
        val omega = 2 * PI * hz / 48_000
        var re = 0.0
        var im = 0.0
        for (i in indices) {
            re += this[i] * cos(omega * i)
            im -= this[i] * sin(omega * i)
        }
        return hypot(re, im)
    }

    @Test fun centerAndLfeStayCenteredWithoutDelayOrEcho() {
        for (speakers in listOf(false, true)) {
            for (channels in listOf(6, 8)) {
                for (channel in listOf(2, 3)) {
                    val ears = impulse(channels, channel, speakers)
                    assertEquals(if (channel == 2) 0.7071f else 0.25f, ears[0][0], 0f)
                    assertArrayEquals(ears[0], ears[1], 0f)
                    assertTrue(ears[0].drop(1).all { it == 0f })
                }
            }
        }
    }

    @Test fun everyDirectionalChannelIsMirroredWithFarEarDelayAndHeadShadow() {
        for (speakers in listOf(false, true)) {
            for (channels in listOf(6, 8)) {
                for (channel in listOf(0, 4, 6).filter { it < channels }) {
                    val left = impulse(channels, channel, speakers)
                    val right = impulse(channels, channel + 1, speakers)
                    assertArrayEquals(left[0], right[1], 0f)
                    assertArrayEquals(left[1], right[0], 0f)
                    assertTrue(left[0][0] > 0.3f)
                    assertTrue(left[1].indexOfFirst { it != 0f } in 10..35)
                    assertTrue(left[1].magnitude(8_000) < left[1].magnitude(300) * 0.5)
                    val weight = when {
                        channel == 0 -> 1f
                        channels == 6 -> 0.7071f
                        else -> 0.5f
                    }
                    assertEquals(weight, left[0].sum() + left[1].sum(), 1e-5f)
                }
            }
        }
    }

    @Test fun sideAndBackDifferInBothTimeAndSpectrum() {
        for (speakers in listOf(false, true)) {
            val back = impulse(8, 4, speakers)
            val side = impulse(8, 6, speakers)
            val surround = impulse(6, 4, speakers)
            val backDelay = back[1].indexOfFirst { it != 0f }
            val surroundDelay = surround[1].indexOfFirst { it != 0f }
            val sideDelay = side[1].indexOfFirst { it != 0f }
            assertTrue(backDelay < surroundDelay && surroundDelay < sideDelay)
            assertTrue(back[0].magnitude(5_800) < side[0].magnitude(5_800) * 0.7)
        }
    }

    @Test fun speakersAddLessCrossfeedThanHeadphones() {
        val headphones = impulse(8, 6, false)
        val speakers = impulse(8, 6, true)
        assertTrue(speakers[1].magnitude(300) < headphones[1].magnitude(300) * 0.5)
        assertTrue(speakers[0].magnitude(8_500) > headphones[0].magnitude(8_500))
    }

    @Test fun timeDifferenceScalesWithSampleRate() {
        for (rate in listOf(8_000, 44_100, 48_000, 96_000, 192_000, 384_000)) {
            val far = impulse(8, 6, false, rate)[1]
            val delay = far.indexOfFirst { it != 0f }
            assertEquals(0.000656, delay.toDouble() / rate, 0.51 / rate)
        }
    }

    @Test fun resetAtSeekDiscardsBothDelayedAudioAndFilterHistory() {
        val dsp = VirtualSurroundDsp(48_000, 8)
        val samples = FloatArray(8) { 1f }
        val output = FloatArray(2)
        repeat(17) { dsp.render(samples, false, output) }
        // The existing linked limiter, not this mixer, owns final headroom.
        assertTrue(output.all { it.isFinite() && abs(it) > 1f })
        dsp.reset()
        samples.fill(0f)
        repeat(256) {
            dsp.render(samples, true, output)
            assertEquals(0f, output[0], 0f)
            assertEquals(0f, output[1], 0f)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun stereoCannotBeUpmixed() {
        VirtualSurroundDsp(48_000, 2)
    }
}
