package com.yingqiao.bridge

import com.yingqiao.bridge.data.download.*
import com.yingqiao.bridge.data.remote.FntvApi
import com.yingqiao.bridge.domain.model.*
import com.yingqiao.bridge.platform.OfflineDecoders
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CacheAdmissionTest {
    @get:Rule val tmp = TemporaryFolder()
    private val file = StreamFileInfo("original", fileName = "film.mkv", size = 100L)
    private val av1 = VideoTrack("av1", "original", codecName = "av1", bitDepth = 8, width = 1920, height = 1080)
    private val avc = av1.copy(guid = "avc", codecName = "h264")
    private val aac = AudioTrack("aac", "中文", codecName = "aac", mediaGuid = "original")
    private val streams = FntvApi.StreamList(listOf(av1), listOf(aac), files = listOf(file))
    private val decoders = object : OfflineDecoders {
        override fun video(mime: String) = when (mime) {
            "video/av01" -> emptyList()
            "video/avc" -> listOf(OfflineDecoders.Video(emptySet()) { w, _ -> w <= 1920 })
            else -> error("unavailable")
        }
        override fun audio(mime: String) = mime == "audio/mp4a-latm"
    }
    private val draft = DownloadEntry("a", "ep1", 0, "ep1", "film.mkv", 10, 0,
        DownloadStatus.QUEUED, 0, sourceId = "original")
    private val blocked = draft.copy(id = "b", mediaGuid = "ep2", bytesTotal = 99, downloadBlocked = true)
    private fun block(s: FntvApi.StreamList) = OfflineCompatibility.confirmedBlock(s, "original", decoders)

    @Test fun onlyVerifiedExhaustionOfAllVideoTracksBlocksTheSelectedFile() {
        assertEquals(OfflineNotice.NO_VIDEO_PATH, block(streams))
        assertTrue(block(streams)!!.blocksDownload)
        assertNull(block(streams.copy(videoStreams = listOf(av1, avc))))
        val multi = streams.copy(files = listOf(file, file.copy(guid = "alt")),
            videoStreams = listOf(av1, avc.copy(mediaGuid = "alt")))
        assertEquals(OfflineNotice.NO_VIDEO_PATH, block(multi))
        assertNull(OfflineCompatibility.confirmedBlock(multi, "alt", decoders))
        assertNull(block(multi.copy(videoStreams = listOf(av1, avc.copy(mediaGuid = "")))))
        assertNull(block(streams.copy(files = emptyList())))
    }

    @Test fun aSingleFileIdentifiedByItsVideoTrackCannotBypassTheSameDecoderCheck() {
        val unnamedId = file.copy(guid = "")
        val inferred = streams.copy(files = listOf(unnamedId))
        val entry = draft.copy(bytesTotal = file.size)
        assertEquals(file, inferred.downloadFile(entry))
        assertEquals(OfflineNotice.NO_VIDEO_PATH, block(inferred))
        assertNull(block(inferred.copy(videoStreams = listOf(av1, avc))))
        assertNull(block(inferred.copy(files = listOf(unnamedId.copy(fileName = "")))))
        assertNull(block(inferred.copy(files = listOf(unnamedId.copy(size = 0)))))
        val ambiguous = inferred.copy(videoStreams = listOf(av1, av1.copy(mediaGuid = "alt")))
        assertNull(ambiguous.downloadFile(entry))
        assertNull(block(ambiguous))
        val duplicate = streams.copy(files = listOf(file, file.copy(fileName = "other.mkv")))
        assertNull(duplicate.downloadFile(entry))
        assertNull(block(duplicate))
    }

    @Test fun ambiguousCodecsAndMetadataAndCapabilityErrorsNeverImplyABlock() {
        listOf(av1.copy(codecName = "unknown-av1"), av1.copy(codecName = "hevc"),
            av1.copy(width = 0), av1.copy(dvProfile = 8), av1.copy(guid = ""),
            avc.copy(width = 16384), avc.copy(bitDepth = 10)).forEach {
            assertNull(block(streams.copy(videoStreams = listOf(it))))
        }
        assertNull(block(streams.copy(files = listOf(file.copy(fileName = "film.MV-HEVC.mp4")))))
        assertTrue(OfflineNotice.entries.filter { it.risk }.none { it.blocksDownload })
    }

    @Test fun aDefaultAudioFailureDoesNotHideUsableOrUnidentifiedAlternatives() {
        val opus = aac.copy(guid = "opus", codecName = "opus", isDefault = true)
        val sample = streams.copy(videoStreams = listOf(avc), audioStreams = listOf(opus))
        assertEquals(OfflineNotice.NO_AUDIO_PATH, block(sample))
        assertNull(block(sample.copy(audioStreams = listOf(opus, aac))))
        assertNull(block(sample.copy(audioStreams = listOf(opus, aac.copy(codecName = "")))))
        assertNull(block(sample.copy(audioStreams = listOf(opus.copy(codecName = "dts-hd")))))
        assertNull(block(sample.copy(audioStreams = emptyList())))
    }

    @Test fun blockedDraftCannotStartAServiceOrReachTheResolver() {
        val store = DownloadStore(tmp.newFolder())
        val manager = DownloadManager(store, OkHttpClient())
        var requested = false
        val promote = { requested = true }
        val resolve: suspend (DownloadEntry) -> TransferTarget = { requested = true; error("unexpected request") }
        assertTrue(runCatching { manager.enqueue(blocked, promote, resolve) }.isFailure)
        assertTrue(runCatching { manager.enqueueBatch(listOf(draft, blocked), promote, resolve) }.isFailure)
        assertTrue(store.list().isEmpty())
        assertFalse(requested)
    }

    @Test fun episodeConfirmationExcludesBlockedBytesAndInvalidatesEveryStaleSelection() {
        val items = listOf(MediaItem("ep1", "1"), MediaItem("ep2", "2"))
        val picks = mutableMapOf("ep1" to draft, "ep2" to blocked)
        val selected = picks.keys.toSet()
        val batch = EpisodeBatch(items, picks, emptyMap())
        assertEquals(10L, batchBytes(batch.pending.map { it.second }))
        assertEquals("ep2", batch.blocked.single().first.guid)
        assertTrue(batch.stillSelected(selected, picks))
        assertFalse(batch.stillSelected(setOf("ep1"), picks))
        picks.remove("ep2")
        assertFalse(batch.stillSelected(selected, picks))
        assertFalse(EpisodeBatch(items, picks, emptyMap()).ready)
        picks["ep2"] = blocked.copy(sourceId = "other", downloadBlocked = false)
        assertFalse(batch.stillSelected(selected, picks))
        assertEquals(2, EpisodeBatch(items, picks, emptyMap()).pending.size)
        picks["ep1"] = draft.copy(downloadBlocked = true)
        picks["ep2"] = blocked
        assertFalse(EpisodeBatch(items, picks, emptyMap()).ready)
    }
}
