package com.yingqiao.bridge.ui.player.stereo2d3d

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DtsUtil
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Reads one Matroska access unit. Never searches inside a payload or advances the caller. */
@OptIn(UnstableApi::class)
internal class DtsAccessUnit {
    private val header = ByteArray(10)
    var coreSize = 0
        private set
    var extension = false
        private set

    fun read(input: ByteBuffer) {
        coreSize = 0
        extension = false
        val start = input.position()
        if (input.remaining() < header.size || type(input, start) != DtsUtil.FRAME_TYPE_CORE) return
        for (i in header.indices) header[i] = input.get(start + i)
        val length = DtsUtil.getDtsFrameSize(header)
        if (length !in 16..input.remaining()) return
        coreSize = length
        val end = start + length
        val aligned = start + ((length + 3) and -4)
        extension = validExtension(input, end) || (end != aligned && validExtension(input, aligned))
    }

    private fun type(data: ByteBuffer, pos: Int): Int {
        val word = data.getInt(pos)
        return DtsUtil.getFrameType(if (data.order() == ByteOrder.BIG_ENDIAN) word else Integer.reverseBytes(word))
    }

    // FFmpeg dca_exss.c: sync(32), user(8), index(2), wide(1), header(8/12), size(16/20).
    private fun validExtension(data: ByteBuffer, start: Int): Boolean {
        val left = data.limit() - start
        if (left < 10 || type(data, start) != DtsUtil.FRAME_TYPE_EXTENSION_SUBSTREAM) return false
        var bits = 0L
        for (i in 5..9) bits = (bits shl 8) or (data.get(start + i).toLong() and 255)
        val wide = bits and (1L shl 37) != 0L
        val headerSize = (if (wide) (bits ushr 25) and 4095 else (bits ushr 29) and 255).toInt() + 1
        val bytes = (if (wide) (bits ushr 5) and 1048575 else (bits ushr 13) and 65535).toInt() + 1
        return headerSize in 10 until bytes && bytes == left
    }
}

/** One-way policy per file and track. Seeking or rebuilding a decoder must not undo a lock. */
internal class DtsContinuity(private val wantsHd: Boolean) {
    @Volatile var locked = false
        private set
    fun tryExtension(present: Boolean): Boolean {
        if (!present && wantsHd) locked = true
        return wantsHd && !locked
    }

    fun acceptHd(layout: Int, hdFrames: Int, coreFrames: Int): Boolean {
        if (layout != 1 || hdFrames <= 0 || hdFrames != coreFrames) locked = true
        return wantsHd && !locked
    }
}
