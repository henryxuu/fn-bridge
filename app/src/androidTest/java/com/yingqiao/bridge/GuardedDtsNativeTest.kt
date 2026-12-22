package com.yingqiao.bridge

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yingqiao.bridge.ui.player.stereo2d3d.GuardedDtsNative
import java.nio.ByteBuffer
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GuardedDtsNativeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Before
    fun requirePreviewBuild() {
        // A failed load in an opted-in build must fail, not silently skip the run.
        val app = instrumentation.targetContext.applicationInfo
        val bundled = (listOf(app.sourceDir) + app.splitSourceDirs.orEmpty()).any { apk ->
            ZipFile(apk).use { it.getEntry("lib/arm64-v8a/libguarded_dts.so") != null }
        }
        assumeTrue("Build does not include guarded DTS", bundled)
        assertTrue("Bundled guarded DTS library failed to load", GuardedDtsNative.available)
    }

    private fun withDecoder(body: (Long) -> Unit) {
        val handle = GuardedDtsNative.open()
        assertTrue("DCA could not be opened", handle != 0L)
        try {
            body(handle)
        } finally {
            GuardedDtsNative.close(handle)
        }
    }

    @Test
    fun rejectsInvalidRangesAndNonDirectBuffersBeforeDecoding() {
        val input = ByteBuffer.allocateDirect(64)
        val output = ByteBuffer.allocateDirect(64)
        assertEquals(-1, GuardedDtsNative.decode(0L, input, 0, 64, output))
        GuardedDtsNative.close(0L)
        withDecoder { handle ->
            for ((offset, bytes) in listOf(-1 to 64, 0 to -1, 0 to 15, 1 to 64, Int.MAX_VALUE to 64)) {
                assertEquals(-1, GuardedDtsNative.decode(handle, input, offset, bytes, output))
            }
            assertEquals(-1, GuardedDtsNative.decode(handle, ByteBuffer.allocate(64), 0, 64, output))
            assertEquals(-1, GuardedDtsNative.decode(handle, input, 0, 64, ByteBuffer.allocate(64)))
            assertEquals(-1, GuardedDtsNative.decode(handle, input, 0, 64, ByteBuffer.allocateDirect(0)))
        }
    }

    @Test
    fun corruptPacketProducesNoPcmAndDecoderCanBeReopened() {
        val input = ByteBuffer.allocateDirect(64)
        val sentinel = ByteArray(128) { 0x55 }
        val output = ByteBuffer.allocateDirect(sentinel.size).apply { put(sentinel); clear() }
        repeat(2) {
            withDecoder { handle ->
                val result = GuardedDtsNative.decode(handle, input, 0, input.capacity(), output)
                assertTrue("Expected packet or frame rejection, got $result", result == -2 || result == -3)
                assertTrue(sentinel.indices.all { output.get(it) == sentinel[it] })
            }
        }
    }

    @Test
    fun continuousDts51ReportsSideLayoutAndRespectsPcmCapacity() {
        // Optional synthetic test APK asset. Only this fixture uses the following
        // header, 2,048-byte packet size and 512 samples per channel.
        val assets = instrumentation.context.assets
        val name = "qa30-hdr-dts.mkv"
        assumeTrue("Missing optional synthetic 5.1 clip", assets.list("").orEmpty().contains(name))
        val prefix = assets.open(name).use { it.readNBytes(256 * 1024) }
        val input = ByteBuffer.allocateDirect(prefix.size).apply { put(prefix); flip() }
        val packetBytes = 2048
        val offsets = (0..input.limit() - packetBytes).asSequence()
            .filter { input.getLong(it) == 0x7ffe8001fc3c7ff2L }.take(4).toList()
        assertEquals(4, offsets.size)
        val pcmBytes = 512 * 6 * 2
        val storage = ByteBuffer.allocateDirect(pcmBytes + 2)
        withDecoder { handle ->
            storage.put(pcmBytes - 1, 0x55)
            val shortOutput = storage.duplicate().apply { limit(pcmBytes - 1) }.slice()
            assertEquals(-5, GuardedDtsNative.decode(handle, input, offsets.first(), packetBytes, shortOutput))
            assertEquals(0x55.toByte(), storage.get(pcmBytes - 1))
        }
        val output = storage.duplicate().apply { position(1); limit(1 + pcmBytes) }.slice()
        storage.put(0, 0x55)
        storage.put(1 + pcmBytes, 0x55)
        val silence = ByteArray(pcmBytes)
        withDecoder { handle ->
            for (offset in offsets) {
                output.put(silence).rewind()
                val result = GuardedDtsNative.decode(handle, input, offset, packetBytes, output)
                assertEquals("Unexpected layout or decode error $result", 2, result ushr 24)
                assertEquals(pcmBytes, result and 0xffffff)
                assertEquals(0x55.toByte(), storage.get(0))
                assertEquals(0x55.toByte(), storage.get(1 + pcmBytes))
            }
        }
        assertTrue("No audio in fourth packet", (0 until pcmBytes).any { output.get(it) != 0.toByte() })
    }
}
