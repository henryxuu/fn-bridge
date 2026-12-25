package com.yingqiao.bridge

import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yingqiao.bridge.data.local.ConfigStore
import com.yingqiao.bridge.data.remote.FntvHttp
import com.yingqiao.bridge.data.remote.LocalPlaybackProxy
import com.yingqiao.bridge.data.repository.LocalDemo
import com.yingqiao.bridge.domain.model.CinemaLight
import com.yingqiao.bridge.domain.model.CinemaRoom
import com.yingqiao.bridge.domain.model.VideoFormat
import com.yingqiao.bridge.platform.AppGraph
import com.yingqiao.bridge.ui.player.PlayerController
import com.yingqiao.bridge.ui.player.PlayerPhase
import com.yingqiao.bridge.ui.player.PlayerStageEvent
import com.yingqiao.bridge.ui.player.PlayerStageViewModel
import com.yingqiao.bridge.ui.player.StageMount
import com.yingqiao.bridge.ui.player.effectiveFormat
import com.yingqiao.bridge.ui.player.hasCustomColors
import com.yingqiao.bridge.ui.player.selectedSourceAudioLabel
import com.yingqiao.bridge.ui.player.stereo2d3d.PlaybackAudioInfo
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import okhttp3.Request
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlayerPlaybackRegressionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext.applicationContext
    @get:Rule val files = TemporaryFolder(context.cacheDir)
    private var cached: CachedPlaybackFixture? = null
    private val prefs = PlaybackTestPreferences(context)
    private val demo = LocalDemo(fromLibrary = AppGraph.currentAccount() != null)
    private val media = PlaybackTestMedia(context, demo)
    private val proxy = LocalPlaybackProxy(FntvHttp())
    private val drain = HandlerThread("playback-test-frames")
    private val outputs = mutableListOf<ImageReader>()
    private lateinit var controller: PlayerController
    private lateinit var stage: PlayerStageViewModel
    private val state get() = controller.state.value
    private val position get() = controller.progress.value.positionMs

    private fun main(block: () -> Unit) {
        var error: Throwable? = null
        instrumentation.runOnMainSync { error = runCatching(block).exceptionOrNull() }
        error?.let { throw it }
    }

    @Before fun setUp() {
        drain.start()
        val config = ConfigStore(prefs).apply { setPlayerVolume(0f) }
        main {
            controller = PlayerController(context, media, config, proxy)
            stage = PlayerStageViewModel(controller)
        }
    }

    @After fun tearDown() {
        try {
            cached?.connected = false
            if (::controller.isInitialized) main { controller.stop() }
            cached?.saved()
        } finally {
            outputs.forEach { it.setOnImageAvailableListener(null, null) }
            drain.quitSafely()
            drain.join(2_000)
            outputs.forEach { it.close() }
            proxy.stop()
            proxy.sharedRelayClient().connectionPool.evictAll()
            media.close()
            prefs.close()
        }
    }

    private fun await(label: String, ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 7_500
        while (SystemClock.elapsedRealtime() < deadline && state.phase != PlayerPhase.ERROR) {
            if (ready()) return
            Thread.sleep(30)
        }
        fail("$label failed, phase=${state.phase}, error=${state.error}, item=${state.plan?.itemGuid}, " +
            "position=$position, source=${state.plan?.sourceIndex}, reports=${media.reports}")
    }

    private fun bind(): ImageReader {
        val output = ImageReader.newInstance(640, 360, PixelFormat.RGBA_8888, 4)
        outputs.add(output)
        val frames = AtomicInteger()
        output.setOnImageAvailableListener({ reader ->
            reader.acquireLatestImage()?.use { frames.incrementAndGet() }
        }, Handler(drain.looper))
        main { checkNotNull(controller.stereoEngine).bindOutputSurface(output.surface, 640, 360) }
        await("frame on surface ${outputs.size}") { frames.get() > 0 }
        return output
    }

    private fun startDemo(): ImageReader {
        main {
            controller.attachWindow()
            controller.play(LocalDemo.ID, startPositionSec = 53, demo = demo)
        }
        await("local sample") { state.playing && position >= 53_000 }
        return bind()
    }

    private fun enterCinema(): StageMount = StageMount().also { mount ->
        main {
            controller.setCinemaMode(true)
            stage.onEvent(PlayerStageEvent.Attached, mount)
            controller.detachWindow()
        }
        assertTrue(controller.hasStageSurface(mount))
    }

    private fun assertStaysPaused() {
        val before = position
        Thread.sleep(700) // Span multiple 200 ms progress polls.
        assertEquals(PlayerPhase.PAUSED, state.phase)
        assertEquals(before, position)
    }

    private fun openCachedMovie(staleCard: Boolean = false): CachedPlaybackFixture {
        val local = CachedPlaybackFixture(context, files.root) { state.plan?.itemGuid }
        cached = local
        val config = ConfigStore(prefs).apply { setPlayerVolume(0f) }
        main {
            controller = PlayerController(context, media, config, proxy, local.progress, local::plan, local::subtitle)
            controller.attachWindow()
            if (staleCard) {
                controller.play("film", sourceMediaGuid = "removed", fromHistoryCard = true)
            } else {
                // A stale detail-page position must not override the matching remote mark.
                controller.play("film", sourceMediaGuid = "cut", startPositionSec = 20)
            }
        }
        await("cached playback from the remote position") {
            state.plan?.itemGuid == local.offlineId && state.playing && position in 60_000L..66_000L &&
                state.subtitleText == "本地字幕" && state.playbackAudio.receivedChannels == 2
        }
        bind()
        local.connected = false
        main { controller.pause(report = true) }
        main { controller.seekTo(91_000) }
        val mark = checkNotNull(local.saved())
        assertTrue(mark.pending)
        assertEquals(91, mark.local)
        assertEquals(60, mark.base)
        return local
    }

    @Test fun repairedHistoryCardRechecksTheMatchingCacheBeforeOpeningAStream() {
        val local = openCachedMovie(staleCard = true)
        assertEquals(local.offlineId, state.plan?.itemGuid)
        assertEquals("cut", checkNotNull(local.saved()).key.file)
        assertTrue(media.reports.isEmpty())
    }

    @Test fun reconnectAfterPausedSeekKeepsLocalPictureTrackAndSubtitle() {
        val local = openCachedMovie()
        val engine = checkNotNull(controller.stereoEngine)
        val mono = state.audioTracks.single { it.channels == 1 }
        main { controller.selectAudio(mono) }
        await("local audio changed") { state.selectedAudioGuid == mono.guid && state.playbackAudio.receivedChannels == 1 }
        local.reconnect()
        local.reconnect()
        assertStaysPaused()
        assertEquals(91_000L, position)
        assertSame(engine, controller.stereoEngine)
        assertEquals(mono.guid, state.selectedAudioGuid)
        assertEquals("本地字幕", state.subtitleText)
        assertNull(controller.resumePrompt.value)
        assertEquals(listOf(91), local.writes.toList())
        assertFalse(checkNotNull(local.saved()).pending)
        assertTrue(media.reports.isEmpty())
    }

    @Test fun conflictWaitsUntilNextOpenAndSurvivesCancelBeforeChoosingEarlierPosition() {
        val local = openCachedMovie()
        local.phone = 75
        local.reconnect()
        assertStaysPaused()
        assertNull(controller.resumePrompt.value)
        main { controller.stop() }
        fun reopen(item: String) {
            main {
                controller.attachWindow()
                controller.play(item, sourceMediaGuid = "cut")
            }
            await("choice before decoding") { controller.resumePrompt.value != null }
            val pair = checkNotNull(controller.resumePrompt.value)
            assertEquals(91, pair.mark.local)
            assertEquals(75, pair.remote)
            assertNull(state.plan)
            assertNull(controller.stereoEngine)
        }
        reopen(local.offlineId)
        main { controller.stop() }
        await("choice dismissed") { controller.resumePrompt.value == null }
        assertTrue(checkNotNull(local.saved()).pending)
        reopen("film")
        main { controller.chooseResume(checkNotNull(controller.resumePrompt.value), useLocal = false) }
        await("earlier position") { state.playing && position in 75_000L..79_000L }
        assertEquals(75, local.saved()?.base)
        assertFalse(checkNotNull(local.saved()).pending)
        assertTrue(local.writes.isEmpty())
        assertTrue(media.reports.isEmpty())
    }

    @Test fun audioDetailsFollowLiveSelectionAndClearWhenStopped() {
        startDemo()
        val engine = checkNotNull(controller.stereoEngine)
        for (channels in listOf(2, 1, 2)) {
            val track = state.audioTracks.single { it.channels == channels }
            main { controller.selectAudio(track) }
            await("audio input and PCM output for ${track.guid}") {
                val current = state
                current.selectedAudioGuid == track.guid &&
                    current.playbackAudio.receivedCodec == "AAC" &&
                    current.playbackAudio.receivedChannels == channels &&
                    current.playbackAudio.outputChannels > 0
            }
            assertEquals(if (channels == 2) "AAC · 双声道" else "AAC · 单声道", state.selectedSourceAudioLabel())
            assertSame(engine, controller.stereoEngine)
        }
        main { controller.stop() }
        assertEquals(PlaybackAudioInfo(), state.playbackAudio)
    }

    @Test fun surroundChoicePersistsAcrossHallsWhileDemoChangesStayTemporary() {
        startStream()
        val engine = checkNotNull(controller.stereoEngine)
        assertTrue(state.virtualSurroundAuto)
        main {
            controller.pause(report = false)
            controller.setCinemaMode(true)
            controller.setVirtualSurroundAuto(false)
            controller.configureCinema(state.cinema.copy(room = CinemaRoom.PRIVATE))
            controller.setCinemaMode(false)
            controller.setCinemaMode(true)
        }
        assertFalse(state.virtualSurroundAuto)
        assertSame(engine, controller.stereoEngine)
        assertStaysPaused()
        main { controller.stop() }
        assertFalse(ConfigStore(prefs).virtualSurroundAuto)
        startDemo()
        assertFalse(state.virtualSurroundAuto)
        main {
            controller.setCinemaMode(true)
            controller.setVirtualSurroundAuto(true)
        }
        assertTrue(state.virtualSurroundAuto)
        assertFalse(ConfigStore(prefs).virtualSurroundAuto)
        main { controller.stop() }
        assertFalse(state.virtualSurroundAuto)
    }

    @Test fun pausedFramesSurviveSixHostChangesAndCloseSavesPosition() {
        var window = startDemo()
        seekAndWait()
        main {
            controller.pause(report = true)
            controller.setSubtitlesEnabled(false)
            controller.setSpeed(1.25f)
        }
        val paused = position
        assertTrue(paused in 91_000L..93_000L)
        val audio = checkNotNull(state.selectedAudioGuid)
        val engine = checkNotNull(controller.stereoEngine)
        repeat(3) {
            val mount = enterCinema()
            val cinema = bind()
            assertTrue(state.subtitlesDisabled)
            assertEquals(1.25f, state.speed)
            assertEquals(audio, state.selectedAudioGuid)
            main {
                engine.unbindOutputSurface(window.surface)
                stage.onEvent(PlayerStageEvent.Paused, mount)
                controller.onForeground()
                controller.setCinemaMode(false)
                controller.detachStage()
                controller.attachWindow()
                stage.onEvent(PlayerStageEvent.Detached, mount)
                engine.unbindOutputSurface(cinema.surface)
            }
            window = bind()
            assertSame(engine, controller.stereoEngine)
            assertEquals(PlayerPhase.PAUSED, state.phase)
            assertEquals(paused, position)
            assertTrue(state.subtitlesDisabled)
            assertEquals(1.25f, state.speed)
            assertEquals(audio, state.selectedAudioGuid)
        }
        val mount = enterCinema()
        main {
            stage.onEvent(PlayerStageEvent.Close, mount)
            stage.onEvent(PlayerStageEvent.Detached, mount)
        }
        assertNull(controller.stereoEngine)
        assertEquals(PlayerPhase.IDLE, state.phase)
        assertEquals((paused / 1_000).toInt(), demo.positionSec)
    }

    @Test fun playingRoundTripKeepsAdvancingAndEndingCinemaSavesProgress() {
        val window = startDemo()
        val engine = checkNotNull(controller.stereoEngine)
        val before = position
        val mount = enterCinema()
        val cinema = bind()
        main { engine.unbindOutputSurface(window.surface) }
        await("playing in cinema") { state.playing && position > before + 400 }
        val leaving = position
        main {
            controller.setCinemaMode(false)
            controller.detachStage()
            controller.attachWindow()
            stage.onEvent(PlayerStageEvent.Detached, mount)
            engine.unbindOutputSurface(cinema.surface)
        }
        bind()
        await("playing in window") { state.playing && position > leaving + 400 }
        assertSame(engine, controller.stereoEngine)
        val last = enterCinema()
        val end = position
        main {
            stage.onEvent(PlayerStageEvent.Close, mount) // a stale close cannot end this visit
            assertTrue(controller.hasStageSurface(last))
            stage.onEvent(PlayerStageEvent.Close, last)
        }
        assertEquals(PlayerPhase.IDLE, state.phase)
        assertTrue(demo.positionSec in (end / 1_000).toInt()..(end / 1_000).toInt() + 1)
    }

    @Test fun duplicateLifecycleEventsResumeOnceAndStopCancelsPendingStarts() {
        startDemo()
        main { repeat(2) { controller.onBackground() } }
        assertStaysPaused()
        val before = position
        main { repeat(2) { controller.onForeground() } }
        await("foreground playback") { state.playing && position > before + 400 }
        main {
            controller.stop()
            repeat(8) {
                controller.play(LocalDemo.ID, demo = demo)
                controller.stop()
            }
        }
        Thread.sleep(800) // Give cancelled prepares a chance to deliver stale callbacks.
        assertEquals(PlayerPhase.IDLE, state.phase)
        assertNull(controller.stereoEngine)
    }

    @Test fun activeStagePausesUntilResumed() {
        startDemo()
        val mount = enterCinema()
        main { stage.onEvent(PlayerStageEvent.Paused, mount) }
        assertStaysPaused()
        val before = position
        main { stage.onEvent(PlayerStageEvent.Resumed, mount) }
        await("stage playback") { state.playing && position > before + 400 }
    }

    @Test fun lateDetachCannotDisableNewStagePause() {
        startDemo()
        val old = enterCinema()
        main {
            controller.setCinemaMode(false)
            controller.detachStage()
            controller.attachWindow()
        }
        val current = enterCinema()
        main {
            stage.onEvent(PlayerStageEvent.Detached, old)
            stage.onEvent(PlayerStageEvent.Paused, current)
        }
        assertTrue(controller.hasStageSurface(current))
        assertStaysPaused()
    }

    @Test fun systemRemovalOfCinemaReturnsPausedMovieToWindow() {
        startDemo()
        val mount = enterCinema()
        main {
            stage.onEvent(PlayerStageEvent.Paused, mount)
            stage.onEvent(PlayerStageEvent.Detached, mount)
        }
        assertStaysPaused()
        assertFalse(controller.hasStageSurface())
        assertFalse(state.shouldUseStage)
        assertEquals(LocalDemo.ID, state.plan?.itemGuid)
        val before = position
        main { controller.attachWindow(); controller.onForeground() }
        bind()
        await("window foreground resumes interrupted playback") { state.playing && position > before + 400 }
    }

    @Test fun manualPauseSurvivesUnexpectedCinemaRemoval() {
        startDemo()
        main { controller.pause() }
        val mount = enterCinema()
        main {
            stage.onEvent(PlayerStageEvent.Paused, mount)
            stage.onEvent(PlayerStageEvent.Detached, mount)
            controller.attachWindow()
            controller.onForeground()
        }
        bind()
        assertFalse(state.shouldUseStage)
        assertStaysPaused()
    }

    @Test fun expiredManifestPreservesHttp410EvenWithOriginalFileFallback() {
        val manifest = media.target("expired.m3u8").copy(isHls = true)
        for (fallback in listOf(null, media.target("sample.mp4"))) {
            val url = proxy.register(manifest, fallback)
            try {
                proxy.sharedRelayClient().newCall(Request.Builder().url(url).build()).execute().use {
                    assertEquals("fallback=${fallback?.fileName}", 410, it.code)
                }
            } finally {
                proxy.unregister(url)
            }
        }
    }

    @Test fun expiredManifestReopensAtTheRequestedPosition() {
        // Media3 reads a real 410 through the proxy. The test repository returns
        // the playable sample only when the controller resolves the source again.
        media.expireFirstManifest = true
        main {
            controller.attachWindow()
            controller.play("ep1", startPositionSec = 91)
        }
        await("playback after expired manifest") { state.playing && position in 91_000L..93_000L }
        assertEquals(listOf(91), media.transcodeRetries.toList())
        bind()
    }

    private fun startStream() {
        main {
            controller.attachWindow()
            controller.play("ep1", startPositionSec = 12)
        }
        await("episode one") { state.playing && position >= 12_000 && state.plan?.canStep(1) == true }
        bind()
        await("first progress report") { media.reports.any { it.first == "ep1" && it.second >= 12 } }
    }

    private fun seekAndWait() {
        main { controller.seekTo(91_000) }
        await("playback advancing after seek") { position > 91_200 }
    }

    private fun awaitSavedPosition() {
        await("episode one saved at seek position") { media.reports.any { it.first == "ep1" && it.second >= 91 } }
    }

    private fun awaitSecondEpisode() {
        await("episode two") {
            state.playing && state.plan?.itemGuid == "ep2" && state.plan?.canStep(-1) == true
        }
    }

    @Test fun stoppingAfterSeekSavesProgress() {
        startStream()
        seekAndWait()
        main { controller.stop() }
        awaitSavedPosition()
    }

    @Test fun switchingEpisodeAfterSeekSavesPreviousProgress() {
        startStream()
        seekAndWait()
        main { controller.nextEpisode() }
        awaitSecondEpisode()
        awaitSavedPosition()
    }

    @Test fun cinemaRecenterSurvivesNextEpisodeAndSourceRebuildUntilWindowReturn() {
        startStream()
        val mount = enterCinema()
        val firstGeneration = state.backendGeneration
        val expectedRequest = state.recenterRequest + 1
        main {
            controller.configureCinema(state.cinema.copy(elevation = 3))
            controller.recenterCinema()
        }
        // Exercise the Stage owner's state, including the gap without a plan.
        // Head tracking and the resulting spatial transforms require a real Stage.
        fun assertSameVisit() {
            assertTrue(controller.hasStageSurface(mount))
            assertTrue(state.cinemaMode)
            assertEquals(expectedRequest, state.recenterRequest)
            assertEquals(3, state.cinema.elevation)
        }
        assertSameVisit()
        assertEquals(firstGeneration, state.backendGeneration)
        seekAndWait()
        main {
            controller.nextEpisode()
            assertSameVisit()
        }
        awaitSecondEpisode()
        assertTrue("new episode starts independently", position in 0L..2_000L)
        awaitSavedPosition()
        bind()
        assertSameVisit()
        val secondGeneration = state.backendGeneration
        assertTrue(secondGeneration > firstGeneration)

        main { controller.seekTo(37_000) }
        await("second episode seek") { position in 37_200L..39_000L }
        main {
            controller.pause()
            controller.setSubtitlesEnabled(false)
            controller.selectSource(1)
            assertSameVisit()
        }
        await("second episode on alternate source") {
            state.plan?.itemGuid == "ep2" && state.plan?.sourceIndex == 1 && state.phase == PlayerPhase.PAUSED
        }
        val cinema = bind()
        assertSameVisit()
        assertTrue(state.backendGeneration > secondGeneration)
        assertEquals(VideoFormat.SBS_3D, state.effectiveFormat())
        assertTrue(state.subtitlesDisabled)
        val paused = position
        assertTrue(paused in 37_000L..39_000L)
        val engine = checkNotNull(controller.stereoEngine)
        main {
            controller.setCinemaMode(false)
            controller.detachStage()
            controller.attachWindow()
            stage.onEvent(PlayerStageEvent.Detached, mount)
            engine.unbindOutputSurface(cinema.surface)
        }
        bind()
        assertFalse(controller.hasStageSurface())
        assertFalse(state.shouldUseStage)
        assertEquals(0, state.cinema.elevation)
        assertSame(engine, controller.stereoEngine)
        assertEquals(paused, position)
        assertStaysPaused()
    }

    @Test fun selectingAnotherEpisodeWhilePausedStartsAtItsOwnPosition() {
        startStream()
        seekAndWait()
        main { controller.pause(report = false) }
        assertStaysPaused()
        main { controller.selectEpisode(1) }
        awaitSecondEpisode()
        assertTrue("unwatched episode should start at zero", position in 0L..2_000L)
        awaitSavedPosition()
        main { controller.seekTo(37_000) }
        await("episode two seek") { position in 37_200L..39_000L }
        main { controller.pause(report = false) }
        assertStaysPaused()
        main { controller.selectEpisode(0) }
        await("episode one auto-resumes its saved progress") {
            state.playing && state.plan?.itemGuid == "ep1" && position in 91_000L..93_000L &&
                state.plan?.canStep(1) == true
        }
        main {
            controller.pause(report = false)
            controller.selectEpisode(1)
        }
        awaitSecondEpisode()
        assertTrue("watched episode should resume its own position", position in 37_000L..39_000L)
    }

    @Test fun rapidReturnUsesSeekPositionWhileTheServerStillReportsOldProgress() {
        startStream()
        val gate = CompletableDeferred<Unit>()
        media.progressGate = gate
        try {
            main {
                controller.seekTo(91_000)
                controller.nextEpisode()
            }
            awaitSecondEpisode()
            main { controller.previousEpisode() }
            await("return to episode one at 91 seconds") {
                state.playing && state.plan?.itemGuid == "ep1" && position in 91_000L..93_000L
            }
            assertTrue("server should still be stale", checkNotNull(state.plan).playInfo.tsSec < 91)
            bind()
        } finally {
            gate.complete(Unit)
        }
        awaitSavedPosition()
    }

    @Test fun reselectingThePausedSourceOrEpisodeDoesNotRestartPlayback() {
        startStream()
        main { controller.pause(report = false) }
        val engine = checkNotNull(controller.stereoEngine)
        val generation = state.backendGeneration
        main {
            val plan = checkNotNull(state.plan)
            controller.selectSource(plan.sourceIndex)
            controller.selectSource(-1)
            controller.selectSource(plan.videoTracks.size)
            controller.selectEpisode(plan.currentIndex)
        }
        assertStaysPaused()
        assertSame(engine, controller.stereoEngine)
        assertEquals(generation, state.backendGeneration)
    }

    @Test fun switchingSourceKeepsPausePositionAndSubtitleOff() {
        startStream()
        seekAndWait()
        main {
            controller.pause(report = false)
            controller.setSubtitlesEnabled(false)
            controller.selectSource(1)
        }
        await("second source paused at the seek position") {
            state.plan?.sourceIndex == 1 && state.phase == PlayerPhase.PAUSED &&
                position in 91_000L..93_000L
        }
        bind()
        assertStaysPaused()
        assertTrue(state.subtitlesDisabled)
        assertEquals(VideoFormat.SBS_3D, state.effectiveFormat())
    }

    @Test fun resetColorsPreservesBrightnessAndCinemaGradeWithLegacyWindowLightEnabled() {
        val config = ConfigStore(prefs)
        config.setHdrBrightness(0.8f)
        config.setHighNitsClip(2)
        config.setVideoContrast(0.7f)
        config.setVideoSaturation(0.25f)
        // Seed a retired key only in this test's isolated ConfigStore.
        val legacy = ConfigStore::class.java.getDeclaredField("prefs").apply {
            isAccessible = true
        }.get(config) as android.content.SharedPreferences
        legacy.edit().putBoolean("player_ambient_light", true).apply()
        config.setPlayerBrightness(0.65f)
        config.setCinemaSettings(config.getCinemaSettings().copy(light = CinemaLight.NORMAL))
        main {
            controller.stop()
            controller = PlayerController(context, media, config, proxy)
            stage = PlayerStageViewModel(controller)
        }
        assertTrue(state.hasCustomColors())
        main { controller.resetColorAdjustments() }
        assertFalse(state.hasCustomColors())
        assertFalse(state.wantsCinemaLight)
        assertEquals(0.65f, state.brightness, 0f)
        assertEquals(CinemaLight.NORMAL, state.cinema.light)
        assertEquals(0f, state.volume)
        val saved = ConfigStore(prefs)
        assertEquals(0.5f, saved.getHdrBrightness())
        assertEquals(0.5f, saved.getVideoContrast())
        assertEquals(0.5f, saved.getVideoSaturation())
        assertEquals(0, saved.getHighNitsClip())
        assertEquals(0.65f, saved.getPlayerBrightness(), 0f)
        assertEquals(CinemaLight.NORMAL, saved.getCinemaSettings().light)
        assertTrue(legacy.getBoolean("player_ambient_light", false))
    }

    private fun switchToStereoSource() {
        main { controller.selectSource(1) }
        await("second source") { state.plan?.sourceIndex == 1 && state.playing }
        assertEquals(VideoFormat.SBS_3D, state.plan?.format)
    }

    @Test fun automaticFormatRedetectsStereoAfterSwitchingSource() {
        startStream()
        assertEquals(VideoFormat.MONO_2D, state.effectiveFormat())
        switchToStereoSource()
        assertEquals(VideoFormat.AUTO, state.formatSelection)
        assertEquals(VideoFormat.SBS_3D, state.effectiveFormat())
    }

    @Test fun manualChoiceCanReturnToAutoOnTheNewSource() {
        startStream()
        main { controller.setFormat(VideoFormat.MONO_2D) }
        switchToStereoSource()
        assertEquals(VideoFormat.MONO_2D, state.formatSelection)
        assertEquals(VideoFormat.MONO_2D, state.effectiveFormat())
        main { controller.setFormat(VideoFormat.AUTO) }
        assertEquals(VideoFormat.AUTO, state.formatSelection)
        assertEquals(VideoFormat.SBS_3D, state.effectiveFormat())
    }
}
