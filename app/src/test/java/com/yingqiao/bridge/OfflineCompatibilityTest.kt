package com.yingqiao.bridge

import android.media.MediaCodecInfo.CodecProfileLevel as Profile
import com.yingqiao.bridge.data.download.OfflineCompatibility
import com.yingqiao.bridge.data.repository.MediaSourceCatalog
import com.yingqiao.bridge.domain.model.*
import com.yingqiao.bridge.platform.OfflineDecoders
import com.yingqiao.bridge.platform.OfflineDecoders.Video
import org.junit.Assert.*
import org.junit.Test

class OfflineCompatibilityTest {
    private val aac = AudioTrack("a", "原声", codecName = "aac")
    private val regular = MediaSourceOption(0, "film", label = "原画", codecName = "H.264",
        width = 1920, height = 1080, bitDepth = 8, fileName = "movie.mkv", audio = listOf(aac))
    private val available = Video(setOf(Profile.AVCProfileHigh)) { w, h -> w <= 4096 && h <= 2160 }
    private fun check(
        source: MediaSourceOption,
        video: List<Video>? = listOf(available),
        checkAudio: (String) -> Boolean? = { it == "audio/mp4a-latm" },
    ) = OfflineCompatibility.check(source, object : OfflineDecoders {
        override fun video(mime: String) = video
        override fun audio(mime: String) = checkAudio(mime)
    })

    @Test fun clearSourceIsSilentRegardlessOfFileSize() {
        assertNull(check(regular.copy(fileSize = 20L shl 30)))
        assertNull(check(regular.copy(bitDepth = 0, profile = "High")))
        assertNull(check(regular.copy(fileName = "no suffix", wrapper = "matroska")))
    }

    @Test fun unknownIsDifferentFromNoDecoderOrAnExplicitLimit() {
        assertEquals(OfflineNotice.UNKNOWN_DEVICE, check(regular, null))
        assertEquals(OfflineNotice.UNKNOWN_DEVICE, check(regular, listOf(Video(emptySet()) { _, _ -> null })))
        assertEquals(OfflineNotice.VIDEO_DECODER, check(regular, emptyList()))
        assertEquals(OfflineNotice.VIDEO_SIZE, check(regular.copy(width = 7680, height = 4320)))
        assertFalse(OfflineNotice.UNKNOWN_DEVICE.risk)
        assertTrue(OfflineNotice.VIDEO_SIZE.risk)
    }

    @Test fun videoInformationGapsDoNotBecomeFailures() {
        listOf(regular.copy(width = 0), regular.copy(height = 0), regular.copy(codecName = "unknown"),
            regular.copy(bitDepth = 0), regular.copy(bitDepth = 12), regular.copy(dvProfile = 5),
            regular.copy(profile = "High 4:4:4")).forEach {
            assertEquals(OfflineNotice.UNKNOWN_VIDEO, check(it))
        }
        assertEquals(OfflineNotice.UNKNOWN_CONTAINER, check(regular.copy(fileName = "movie.xyz")))
    }

    @Test fun multiViewUsesADifferentPlayerAndIsNotCertifiedByAnOrdinaryHevcDecoder() {
        val mv = regular.copy(codecName = "hevc", fileName = "clip.MV-HEVC.mp4")
        assertEquals(OfflineNotice.UNKNOWN_VIDEO, check(mv))
        assertEquals(OfflineNotice.UNKNOWN_VIDEO, check(regular.copy(codecName = "mvhevc"), emptyList()))
        assertEquals(OfflineNotice.UNKNOWN_VIDEO, check(regular.copy(codecName = "mv-hevc"), emptyList()))
    }

    @Test fun high10NeedsOneDecoderThatHandlesBothDimensionsAndProfile() {
        val high10 = regular.copy(profile = "High 10", bitDepth = 0)
        val limited = Video(setOf(Profile.AVCProfileHigh10)) { _, h -> h <= 720 }
        assertEquals(OfflineNotice.VIDEO_PROFILE, check(high10, listOf(available, limited)))
        assertEquals(OfflineNotice.UNKNOWN_DEVICE, check(high10, listOf(available, Video(emptySet()) { _, _ -> true })))
        assertNull(check(high10.copy(width = 1280, height = 720), listOf(available, limited)))
        assertNull(check(regular))
    }

    @Test fun tenBitIsNotAutomaticallyAWarning() {
        val hevc = regular.copy(codecName = "HEVC", bitDepth = 10, width = 3840, height = 2160)
        val decoder = Video(setOf(Profile.HEVCProfileMain10HDR10)) { _, _ -> true }
        assertNull(check(hevc, listOf(decoder)))
        assertEquals(OfflineNotice.VIDEO_PROFILE, check(hevc, listOf(Video(setOf(Profile.HEVCProfileMain)) { _, _ -> true })))
    }

    @Test fun oneDecodableAudioTrackIsEnoughAndUnknownIsNotFailure() {
        val dts = aac.copy(codecName = "dts")
        val unknown = aac.copy(codecName = "")
        assertNull(check(regular.copy(audio = listOf(dts, aac))))
        assertNull(check(regular.copy(audio = listOf(dts))) { it == "audio/vnd.dts" })
        assertEquals(OfflineNotice.AUDIO_DECODER, check(regular.copy(audio = listOf(dts))))
        assertEquals(OfflineNotice.UNKNOWN_AUDIO, check(regular.copy(audio = listOf(dts, unknown))))
        assertEquals(OfflineNotice.UNKNOWN_AUDIO, check(regular.copy(audio = emptyList())))
        assertEquals(OfflineNotice.UNKNOWN_AUDIO, check(regular) { error("decoder query failed") })
    }

    @Test fun versionSwitchUsesItsOwnMetadataEvenIfFileOrderDiffers() {
        val video = VideoTrack("1", "one", codecName = "AVC", width = 1920, height = 1080,
            bitDepth = 10, profile = "High 10", wrapper = "matroska")
        val sources = MediaSourceCatalog.buildSourceOptions(
            listOf(video, video.copy(guid = "2", mediaGuid = "two", bitDepth = 8, profile = "High")),
            listOf(StreamFileInfo("two", fileName = "clear.mp4"), StreamFileInfo("one", fileName = "risk.mkv")),
        )
        assertEquals("risk.mkv", sources.first().fileName)
        assertEquals("matroska", sources.first().wrapper)
        assertEquals(listOf(OfflineNotice.VIDEO_PROFILE, null, OfflineNotice.VIDEO_PROFILE),
            listOf(0, 1, 0).map { check(sources[it].copy(audio = listOf(aac))) })
    }
}
