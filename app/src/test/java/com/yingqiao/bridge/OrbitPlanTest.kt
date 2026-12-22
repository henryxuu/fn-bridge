package com.yingqiao.bridge

import com.yingqiao.bridge.data.repository.LocalDemo
import com.yingqiao.bridge.domain.model.VideoFormat
import com.yingqiao.bridge.ui.player.*
import com.yingqiao.bridge.ui.player.stereo2d3d.PlaybackAudioInfo
import org.junit.Assert.*
import org.junit.Test

class OrbitPlanTest {
    private val demo = LocalDemo()
    private val plan = demo.orbitPlan()
    private val track = plan.audioTracks.single()

    @Test fun openingOrbitLeavesFirstMovieUntouched() {
        demo.rememberPosition(61)
        assertEquals(VideoFormat.SBS_3D, plan.format)
        assertTrue(plan.subtitleTracks.isEmpty())
        assertTrue(plan.isOffline && plan.isOrbit && plan.surroundPathVerified())
        assertEquals(0, demo.orbitPlan().startPositionSec)
        assertEquals(61, demo.plan(null, null, true).startPositionSec)
        assertFalse(demo.plan(null, null, true).surroundPathVerified())
    }

    @Test fun trustIsLimitedToOneLocalAssetAndOneKnownTrack() {
        assertFalse(plan.copy(demo = null).isOrbit)
        assertFalse(plan.copy(target = plan.target.copy(url = "asset:///showcase/halo.mp4")).surroundPathVerified())
        assertFalse(plan.copy(audioTracks = listOf(track.copy(channels = 6))).surroundPathVerified())
        assertEquals("7.1", plan.confirmedSurroundLayout(listOf(track), 0, track.guid))
        for (bad in listOf(track.copy(codecName = "FLAC"), track.copy(sampleRate = 44100),
            track.copy(channels = 6))) {
            assertNull(plan.confirmedSurroundLayout(listOf(bad), 0, track.guid))
        }
        assertNull(plan.confirmedSurroundLayout(listOf(track, track), 1, track.guid))
    }

    @Test fun guestAndLibraryVisitsUseTheSameLocalAssetWithSeparateBookmarks() {
        for (fromLibrary in listOf(false, true)) {
            val visit = LocalDemo(fromLibrary)
            visit.rememberPosition(61, "halo-mono", captions = false)
            val orbit = visit.orbitPlan()
            assertEquals("asset:///showcase/orbit.mkv", orbit.target.url)
            assertTrue(orbit.target.headers.isEmpty() && orbit.fallbackTarget == null && orbit.playLink == null)
            assertFalse(orbit.canStep(1) || orbit.canStep(-1))
            assertEquals(30, orbit.durationSec)
            assertEquals(0, orbit.startPositionSec)
            val original = visit.plan(null, null, true)
            assertEquals(61, original.startPositionSec)
            assertEquals("halo-mono", original.selectedAudioGuid)
            assertEquals("", original.selectedSubtitleGuid)
            assertTrue(original.target.url.endsWith("/halo.mp4"))
            assertEquals(0, visit.orbitPlan().startPositionSec)
            val nextVisit = LocalDemo(fromLibrary).plan(null, null, true)
            assertEquals(0, nextVisit.startPositionSec)
            assertEquals("halo-stereo", nextVisit.selectedAudioGuid)
            assertEquals("halo-zh", nextVisit.selectedSubtitleGuid)
        }
    }

    @Test fun orbitUsesOneFullWidthStereoFrameOnTheNormalScreen() {
        val state = PlayerUiState(plan = plan).withCinemaMode(true)
        assertTrue(state.shouldUseStage && state.inSurroundCinema)
        assertFalse(state.effectiveFormat().isImmersive)
        assertEquals(16f / 9f, state.eyeAspect(), 0.001f)
        assertEquals(1920 to 540, computeCinemaSurfaceSize(1920, 540))
        val window = state.withCinemaMode(false)
        assertFalse(window.shouldUseStage || window.wantsCinemaLight || window.inSurroundCinema)
        assertEquals(VideoFormat.SBS_3D, window.effectiveFormat())
    }

    @Test fun unrelatedOrAmbiguousPlansCannotAuthorizeRawAudio() {
        val video = plan.videoTracks.single()
        for (other in listOf(
            plan.copy(demo = null),
            plan.copy(itemGuid = LocalDemo.ID),
            plan.copy(playInfo = plan.playInfo.copy(mediaGuid = LocalDemo.ID)),
            plan.copy(completeCacheSourceId = "cached"),
            plan.copy(playLink = "stream"),
            plan.copy(target = plan.target.copy(headers = mapOf("X-Test" to "1"))),
            plan.copy(target = plan.target.copy(isHls = true)),
            plan.copy(target = plan.target.copy(url = plan.target.url + "?alternate")),
            plan.copy(fallbackTarget = plan.target),
            plan.copy(format = VideoFormat.MONO_2D),
            plan.copy(videoTracks = listOf(video.copy(width = 960))),
            plan.copy(selectedAudioGuid = ""),
            plan.copy(audioTracks = listOf(track, track)),
            plan.copy(isTranscoding = true),
        )) {
            assertFalse(other.isOrbit)
            assertFalse(other.surroundPathVerified())
        }
    }

    @Test fun onlyTheRealGuardedOutputGetsAnActiveSurroundLabel() {
        val state = PlayerUiState(
            plan = plan, phase = PlayerPhase.PLAYING, cinemaMode = true,
            audioDecoderName = "orbit-pcm16-guarded",
            playbackAudio = PlaybackAudioInfo("RAW", 8, 2),
        )
        val processing = "7.1 已生效 · 自带扬声器"
        assertEquals(processing, state.surroundStatus(processing))
        assertEquals("已关闭", state.copy(virtualSurroundAuto = false).surroundStatus(processing))
        assertTrue(state.withCinemaMode(false).surroundStatus(processing).contains("窗口"))
        assertTrue(state.copy(audioDecoderName = "stock").surroundStatus(processing).contains("兼容"))
        assertFalse(state.copy(phase = PlayerPhase.ERROR).surroundStatus(processing).contains("已生效"))
        assertFalse(state.copy(playbackAudio = PlaybackAudioInfo("RAW", 8, 0))
            .surroundStatus(processing).contains("已生效"))
        assertFalse(state.copy(playbackAudio = PlaybackAudioInfo("RAW", 2, 2))
            .surroundStatus(processing).contains("已生效"))
    }
}
