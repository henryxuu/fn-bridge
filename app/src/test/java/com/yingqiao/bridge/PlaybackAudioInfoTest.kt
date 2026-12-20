package com.yingqiao.bridge

import com.yingqiao.bridge.data.download.DownloadEntry
import com.yingqiao.bridge.data.download.DownloadStatus
import com.yingqiao.bridge.data.download.OfflineMedia
import com.yingqiao.bridge.data.remote.FntvApi
import com.yingqiao.bridge.data.repository.resolveAudioTracksForVersion
import com.yingqiao.bridge.domain.model.AudioTrack
import com.yingqiao.bridge.ui.common.audioSummary
import com.yingqiao.bridge.ui.common.channelCountLabel
import com.yingqiao.bridge.ui.common.receivedAudioLabel
import com.yingqiao.bridge.ui.common.sourceAudioDetails
import com.yingqiao.bridge.ui.common.sourceAudioLabel
import com.yingqiao.bridge.ui.player.PlayerUiState
import com.yingqiao.bridge.ui.player.selectedSourceAudioLabel
import com.yingqiao.bridge.ui.player.stereo2d3d.PlaybackAudioInfo
import com.yingqiao.bridge.ui.player.stereo2d3d.PlaybackAudioMonitor
import com.yingqiao.bridge.ui.player.stereo2d3d.formatAudioCodecLabel
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackAudioInfoTest {
    private val original = AudioTrack("a", "", "eng", "eac3", 6, true, "cut", 48000, "5.1(side)")
    private val dub = AudioTrack("b", "", "zh", "aac", 2, false, "cut", 44100, "stereo")
    private val tracks = listOf(original, dub)
    private val entry = DownloadEntry("copy", "movie", 0, "电影", "film.mkv", 20L, 20L,
        DownloadStatus.DONE, 0L, sourceId = "cut")

    private fun plan(metadata: String) = OfflineMedia.localPlan(
        entry.copy(metadata = metadata), "file:///movie", dub.guid, null, false,
    )

    @Test fun summaryRequiresASingleUnambiguousDefault() {
        assertEquals("", audioSummary(emptyList()))
        assertEquals("英语 5.1", audioSummary(listOf(original)))
        assertEquals("2 条音轨 · 原片默认英语 5.1", audioSummary(tracks))
        assertEquals("2 条音轨", audioSummary(tracks.map { it.copy(isDefault = false) }))
        assertEquals("2 条音轨", audioSummary(tracks.map { it.copy(isDefault = true) }))
        assertEquals("中文 双声道", audioSummary(listOf(dub)))
    }

    @Test fun unknownAndInconsistentLayoutsDoNotInventSurround() {
        assertEquals("英语 · E-AC-3 · 6 声道", original.copy(layout = "").sourceAudioLabel())
        assertEquals("英语 · E-AC-3 · 6 声道", original.copy(layout = "7.1").sourceAudioLabel())
        assertEquals("8 声道", channelCountLabel(8))
        assertEquals("6 声道", receivedAudioLabel("", 6))
        assertEquals("", receivedAudioLabel("", -1))
        assertEquals("", channelCountLabel(0))
    }

    @Test fun sparseFileProbeKeepsTheMatchingTracksLanguageAndExplicitLayout() {
        val probe = AudioTrack("a", "", codecName = "eac3", channels = 6, mediaGuid = "cut")
        val listed = listOf(original, dub.copy(guid = "a", mediaGuid = "another"))
        val resolved = resolveAudioTracksForVersion(listed, listOf(probe), "cut")
        assertEquals(listOf(original), resolved)
        val playback = plan(OfflineMedia.snapshot(FntvApi.StreamList(audioStreams = resolved), "cut"))
        val state = PlayerUiState(plan = playback, selectedAudioGuid = playback.selectedAudioGuid)
        assertEquals("英语 · E-AC-3 · 5.1", state.selectedSourceAudioLabel())
        // A more complete roster in stream/list keeps its order as well.
        assertEquals(listOf(dub, original),
            resolveAudioTracksForVersion(listOf(dub, probe), listOf(original.copy(mediaGuid = "")), "cut"))
    }

    @Test fun ambiguousOrConflictingTracksCannotSupplyMissingAudioDetails() {
        val probe = AudioTrack("a", "", codecName = "eac3", channels = 6, mediaGuid = "cut")
        for (other in listOf(
            original.copy(mediaGuid = "another"), original.copy(mediaGuid = ""), original.copy(guid = "b"),
            original.copy(channels = 2), original.copy(codecName = "aac"),
        )) {
            assertEquals(listOf(probe), resolveAudioTracksForVersion(listOf(other), listOf(probe), "cut"))
        }
        val anonymous = probe.copy(guid = "")
        assertEquals(listOf(anonymous),
            resolveAudioTracksForVersion(listOf(original.copy(guid = "")), listOf(anonymous), "cut"))
        assertEquals(listOf(probe, probe),
            resolveAudioTracksForVersion(listOf(original), listOf(probe, probe), "cut"))
        assertEquals(listOf(probe, dub),
            resolveAudioTracksForVersion(listOf(original, original), listOf(probe, dub), "cut"))
    }

    @Test fun expandedFileDetailsValidateTheSameLayoutAsSummaryAndPlayback() {
        val named = original.copy(title = "导演解说")
        assertEquals("英语 · 导演解说 · E-AC-3 · 5.1(side) · 48000 Hz · 默认", named.sourceAudioDetails())
        val conflicting = original.copy(title = "eng", layout = "7.1")
        assertEquals("英语 6 声道", audioSummary(listOf(conflicting)))
        assertEquals("英语 · E-AC-3 · 6 声道 · 48000 Hz · 默认", conflicting.sourceAudioDetails())
        assertEquals("英语 · E-AC-3 · 6 声道", conflicting.sourceAudioLabel())
        val empty = AudioTrack("c", "und", "und", "unknown", layout = "unknown")
        assertEquals("暂未获取", empty.sourceAudioDetails())
        assertEquals("1 条音轨", audioSummary(listOf(empty.copy(language = "N/A"))))
    }

    @Test fun receivedCodecDoesNotMisidentifyMpegLayersOrUseVideoAndUnknownIds() {
        assertEquals("MP1", formatAudioCodecLabel("audio/mpeg-L1"))
        assertEquals("MP2", formatAudioCodecLabel("audio/mpeg-L2"))
        assertEquals("MP3", formatAudioCodecLabel("audio/mpeg"))
        assertEquals("EAC3", formatAudioCodecLabel("audio/e-ac-3"))
        assertEquals("", formatAudioCodecLabel("audio/x-unknown"))
        assertEquals("", formatAudioCodecLabel(null, "avc1.64001f,mp4a.40.2"))
        assertEquals("", formatAudioCodecLabel(null, "mp4a"))
        assertEquals("AAC", formatAudioCodecLabel(null, "mp4a.40.2"))
        assertEquals("6 声道", receivedAudioLabel("X-UNKNOWN", 6))
    }

    @Test fun newCachePreservesSelectedFileMetadataAndLegacyCacheKeepsOnlyKnownFields() {
        val streams = FntvApi.StreamList(audioStreams = tracks + original.copy(mediaGuid = "other"))
        val saved = plan(OfflineMedia.snapshot(streams, "cut"))
        assertEquals(tracks, saved.audioTracks)
        assertEquals(dub.guid, saved.selectedAudioGuid)
        val legacy = plan("""{"audio":[{"id":"a","lang":"eng","codec":"eac3","channels":6}],"subs":[]}""")
        assertEquals("英语 · E-AC-3 · 6 声道", legacy.audioTracks.single().sourceAudioLabel())
        assertEquals(0, legacy.audioTracks.single().sampleRate)
    }

    @Test fun sourceFollowsSelectedIdNotDefaultOrDecoderMenuAndDoesNotLeakAcrossFiles() {
        val saved = plan(OfflineMedia.snapshot(FntvApi.StreamList(audioStreams = tracks), "cut"))
        val state = PlayerUiState(plan = saved, selectedAudioGuid = saved.selectedAudioGuid,
            audioTracks = listOf(dub.copy(channels = 1, codecName = "opus")))
        assertEquals("中文 · AAC · 双声道", state.selectedSourceAudioLabel())
        assertEquals("英语 · E-AC-3 · 5.1", state.copy(selectedAudioGuid = "a").selectedSourceAudioLabel())
        assertEquals("", state.copy(selectedAudioGuid = "missing").selectedSourceAudioLabel())
        val other = saved.copy(playInfo = saved.playInfo.copy(mediaGuid = "other"))
        assertEquals("", state.copy(plan = other).selectedSourceAudioLabel())
    }

    @Test fun transcodeDoesNotPrepopulateReceivedOrOutputAndBackendChangeClearsBoth() {
        val saved = plan(OfflineMedia.snapshot(FntvApi.StreamList(audioStreams = tracks), "cut"))
        val online = saved.copy(isTranscoding = true, target = saved.target.copy(url = "https://example.org/movie.m3u8"))
        var state = PlayerUiState(plan = online, selectedAudioGuid = "a")
        val monitor = PlaybackAudioMonitor { state = state.copy(playbackAudio = it) }
        assertEquals(PlaybackAudioInfo(), state.playbackAudio)
        monitor.input("AAC", 2)
        assertEquals("英语 · E-AC-3 · 5.1", state.selectedSourceAudioLabel())
        assertEquals("AAC · 双声道", receivedAudioLabel(state.playbackAudio.receivedCodec, state.playbackAudio.receivedChannels))
        assertEquals(0, state.playbackAudio.outputChannels)
        monitor.outputInitialized(true, 0x0c)
        assertEquals("双声道", channelCountLabel(state.playbackAudio.outputChannels))
        assertEquals(state.playbackAudio, state.withCinemaMode(true).playbackAudio)
        assertEquals(PlaybackAudioInfo(), state.clearDecoderInfo().playbackAudio)
    }

    @Test fun liveSwitchCanReuseOutputOrReplaceItBeforeAsyncRelease() {
        var info = PlaybackAudioInfo()
        val monitor = PlaybackAudioMonitor { info = it }
        monitor.input("DTS", 6)
        monitor.outputInitialized(true, 0x0c)
        assertEquals(PlaybackAudioInfo("DTS", 6, 2), info)
        monitor.input("AAC", 2)
        assertEquals(PlaybackAudioInfo("AAC", 2, 2), info)
        monitor.input("Opus", 1)
        monitor.outputInitialized(true, 0x04)
        monitor.outputReleased()
        assertEquals(PlaybackAudioInfo("Opus", 1, 1), info)
        monitor.outputReleased()
        assertEquals(PlaybackAudioInfo("Opus", 1, 0), info)
        monitor.disabled()
        assertEquals(PlaybackAudioInfo(), info)
    }

    @Test fun compressedOrUnspecifiedOutputCannotConfirmChannels() {
        var info = PlaybackAudioInfo()
        val monitor = PlaybackAudioMonitor { info = it }
        monitor.input("DTS", -1)
        monitor.outputInitialized(false, 0xfc)
        assertEquals(PlaybackAudioInfo("DTS", 0, 0), info)
        monitor.outputReleased()
        monitor.outputInitialized(true, 1)
        assertEquals(0, info.outputChannels)
    }
}
