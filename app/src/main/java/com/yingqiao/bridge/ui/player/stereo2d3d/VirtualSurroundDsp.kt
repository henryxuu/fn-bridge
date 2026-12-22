package com.yingqiao.bridge.ui.player.stereo2d3d

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Fixed cinema directions for the listening trial. Synthetic, symmetrical ear
 * responses, not measured HRTFs. The caller must verify and order the channels
 * before use (FL FR FC LFE [BL BR] SL SR), and limit both ears together after
 * mixing. Only the far ear is delayed, so dialogue needs no extra buffering.
 */
internal class VirtualSurroundDsp(sampleRate: Int, channels: Int) {
    init {
        require(sampleRate in 8_000..384_000)
        require(channels == 6 || channels == 8)
    }

    private val front = PairFilter(sampleRate, Direction.FRONT)
    private val surround = PairFilter(sampleRate, if (channels == 6) Direction.SURROUND else Direction.BACK)
    private val side = if (channels == 8) PairFilter(sampleRate, Direction.SIDE) else null

    fun reset() {
        front.reset()
        surround.reset()
        side?.reset()
    }

    // One normalized PCM frame. Reuse both arrays and never clip individual channels.
    fun render(samples: FloatArray, speakers: Boolean, output: FloatArray) {
        val common = samples[2] * 0.7071f + samples[3] * 0.25f
        output[0] = common
        output[1] = common
        front.mix(samples, 0, speakers, output)
        surround.mix(samples, 4, speakers, output)
        side?.mix(samples, 6, speakers, output)
    }

    // Trial values. Different pinna dips help distinguish directions with
    // similar arrival times (in particular front 30° and back 145°).
    private enum class Direction(
        val degrees: Int,
        val weight: Float,
        val lowCrossfeed: Float,
        val highCrossfeed: Float,
        val dipHz: Int,
        val dipDepth: Float,
    ) {
        FRONT(30, 1f, 0.37f, 0.12f, 10_000, 0.18f),
        SIDE(90, 0.5f, 0.27f, 0.03f, 8_500, 0.21f),
        SURROUND(110, 0.7071f, 0.29f, 0.05f, 7_000, 0.38f),
        BACK(145, 0.5f, 0.35f, 0.13f, 5_800, 0.64f),
    }

    private class PairFilter(sampleRate: Int, private val direction: Direction) {
        // Spherical head approximation, folded into the front hemisphere for ITD.
        private val angle = min(direction.degrees, 180 - direction.degrees) * PI / 180
        private val delay = (sampleRate * 0.0875 / 343 * (angle + sin(angle))).roundToInt().coerceAtLeast(1)
        private val shadow = (1.0 - exp(-2 * PI * 1_250 / sampleRate)).toFloat()

        // Band-pass with unity peak, Q = 1.5. Subtract a fraction to make
        // the dip. Keep the centre frequency below Nyquist on low-rate input.
        private val omega = 2 * PI * min(0.43, direction.dipHz.toDouble() / sampleRate)
        private val alpha = sin(omega) / 3
        private val b0 = (alpha / (1 + alpha)).toFloat()
        private val a1 = (-2 * cos(omega) / (1 + alpha)).toFloat()
        private val a2 = ((1 - alpha) / (1 + alpha)).toFloat()

        private val left = Source()
        private val right = Source()
        private var cursor = 0

        fun reset() {
            left.reset()
            right.reset()
            cursor = 0
        }

        fun mix(samples: FloatArray, index: Int, speakers: Boolean, output: FloatArray) {
            // Open speakers already reach both ears. Use less electronic
            // crossfeed and milder coloration, without inverting the other side.
            val cross = if (speakers) 0.32f else 1f
            val depth = direction.dipDepth * if (speakers) 0.7f else 1f
            val directL = left.filter(samples[index], cross, depth)
            val directR = right.filter(samples[index + 1], cross, depth)
            // Sum each mirrored pair in the same order before adding it to the mix.
            output[0] += directL + right.delayed
            output[1] += directR + left.delayed
            if (++cursor == delay) cursor = 0
        }

        private inner class Source {
            private val farEar = FloatArray(delay)
            private var z1 = 0f
            private var z2 = 0f
            private var low = 0f

            fun reset() {
                farEar.fill(0f)
                z1 = 0f
                z2 = 0f
                low = 0f
            }

            var delayed = 0f
                private set

            fun filter(input: Float, cross: Float, depth: Float): Float {
                val x = input * b0
                val band = x + z1
                z1 = quiet(z2 - a1 * band)
                z2 = quiet(-x - a2 * band)
                val direct = direction.weight * (input - depth * band)
                low = quiet(low + shadow * (direct - low))

                // The head shadows treble more strongly than bass. Split each
                // source between the ears before delaying the far component,
                // preserving the ordinary downmix's gain at DC.
                val far = cross * (direction.highCrossfeed * direct +
                    (direction.lowCrossfeed - direction.highCrossfeed) * low)
                delayed = farEar[cursor]
                farEar[cursor] = far
                return direct - far
            }

            // Do not carry subnormal filter state through silent passages.
            private fun quiet(value: Float) = if (abs(value) < 1e-20f) 0f else value
        }
    }
}
