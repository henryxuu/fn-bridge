package com.yingqiao.bridge.ui.player.stereo2d3d

import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt

/** One stereo frame per input frame, including on a 7.1 -> core transition.
 * Limit linked pairs in bounded blocks without carrying audio across PTS boundaries. */
internal class SurroundMixer {
    private val six = VirtualSurroundDsp(48_000, 6)
    private val eight = VirtualSurroundDsp(48_000, 8)
    private val samples = FloatArray(8)
    private val stereo = FloatArray(2)
    private val block = FloatArray(192 * 2)
    private var gain = 1f
    private var blend = 0f
    private var map = 0
    private var speakers = false

    fun reset() {
        six.reset()
        eight.reset()
        gain = 1f
        blend = 0f
        map = 0
    }

    fun mix(pcm: ByteBuffer, out: ByteBuffer, layout: Int, target: SurroundPreview.Route) {
        val channels = pcmChannels(layout)
        val dsp = if (channels == 8) eight else six
        val weight = if (channels == 8) 0.5f else 0.7071f
        val desired = (layout == 1 || layout == 2) && target != SurroundPreview.Route.UNKNOWN
        val newSpeakers = target == SurroundPreview.Route.SPEAKER
        if (map != layout) {
            dsp.reset()
            blend = 0f
            map = layout
        }
        // Fade through ordinary playback when changing between output models.
        if (blend == 0f && desired) speakers = newSpeakers
        val enabled = desired && speakers == newSpeakers
        while (pcm.hasRemaining()) {
            val frames = minOf(block.size / 2, pcm.remaining() / (channels * 2))
            require(frames > 0)
            var peak = 0f
            repeat(frames) { frame ->
                for (c in 0 until channels) samples[c] = pcm.short * (1f / 32768f)
                val common = samples[2] * 0.7071f + samples[3] * 0.25f
                var l = samples[0] + common + samples[4] * weight
                var r = samples[1] + common + samples[5] * weight
                if (channels == 8) {
                    l += samples[6] * weight
                    r += samples[7] * weight
                }
                blend = if (enabled) minOf(1f, blend + STEP) else maxOf(0f, blend - STEP)
                if (blend > 0f) {
                    dsp.render(samples, speakers, stereo)
                    l += blend * (stereo[0] - l)
                    r += blend * (stereo[1] - r)
                }
                block[2 * frame] = l
                block[2 * frame + 1] = r
                peak = maxOf(peak, abs(l), abs(r))
            }
            val limit = if (peak > HEADROOM) HEADROOM / peak else 1f
            val start = minOf(gain, limit)
            gain = minOf(limit, start + (1f - start) * (frames / 7680f))
            val step = (gain - start) / frames
            repeat(frames) { frame ->
                val scale = (start + frame * step) * 32768f
                out.putShort((block[2 * frame] * scale).roundToInt().toShort())
                out.putShort((block[2 * frame + 1] * scale).roundToInt().toShort())
            }
        }
        if (blend == 0f) dsp.reset()
    }

    private companion object {
        const val STEP = 1f / 768f
        const val HEADROOM = 29200f / 32768f
    }
}
