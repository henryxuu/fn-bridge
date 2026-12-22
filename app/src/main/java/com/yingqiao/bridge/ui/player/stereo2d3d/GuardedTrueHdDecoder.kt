package com.yingqiao.bridge.ui.player.stereo2d3d

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Media3 may group multiple TrueHD access units in one sample. A fresh decoder
 * cannot use units before the first major sync. Follow declared AU boundaries
 * only, and move the first output PTS to the first decodable unit.
 */
internal class TrueHdSync {
    var skippedUnits = 0
        private set

    fun findStart(input: ByteBuffer): Int {
        skippedUnits = 0
        var pos = input.position()
        while (pos < input.limit()) {
            if (input.limit() - pos < 4) return -1
            val length = ((input.get(pos).toInt() and 15) * 256 +
                (input.get(pos + 1).toInt() and 255)) * 2
            if (length < 4 || length > input.limit() - pos) return -1
            if (length >= 32 && input.get(pos + 4) == 0xf8.toByte() &&
                input.get(pos + 5) == 0x72.toByte() && input.get(pos + 6) == 0x6f.toByte() &&
                input.get(pos + 7) == 0xba.toByte()
            ) return pos
            pos += length
            skippedUnits++
        }
        return pos
    }

    // The only accepted sample rate is 48 kHz, i.e. 40 samples per AU.
    fun offsetUs(): Long = skippedUnits * 40_000_000L / 48_000L
}

/** Use media time, not wall time: pauses and a stalled network do not consume the budget.
 * Packet count also bounds streams whose timestamps are missing, repeated or discontinuous. */
internal class TrueHdOutputGap {
    private var startUs = Long.MIN_VALUE
    private var packets = 0

    fun reset() {
        startUs = Long.MIN_VALUE
        packets = 0
    }

    fun canSkip(timeUs: Long): Boolean {
        if (++packets >= 512) return false
        if (timeUs == C.TIME_UNSET) return true
        if (startUs == Long.MIN_VALUE) startUs = timeUs
        return timeUs - startUs < 500_000L
    }
}

/** Decode the horizontal channel bed. Object metadata never enters the mixer. */
@OptIn(UnstableApi::class)
internal class GuardedTrueHdDecoder(
    route: SurroundPreview.Output,
    guard: SurroundGuard = SurroundGuard(),
) : SurroundPcmDecoder(8, route, guard) {
    private val gap = TrueHdOutputGap()
    private val sync = TrueHdSync()
    private val pcm = ByteBuffer.allocateDirect(131072).order(ByteOrder.LITTLE_ENDIAN)
    private var handle = 0L

    override fun getName() = "ffmpegLavc60.3.100-truehd-guarded"

    override fun closeCodec() {
        if (handle != 0L) GuardedDtsNative.close(handle)
        handle = 0
        gap.reset()
    }

    private fun waitForPcm(timeUs: Long, output: SimpleDecoderOutputBuffer): DecoderException? {
        SurroundPreview.awaitingPcm(stats)
        if (!gap.canSkip(timeUs)) return GuardedDecodeException(guard, "TrueHD produced no PCM")
        output.shouldBeSkipped = true
        return null
    }

    override fun decodePacket(
        data: ByteBuffer, timeUs: Long, output: SimpleDecoderOutputBuffer,
    ): DecoderException? {
        val startNs = System.nanoTime()
        var start = data.position()
        var pts = timeUs
        if (handle == 0L) {
            start = sync.findStart(data)
            if (start < 0) return GuardedDecodeException(guard, "Invalid TrueHD access unit")
            if (start == data.limit()) return waitForPcm(timeUs, output)
            if (pts != C.TIME_UNSET) pts += sync.offsetUs()
            handle = GuardedDtsNative.openTrueHd()
            if (handle == 0L) return GuardedDecodeException(guard, "Cannot start TrueHD decoder")
        }
        // Keep the same context for all subsequent units, including non-sync samples.
        val result = GuardedDtsNative.decode(handle, data, start, data.limit() - start, pcm)
        guard.trueHdTime(System.nanoTime() - startNs)
        if (result == 0) return waitForPcm(timeUs, output)
        if (result < 0) {
            stats.lastCode = result
            return GuardedDecodeException(guard, "TrueHD frame rejected ($result)")
        }
        val layout = result ushr 24
        val bytes = result and 0xffffff
        val stride = pcmChannels(layout) * 2
        if (bytes == 0 || bytes % stride != 0 || bytes > pcm.capacity()) {
            return GuardedDecodeException(guard, "Invalid TrueHD PCM length")
        }
        gap.reset()
        return render(pcm, bytes / stride, layout, pts, output)
    }
}
