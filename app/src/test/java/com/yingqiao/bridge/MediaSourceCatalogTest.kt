package com.yingqiao.bridge

import com.yingqiao.bridge.data.repository.MediaSourceCatalog
import com.yingqiao.bridge.data.repository.forPlaybackFile
import com.yingqiao.bridge.data.repository.resumeSeconds
import com.yingqiao.bridge.data.remote.FntvApi
import com.yingqiao.bridge.data.remote.parseMediaItem
import com.yingqiao.bridge.data.repository.resolveAudioTracksForVersion
import com.yingqiao.bridge.data.repository.resolveSubtitleTracksForVersion
import com.yingqiao.bridge.domain.model.AudioTrack
import com.yingqiao.bridge.domain.model.DirectLink
import com.yingqiao.bridge.domain.model.PlayInfo
import com.yingqiao.bridge.domain.model.PlaybackQualityOption
import com.yingqiao.bridge.domain.model.StreamFileInfo
import com.yingqiao.bridge.domain.model.StreamInfo
import com.yingqiao.bridge.domain.model.StreamQuality
import com.yingqiao.bridge.domain.model.SubtitleTrack
import com.yingqiao.bridge.domain.model.VideoTrack
import com.yingqiao.bridge.ui.player.trackTitle
import com.yingqiao.bridge.ui.player.stereo2d3d.formatAudioCodecLabel
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaSourceCatalogTest {
    @Test fun canPlayAcceptsBooleansAndLegacyFlagsForItemsAndFiles() {
        for ((value, expected) in listOf(
            true to true, false to false, 1 to true, 0 to false,
            "true" to true, "false" to false, "1" to true, "0" to false, null to true,
        )) {
            val row = JSONObject().put("guid", "b").put("file_name", "alternate.mkv")
            if (value != null) row.put("can_play", value)
            assertEquals(expected, parseMediaItem(row).canPlay)
            val file = checkNotNull(FntvApi.parseStreamResponse(JSONObject().put("file_stream", row)).fileStream)
            assertEquals(expected, file.canPlay)
            val options = MediaSourceCatalog.buildSourceOptions(listOf(VideoTrack("v", "a")), listOf(file))
            assertEquals(expected, options.any { it.mediaGuid == "b" })
        }
    }

    @Test fun conflictingStreamRequiresTwoMatchingIdsAndAnExistingOtherFile() {
        val files = listOf(StreamFileInfo("a"), StreamFileInfo("b"))
        val list = FntvApi.StreamList(files = files)
        val first = StreamInfo(videoStream = VideoTrack("track", "a"), fileStream = files.first())
        assertTrue(list.identifiesOtherFile("b", first))
        assertEquals(false, list.identifiesOtherFile("a", first))
        assertEquals(false, list.identifiesOtherFile("b", first.copy(videoStream = null)))
        assertEquals(false, list.identifiesOtherFile("b", first.copy(videoStream = VideoTrack("v", "b"))))
        assertEquals(false, list.identifiesOtherFile("b", first.copy(fileStream = StreamFileInfo("local-id"))))
        assertEquals(false, FntvApi.StreamList().identifiesOtherFile("b", first))
    }

    @Test
    fun mixedProbeResultsRetainTheUnprobedVideoAcrossReordering() {
        val known = VideoTrack("track-a", "a", width = 1920)
        val unprobed = StreamFileInfo("b", path = "/media/alternate.VR180.MKV", size = 12345L)
        val streams = FntvApi.StreamList(
            videoStreams = listOf(known, VideoTrack("aux", "a")),
            files = listOf(unprobed, StreamFileInfo("a", fileName = "primary.mp4"), unprobed),
        )
        val options = MediaSourceCatalog.buildSourceOptions(streams.fileVideos, streams.files)
        assertEquals(listOf("a", "b"), options.map { it.mediaGuid })
        assertEquals(listOf(0, 1), options.map { it.index })
        assertEquals("alternate.VR180.MKV", options[1].fileName)
        assertEquals(12345L, options[1].fileSize)
        assertEquals("", options[1].videoGuid)
        assertEquals(0, options[1].width)

        val choice = MediaSourceCatalog.playbackSource(options, 0, "b", false, "a")
        val discovered = VideoTrack("track-b", "", width = 3840)
        val history = PlayInfo("item", mediaGuid = "a", videoGuid = "track-a")
        val tracks = MediaSourceCatalog.playbackTracks(options, streams.fileVideos, choice, discovered, history)
        assertEquals(listOf(known, discovered.copy(mediaGuid = "b")), tracks)
        val wrong = MediaSourceCatalog.playbackTracks(options, streams.fileVideos, choice, known, history)
        assertEquals("", wrong[1].guid)
        assertEquals(0, wrong[1].width)

        val refreshed = MediaSourceCatalog.buildSourceOptions(listOf(discovered.copy(mediaGuid = "b"), known), streams.files)
        assertEquals(0, MediaSourceCatalog.playbackSource(refreshed, choice.index, "b", false, "a").index)
    }

    @Test
    fun unassignedTracksAndSidecarsAreNeverMatchedByFileOrder() {
        val streams = FntvApi.StreamList(
            videoStreams = listOf(VideoTrack("unknown", "", width = 4096), VideoTrack("a-main", "a")),
            files = listOf(
                StreamFileInfo("sub", fileName = "caption.srt"),
                StreamFileInfo("cover", fileName = "cover.jpg"),
                StreamFileInfo("no", fileName = "blocked.mp4", canPlay = false),
                StreamFileInfo("error", fileName = "bad.mkv", playError = "不可读"),
                StreamFileInfo("", fileName = "untagged.mkv"),
                StreamFileInfo("../invalid", fileName = "invalid.mp4"),
                StreamFileInfo("a", fileName = "a.mkv"),
                StreamFileInfo("b", fileName = "b.strm"),
            ),
        )
        assertEquals(listOf("a-main"), streams.fileVideos.map { it.guid })
        for (tracks in listOf(streams.fileVideos, emptyList())) {
            val options = MediaSourceCatalog.buildSourceOptions(tracks, streams.files)
            assertEquals(listOf("a", "b"), options.map { it.mediaGuid })
            assertEquals(0, options[1].width)
            assertTrue(runCatching { MediaSourceCatalog.playbackSource(options, 0, "sub", false, "sub") }.isFailure)
        }
        assertTrue(runCatching { MediaSourceCatalog.playbackSource(emptyList(), -1, "", true, "../invalid") }.isFailure)
    }

    @Test
    fun extraVideoTracksAreNotSeparateFileChoices() {
        val first = VideoTrack("primary", "one")
        val streams = FntvApi.StreamList(
            videoStreams = listOf(first, VideoTrack("aux", "one"), VideoTrack("other", "")),
            files = listOf(StreamFileInfo("one", fileName = "one.mkv")),
        )
        assertTrue(streams.singleFile)
        assertEquals(listOf(first), streams.fileVideos)
        assertEquals("one", MediaSourceCatalog.buildSourceOptions(streams.fileVideos, streams.files).single().mediaGuid)

        val multiple = streams.copy(videoStreams = streams.videoStreams.take(2) + VideoTrack("second", "two"),
            files = streams.files + StreamFileInfo("two", fileName = "two.mkv"))
        assertEquals(false, multiple.singleFile)
        val options = MediaSourceCatalog.buildSourceOptions(multiple.fileVideos, multiple.files)
        assertEquals(listOf("one", "two"), options.map { it.mediaGuid })
        assertEquals("second", options[1].videoGuid)
        assertEquals(1, options[1].index)
    }

    @Test
    fun refreshUsesSelectedFileIdInsteadOfStaleIndexAndDoesNotSubstituteRemovedFiles() {
        val tracks = listOf(VideoTrack("video-b", "b"), VideoTrack("video-a", "a"))
        val options = MediaSourceCatalog.buildSourceOptions(tracks, listOf(StreamFileInfo("a", fileName = "a.mkv")))
        assertEquals("", options.first().fileName)
        assertEquals("a.mkv", options.last().fileName)
        assertEquals(1, MediaSourceCatalog.playbackSource(options, 0, "a", false, "b").index)
        assertEquals(MediaSourceCatalog.pickDefaultSourceIndex(options),
            MediaSourceCatalog.playbackSource(options, -1, "", false, "b").index)
        val removed = runCatching { MediaSourceCatalog.playbackSource(options, 0, "gone", false, "b") }
        assertTrue(removed.exceptionOrNull() is IllegalStateException)
    }

    @Test
    fun staleCardCanUseOnlyTheConfirmedFileAndItsOwnResumePosition() {
        val listing = FntvApi.StreamList(
            videoStreams = listOf(VideoTrack("video", "current")),
            files = listOf(StreamFileInfo("current", fileName = "film.mkv")),
        )
        val history = JSONObject("""{"guid":"item","media_guid":"current","ts":6960,"duration":7200}""")
        val file = MediaSourceCatalog.confirmedHistoryFile("item", "removed", listing, history)
        assertEquals("current", file)
        val options = MediaSourceCatalog.buildSourceOptions(listing.fileVideos, listing.files)
        val chosen = MediaSourceCatalog.playbackSource(options, -1, file, false, "current")
        val current = PlayInfo("item", mediaGuid = "current", tsSec = 6960)
        assertEquals(6960, current.forPlaybackFile(chosen.mediaGuid).resumeSeconds(mapOf("removed" to 61)))
        // A deliberate detail-page selection still requires the exact ID, even for one file.
        assertTrue(runCatching { MediaSourceCatalog.playbackSource(options, -1, "removed", false, "current") }.isFailure)
    }

    @Test
    fun staleCardNeedsIndependentItemFileAndProgressEvidence() {
        val listing = FntvApi.StreamList(files = listOf(StreamFileInfo("current", fileName = "film.mkv")))
        for (json in listOf(
            null,
            """{"guid":"other","media_guid":"current","ts":60}""",
            """{"guid":"item","item":{"guid":"other"},"media_guid":"current","ts":60}""",
            """{"guid":"item","media_guid":"removed","ts":60}""",
            """{"guid":"item","ts":60}""",
            """{"guid":"item","media_guid":"current"}""",
            """{"guid":"item","media_guid":"current","ts":100,"duration":90}""",
        )) {
            val history = json?.let { JSONObject(it) }
            assertEquals("removed", MediaSourceCatalog.confirmedHistoryFile("item", "removed", listing, history))
        }
    }

    @Test
    fun staleCardDoesNotGuessBetweenVersionsOrUseBlockedFiles() {
        val one = StreamFileInfo("current", fileName = "current.mkv")
        val other = StreamFileInfo("other", fileName = "other.mkv")
        val history = JSONObject("""{"guid":"item","media_guid":"current","ts":60}""")
        for (listing in listOf(
            FntvApi.StreamList(),
            FntvApi.StreamList(files = listOf(one, other)),
            FntvApi.StreamList(files = listOf(one, other.copy(guid = "removed"))),
            FntvApi.StreamList(videoStreams = listOf(VideoTrack("video", "current")), files = listOf(other)),
            FntvApi.StreamList(videoStreams = listOf(VideoTrack("video", "current")), files = listOf(one.copy(canPlay = false))),
            FntvApi.StreamList(videoStreams = listOf(VideoTrack("video", "current")), files = listOf(one.copy(playError = "不可用"))),
        )) {
            assertEquals("removed", MediaSourceCatalog.confirmedHistoryFile("item", "removed", listing, history))
        }
    }

    @Test
    fun unprobedFilesRetainTheirOwnIndicesAndOnlyTheRequestedFileUsesItsStream() {
        val options = MediaSourceCatalog.buildSourceOptions(emptyList(), listOf(
            StreamFileInfo("a", fileName = "a.strm"), StreamFileInfo("b", fileName = "b.strm"),
        ))
        val history = PlayInfo("item", mediaGuid = "a", videoGuid = "video-a")
        val choice = MediaSourceCatalog.playbackSource(options, 1, "", true, history.mediaGuid)
        assertEquals("b", choice.mediaGuid)
        val tracks = MediaSourceCatalog.playbackTracks(
            options, emptyList(), choice, VideoTrack("video-b", "", width = 1920), history,
        )
        assertEquals(options.map { it.mediaGuid }, tracks.map { it.mediaGuid })
        assertEquals(listOf("video-a", "video-b"), tracks.map { it.guid })
        assertEquals(1920, tracks[choice.index].width)
        assertEquals(0, tracks[0].width)
        val missing = MediaSourceCatalog.playbackTracks(options, emptyList(), choice, null, history)
        assertEquals("", missing[choice.index].guid)
        assertEquals("b", MediaSourceCatalog.playbackSource(options, -1, "", true, "b").mediaGuid)
        val onlyHistory = MediaSourceCatalog.playbackSource(emptyList(), -1, "", true, "a")
        assertEquals("a", MediaSourceCatalog.playbackTracks(emptyList(), emptyList(), onlyHistory, null, history).single().mediaGuid)
    }

    @Test
    fun newPlaybackDoesNotReuseAnotherFilesPositionOrTracks() {
        val old = PlayInfo("item", mediaGuid = "a", videoGuid = "v", audioGuid = "en", subtitleGuid = "zh", tsSec = 91)
        assertEquals(old, old.forPlaybackFile("a"))
        assertEquals(PlayInfo("item", mediaGuid = "b"), old.forPlaybackFile("b"))
        assertEquals(91, old.copy(mediaGuid = "").forPlaybackFile("b", singleFile = true).tsSec)
    }

    @Test
    fun audioAndSubtitlesNeverFallBackToAnotherFile() {
        val wrongAudio = AudioTrack("audio-a", "音轨", mediaGuid = "a")
        val scopedAudio = AudioTrack("audio-b", "音轨")
        val wrongSubtitle = SubtitleTrack("sub-a", "字幕", mediaGuid = "a")
        val scopedSubtitle = SubtitleTrack("sub-b", "字幕")
        val audio = listOf(wrongAudio, scopedAudio)
        val subtitles = listOf(wrongSubtitle, scopedSubtitle)
        assertTrue(resolveAudioTracksForVersion(audio, listOf(wrongAudio), "b").isEmpty())
        assertTrue(resolveSubtitleTracksForVersion(subtitles, listOf(wrongSubtitle), "b", false).isEmpty())
        assertEquals(listOf(scopedAudio), resolveAudioTracksForVersion(audio, audio, "b"))
        assertEquals(listOf(scopedSubtitle), resolveSubtitleTracksForVersion(subtitles, subtitles, "b", false))
        assertEquals(listOf(scopedAudio), resolveAudioTracksForVersion(audio, emptyList(), "b", true))
        assertEquals(listOf(scopedSubtitle), resolveSubtitleTracksForVersion(subtitles, emptyList(), "b", true))
        assertEquals(listOf(wrongSubtitle), resolveSubtitleTracksForVersion(subtitles, emptyList(), "a", false))
    }

    @Test
    fun buildSourceOptionsMatchesFilesDisambiguatesLabelsAndPrefers4kMkvOverRmvb() {
        val tracks = listOf(
            VideoTrack(guid = "v0", mediaGuid = "m0", resolutionType = "other", colorRangeType = "SDR"),
            VideoTrack(guid = "v1", mediaGuid = "m1"),
            VideoTrack(guid = "v2", mediaGuid = "m2"),
        )
        val files = listOf(
            StreamFileInfo(
                guid = "m0",
                path = "/cloud/sample-show/01.rmvb",
                fileName = "01.rmvb",
                size = 180L * 1024 * 1024,
            ),
            StreamFileInfo(
                guid = "m1",
                path = "/cloud/sample-show/Season 1 - 2160p WEB-DL DV H265/SampleShow S01E01 - 2160p WEB-DL DV H265.mkv",
                fileName = "SampleShow S01E01 - 2160p WEB-DL DV H265.mkv",
                size = 8_680_000_000L,
            ),
            StreamFileInfo(
                guid = "m2",
                path = "/cloud/sample-show/Season 1 - 1080p/SampleShow S01E01 - 1080p.mkv",
                fileName = "SampleShow S01E01 - 1080p.mkv",
                size = 2_100_000_000L,
            ),
        )

        val options = MediaSourceCatalog.buildSourceOptions(tracks, files)
        assertEquals(3, options.size)
        assertEquals("其他 SDR", options[0].label)
        assertEquals("4K DV", options[1].label)
        assertEquals("1080P", options[2].label)
        assertEquals("/cloud/sample-show/Season 1 - 2160p WEB-DL DV H265/SampleShow S01E01 - 2160p WEB-DL DV H265.mkv", options[1].filePath)
        assertEquals(8_680_000_000L, options[1].fileSize)

        // Automatically selects the 2160p MKV instead of index 0's 01.rmvb.
        assertEquals(1, MediaSourceCatalog.pickDefaultSourceIndex(options))
    }

    @Test
    fun duplicateVersionLabelsAreDisambiguatedWithFileSize() {
        val tracks = listOf(
            VideoTrack(guid = "v0", mediaGuid = "m0"),
            VideoTrack(guid = "v1", mediaGuid = "m1"),
        )
        val files = listOf(
            StreamFileInfo(guid = "m0", fileName = "ep01.mkv", size = 1_500_000_000L),
            StreamFileInfo(guid = "m1", fileName = "ep01_remux.mkv", size = 9_200_000_000L),
        )

        val options = MediaSourceCatalog.buildSourceOptions(tracks, files)
        assertTrue(options[0].label.contains("GB"))
        assertTrue(options[1].label.contains("GB"))
        assertTrue(options[0].label != options[1].label)
        assertEquals(1, MediaSourceCatalog.pickDefaultSourceIndex(options))
    }

    @Test
    fun buildQualityOptionsAlwaysStartsWithOriginalAndSortsAdditionalTiersDescending() {
        val track = VideoTrack(
            guid = "v1",
            mediaGuid = "m1",
            width = 3840,
            height = 2160,
            resolutionType = "4k",
            bitrate = 24_500_000L,
        )
        val stream = StreamInfo(
            directLinks = listOf(
                DirectLink(url = "https://cdn.example.com/original.mkv", resolution = "4k", bitrate = 24_500_000L),
                DirectLink(url = "https://cdn.example.com/1080p.mp4", resolution = "1080p", bitrate = 6_000_000L),
            ),
            qualities = listOf(
                StreamQuality(resolution = "480", bitrate = 1_500_000L),
                StreamQuality(resolution = "1080", bitrate = 8_000_000L),
                StreamQuality(resolution = "720", bitrate = 4_000_000L),
                StreamQuality(resolution = "4k", bitrate = 20_000_000L),
            ),
        )

        val options = MediaSourceCatalog.buildQualityOptions(track, stream)
        assertEquals(PlaybackQualityOption.ORIGINAL_ID, options.first().id)
        assertEquals("原画", options.first().label)
        assertTrue(options.first().isOriginal)
        assertEquals(listOf("原画", "4K", "1080P", "1080P", "720P", "480P"), options.map { it.label })
        // Within 1080P, higher bitrate (8 Mbps) comes before lower bitrate (6 Mbps).
        assertEquals(8_000_000L, options[2].bitrate)
        assertEquals(6_000_000L, options[3].bitrate)
    }

    @Test
    fun buildQualityOptionsStillExposesOriginalWhenServerReturnsNoExtraQualities() {
        val track = VideoTrack(guid = "v1", mediaGuid = "m1")
        val options = MediaSourceCatalog.buildQualityOptions(track, StreamInfo())
        assertEquals(1, options.size)
        assertEquals(PlaybackQualityOption.ORIGINAL_ID, options[0].id)
        assertEquals("原画", options[0].label)
    }

    @Test
    fun resolveAudioTracksPrefersSelectedVersionAndFallsBackCleanly() {
        val v1Tracks = listOf(
            AudioTrack(guid = "a1", title = "国语", mediaGuid = "m1"),
        )
        val v2Tracks = listOf(
            AudioTrack(guid = "a2", title = "日语原声", codecName = "eac3", channels = 6, mediaGuid = "m2"),
            AudioTrack(guid = "a3", title = "国语配音", codecName = "aac", channels = 2, mediaGuid = "m2"),
        )
        // Multi-version stream/list has tracks from both m1 and m2 -> filters to selected m2.
        val resolved = resolveAudioTracksForVersion(
            streamListAudio = v1Tracks + v2Tracks,
            streamInfoAudio = emptyList(),
            selectedMediaGuid = "m2",
        )
        assertEquals(listOf("a2", "a3"), resolved.map { it.guid })

        // Unprobed STRM where stream/list is empty but /stream returned tracks -> uses streamInfo.
        val fromStreamInfo = resolveAudioTracksForVersion(
            streamListAudio = emptyList(),
            streamInfoAudio = v2Tracks,
            selectedMediaGuid = "m2",
        )
        assertEquals(listOf("a2", "a3"), fromStreamInfo.map { it.guid })

        // Codec & UI label formatting.
        assertEquals("EAC3 Atmos", formatAudioCodecLabel("audio/eac3-joc"))
        assertEquals("AAC", formatAudioCodecLabel("audio/mp4a-latm"))
        assertEquals("DTS", formatAudioCodecLabel("audio/vnd.dts"))
        assertEquals(
            "日语原声",
            trackTitle(v2Tracks[0].title, v2Tracks[0].language, "音轨 1"),
        )
    }
}
