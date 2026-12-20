package com.yingqiao.bridge

import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.media3.datasource.AssetDataSource
import androidx.media3.datasource.DataSpec
import androidx.test.platform.app.InstrumentationRegistry
import com.yingqiao.bridge.data.repository.LocalDemo
import com.yingqiao.bridge.data.download.OfflineCompatibility
import com.yingqiao.bridge.domain.model.AudioTrack
import com.yingqiao.bridge.domain.model.MediaSourceOption
import com.yingqiao.bridge.domain.model.OfflineNotice
import com.yingqiao.bridge.domain.usecase.SubtitleParser
import org.junit.Assert.*
import org.junit.Test

class LocalDemoAssetTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun offlineNoticeUsesLocalDecodersAndResetsOnSourceChange() {
        val source = MediaSourceOption(0, "demo", label = "原画", fileName = LocalDemo.VIDEO,
            codecName = "AVC", width = 1280, height = 720, bitDepth = 8,
            audio = listOf(AudioTrack("a", "原声", codecName = "aac")))
        assertNull(OfflineCompatibility.check(source))
        assertEquals(OfflineNotice.VIDEO_SIZE, OfflineCompatibility.check(source.copy(width = 131072)))
        assertEquals(OfflineNotice.UNKNOWN_VIDEO, OfflineCompatibility.check(source.copy(width = 0)))
        assertNull(OfflineCompatibility.check(source))
    }

    @Test fun media3ReadsAndSeeksInBundledAsset() {
        val plan = LocalDemo().plan(null, null, true)
        val source = AssetDataSource(context)
        val sample = ByteArray(32)
        try {
            source.open(DataSpec.Builder().setUri(plan.target.url).setPosition(1048576L).build())
            assertEquals(sample.size, source.read(sample, 0, sample.size))
            val expected = context.assets.open(LocalDemo.VIDEO).use {
                assertEquals(1048576L, it.skip(1048576L))
                it.readNBytes(sample.size)
            }
            assertArrayEquals(expected, sample)
        } finally {
            source.close()
        }
    }

    @Test fun installedMovieHasBothAudioTracksAndReviewCaption() {
        val extractor = MediaExtractor()
        try {
            context.assets.openFd(LocalDemo.VIDEO).use {
                extractor.setDataSource(it.fileDescriptor, it.startOffset, it.length)
            }
            val tracks = (0 until extractor.trackCount).map(extractor::getTrackFormat)
            val video = tracks.single { it.getString(MediaFormat.KEY_MIME) == "video/avc" }
            assertEquals(1280, video.getInteger(MediaFormat.KEY_WIDTH))
            assertEquals(720, video.getInteger(MediaFormat.KEY_HEIGHT))
            assertEquals(180.0, video.getLong(MediaFormat.KEY_DURATION) / 1000000.0, 0.1)
            assertEquals(listOf(2, 1), tracks.filter { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                .map { it.getInteger(MediaFormat.KEY_CHANNEL_COUNT) })
        } finally {
            extractor.release()
        }
        val cues = context.assets.open(LocalDemo.SUBTITLES).use { SubtitleParser.parse(it.readBytes()) }
        assertTrue(SubtitleParser.cueAt(cues, 61000L).contains("05 / 12"))
    }
}
