package com.yingqiao.bridge.ui.player.stereo2d3d

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

@OptIn(UnstableApi::class)
class OrbitPcmTest {
    @Test fun onlyExplicitlyTrustedBundledSourceCanDeclareTheFixedChannelOrder() {
        val uri = "asset:///showcase/orbit.mkv"
        assertTrue(isOrbitAsset(true, uri))
        assertFalse(isOrbitAsset(false, uri))
        for (other in listOf("asset:///showcase/halo.mp4", "file:///showcase/orbit.mkv",
            "https://example.test/showcase/orbit.mkv", "asset:///showcase/../showcase/orbit.mkv",
            "$uri?sample=1", "$uri#fake", "asset:///showcase/ORBIT.mkv")) {
            assertFalse(isOrbitAsset(true, other))
        }
    }

    @Test fun onlyClearEightChannelRawPcm16At48kHzIsEligible() {
        fun accepts(mime: String? = "audio/raw", encoding: Int = C.ENCODING_PCM_16BIT,
                    rate: Int = 48_000, channels: Int = 8, clear: Boolean = true) =
            acceptsOrbitPcm(mime, encoding, rate, channels, clear)
        assertTrue(accepts())
        for (mime in listOf(null, "audio/flac", "audio/true-hd", "audio/vnd.dts", "audio/unknown")) {
            assertFalse(accepts(mime = mime))
        }
        for (encoding in listOf(C.ENCODING_INVALID, C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_8BIT)) {
            assertFalse(accepts(encoding = encoding))
        }
        for (rate in listOf(-1, 44_100, 96_000)) assertFalse(accepts(rate = rate))
        for (channels in listOf(-1, 2, 6, 7, 9)) assertFalse(accepts(channels = channels))
        assertFalse(accepts(clear = false))
    }

    @Test fun frameAlignmentAndLimitsAreCheckedBeforeMixing() {
        for (n in listOf(0, 1, 15, 17, 31, 48_001 * 16)) assertNull(orbitPcmPayload(ByteBuffer.allocate(n)))
        val packet = ByteBuffer.allocateDirect(5 + 16 + 4).order(ByteOrder.LITTLE_ENDIAN)
        packet.position(5)
        for (i in 1..8) packet.putShort((i * 201).toShort())
        packet.limit(packet.position()).position(5)
        packet.order(ByteOrder.BIG_ENDIAN)
        val pcm = checkNotNull(orbitPcmPayload(packet))
        assertEquals(0, pcm.position())
        assertEquals(16, pcm.remaining())
        for (i in 1..8) assertEquals(i * 201, pcm.short.toInt())
        assertFalse(pcm.hasRemaining())
        val regular = ByteBuffer.allocateDirect(1024 * 16)
        assertSame(regular, orbitPcmPayload(regular))
        assertEquals(ByteOrder.LITTLE_ENDIAN, regular.order())
    }

    @Test fun failedRawEnhancementFallsBackOnlyOnceForThatVisitAndStream() {
        val key = AudioStreamKey("1", "audio/raw", null, 8, 48_000)
        val visit = SurroundVisit()
        val guard = checkNotNull(visit.resolve(key))
        assertEquals(key, visit.retryOnce(guard))
        assertTrue(visit.isLegacy(key))
        assertNull(visit.retryOnce(guard))
        assertNull(visit.resolve(key))
        assertNotNull(visit.resolve(key.copy(id = "2")))
        assertNotNull(SurroundVisit().resolve(key))
    }
}
