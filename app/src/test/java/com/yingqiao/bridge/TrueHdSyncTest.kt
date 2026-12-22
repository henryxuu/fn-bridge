package com.yingqiao.bridge

import com.yingqiao.bridge.ui.player.stereo2d3d.TrueHdSync
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Test

class TrueHdSyncTest {
    private fun ByteBuffer.unit(major: Boolean = false, length: Int = 40) {
        val start = position()
        putShort((0xa000 or (length / 2)).toShort())
        putShort(0)
        if (major) putInt(0xf8726fba.toInt())
        position(start + length)
    }

    @Test fun syncFollowsUnitBoundariesAndPreservesTheInputWindow() {
        val sync = TrueHdSync()
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            val packet = ByteBuffer.allocateDirect(2048)
            packet.position(9)
            packet.unit(length = 520)
            packet.putInt(31, 0xf8726fba.toInt()) // Payload, not the beginning of a unit.
            packet.unit()
            packet.unit()
            packet.unit(major = true)
            packet.flip().position(9)
            packet.order(order)
            assertEquals(9 + 520 + 80, sync.findStart(packet))
            assertEquals(9, packet.position())
            assertEquals(3, sync.skippedUnits)
            assertEquals(2500L, sync.offsetUs())
        }
    }

    @Test fun useOnlyThisPacketsOffsetAfterSkippingEntireUnsyncedPackets() {
        val sync = TrueHdSync()
        val input = ByteBuffer.allocate(640)
        repeat(16) { input.unit() }
        input.flip()
        assertEquals(input.limit(), sync.findStart(input))
        input.clear()
        repeat(15) { input.unit() }
        input.unit(major = true)
        input.flip()
        assertEquals(600, sync.findStart(input))
        assertEquals(12500L, sync.offsetUs())
        input.position(600)
        assertEquals(600, sync.findStart(input))
        assertEquals(0L, sync.offsetUs())
    }

    @Test fun rejectsTruncatedOrImpossibleLengthsWithoutScanningThePayload() {
        val sync = TrueHdSync()
        val packet = ByteBuffer.allocate(80)
        packet.unit(major = true)
        packet.flip()
        for (end in listOf(1, 3, 8, 39)) {
            packet.limit(end)
            assertEquals(-1, sync.findStart(packet))
        }
        packet.limit(40)
        for (words in listOf(0, 1, 21, 4095)) {
            packet.putShort(0, words.toShort())
            assertEquals(-1, sync.findStart(packet))
        }
    }
}
