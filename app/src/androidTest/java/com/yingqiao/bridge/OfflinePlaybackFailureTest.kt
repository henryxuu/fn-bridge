package com.yingqiao.bridge

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yingqiao.bridge.data.repository.LocalDemo
import com.yingqiao.bridge.ui.player.stereo2d3d.OfflineAudioRetry
import com.yingqiao.bridge.ui.player.stereo2d3d.OfflinePlaybackFailure.Reason
import com.yingqiao.bridge.ui.player.stereo2d3d.PlaybackErrorKind
import com.yingqiao.bridge.ui.player.stereo2d3d.classifyPlaybackException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException

@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class OfflinePlaybackFailureTest {
    private fun track(mime: String, id: String) = Format.Builder().setSampleMimeType(mime).setId(id).build()

    @Test fun rendererEvidenceRefinesLocalErrorsAndPreservesOnlineFallback() {
        for ((mime, reason) in listOf("video/hevc" to Reason.VIDEO, "audio/ac3" to Reason.AUDIO)) {
            val error = ExoPlaybackException.createForRenderer(
                IllegalStateException(), "test", 0, track(mime, "1"), C.FORMAT_UNSUPPORTED_SUBTYPE,
                false, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            )
            val info = classifyPlaybackException(error)
            assertEquals(PlaybackErrorKind.DECODE, info.kind)
            assertEquals(reason, info.offlineFailure.reason)
            assertTrue(info.offlineFailure.message().contains("4005"))
        }
        val malformed = ExoPlaybackException.createForSource(
            IOException("private path"), PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        )
        assertEquals("该视频暂时无法播放（错误码 3001）", classifyPlaybackException(malformed).offlineFailure.message())
    }

    @Test fun retryRequiresAnotherSupportedTrackAndNeverLoopsBackToFailedTracks() {
        val first = track("audio/ac3", "1")
        val second = track("audio/mp4a-latm", "2")
        fun tracks(firstSelected: Boolean, secondSupport: Int) = Tracks(listOf(
            Tracks.Group(TrackGroup("1", first), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(firstSelected)),
            Tracks.Group(TrackGroup("2", second), false, intArrayOf(secondSupport), booleanArrayOf(!firstSelected)),
        ))
        val retry = OfflineAudioRetry()
        retry.onFailure(Tracks.EMPTY, first)
        assertFalse(retry.available)
        retry.onFailure(tracks(true, C.FORMAT_UNSUPPORTED_SUBTYPE), first)
        assertFalse(retry.available)
        retry.onFailure(tracks(true, C.FORMAT_HANDLED), second)
        assertFalse(retry.available)
        retry.onFailure(tracks(true, C.FORMAT_HANDLED), first)
        assertTrue(retry.available)
        retry.onFailure(tracks(false, C.FORMAT_HANDLED), second)
        assertFalse(retry.available)
    }

    @Test fun idlePlayerReopensSameDemoOnOtherAudioTrackAtPausedPosition() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        withContext(Dispatchers.Main) {
            val player = ExoPlayer.Builder(context).build()
            suspend fun ready() = withTimeout(15_000) {
                while (player.playbackState != Player.STATE_READY) {
                    player.playerError?.let { throw it }
                    delay(30)
                }
            }
            try {
                player.volume = 0f
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
                player.setMediaItem(MediaItem.fromUri("asset:///${LocalDemo.VIDEO}"))
                player.prepare()
                ready()
                val first = player.audioFormat!!
                val retry = OfflineAudioRetry()
                retry.onFailure(player.currentTracks, first)
                assertTrue(retry.available)
                // Simulate the terminal idle state without corrupting the packaged movie.
                player.stop()
                retry.retry(player, 91_000L, false)
                ready()
                assertNotEquals(first.id, player.audioFormat!!.id)
                assertNotEquals(first.channelCount, player.audioFormat!!.channelCount)
                assertFalse(player.playWhenReady)
                assertEquals(91_000L, player.currentPosition)
                assertFalse(retry.available)
            } finally {
                player.release()
            }
        }
    }
}
