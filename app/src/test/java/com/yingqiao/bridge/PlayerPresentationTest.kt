package com.yingqiao.bridge

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.yingqiao.bridge.data.repository.LocalDemo
import com.yingqiao.bridge.domain.model.SubtitleSettings
import com.yingqiao.bridge.domain.model.MediaSourceOption
import com.yingqiao.bridge.domain.model.VideoFormat
import com.yingqiao.bridge.ui.player.PlayerUiState
import com.yingqiao.bridge.ui.player.eyeAspect
import com.yingqiao.bridge.ui.player.playbackSpeedLabel
import com.yingqiao.bridge.ui.player.stageSurface
import com.yingqiao.bridge.ui.player.windowCaptions
import com.yingqiao.bridge.ui.player.windowState
import org.junit.Assert.*
import org.junit.Test

class PlayerPresentationTest {
    @Test fun automaticFormatFollowsSourceWhileExplicitSelectionSurvives() {
        val plan = LocalDemo().plan(null, null, false)
        val first = PlayerUiState(plan = plan)
        assertEquals(VideoFormat.MONO_2D, first.format)
        val second = first.copy(plan = plan.copy(format = VideoFormat.SBS_3D))
        assertEquals(VideoFormat.AUTO, second.formatSelection)
        assertEquals(VideoFormat.SBS_3D, second.format)
        val forced = second.copy(formatSelection = VideoFormat.MONO_2D)
        assertEquals(VideoFormat.MONO_2D, forced.format)
        assertEquals(VideoFormat.SBS_3D, forced.copy(formatSelection = VideoFormat.AUTO).format)
    }

    private val base = PlayerUiState(videoWidth = 1920, videoHeight = 1080)

    @Test
    fun controlsAndSubtitlesDoNotInvalidateTheWindowVideo() {
        val changed = base.copy(
            playing = true, locked = true, brightness = 0.75f,
            subtitleText = "第一行\n第二行", subtitleSettings = SubtitleSettings(heightPercent = 35, fontSizePercent = 150),
            subtitleBitmapPosition = 0.1f, subtitleBitmapSize = 0.8f, subtitleBitmapHeight = 0.2f,
        )
        assertEquals(base.windowState(null, null), changed.windowState(null, null))
        val cue = changed.windowCaptions()
        assertEquals(changed.subtitleText, cue.text)
        assertEquals(0.35f, cue.settings.heightFraction)
        assertEquals(1.5f, cue.settings.fontScale)
        assertEquals(0.1f, cue.position)
        assertEquals(0.8f, cue.size)
        assertEquals(0.2f, cue.bitmapHeight)
        assertEquals(cue, changed.copy(locked = false, brightness = 1f).windowCaptions())
        assertTrue(changed.copy(subtitleText = "").windowCaptions().text.isEmpty())
    }

    @Test
    fun newBackendOrErrorStillInvalidatesTheVideo() {
        val initial = base.windowState(null, null)
        assertFalse(initial.hasActiveBackend)
        assertNotEquals(initial, base.copy(backendGeneration = 1).windowState(null, null))
        assertNotEquals(initial, base.copy(error = "offline").windowState(null, null))
        assertNotEquals(initial, base.copy(videoWidth = 3840).windowState(null, null))
        assertFalse(initial.nativeStereoContent)
        for (format in VideoFormat.flatStereoOptions()) {
            val video = base.copy(formatSelection = format)
            assertFalse(video.shouldUseStage)
            assertTrue(video.windowState(null, null).nativeStereoContent)
        }
    }

    @Test
    fun vrDecoderSizeAndViewChangesKeepTheSameSurfaceKeys() {
        for (format in VideoFormat.entries.filter { it.isImmersive }) {
            val vr = base.copy(formatSelection = format)
            assertTrue(vr.shouldUseStage)
            val first = vr.stageSurface(isDirectVr = true)
            val resized = vr.copy(
                videoWidth = 8192, videoHeight = 4096, vrFov = 120f, vrScreenDistance = 5f,
            ).stageSurface(isDirectVr = true)
            assertEquals(8192 to 4096, resized.surfaceW to resized.surfaceH)
            assertEquals(0 to 0, first.surfaceKeyW to first.surfaceKeyH)
            assertEquals(first.surfaceKeyW to first.surfaceKeyH, resized.surfaceKeyW to resized.surfaceKeyH)
        }
    }

    @Test
    fun cinemaBindsTheOriginalSurfaceSize() {
        val cinema = base.copy(cinemaMode = true)
        assertTrue(cinema.shouldUseStage)
        val plain = cinema.stageSurface(isDirectVr = false)
        assertEquals(1920 to 1080, plain.surfaceKeyW to plain.surfaceKeyH)
    }

    @Test
    fun nativeStereoCinemaKeepsBothEyesInOneSurface() {
        for ((format, width, height) in listOf(
            Triple(VideoFormat.SBS_3D, 3840, 1080),
            Triple(VideoFormat.TB_3D, 1920, 2160),
        )) {
            val cinema = base.copy(cinemaMode = true, formatSelection = format, videoWidth = width, videoHeight = height)
            val surface = cinema.stageSurface(isDirectVr = false)
            assertEquals(width to height, surface.surfaceW to surface.surfaceH)
            assertEquals(width to height, surface.surfaceKeyW to surface.surfaceKeyH)
            assertEquals(16f / 9f, cinema.eyeAspect(), 1e-5f)
        }
    }

    @Test
    fun sourceSelectionRequiresMultipleOnlineSources() {
        val demo = LocalDemo().plan(null, null, true)
        val saved = demo.copy(demo = null, target = demo.target.copy(url = "file:///downloads/movie.mp4"))
        val online = saved.copy(target = saved.target.copy(url = "https://nas.example/movie.mp4"))
        val sources = listOf(MediaSourceOption(0, "a", label = "A"), MediaSourceOption(1, "b", label = "B"))
        val multiple = online.copy(videoTracks = online.videoTracks + online.videoTracks)
        assertFalse(base.canSelectSource)
        assertFalse(base.copy(plan = demo.copy(sourceOptions = sources)).canSelectSource)
        assertFalse(base.copy(plan = saved.copy(sourceOptions = sources)).canSelectSource)
        assertFalse(base.copy(plan = online).canSelectSource)
        assertTrue(base.copy(plan = online.copy(sourceOptions = sources)).canSelectSource)
        assertTrue(base.copy(plan = multiple).canSelectSource)
        assertFalse(base.copy(plan = multiple.copy(sourceOptions = sources.take(1))).canSelectSource)
    }

    @Test
    fun lightSamplingRequiresAProcessedVideoSurface() {
        assertFalse(base.supportsVideoEffects)
        val demo = LocalDemo().plan(null, null, true)
        for (format in VideoFormat.entries.filter { it != VideoFormat.AUTO }) {
            val state = base.copy(plan = demo.copy(format = format))
            val expected = !format.isImmersive && format != VideoFormat.MV_HEVC_3D
            assertEquals(format.name, expected, state.supportsVideoEffects)
            assertEquals(expected, state.copy(cinemaMode = true).supportsVideoEffects)
            assertTrue(state.copy(formatSelection = VideoFormat.MONO_2D).supportsVideoEffects)
        }
    }

    @Test
    fun playbackSpeedsShareACompactLabel() {
        assertEquals(
            listOf("0.75×", "1×", "1.25×", "1.5×", "2×"),
            listOf(0.75f, 1f, 1.25f, 1.5f, 2f).map(::playbackSpeedLabel),
        )
    }

    @Test
    fun browseScaleAndHalfOrFullStereoPlaybackKeepTheirAspect() {
        assertEquals(DpSize(1584.dp, 880.dp), resolveBrowseWindowSize())
        assertEquals(1f, computeBrowseUiScale(1584.dp, 880.dp))
        assertEquals(0.5f, computeBrowseUiScale(792.dp, 440.dp))
        assertEquals(DpSize(2160.dp, 1200.dp), resolveBrowseWindowSize(2160.dp))
        val expected = resolvePlaybackWindowSize(16f / 9f)
        assertEquals(1480.dp, expected.width)
        val sbs = base.copy(formatSelection = VideoFormat.SBS_3D)
        val ou = base.copy(formatSelection = VideoFormat.TB_3D)
        for (video in listOf(base, sbs, sbs.copy(videoWidth = 3840), ou, ou.copy(videoHeight = 2160))) {
            assertEquals(expected, resolvePlaybackWindowSize(video.eyeAspect()))
        }
    }
}
