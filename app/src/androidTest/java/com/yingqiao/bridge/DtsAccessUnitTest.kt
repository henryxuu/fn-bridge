package com.yingqiao.bridge

import com.yingqiao.bridge.ui.player.stereo2d3d.DtsAccessUnit
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class DtsAccessUnitTest {
    private val core = ByteBuffer.allocate(2012).putInt(0x7ffe8001).putInt(0xfc3c7db0.toInt()).array()
    private val parser = DtsAccessUnit()

    // Header structure only. No synthetic access unit is passed to FFmpeg.
    private fun extension(wide: Boolean, size: Int = 68): ByteArray {
        val bytes = ByteBuffer.allocate(68).putInt(0x64582025).array()
        val bits = if (wide) (1L shl 37) or (11L shl 25) or ((size - 1L) shl 5)
            else (11L shl 29) or ((size - 1L) shl 13)
        for (i in 5..9) bytes[i] = (bits ushr ((9 - i) * 8)).toByte()
        return bytes
    }

    private fun read(data: ByteArray, expected: Int, hd: Boolean) {
        for (order in listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
            val buf = ByteBuffer.allocateDirect(data.size + 13).order(order)
            buf.position(3)
            buf.put(data)
            buf.limit(buf.position())
            buf.position(3)
            parser.read(buf)
            assertEquals(3, buf.position())
            assertEquals(order, buf.order())
            assertEquals(expected, parser.coreSize)
            assertEquals(hd, parser.extension)
        }
    }

    @Test fun shortAndWideHeadersAndAlignment() {
        read(core + extension(false), 2012, true)
        read(core, 2012, false)
        read(core + extension(true), 2012, true)
        val padded = core.copyOf(2010).apply { this[7] = 0x90.toByte() } + ByteArray(2)
        read(padded + extension(true), 2010, true)
    }

    @Test fun rejectsTruncatedAndUnrelatedDataWithoutLosingGoodCore() {
        read(core.copyOf(2011), 0, false)
        read(extension(true), 0, false)
        read(core + extension(false, 69), 2012, false)
        read(core + extension(true, 69), 2012, false)
        read(core + extension(false).copyOf(6), 2012, false)
        read(core + ByteArray(10) + extension(false), 2012, false)
    }
}
