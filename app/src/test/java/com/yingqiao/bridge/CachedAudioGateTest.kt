package com.yingqiao.bridge

import com.yingqiao.bridge.data.download.DownloadEntry
import com.yingqiao.bridge.data.download.DownloadStatus
import com.yingqiao.bridge.data.download.OfflineMedia
import com.yingqiao.bridge.data.remote.FntvApi
import com.yingqiao.bridge.data.repository.PlaybackPlan
import com.yingqiao.bridge.domain.model.AudioTrack
import com.yingqiao.bridge.domain.model.VideoTrack
import com.yingqiao.bridge.ui.player.confirmedSurroundLayout
import com.yingqiao.bridge.ui.player.stereo2d3d.AudioStreamKey
import com.yingqiao.bridge.ui.player.stereo2d3d.CachedAudioGate
import com.yingqiao.bridge.ui.player.surroundPathVerified
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CachedAudioGateTest {
    private val dts = AudioTrack("dts", "", "eng", "DTS-HD MA", 8, false, "cut", 48_000, "7.1")
    private val thd = dts.copy(guid = "default", codecName = "Dolby TrueHD / Atmos", isDefault = true)
    private val side = dts.copy(guid = "side", codecName = "dts", channels = 6, layout = "5.1(side)")
    private val rawDts = AudioStreamKey("3", "audio/vnd.dts", "en", 8, 48_000)
    private val rawThd = rawDts.copy(id = "2", mime = "audio/true-hd")
    private val rawSide = rawDts.copy(id = "1", channels = 6)
    private val streams = listOf(rawSide, rawThd, rawDts)
    private val entry = DownloadEntry(
        DownloadEntry.idOf("nas", "account", "movie", "cut"), "movie", 0, "movie", "movie.mkv",
        100, 100, DownloadStatus.DONE, 0, sourceId = "cut",
        metadata = OfflineMedia.snapshot(FntvApi.StreamList(
            videoStreams = listOf(VideoTrack("v", "cut", durationSec = 300)),
            audioStreams = listOf(thd, dts, side, dts.copy(mediaGuid = "other")),
        ), "cut"),
    )

    private fun metadataOnly(saved: DownloadEntry = entry, requested: String? = null): PlaybackPlan =
        OfflineMedia.localPlan(saved, "file:///private/movie", requested, null, false)
    // Stand in for OfflineMedia.plan's ownership and file checks. No account, device or network.
    private val cache = metadataOnly().copy(completeCacheSourceId = entry.sourceId)

    @Test fun onlyPublishedLocalOriginalWithMatchingSourceMayEnterTheAudioPath() {
        assertTrue(cache.surroundPathVerified())
        assertEquals(listOf(thd, dts, side), cache.audioTracks)
        assertEquals(thd.guid, cache.selectedAudioGuid)
        assertEquals(dts.guid, metadataOnly(requested = dts.guid).selectedAudioGuid)
        assertEquals(thd.guid, metadataOnly(requested = "unknown").selectedAudioGuid)
        assertTrue(cache.isOffline)
        assertTrue(cache.target.headers.isEmpty())
        assertNull(cache.fallbackTarget)
        for (invalid in listOf(
            metadataOnly(), metadataOnly(entry.copy(status = DownloadStatus.DOWNLOADING, bytesDone = 50)),
            cache.copy(itemGuid = "movie"), cache.copy(completeCacheSourceId = "other"),
            cache.copy(playInfo = cache.playInfo.copy(mediaGuid = "other")),
            cache.copy(videoTracks = emptyList()), cache.copy(isTranscoding = true),
            cache.copy(target = cache.target.copy(isHls = true)),
            cache.copy(target = cache.target.copy(url = "https://example.invalid/movie")),
            cache.copy(target = cache.target.copy(url = "file://other/movie")),
            cache.copy(fallbackTarget = cache.target.copy(url = "https://example.invalid/backup")),
        )) assertFalse(invalid.surroundPathVerified())
    }

    @Test fun legacyMetadataStillOpensWithoutGuessingLayoutOrSampleRate() {
        for (field in listOf("layout", "sampleRate")) {
            val metadata = JSONObject(entry.metadata)
            val audio = metadata.getJSONArray("audio")
            for (i in 0 until audio.length()) audio.getJSONObject(i).remove(field)
            val old = metadataOnly(entry.copy(metadata = metadata.toString())).copy(completeCacheSourceId = "cut")
            assertEquals(3, old.audioTracks.size)
            assertEquals(thd.guid, old.selectedAudioGuid)
            assertFalse(old.surroundPathVerified())
            val gate = CachedAudioGate(old)
            gate.inspect(streams)
            assertFalse(streams.any(gate::admits))
        }
    }

    @Test fun reorderedFileTracksAreCheckedIndividuallyBeforeAnyMenuCallback() {
        val gate = CachedAudioGate(cache)
        assertFalse(streams.any(gate::admits))
        gate.inspect(streams)
        assertTrue(streams.all(gate::admits))
        // A switched 5.1 or TrueHD track must not inherit the previous decoder's 7.1 map.
        assertFalse(gate.admits(rawSide.copy(channels = 8)))
        assertFalse(gate.admits(rawThd.copy(mime = rawDts.mime)))
        val actual = listOf(side.copy(guid = "local-audio-0"), thd.copy(guid = "local-audio-1"),
            dts.copy(guid = "local-audio-2", codecName = "DTS"))
        assertEquals("5.1(side)", cache.confirmedSurroundLayout(actual, 0, side.guid))
        assertEquals("7.1", cache.confirmedSurroundLayout(actual, 1, thd.guid))
        assertEquals("7.1", cache.confirmedSurroundLayout(actual, 2, dts.guid))
        assertNull(cache.confirmedSurroundLayout(actual, 1, dts.guid))
        assertNull(cache.confirmedSurroundLayout(actual, 2, thd.guid))
        gate.inspect(emptyList())
        assertFalse(streams.any(gate::admits))
    }

    @Test fun missingOrAmbiguousSnapshotFallsBackPerTrackNotPerMovie() {
        for (unverified in listOf(
            dts.copy(guid = ""), dts.copy(mediaGuid = "other"), dts.copy(language = "und"),
            dts.copy(sampleRate = 0), dts.copy(sampleRate = 96_000), dts.copy(layout = ""),
            dts.copy(layout = "7.1(wide)"), dts.copy(layout = "5.1(side)"),
            side.copy(layout = "5.1"), side.copy(codecName = "truehd"), dts.copy(codecName = "ac3"),
        )) {
            assertFalse(cache.copy(audioTracks = listOf(unverified)).surroundPathVerified())
            val gate = CachedAudioGate(cache.copy(audioTracks = listOf(unverified, thd)))
            gate.inspect(streams)
            assertTrue(gate.admits(rawThd))
            assertFalse(gate.admits(rawDts))
            assertFalse(gate.admits(rawSide))
        }
        for (conflict in listOf(dts.copy(guid = "commentary", codecName = "DTS"),
            dts.copy(language = "zh"))) {
            val gate = CachedAudioGate(cache.copy(audioTracks = cache.audioTracks + conflict))
            gate.inspect(streams)
            assertFalse(gate.admits(rawDts))
            assertTrue(gate.admits(rawThd))
        }
    }

    @Test fun actualStreamAmbiguityAndFormatChangesCannotReusePriorApproval() {
        val gate = CachedAudioGate(cache)
        for (bad in listOf(rawDts.copy(id = null), rawDts.copy(id = ""),
            rawDts.copy(language = "und"), rawDts.copy(language = "zh"), rawDts.copy(rate = 0),
            rawDts.copy(rate = 44_100), rawDts.copy(channels = 2), rawDts.copy(mime = null))) {
            gate.inspect(listOf(bad, rawThd))
            assertFalse(gate.admits(bad))
            assertFalse(gate.admits(rawDts))
            assertTrue(gate.admits(rawThd))
        }
        gate.inspect(streams + rawDts.copy(id = "commentary"))
        assertFalse(gate.admits(rawDts))
        assertTrue(gate.admits(rawThd))
        gate.inspect(streams + rawDts.copy(language = "zh"))
        assertFalse(gate.admits(rawDts))
        assertTrue(gate.admits(rawThd))
        assertFalse(CachedAudioGate(cache).admits(rawThd))
        gate.inspect(streams)
        assertTrue(streams.all(gate::admits))
    }
}
