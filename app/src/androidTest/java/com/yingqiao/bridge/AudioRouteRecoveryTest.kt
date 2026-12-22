package com.yingqiao.bridge

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import com.yingqiao.bridge.data.download.DownloadEntry
import com.yingqiao.bridge.data.download.DownloadStatus
import com.yingqiao.bridge.data.download.OfflineMedia
import com.yingqiao.bridge.data.remote.FntvApi
import com.yingqiao.bridge.domain.model.AudioTrack
import com.yingqiao.bridge.domain.model.VideoTrack
import com.yingqiao.bridge.ui.player.stereo2d3d.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

@OptIn(UnstableApi::class)
class AudioRouteRecoveryTest {
    private val dts = Format.Builder().setId("2").setChannelCount(8).setSampleRate(48000)
        .setSampleMimeType(MimeTypes.AUDIO_DTS).build()
    private val dolby = dts.buildUpon().setId("1").setSampleMimeType(MimeTypes.AUDIO_TRUEHD).build()

    @Test fun errorAfterReleaseRetriesSameFormatOnlyAndNeverAffectsNetworkErrors() {
        val visit = SurroundVisit()
        val route = AudioDecodeRoute(visit, true, true, true, 1f)
        assertTrue(route.admits(dts))
        val first = checkNotNull(route.decoder(dts))
        val decoder = GuardedDtsDecoder(8, SurroundPreview.Output(), first)
        try {
            assertTrue(route.processing)
            assertNull(route.recover(IOException("network")))
        } finally {
            decoder.release()
        }
        assertFalse(route.processing)
        val error = IllegalStateException(GuardedDecodeException(first, "packet"))
        assertEquals(dts.streamKey(), route.recover(error))
        assertNull(route.recover(error))
        assertFalse(route.admits(dts))
        assertNull(route.decoder(dts))
        assertNotNull(route.decoder(dolby))
        assertNull(route.recover(error))
        assertFalse(AudioDecodeRoute(visit, true, true, true, 1f).admits(dts))
    }

    @Test fun codecChecksAreIndependentAndStaleErrorsCannotReplaceTheCurrentTrack() {
        val visit = SurroundVisit()
        val onlyDts = AudioDecodeRoute(visit, true, true, false, 1f)
        assertTrue(onlyDts.admits(dts))
        assertFalse(onlyDts.admits(dolby))
        val onlyTrueHd = AudioDecodeRoute(visit, true, false, true, 1f)
        assertFalse(onlyTrueHd.admits(dts))
        assertTrue(onlyTrueHd.admits(dolby))
        assertFalse(onlyTrueHd.admits(dolby.buildUpon().setChannelCount(6).build()))
        assertFalse(onlyDts.admits(dts.buildUpon().setSampleRate(96000).build()))
        val route = AudioDecodeRoute(visit, true, true, true, 1f)
        val stale = checkNotNull(route.decoder(dts))
        val current = checkNotNull(route.decoder(dolby))
        assertNull(route.recover(GuardedDecodeException(stale, "stale")))
        assertEquals(dolby.streamKey(), route.recover(GuardedDecodeException(current, "current")))
        assertTrue(route.admits(dts))
    }

    @Test fun cacheAcceptsOnlyConfirmedFileTracksAndRetriesSameStreamOnce() {
        val original = AudioTrack("dts", "", "eng", "DTS-HD MA", 8, false, "file", 48_000, "7.1")
        val other = original.copy(guid = "thd", codecName = "truehd", isDefault = true)
        val entry = DownloadEntry(
            DownloadEntry.idOf("nas", "account", "movie", "file"), "movie", 0, "movie", "movie.mkv",
            100, 100, DownloadStatus.DONE, 0, sourceId = "file",
            metadata = OfflineMedia.snapshot(FntvApi.StreamList(
                videoStreams = listOf(VideoTrack("v", "file")), audioStreams = listOf(other, original),
            ), "file"),
        )
        // Only synthetic formats and local metadata. No media, account or network access.
        val local = OfflineMedia.localPlan(entry, "file:///private/movie", null, null, false)
        val gate = CachedAudioGate(local.copy(completeCacheSourceId = entry.sourceId))
        val visit = SurroundVisit()
        val route = AudioDecodeRoute(visit, true, true, true, 1f, gate)
        val selected = dts.buildUpon().setLanguage("en").build()
        val alternate = dolby.buildUpon().setLanguage("en").build()
        val streams = listOf(selected.streamKey(), alternate.streamKey())
        assertFalse(route.admits(selected))
        gate.inspect(streams + selected.streamKey().copy(id = "commentary"))
        assertFalse(route.admits(selected))
        assertNull(route.decoder(selected))
        assertTrue(route.admits(alternate))
        gate.inspect(streams)
        val guard = checkNotNull(route.decoder(selected))
        assertNull(route.recover(IOException("file")))
        val failure = GuardedDecodeException(guard, "packet")
        assertEquals(selected.streamKey(), route.recover(failure))
        assertNull(route.recover(failure))
        gate.inspect(streams.reversed())
        assertFalse(route.admits(selected))
        assertNull(route.decoder(selected))
        assertNotNull(route.decoder(alternate))
        assertFalse(AudioDecodeRoute(visit, true, true, true, 1f, gate).admits(selected))
        assertTrue(AudioDecodeRoute(SurroundVisit(), true, true, true, 1f, gate).admits(selected))
    }
}
