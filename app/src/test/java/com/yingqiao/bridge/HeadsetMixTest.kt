package com.yingqiao.bridge

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import com.yingqiao.bridge.ui.player.stereo2d3d.HeadsetDownmixAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class HeadsetMixTest {
    private fun downmix(frame: List<Int>, chunks: List<Int>): List<Int> {
        val mixer = HeadsetDownmixAudioProcessor()
        assertEquals(2, mixer.configure(AudioFormat(48_000, frame.size, C.ENCODING_PCM_16BIT)).channelCount)
        mixer.flush()
        val samples = mutableListOf<Int>()
        fun drain() {
            val output = mixer.output
            while (output.hasRemaining()) samples.add(output.short.toInt())
        }
        for (count in chunks) {
            val input = ByteBuffer.allocateDirect(count * frame.size * 2).order(ByteOrder.nativeOrder())
            repeat(count) { frame.forEach { input.putShort(it.toShort()) } }
            input.flip()
            mixer.queueInput(input)
            assertFalse(input.hasRemaining())
            drain()
        }
        mixer.queueEndOfStream()
        drain()
        assertTrue(mixer.isEnded)
        mixer.reset()
        return samples
    }

    @Test fun stereoIsNotConvertedAgain() {
        val mixer = HeadsetDownmixAudioProcessor()
        val output = mixer.configure(AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
        assertEquals(AudioFormat.NOT_SET, output)
    }

    @Test fun centerDialogueHitsBothEarsEvenAtFinalPartialBlock() {
        val result = downmix(listOf(0, 0, 10_000, 0, 0, 0), listOf(30, 171, 1, 185, 69))
        assertEquals(912, result.size)
        assertTrue(result.all { it == 7071 })
    }

    @Test fun loudSevenPointOneStaysWithinHeadroomAndPreservesLength() {
        val frame = List(8) { 32767 }
        val whole = downmix(frame, listOf(905))
        assertEquals(1810, whole.size)
        assertTrue(whole.all { it in 29_198..29_201 })
        assertEquals(whole, downmix(frame, listOf(1, 199, 500, 205)))
    }
}
