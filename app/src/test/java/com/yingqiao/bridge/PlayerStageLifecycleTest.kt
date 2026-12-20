package com.yingqiao.bridge

import com.yingqiao.bridge.data.repository.LocalDemo
import com.yingqiao.bridge.domain.model.VideoFormat
import com.yingqiao.bridge.ui.player.PlayerPhase
import com.yingqiao.bridge.ui.player.PlayerSurfaces
import com.yingqiao.bridge.ui.player.PlayerUiState
import com.yingqiao.bridge.ui.player.StageMount
import com.yingqiao.bridge.ui.player.StageRemoval
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerStageLifecycleTest {
    private val surfaces = PlayerSurfaces()
    private val first = StageMount()
    private val next = StageMount()
    private val cinema = PlayerUiState(
        plan = LocalDemo().plan(null, null, true),
        phase = PlayerPhase.PLAYING,
        playing = true,
        cinemaMode = true,
    )

    @Test fun lateCallbacksDoNotBelongToTheNextStage() {
        surfaces.attach("stage", first)
        surfaces.remove("stage")
        surfaces.attach("window")
        surfaces.attach("stage", next)
        surfaces.remove("window")
        assertFalse(surfaces.hasStage(first))
        assertEquals(StageRemoval.IGNORE, surfaces.disposeStage(first, cinema))
        assertTrue(surfaces.hasStage(next))
        assertFalse(surfaces.stageLost)
    }

    @Test fun explicitReturnAndStopDoNotCauseAnotherExit() {
        surfaces.attach("stage", first)
        surfaces.attach("window")
        assertEquals(StageRemoval.IGNORE, surfaces.disposeStage(first, cinema.withCinemaMode(false)))
        assertTrue(surfaces.isNotEmpty())
        assertFalse(surfaces.hasStage())
        surfaces.attach("stage", next)
        surfaces.clear()
        assertEquals(StageRemoval.IGNORE, surfaces.disposeStage(next, cinema))
        assertFalse(surfaces.stageLost)
    }

    @Test fun externalCinemaRemovalRecoversTheWindowOnce() {
        for (phase in listOf(PlayerPhase.PLAYING, PlayerPhase.PAUSED, PlayerPhase.ENDED)) {
            val state = cinema.copy(phase = phase, playing = phase == PlayerPhase.PLAYING)
            surfaces.attach("stage", first)
            assertEquals(StageRemoval.RETURN_TO_WINDOW, surfaces.disposeStage(first, state))
            assertFalse(surfaces.hasStage())
            assertTrue(surfaces.stageLost)
            assertEquals(StageRemoval.IGNORE, surfaces.disposeStage(first, state))
            assertFalse(state.withCinemaMode(false).shouldUseStage)
        }
    }

    @Test fun lostDomeStopsAndDoesNotRequestAnActivityLaunch() {
        for (format in listOf(VideoFormat.VR180_3D, VideoFormat.VR360_2D)) {
            val dome = cinema.copy(cinemaMode = false, formatSelection = format)
            surfaces.attach("stage", first)
            assertEquals(StageRemoval.STOP, surfaces.disposeStage(first, dome))
            surfaces.clear()
            assertTrue(surfaces.stageLost)
            surfaces.attach("stage", next)
            assertFalse(surfaces.stageLost)
        }
    }

    @Test fun removalDuringAnEpisodeChangeCancelsThePendingOpen() {
        val loading = cinema.copy(plan = null, phase = PlayerPhase.LOADING, playing = false)
        surfaces.attach("stage", first)
        assertEquals(StageRemoval.STOP, surfaces.disposeStage(first, loading))
        assertFalse(surfaces.isNotEmpty())
    }
}
