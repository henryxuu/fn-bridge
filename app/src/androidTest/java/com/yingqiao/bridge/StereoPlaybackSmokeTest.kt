package com.yingqiao.bridge

import android.graphics.PixelFormat
import android.media.Image
import android.media.ImageReader
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.AssetDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.FileDataSource
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yingqiao.bridge.data.repository.LocalDemo
import com.yingqiao.bridge.domain.model.StereoMode
import com.yingqiao.bridge.ui.player.stereo2d3d.AmbientLightSample
import com.yingqiao.bridge.ui.player.stereo2d3d.Stereo2D3DPlaybackEngine
import com.yingqiao.bridge.ui.player.stereo2d3d.Stereo2D3DPlaybackListener
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The built-in movie needs no setup. For the optional playLocalClip benchmark,
 * stage the 24 s AVC clip in the target app's external cache.
 * Default input: ffmpeg -f lavfi -i testsrc2=size=1920x1080:rate=24:duration=24
 * -c:v libx264 -preset veryfast -crf 18 -pix_fmt yuv420p -an v14-edge24.mp4
 * For native half-SBS use -e stereoLayout sbs and v14-sbs24.mp4, replacing the source by
 * "color=red:s=960x1080:r=24:d=24[l];color=blue:s=960x1080:r=24:d=24[r];[l][r]hstack".
 * For -e stereoLayout tb use 1920x540, vstack and v14-tb24.mp4.
 * For a different frame rate, change the input rate, filename and -e stereoFps together.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class StereoPlaybackSmokeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun bundledMovieReportsAudioAndVideoDecoders() {
        val plan = LocalDemo().plan(null, null, true)
        val track = plan.videoTracks.single()
        // Seek near the end to check both decoder callbacks and presentation without
        // waiting for the entire demo. This test deliberately has no frame-rate target.
        play(
            url = plan.target.url, source = DataSource.Factory { AssetDataSource(context) },
            width = track.width, height = track.height, layout = StereoMode.MONO,
            startMs = (plan.durationSec - 3) * 1000L, expectAudio = true,
        )
    }

    @Test
    fun offlineFilePlaysWithLocalAudioAndVideoDecoders() {
        // Exercise the file: data source used by downloads without touching the user's library.
        val clip = File.createTempFile("offline-playback-", ".mp4", context.cacheDir)
        try {
            context.assets.open(LocalDemo.VIDEO).use { input ->
                clip.outputStream().use { output -> input.copyTo(output) }
            }
            val plan = LocalDemo().plan(null, null, true)
            val track = plan.videoTracks.single()
            play(
                url = Uri.fromFile(clip).toString(), source = FileDataSource.Factory(),
                width = track.width, height = track.height, layout = StereoMode.MONO,
                startMs = (plan.durationSec - 3) * 1000L, expectAudio = true,
            )
        } finally {
            clip.delete()
        }
    }

    @Test
    fun playLocalClip() {
        val arguments = InstrumentationRegistry.getArguments()
        val fps = arguments.getString("stereoFps", "24").toInt()
        val (layout, name) = when (arguments.getString("stereoLayout", "mono")) {
            "mono" -> StereoMode.MONO to "edge"
            "sbs" -> StereoMode.SIDE_BY_SIDE to "sbs"
            "tb" -> StereoMode.TOP_AND_DOWN to "tb"
            else -> error("Expected stereoLayout=mono, sbs or tb")
        }
        require(fps in listOf(24, 25, 30, 60))
        val clip = File(context.externalCacheDir, "v14-$name$fps.mp4")
        if (arguments.containsKey("stereoLayout") || arguments.containsKey("stereoFps")) {
            assertTrue("Missing requested test video $clip", clip.isFile)
        } else {
            assumeTrue("Missing optional test video $clip", clip.isFile)
        }
        play(
            url = Uri.fromFile(clip).toString(), source = FileDataSource.Factory(),
            width = 1920, height = 1080, layout = layout, fps = fps,
        )
    }

    private fun play(
        url: String, source: DataSource.Factory, width: Int, height: Int, layout: StereoMode,
        startMs: Long = 0L, expectAudio: Boolean = false, fps: Int? = null,
    ) {
        val expected = if (fps == null) 1 else 24 * fps
        val complete = CountDownLatch(1)
        val drained = CountDownLatch(expected)
        val failure = AtomicReference<String>()
        val videoDecoder = AtomicReference("")
        val audioDecoder = AtomicReference("")
        val frames = AtomicInteger()
        val arrivalsNs = LongArray(expected)
        val player = Stereo2D3DPlaybackEngine(context, object : Stereo2D3DPlaybackListener {
            override fun onPrepared(durationMs: Long, videoWidth: Int, videoHeight: Int) = Unit
            override fun onStarted() = Unit
            override fun onPaused() = Unit
            override fun onCompleted() = complete.countDown()
            override fun onSeekCompleted(request: Long, actualMs: Long) = Unit
            override fun onVideoSizeChanged(width: Int, height: Int) = Unit
            override fun onError(message: String) {
                failure.set(message)
                complete.countDown()
            }
            override fun onVideoDecoderChanged(name: String) {
                if (name.isNotBlank()) videoDecoder.set(name)
            }
            override fun onAudioDecoderChanged(name: String) {
                if (name.isNotBlank()) audioDecoder.set(name)
            }
            override fun onColorPipelineChanged(description: String) = Unit
            override fun onEmbeddedSubtitle(text: String) = Unit
            override fun onAmbientLight(sample: AmbientLightSample) = Unit
        })
        val drain = HandlerThread("stereo-test-output").apply { start() }
        val output = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 4)
        try {
            output.setOnImageAvailableListener({ reader ->
                reader.acquireNextImage()?.use { image ->
                    val index = frames.get()
                    if (index < expected) arrivalsNs[index] = System.nanoTime()
                    // Check the native pair once, well after startup. A doubled mono frame
                    // or swapped eyes can produce the right buffer count but wrong content.
                    if (index == fps && layout != StereoMode.MONO && !hasNativePair(image, layout)) {
                        failure.compareAndSet(null, "Expected red then blue in the native $layout frame")
                    }
                    frames.incrementAndGet()
                    drained.countDown()
                }
            }, Handler(drain.looper))
            player.start(
                mediaUrl = url, isHls = false, startPositionMs = startMs,
                volume = 0f, speed = 1f,
                nativeStereoContent = layout != StereoMode.MONO, nativeStereoLayout = layout,
                directDataSourceFactory = source,
            )
            player.bindOutputSurface(output.surface, output.width, output.height)
            assertTrue("Playback did not finish", complete.await(45, TimeUnit.SECONDS))
            // ExoPlayer EOS precedes the last scheduled presentation.
            drained.await(500, TimeUnit.MILLISECONDS)
            assertNull(failure.get())
            assertTrue("Missing video decoder name", videoDecoder.get().isNotBlank())
            if (expectAudio) assertTrue("Missing audio decoder name", audioDecoder.get().isNotBlank())
            val count = frames.get()
            assertTrue("No frames rendered", count > 0)
            if (fps == null) return
            // Interval between ImageReader callbacks, excluding the first second.
            // This includes scheduling jitter and is independent of headset refresh.
            val gaps = (fps until minOf(count, expected)).map {
                (arrivalsNs[it] - arrivalsNs[it - 1]) / 1_000_000f
            }.sorted()
            val p95 = gaps.getOrNull(gaps.size * 95 / 100)
            Log.i("StereoPlayback", "Presented $count/$expected buffers @ ${fps}fps, " +
                "p95 interval=${p95}ms, max=${gaps.lastOrNull()}ms, layout=$layout")
            // Permit pending presentation slots at EOS, but catch a stalled renderer.
            assertTrue("Only $count/$expected output buffers", count >= expected - 6)
        } finally {
            player.release()
            output.setOnImageAvailableListener(null, null)
            drain.quitSafely()
            drain.join(2000)
            output.close()
        }
    }

    private fun hasNativePair(image: Image, layout: StereoMode): Boolean {
        val plane = image.planes.first()
        val pixels = plane.buffer
        fun redMinusBlue(x: Int, y: Int): Int {
            val offset = y * plane.rowStride + x * plane.pixelStride
            return (pixels[offset].toInt() and 255) - (pixels[offset + 2].toInt() and 255)
        }
        val x = if (layout == StereoMode.SIDE_BY_SIDE) image.width / 4 else image.width / 2
        val y = if (layout == StereoMode.TOP_AND_DOWN) image.height / 4 else image.height / 2
        return redMinusBlue(x, y) >= 100 && redMinusBlue(image.width - x, image.height - y) <= -100
    }
}
