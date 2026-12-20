package com.yingqiao.bridge

import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import com.yingqiao.bridge.data.download.DownloadEntry
import com.yingqiao.bridge.data.download.DownloadStatus
import com.yingqiao.bridge.data.download.DownloadStore
import com.yingqiao.bridge.data.download.OfflineFileIssue
import com.yingqiao.bridge.ui.player.stereo2d3d.OfflinePlaybackFailure
import com.yingqiao.bridge.ui.player.stereo2d3d.OfflinePlaybackFailure.Reason
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OfflinePlaybackMessageTest {
    @get:Rule val tmp = TemporaryFolder()
    private val done = DownloadEntry("id", "movie", 0, "电影", "movie.mkv", 6, 6,
        DownloadStatus.DONE, 0, sourceId = "file")
    private val unsupported = PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED

    @Test fun sameUnsupportedErrorRequiresConfirmedTrackType() {
        val video = OfflinePlaybackFailure.media3(unsupported, "video/hevc")
        assertEquals(Reason.VIDEO, video.reason)
        assertTrue(video.message().contains("尝试其他片源"))
        assertEquals(Reason.VIDEO_LIMIT, OfflinePlaybackFailure.media3(
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES, "video/avc").reason)
        assertEquals(Reason.UNKNOWN, OfflinePlaybackFailure.media3(unsupported, null).reason)
        assertEquals(Reason.UNKNOWN, OfflinePlaybackFailure.media3(unsupported, "text/vtt").reason)
    }

    @Test fun unsupportedAudioOnlySuggestsSwitchingWhenAnAlternativeIsSelectable() {
        val audio = OfflinePlaybackFailure.media3(unsupported, "audio/vnd.dts")
        assertEquals(Reason.AUDIO, audio.reason)
        assertFalse(audio.message().contains("切换"))
        assertTrue(audio.message(alternateAudio = true).contains("切换音轨"))
        assertFalse(audio.message().contains("重新缓存"))
        assertEquals(Reason.AUDIO, OfflinePlaybackFailure.media3(
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, "audio/ac3", C.FORMAT_UNSUPPORTED_SUBTYPE).reason)
    }

    @Test fun onlyAnUnsupportedContainerIsReportedAsSuch() {
        val unsupported = OfflinePlaybackFailure.media3(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED, null)
        assertTrue(unsupported.message().contains("文件格式暂不支持"))
        assertFalse(unsupported.message().contains("重新缓存"))
        val malformed = OfflinePlaybackFailure.media3(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED, null)
        assertEquals(Reason.UNKNOWN, malformed.reason)
        assertEquals("该视频暂时无法播放（错误码 3001）", malformed.message())
    }

    @Test fun unknownFailuresAndOutputErrorsDoNotInventAFileOrCodecProblem() {
        for (code in listOf(
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND, PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED, PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED, 987654,
        )) {
            val failure = OfflinePlaybackFailure.media3(code, "audio/ac3", C.FORMAT_HANDLED)
            assertEquals("该视频暂时无法播放（错误码 $code）", failure.message(alternateAudio = true))
        }
        assertEquals("该视频暂时无法播放", OfflinePlaybackFailure().message())
        assertEquals("该视频暂时无法播放（错误码 -7）", OfflinePlaybackFailure(-7).message())
    }

    @Test fun actualMissingOrChangedFileTakesPrecedenceOverDecoderError() {
        val store = DownloadStore(tmp.newFolder())
        val file = store.fileFor(done)
        file.writeText("abcdef")
        assertNull(store.playbackFileIssue(done))
        file.writeText("abc")
        val failure = OfflinePlaybackFailure.media3(unsupported, "audio/ac3")
        assertEquals(OfflineFileIssue.INCOMPLETE, store.playbackFileIssue(done))
        assertEquals("本地文件不完整，请在「我的下载」中删除后重新缓存（错误码 4005）",
            failure.message(store.playbackFileIssue(done), true))
        assertTrue(file.delete())
        assertEquals(OfflineFileIssue.MISSING, store.playbackFileIssue(done))
        assertTrue(failure.message(store.playbackFileIssue(done)).contains("文件缺失，请重新缓存"))
        store.upsert(done)
        assertEquals(OfflineFileIssue.MISSING.message, store.recover().single().message)
    }

    @Test fun invalidMetadataAndIncompleteQueueEntriesAreNotMissingFiles() {
        val store = DownloadStore(tmp.newFolder())
        assertNull(store.playbackFileIssue(done.copy(status = DownloadStatus.PAUSED)))
        assertNull(store.playbackFileIssue(done.copy(bytesTotal = 0)))
        assertNull(store.playbackFileIssue(done.copy(storageVersion = 1)))
        store.fileFor(done).writeText("abcdef")
        assertNull(store.playbackFileIssue(done.copy(metadata = "malformed")))
    }
}
