package com.yingqiao.bridge

import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Bundle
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
import com.yingqiao.bridge.ui.player.effectiveFormat
import com.yingqiao.bridge.ui.player.eyeAspect
import com.yingqiao.bridge.ui.player.isOrbit
import com.yingqiao.bridge.ui.player.stereo2d3d.SurroundPreview
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Muted local assets, an isolated preference namespace and a repository with no user session.
 *  No activity, login, real cache, system audio settings or display capture is involved.
 */
@RunWith(AndroidJUnit4::class)
class OrbitPlaybackTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext.applicationContext
    private val previous = SurroundPreview.presentation
    private lateinit var config: ConfigStore
    private val prefs = PlaybackTestPreferences(context)
    private val demo = LocalDemo(fromLibrary = AppGraph.currentAccount() != null)
    private val media = PlaybackTestMedia(context, demo)
    private val proxy = LocalPlaybackProxy(FntvHttp())
    private val drain = HandlerThread("playback-test-frames")
    private val outputs = mutableListOf<ImageReader>()
    private lateinit var controller: PlayerController
    private val state get() = controller.state.value
    private val position get() = controller.progress.value.positionMs

    private fun main(block: () -> Unit) {
        var error: Throwable? = null
        instrumentation.runOnMainSync { error = runCatching(block).exceptionOrNull() }
        error?.let { throw it }
    }

    @Before fun setUp() {
        drain.start()
        config = ConfigStore(prefs).apply {
            setPlayerVolume(0f)
            virtualSurroundAuto = true
            setCinemaSettings(getCinemaSettings().copy(room = CinemaRoom.DARK, light = CinemaLight.NORMAL))
        }
        main {
            controller = PlayerController(context, media, config, proxy,
                openDownload = { _, _, _, _ -> error("Unexpected download") },
                localSubtitle = { _, _ -> error("Unexpected cached subtitle") })
            check(state.volume == 0f)
        }
    }

    @After fun tearDown() {
        try {
            if (::controller.isInitialized) main { controller.stop() }
        } finally {
            outputs.forEach { it.setOnImageAvailableListener(null, null) }
            drain.quitSafely()
            drain.join(2_000)
            outputs.forEach { it.close() }
            proxy.stop()
            proxy.sharedRelayClient().connectionPool.evictAll()
            media.close()
            prefs.close()
            SurroundPreview.setPresentation(previous.cinema, previous.enabled, previous.layout)
        }
    }

    private fun await(label: String, ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 7_500
        while (SystemClock.elapsedRealtime() < deadline) {
            if (ready()) return
            if (state.phase == PlayerPhase.ERROR) break
            Thread.sleep(30)
        }
        fail("$label failed, phase=${state.phase}, decoder=${state.audioDecoderName}, audio=${state.playbackAudio.receivedCodec}, " +
            "position=$position, source=${state.plan?.sourceIndex}, reports=${media.reports}")
    }

    private fun bind() {
        val width = if (state.plan?.isOrbit == true) 1920 else 1280
        val height = if (width == 1920) 540 else 720
        val output = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        outputs.add(output)
        val frames = AtomicInteger()
        output.setOnImageAvailableListener({ reader ->
            reader.acquireLatestImage()?.use { frames.incrementAndGet() }
        }, Handler(drain.looper))
        main { checkNotNull(controller.stereoEngine).bindOutputSurface(output.surface, width, height) }
        await("frame on surface ${outputs.size}") { frames.get() > 0 }
    }

    // The formal Stage also grants the sampler ownership only while the light option is on.
    private fun updateLight() {
        val engine = checkNotNull(controller.stereoEngine)
        if (state.wantsCinemaLight) engine.showLight(this) else engine.hideLight(this)
    }

    private fun count(name: String) = SurroundPreview.diagnostics().split(' ')
        .single { it.startsWith("$name=") }.substringAfter('=').toLong()

    private fun metric(label: String) {
        val value = "Orbit45 $label pos=$position format=${state.effectiveFormat()} room=${state.cinema.room} " +
            "cinema=${state.cinemaMode} auto=${state.virtualSurroundAuto} muted=${state.volume == 0f} " +
            "codec=${state.playbackAudio.receivedCodec} in=${state.playbackAudio.receivedChannels} " +
            "out=${state.playbackAudio.outputChannels} decoder=${state.audioDecoderName} " +
            "${SurroundPreview.diagnostics()} light=${controller.stereoEngine?.ambientDiagnostics()}"
        instrumentation.sendStatus(2, Bundle().apply { putString("stream", "\n$value\n") })
    }

    private fun openOrbit(requestedSec: Int = 0) {
        main {
            controller.attachWindow()
            controller.play(LocalDemo.ORBIT_ID, startPositionSec = requestedSec, demo = demo)
        }
        await("orbit plan") { state.plan?.isOrbit == true && controller.stereoEngine != null }
        assertTrue(state.cinemaMode && state.cinema.room == CinemaRoom.PRIVATE)
        assertEquals(VideoFormat.SBS_3D, state.effectiveFormat())
        assertEquals(16f / 9f, state.eyeAspect(), 0.001f)
        assertEquals(0f, state.volume, 0f)
        assertTrue(state.subtitleTracks.isEmpty() && state.subtitleText.isEmpty())
        main {
            controller.attachStage()
            controller.detachWindow()
            updateLight()
        }
        bind()
        await("orbit output") { state.playing && position >= 400 }
        assertTrue(position < 5_000)
        await("orbit PCM") { state.audioDecoderName == "orbit-pcm16-guarded" &&
            state.playbackAudio.receivedChannels == 8 && state.playbackAudio.outputChannels == 2 &&
            SurroundPreview.diagnostics().contains("layout=1") }
        metric("opened")
    }

    private fun openHalo() {
        main {
            controller.attachWindow()
            controller.play(LocalDemo.ID, startPositionSec = demo.positionSec, demo = demo)
        }
        await("original movie") { state.playing && controller.stereoEngine != null }
        bind()
        assertEquals(VideoFormat.MONO_2D, state.effectiveFormat())
        assertFalse(state.cinemaMode)
        assertEquals(0f, state.volume, 0f)
        assertTrue(state.subtitleTracks.isNotEmpty())
    }

    @Test fun orbitRestoresOriginalMovieAndPreferences() {
        // Exercise an actual seek in the original player instead of seeding its bookmark.
        openHalo()
        main {
            controller.pause()
            controller.seekTo(61_000)
            controller.selectAudio(state.audioTracks.single { it.channels == 1 })
        }
        await("mono selected") { state.selectedAudioGuid == "halo-mono" && position in 61_000L..61_999L }
        main {
            controller.setSubtitlesEnabled(false)
            controller.stop()
        }
        assertEquals(61, demo.positionSec)
        val original = state
        openOrbit()
        await("orbit light") { controller.ambientLight.value.leftZones.size == 3 }
        metric("zones")
        main {
            controller.pause()
            controller.seekTo(12_000)
            controller.setVirtualSurroundAuto(false)
            controller.configureCinema(state.cinema.copy(room = CinemaRoom.DARK, light = CinemaLight.OFF))
            updateLight()
            controller.setBrightness(0.75f)
            controller.setSubtitleSettings(state.subtitleSettings.copy(delayMs = 100))
            controller.setSpeed(1.25f)
            controller.setAutoSkip(!state.autoSkip)
        }
        await("orbit parked") { !state.playing && position in 11_900L..12_100L }
        assertEquals(original.cinema, config.getCinemaSettings())
        assertEquals(original.subtitleSettings, config.getSubtitleSettings())
        assertTrue(config.virtualSurroundAuto)
        metric("bookmark")
        main { controller.stop() }
        assertEquals(original, state)
        assertEquals(61, demo.positionSec)
        openOrbit(requestedSec = 12)
        main { controller.stop() }
        assertEquals(61, demo.positionSec)
        openHalo()
        await("original resume") { position in 61_000L..65_999L && state.selectedAudioGuid == "halo-mono" }
        assertTrue(state.subtitlesDisabled && state.selectedSubtitleGuid == null)
        assertTrue(media.reports.isEmpty() && media.transcodeRetries.isEmpty())
        metric("halo-restored")
    }

    @Test fun orbitFullFilmAndReplay() {
        openOrbit()
        for (target in 3..27 step 3) {
            await("time $target") { position >= target * 1_000L }
            assertEquals("orbit-pcm16-guarded", state.audioDecoderName)
            assertTrue(count("full") > 0 && count("fallback") == 0L)
            metric("t$target")
        }
        val stats = SurroundPreview.diagnostics()
        if ("route=speaker" in stats || "route=headphones" in stats) {
            assertTrue(count("virtual") > 0)
        }
        assertTrue(controller.ambientLight.value.leftZones.size == 3)
        main {
            controller.configureCinema(state.cinema.copy(room = CinemaRoom.DARK))
            controller.setVirtualSurroundAuto(false)
        }
        await("end") { state.phase == PlayerPhase.ENDED }
        assertFalse(state.endedWithNext || state.virtualSurroundAuto)
        assertEquals(CinemaRoom.DARK, state.cinema.room)
        main { controller.togglePlay() }
        await("replay") { state.playing && position in 100L..4_500L }
        assertFalse(state.virtualSurroundAuto)
        assertEquals(CinemaRoom.DARK, state.cinema.room)
        metric("replay")
        assertTrue(media.reports.isEmpty() && media.transcodeRetries.isEmpty())
        assertEquals(0, demo.positionSec)
    }

    @Test fun orbitRespectsDisabledEffectsAndWindowHandoff() {
        // Only this test's disposable preference store is changed.
        config.virtualSurroundAuto = false
        val personal = config.getCinemaSettings().copy(light = CinemaLight.OFF, widthPercent = 110)
        config.setCinemaSettings(personal)
        openOrbit()
        assertFalse(state.virtualSurroundAuto || state.wantsCinemaLight)
        assertEquals(110, state.cinema.widthPercent)
        assertEquals(0L, count("virtual"))
        val engine = checkNotNull(controller.stereoEngine)
        assertFalse("active=true" in engine.ambientDiagnostics())
        metric("effects-off")
        main {
            controller.configureCinema(state.cinema.copy(room = CinemaRoom.DARK, light = CinemaLight.NORMAL))
            controller.setVirtualSurroundAuto(true)
            updateLight()
        }
        await("dark hall") { controller.ambientLight.value.leftZones.size == 3 && state.playing }
        assertTrue(SurroundPreview.presentation.cinema && SurroundPreview.presentation.enabled)
        metric("dark")
        main {
            controller.setCinemaMode(false)
            controller.attachWindow()
            controller.detachStage()
            updateLight()
        }
        val at = position
        await("window handoff") { position > at + 500 && "active=false" in engine.ambientDiagnostics() }
        assertFalse(SurroundPreview.presentation.cinema || state.wantsCinemaLight)
        assertTrue(state.virtualSurroundAuto && state.cinema.light == CinemaLight.NORMAL)
        assertSame(engine, controller.stereoEngine)
        metric("window")
        main {
            controller.setCinemaMode(true)
            controller.attachStage()
            controller.detachWindow()
            updateLight()
        }
        await("return to cinema") { state.wantsCinemaLight && "active=true" in engine.ambientDiagnostics() }
        assertTrue(SurroundPreview.presentation.cinema && SurroundPreview.presentation.enabled)
        assertEquals(CinemaRoom.DARK, state.cinema.room)
        metric("reentered")
        main { controller.stop() }
        assertFalse(state.virtualSurroundAuto || config.virtualSurroundAuto)
        assertEquals(personal, state.cinema)
        assertEquals(personal, config.getCinemaSettings())
    }

    @Test fun orbitRequiresAnActiveDemoVisitAndNeverRetriesOnline() {
        demo.rememberPosition(61)
        // A reserved title without a demo session must fail before touching the library or cache.
        main {
            controller.attachWindow()
            controller.play(LocalDemo.ORBIT_ID)
            controller.setBrightness(0.75f)
        }
        await("unowned demo") { state.phase == PlayerPhase.ERROR }
        assertFalse(state.canRetryOnline || state.canRetryAudio)
        assertNull(state.plan)
        assertNull(controller.resumePrompt.value)
        assertTrue(media.reports.isEmpty() && media.transcodeRetries.isEmpty())
        main { controller.stop() }
        assertEquals(1f, state.brightness, 0f)
        assertEquals(61, demo.positionSec)
        openHalo()
        await("still usable") { position >= 61_000L }
        assertNotNull(state.selectedSubtitleGuid)
        assertTrue(media.reports.isEmpty())
    }
}
