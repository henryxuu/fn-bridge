package com.yingqiao.bridge

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DrmInitData
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yingqiao.bridge.ui.player.stereo2d3d.GuardedDtsNative
import com.yingqiao.bridge.ui.player.stereo2d3d.GuardedDtsRenderer
import java.nio.ByteBuffer
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class GuardedTrueHdTest {
    @Test fun onlyClear48kEightChannelTrueHdIsEligibleAndNeverParsedAsDts() {
        val source = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_TRUEHD)
            .setChannelCount(8).setSampleRate(48_000).build()
        assertTrue(GuardedDtsRenderer.acceptsTrueHd(source))
        assertFalse(GuardedDtsRenderer.accepts(source))
        for (other in listOf(
            source.buildUpon().setSampleMimeType(MimeTypes.AUDIO_DTS).build(),
            source.buildUpon().setChannelCount(6).build(),
            source.buildUpon().setSampleRate(96_000).build(),
            source.buildUpon().setSampleRate(Format.NO_VALUE).build(),
            source.buildUpon().setCryptoType(C.CRYPTO_TYPE_FRAMEWORK).build(),
            source.buildUpon().setDrmInitData(DrmInitData(emptyList())).build(),
        )) assertFalse(GuardedDtsRenderer.acceptsTrueHd(other))
    }

    @Test fun invalidDataDoesNotProduceAudioOrPreventReopening() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationInfo
        assumeTrue((listOf(app.sourceDir) + app.splitSourceDirs.orEmpty()).any { path ->
            ZipFile(path).use { it.getEntry("lib/arm64-v8a/libguarded_dts.so") != null }
        })
        assertTrue(GuardedDtsNative.trueHdAvailable)
        val input = ByteBuffer.allocateDirect(64)
        val output = ByteBuffer.allocateDirect(128)
        val sentinel = ByteArray(128) { 0x55 }
        output.put(sentinel).rewind()
        repeat(2) {
            val handle = GuardedDtsNative.openTrueHd()
            assertTrue(handle != 0L)
            try {
                assertEquals(-1, GuardedDtsNative.decode(handle, input, 0, 3, output))
                assertTrue(GuardedDtsNative.decode(handle, input, 0, 64, output) <= 0)
                assertTrue(sentinel.indices.all { output.get(it) == sentinel[it] })
            } finally {
                GuardedDtsNative.close(handle)
            }
        }
    }
}
