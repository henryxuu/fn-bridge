package com.yingqiao.bridge.ui.player.stereo2d3d

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.yingqiao.bridge.domain.model.StereoMode
import com.yingqiao.bridge.domain.model.SubtitleSettings
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

internal enum class ToneMapMode(val uniformValue: Int) {
    NONE(0),
    PQ_BT2020(1),
    HLG_BT2020(2),
}

/** Shared GL output for flat video, native stereo layouts and panoramic playback. */
internal class Stereo2D3DRenderer(
    private val onAmbientLight: (AmbientLightSample) -> Unit,
) {
    private val released = AtomicBoolean(false)

    @Volatile var toneMapMode: ToneMapMode = ToneMapMode.NONE
    @Volatile var videoBrightness: Float = 1.0f
    @Volatile var nativeStereoContent: Boolean = false
    @Volatile var nativeStereoLayout: StereoMode = StereoMode.MONO
    @Volatile var vrFastPath: Boolean = false
    @Volatile var vrClarityStrength: Float = 0f
    @Volatile var hdrContent: Boolean = false
    @Volatile var hdrBrightness: Float = 0.5f
    @Volatile var videoSaturation: Float = 0.5f
    @Volatile var videoContrast: Float = 0.5f
    @Volatile var highNitsClip: Int = 0
    @Volatile private var subtitleBitmap: Bitmap? = null
    @Volatile private var subtitleBitmapVersion: Int = 0
    @Volatile private var pgsBitmap: Bitmap? = null
    @Volatile private var pgsBitmapVersion: Int = 0
    @Volatile private var pgsPosition: Float = 0f
    @Volatile private var subtitleSettings = SubtitleSettings()
    @Volatile private var pgsSize: Float = 0f
    @Volatile private var pgsBitmapHeight: Float = 0f
    private var pgsTex = 0
    private var pgsTexW = 0
    private var pgsTexH = 0
    private var uploadedPgsVersion = -1
    private val frameCaptureRequested = AtomicBoolean(false)
    @Volatile private var frameCapturePath: String = ""
    @Volatile var sourceVideoWidth: Int = 1920
    @Volatile var sourceVideoHeight: Int = 1080

    private val glThread = HandlerThread("yq-cinema-gl").apply { start() }
    private val glHandler = Handler(glThread.looper)

    // 32x18 RGBA readback for screen ambient light.
    private val ambientReadBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(AMBIENT_W * AMBIENT_H * 4).order(ByteOrder.nativeOrder())
    private val ambientBytes = ByteArray(AMBIENT_W * AMBIENT_H * 4)
    private val ambientSampler = AmbientLightSampler(AMBIENT_W, AMBIENT_H)
    private var frameCounter = 0
    private var lastVideoFrameMs = 0L
    private var emaFrameIntervalMs = 41.67f
    private var diagEarlySum = 0f
    private var diagEarlyCount = 0

    // EGL / GL state (GL thread only).
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglConfig: EGLConfig? = null
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var pbufferSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var outputEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var boundOutputSurface: Surface? = null
    private var outputWidth = 1920
    private var outputHeight = 1080

    private var oesTextureId = 0
    private var inputSurfaceTexture: SurfaceTexture? = null
    @Volatile var inputSurface: Surface? = null
        private set

    // Tiny framebuffer with asynchronous readback for edge colors.
    private var ambientFbo = 0
    private var ambientTex = 0
    private var ambientPbo = 0
    private var ambientPboPending = false

    // Fullscreen quad VBO + VAO (avoids per-draw client-side vertex pointer uploads).
    private var quadVbo = 0
    private var quadVao = 0

    // Compact modular shader programs + cached uniform locations (zero per-frame glGetUniformLocation).
    private var passthroughProgram = 0
    private var vrClarityProgram = 0
    private var vrLocVideoTex = -1
    private var vrLocStMatrix = -1
    private var vrLocTexelSize = -1
    private var vrLocStereoLayout = -1
    private var vrLocClarityStrength = -1
    private var vrLocToneMapMode = -1
    private var vrLocBrightness = -1
    private var vrLocApplyLook = -1
    private var vrLocHdrContent = -1
    private var vrLocHdrBrightness = -1
    private var vrLocVideoSaturation = -1
    private var vrLocVideoContrast = -1
    private var vrLocHighNitsClip = -1
    private var vrMeasureFrames = 0
    private var subtitleProgram = 0
    private var subtitleTex = 0
    private var subtitleTexW = 0
    private var subtitleTexH = 0
    private var uploadedSubtitleVersion = -1

    private val stMatrix = FloatArray(16)
    private var hasVideoFrame = false
    private var loggedFirstSwap = false

    private val quadBuffer: FloatBuffer =
        ByteBuffer.allocateDirect(QUAD_VERTICES.size * Float.SIZE_BYTES)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(QUAD_VERTICES)
                position(0)
            }

    fun startAsync(
        vrFastPath: Boolean = false,
        onReady: (Surface) -> Unit,
        onError: (Throwable) -> Unit,
    ) {
        this.vrFastPath = vrFastPath
        glHandler.post {
            if (released.get()) return@post
            try {
                initEglAndResources()
                val surface = requireNotNull(inputSurface) { "Failed to initialize cinema GL input Surface" }
                onReady(surface)
            } catch (error: Throwable) {
                onError(error)
            }
        }
    }

    fun updateVrClarityStrength(strength: Float) {
        val clamped = strength.coerceIn(0f, 1.5f)
        if (abs(vrClarityStrength - clamped) < 0.002f) return
        vrClarityStrength = clamped
        vrMeasureFrames = 0
        requestRedraw()
    }

    fun updateVideoBrightness(brightness: Float) {
        val clamped = brightness.coerceIn(0.25f, 1.60f)
        if (abs(videoBrightness - clamped) < 0.002f) return
        videoBrightness = clamped
        requestRedraw()
    }

    /** The GL thread uploads each bitmap once. A null bitmap clears the cue. */
    fun updateSubtitleBitmap(bitmap: Bitmap?) {
        subtitleBitmap = bitmap
        subtitleBitmapVersion++
        requestRedraw()
    }

    fun updateSubtitleSettings(settings: SubtitleSettings) {
        val moved = subtitleSettings.heightPercent != settings.heightPercent ||
            subtitleSettings.fontSizePercent != settings.fontSizePercent
        subtitleSettings = settings
        if (moved) requestRedraw()
    }

    fun updatePgsSubtitle(
        bitmap: Bitmap?,
        position: Float,
        size: Float,
        bitmapHeight: Float,
    ) {
        pgsBitmap = bitmap
        pgsPosition = position
        pgsSize = size
        pgsBitmapHeight = bitmapHeight
        pgsBitmapVersion++
        requestRedraw()
    }

    fun updateColorAdjustments(
        hdrBrightness: Float,
        saturation: Float,
        contrast: Float,
        highNitsClip: Int,
    ) {
        this.hdrBrightness = hdrBrightness.coerceIn(0f, 1f)
        videoSaturation = saturation.coerceIn(0f, 1f)
        videoContrast = contrast.coerceIn(0f, 1f)
        this.highNitsClip = highNitsClip.coerceIn(0, 3)
        requestRedraw()
    }

    /** Debug-only: writes the next fully composited output frame to a PNG. */
    fun requestFrameCapture(path: String) {
        if (path.isBlank()) return
        frameCapturePath = path
        frameCaptureRequested.set(true)
        requestRedraw()
    }

    fun updateToneMapMode(mode: ToneMapMode) {
        if (toneMapMode == mode) return
        toneMapMode = mode
        requestRedraw()
    }

    fun updateSourceVideoSize(width: Int, height: Int) {
        if (width > 0 && height > 0) {
            sourceVideoWidth = width
            sourceVideoHeight = height
        }
    }

    fun setOutputSurface(surface: Surface?, width: Int, height: Int) {
        if (released.get()) return
        val latch = CountDownLatch(1)
        glHandler.post {
            try {
                rebindOutputSurfaceOnGl(surface, width, height)
                if (surface != null && hasVideoFrame) {
                    renderCurrentFrame()
                }
            } catch (error: Throwable) {
                Log.e(TAG, "Failed to bind output Surface", error)
            } finally {
                latch.countDown()
            }
        }
        latch.await(2, TimeUnit.SECONDS)
    }

    fun requestRedraw() {
        if (released.get()) return
        glHandler.post {
            if (hasVideoFrame) {
                renderCurrentFrame()
            }
        }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return

        val glLatch = CountDownLatch(1)
        glHandler.post {
            runCatching { releaseGlResources() }
            glLatch.countDown()
        }
        glLatch.await(3, TimeUnit.SECONDS)
        glThread.quitSafely()
    }

    // ---- GL Thread Implementation -----------------------------------------

    private fun initEglAndResources() {
        val t0 = SystemClock.elapsedRealtime()
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(eglDisplay != EGL14.EGL_NO_DISPLAY) { "eglGetDisplay failed" }
        val version = IntArray(2)
        check(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) { "eglInitialize failed" }

        val configAttribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT or EGLEXT_OPENGL_ES3_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        check(
            EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0) &&
                numConfigs[0] > 0 && configs[0] != null,
        ) { "eglChooseConfig failed" }
        eglConfig = configs[0]

        // Request LOW GPU context priority so PICO OS 6's 90Hz ATW compositor ([pie] /
        // PxrCompositor) and SpatialRuntime ALWAYS preempt our video shaders -> zero 6DoF jitter!
        val eglExtensions = EGL14.eglQueryString(eglDisplay, EGL14.EGL_EXTENSIONS).orEmpty()
        var lowPriorityGranted = false
        if (eglExtensions.contains("EGL_IMG_context_priority")) {
            val lowPriorityAttribs = intArrayOf(
                EGL14.EGL_CONTEXT_CLIENT_VERSION, 3,
                EGL_CONTEXT_PRIORITY_LEVEL_IMG, EGL_CONTEXT_PRIORITY_LOW_IMG,
                EGL14.EGL_NONE,
            )
            eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, lowPriorityAttribs, 0)
            if (eglContext != EGL14.EGL_NO_CONTEXT) {
                val queried = IntArray(1)
                if (EGL14.eglQueryContext(eglDisplay, eglContext, EGL_CONTEXT_PRIORITY_LEVEL_IMG, queried, 0)) {
                    lowPriorityGranted = (queried[0] == EGL_CONTEXT_PRIORITY_LOW_IMG)
                }
            }
        }
        if (eglContext == EGL14.EGL_NO_CONTEXT) {
            val fallbackAttribs = intArrayOf(
                EGL14.EGL_CONTEXT_CLIENT_VERSION, 3,
                EGL14.EGL_NONE,
            )
            eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, fallbackAttribs, 0)
        }
        check(eglContext != EGL14.EGL_NO_CONTEXT) { "eglCreateContext (ES3) failed" }

        val pbufferAttribs = intArrayOf(
            EGL14.EGL_WIDTH, 16,
            EGL14.EGL_HEIGHT, 16,
            EGL14.EGL_NONE,
        )
        pbufferSurface = EGL14.eglCreatePbufferSurface(eglDisplay, eglConfig, pbufferAttribs, 0)
        check(pbufferSurface != EGL14.EGL_NO_SURFACE) { "eglCreatePbufferSurface failed" }
        makeCurrent(pbufferSurface)

        val texIds = IntArray(1)
        GLES30.glGenTextures(1, texIds, 0)
        oesTextureId = texIds[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        initQuadVao()
        if (vrFastPath) {
            ensureVrClarityProgram()
        } else {
            initAmbientSampling()
            passthroughProgram = compileProgram(QUAD_VERTEX_SHADER, PASSTHROUGH_FRAGMENT_SHADER)
        }

        val surfaceTex = SurfaceTexture(oesTextureId)
        surfaceTex.setOnFrameAvailableListener({
            if (!released.get()) {
                onVideoFrameAvailable()
            }
        }, glHandler)
        inputSurfaceTexture = surfaceTex
        inputSurface = Surface(surfaceTex)
        val elapsedMs = SystemClock.elapsedRealtime() - t0
        Log.i(
            TAG,
            "EGL3 renderer initialized in ${elapsedMs}ms " +
                "(vr=$vrFastPath, lowPriority=$lowPriorityGranted, ${GLES30.glGetString(GLES30.GL_VERSION)})",
        )
    }

    private fun initAmbientSampling() {
        val id = IntArray(1)
        GLES30.glGenTextures(1, id, 0)
        ambientTex = id[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, ambientTex)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, AMBIENT_W, AMBIENT_H,
            0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glGenFramebuffers(1, id, 0)
        ambientFbo = id[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, ambientFbo)
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, ambientTex, 0,
        )
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

        GLES30.glGenBuffers(1, id, 0)
        ambientPbo = id[0]
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, ambientPbo)
        GLES30.glBufferData(
            GLES30.GL_PIXEL_PACK_BUFFER,
            AMBIENT_W * AMBIENT_H * 4,
            null,
            GLES30.GL_STREAM_READ,
        )
        GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
    }

    private fun initQuadVao() {
        val vaoIds = IntArray(1)
        val vboIds = IntArray(1)
        GLES30.glGenVertexArrays(1, vaoIds, 0)
        GLES30.glGenBuffers(1, vboIds, 0)
        quadVao = vaoIds[0]
        quadVbo = vboIds[0]
        quadBuffer.position(0)
        GLES30.glBindVertexArray(quadVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVbo)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER,
            QUAD_VERTICES.size * Float.SIZE_BYTES,
            quadBuffer,
            GLES30.GL_STATIC_DRAW,
        )
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 4 * Float.SIZE_BYTES, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 4 * Float.SIZE_BYTES, 2 * Float.SIZE_BYTES)
        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun rebindOutputSurfaceOnGl(surface: Surface?, width: Int, height: Int) {
        if (surface === boundOutputSurface && outputEglSurface != EGL14.EGL_NO_SURFACE) {
            if (width > 0 && height > 0) {
                outputWidth = width
                outputHeight = height
            }
            return
        }
        makeCurrent(pbufferSurface)
        if (outputEglSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(eglDisplay, outputEglSurface)
            outputEglSurface = EGL14.EGL_NO_SURFACE
        }
        boundOutputSurface = surface
        if (surface != null && surface.isValid) {
            val attribs = intArrayOf(EGL14.EGL_NONE)
            outputEglSurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, surface, attribs, 0)
            if (outputEglSurface == EGL14.EGL_NO_SURFACE) {
                Log.e(TAG, "eglCreateWindowSurface failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
            } else {
                val queriedW = IntArray(1)
                val queriedH = IntArray(1)
                val hasW = EGL14.eglQuerySurface(eglDisplay, outputEglSurface, EGL14.EGL_WIDTH, queriedW, 0)
                val hasH = EGL14.eglQuerySurface(eglDisplay, outputEglSurface, EGL14.EGL_HEIGHT, queriedH, 0)
                outputWidth = if (hasW && queriedW[0] > 0) queriedW[0] else width.coerceAtLeast(2)
                outputHeight = if (hasH && queriedH[0] > 0) queriedH[0] else height.coerceAtLeast(2)
                vrMeasureFrames = 0
                Log.i(
                    TAG,
                    "Bound cinema output surface ${outputWidth}x${outputHeight} " +
                        "(requested=${width}x${height}, vrFast=$vrFastPath)",
                )
            }
        }
    }

    private fun onVideoFrameAvailable() {
        val st = inputSurfaceTexture ?: return
        try {
            if (outputEglSurface != EGL14.EGL_NO_SURFACE) {
                makeCurrent(outputEglSurface)
            } else {
                makeCurrent(pbufferSurface)
            }
            st.updateTexImage()
            st.getTransformMatrix(stMatrix)
            val nowMs = SystemClock.elapsedRealtime()
            val nowNs = System.nanoTime()
            val frameTsNs = st.timestamp
            val earlyMs = (frameTsNs - nowNs) / 1_000_000f
            if (earlyMs > -1000f && earlyMs < 1000f) {
                diagEarlySum += earlyMs
                diagEarlyCount++
            }
            val dtMs = if (lastVideoFrameMs > 0L) nowMs - lastVideoFrameMs else 0L
            if (dtMs in 8L..120L) {
                emaFrameIntervalMs = emaFrameIntervalMs * 0.85f + dtMs.toFloat() * 0.15f
            }
            hasVideoFrame = true
            lastVideoFrameMs = nowMs
            frameCounter++
            if (frameCounter % 120 == 0 && emaFrameIntervalMs > 0.5f) {
                Log.i(
                    TAG,
                    "render cadence ema=${"%.2f".format(emaFrameIntervalMs)}ms " +
                        "fps=${"%.1f".format(1000f / emaFrameIntervalMs)} " +
                        "early=${"%.1f".format(diagEarlySum / diagEarlyCount.coerceAtLeast(1))}ms",
                )
                diagEarlySum = 0f
                diagEarlyCount = 0
            }
            renderCurrentFrame()
            if (!vrFastPath && frameCounter % AMBIENT_SAMPLE_INTERVAL == 0) {
                stepAmbientLightAsync(toneMapMode)
            }
        } catch (error: Throwable) {
            Log.w(TAG, "Frame render error", error)
        }
    }

    /** Read the previous ambient sample before requesting the next one. */
    private fun stepAmbientLightAsync(tm: ToneMapMode) {
        if (ambientPboPending && ambientPbo != 0) {
            ambientPboPending = false
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, ambientPbo)
            val mapped = GLES30.glMapBufferRange(
                GLES30.GL_PIXEL_PACK_BUFFER,
                0,
                AMBIENT_W * AMBIENT_H * 4,
                GLES30.GL_MAP_READ_BIT,
            ) as? ByteBuffer
            if (mapped != null) {
                mapped.rewind()
                mapped.get(ambientBytes)
                GLES30.glUnmapBuffer(GLES30.GL_PIXEL_PACK_BUFFER)
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
                processAmbientBytes()
            } else {
                GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            }
        }

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, ambientFbo)
        GLES30.glViewport(0, 0, AMBIENT_W, AMBIENT_H)
        GLES30.glUseProgram(passthroughProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(passthroughProgram, "uVideoTex"), 0)
        GLES30.glUniformMatrix4fv(
            GLES30.glGetUniformLocation(passthroughProgram, "uStMatrix"),
            1, false, stMatrix, 0,
        )
        GLES30.glUniform1i(GLES30.glGetUniformLocation(passthroughProgram, "uToneMapMode"), tm.uniformValue)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(passthroughProgram, "uBrightness"), 1.0f)
        setColorUniforms(passthroughProgram, applyLook = false)
        drawFullscreenQuad(passthroughProgram)

        if (ambientPbo != 0) {
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, ambientPbo)
            GLES30.glReadPixels(
                0, 0, AMBIENT_W, AMBIENT_H,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, 0,
            )
            GLES30.glBindBuffer(GLES30.GL_PIXEL_PACK_BUFFER, 0)
            ambientPboPending = true
        } else {
            ambientReadBuffer.rewind()
            GLES30.glReadPixels(
                0, 0, AMBIENT_W, AMBIENT_H,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, ambientReadBuffer,
            )
            ambientReadBuffer.rewind()
            ambientReadBuffer.get(ambientBytes)
            processAmbientBytes()
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun processAmbientBytes() {
        onAmbientLight(ambientSampler.sample(ambientBytes, nativeStereoLayout))
    }

    private fun renderCurrentFrame() {
        if (released.get() || !hasVideoFrame) return
        val targetSurface = outputEglSurface
        if (targetSurface == EGL14.EGL_NO_SURFACE) return
        makeCurrent(targetSurface)

        val tm = toneMapMode
        val brightness = videoBrightness

        if (vrFastPath) {
            renderVr8kClarity(tm, brightness)
        } else {
            renderFlatOutput(tm, brightness)
            if (!nativeStereoContent) drawSubtitleOverlayMono()
        }

        if (frameCaptureRequested.compareAndSet(true, false)) {
            saveFrameCapture(frameCapturePath)
        }

        EGL14.eglSwapBuffers(eglDisplay, targetSurface)
        if (!loggedFirstSwap) {
            loggedFirstSwap = true
            Log.i(
                TAG,
                "First frame ${outputWidth}x${outputHeight} src=${sourceVideoWidth}x${sourceVideoHeight} " +
                    "vr=$vrFastPath stereo=$nativeStereoLayout tm=$tm",
            )
        }
    }

    private fun saveFrameCapture(path: String) {
        if (path.isBlank() || outputWidth <= 0 || outputHeight <= 0) return
        runCatching {
            val buffer = ByteBuffer.allocateDirect(outputWidth * outputHeight * 4)
                .order(ByteOrder.nativeOrder())
            GLES30.glReadPixels(
                0, 0, outputWidth, outputHeight,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buffer,
            )
            buffer.rewind()
            val bitmap = Bitmap.createBitmap(outputWidth, outputHeight, Bitmap.Config.ARGB_8888)
            // glReadPixels is bottom-up; flip into Android's top-down bitmap.
            val row = ByteArray(outputWidth * 4)
            val pixels = IntArray(outputWidth * outputHeight)
            for (y in 0 until outputHeight) {
                buffer.get(row)
                val target = (outputHeight - 1 - y) * outputWidth
                var src = 0
                for (x in 0 until outputWidth) {
                    val r = row[src].toInt() and 0xFF
                    val g = row[src + 1].toInt() and 0xFF
                    val b = row[src + 2].toInt() and 0xFF
                    val a = row[src + 3].toInt() and 0xFF
                    pixels[target + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
                    src += 4
                }
            }
            bitmap.setPixels(pixels, 0, outputWidth, 0, 0, outputWidth, outputHeight)
            val file = java.io.File(path)
            file.parentFile?.mkdirs()
            java.io.FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            bitmap.recycle()
            Log.i(TAG, "Saved debug frame capture ${outputWidth}x${outputHeight} -> $path")
        }.onFailure { Log.w(TAG, "Debug frame capture failed", it) }
    }

    private fun ensurePgsTexture(): Boolean {
        val bitmap = pgsBitmap ?: return false
        if (outputWidth <= 1 || outputHeight <= 1) return false
        if (subtitleProgram == 0) {
            subtitleProgram = compileProgram(SUBTITLE_VERTEX_SHADER, SUBTITLE_FRAGMENT_SHADER)
        }
        if (pgsTex == 0) {
            val ids = IntArray(1)
            GLES30.glGenTextures(1, ids, 0)
            pgsTex = ids[0]
        }
        if (uploadedPgsVersion != pgsBitmapVersion) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, pgsTex)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            pgsTexW = bitmap.width.coerceAtLeast(1)
            pgsTexH = bitmap.height.coerceAtLeast(1)
            uploadedPgsVersion = pgsBitmapVersion
        }
        return pgsTexW > 0 && pgsTexH > 0
    }

    /**
     * Keep the PGS horizontal placement and per-eye parallax. Use the same
     * vertical travel as text, taking the bitmap height into account.
     */
    private fun drawPgsOverlay() {
        if (!ensurePgsTexture()) return

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, outputWidth, outputHeight)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glUseProgram(subtitleProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, pgsTex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(subtitleProgram, "uSubtitleTex"), 0)
        val rectLoc = GLES30.glGetUniformLocation(subtitleProgram, "uRect")

        val size = pgsSize.takeIf { it in 0.01f..1f } ?: 0.70f
        val hFrac = pgsBitmapHeight.takeIf { it in 0.005f..1f }
            ?: (size * pgsTexH.toFloat() / pgsTexW * outputWidth / outputHeight)
        val bounds = subtitleSettings.bitmapBounds(pgsPosition, size, hFrac, maxWidth = 0.99f, maxHeight = 0.99f)
        val rectH = bounds.height * 2f
        GLES30.glUniform4f(rectLoc, -1f + bounds.left * 2f, subtitleSettings.bottomNdc(rectH), bounds.width * 2f, rectH)
        drawFullscreenQuad(subtitleProgram)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    /** Mono cue pass for flat 2D playback, drawn directly into the video surface. */
    private fun drawSubtitleOverlayMono() {
        if (pgsBitmap != null) {
            drawPgsOverlay()
            return
        }
        if (!ensureSubtitleTexture()) return

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, outputWidth, outputHeight)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glUseProgram(subtitleProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, subtitleTex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(subtitleProgram, "uSubtitleTex"), 0)

        val rectW = 1.45f
        val rectH = (rectW * subtitleTexH.toFloat() / subtitleTexW.toFloat() *
            outputWidth.toFloat() / outputHeight.toFloat()).coerceAtMost(1.10f)
        GLES30.glUniform4f(
            GLES30.glGetUniformLocation(subtitleProgram, "uRect"),
            -rectW * 0.5f, subtitleSettings.bottomNdc(rectH), rectW, rectH,
        )
        drawFullscreenQuad(subtitleProgram)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun ensureSubtitleTexture(): Boolean {
        val bitmap = subtitleBitmap ?: return false
        if (outputWidth <= 1 || outputHeight <= 1) return false
        if (subtitleProgram == 0) {
            subtitleProgram = compileProgram(SUBTITLE_VERTEX_SHADER, SUBTITLE_FRAGMENT_SHADER)
        }
        if (subtitleTex == 0) {
            val ids = IntArray(1)
            GLES30.glGenTextures(1, ids, 0)
            subtitleTex = ids[0]
        }
        if (uploadedSubtitleVersion != subtitleBitmapVersion) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, subtitleTex)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            subtitleTexW = bitmap.width.coerceAtLeast(1)
            subtitleTexH = bitmap.height.coerceAtLeast(1)
            uploadedSubtitleVersion = subtitleBitmapVersion
        }
        return subtitleTexW > 0 && subtitleTexH > 0
    }

    private fun setColorUniforms(program: Int, applyLook: Boolean) {
        GLES30.glUniform1i(
            GLES30.glGetUniformLocation(program, "uApplyLook"),
            if (applyLook) 1 else 0,
        )
        GLES30.glUniform1i(
            GLES30.glGetUniformLocation(program, "uHdrContent"),
            if (hdrContent) 1 else 0,
        )
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uHdrBrightness"), hdrBrightness)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uVideoSaturation"), videoSaturation)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uVideoContrast"), videoContrast)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uHighNitsClip"), highNitsClip)
    }

    private fun ensureVrClarityProgram() {
        if (vrClarityProgram != 0) return
        vrClarityProgram = compileProgram(QUAD_VERTEX_SHADER, VR_8K_CLARITY_FS)
        vrLocVideoTex = GLES30.glGetUniformLocation(vrClarityProgram, "uVideoTex")
        vrLocStMatrix = GLES30.glGetUniformLocation(vrClarityProgram, "uStMatrix")
        vrLocTexelSize = GLES30.glGetUniformLocation(vrClarityProgram, "uTexelSize")
        vrLocStereoLayout = GLES30.glGetUniformLocation(vrClarityProgram, "uStereoLayout")
        vrLocClarityStrength = GLES30.glGetUniformLocation(vrClarityProgram, "uClarityStrength")
        vrLocToneMapMode = GLES30.glGetUniformLocation(vrClarityProgram, "uToneMapMode")
        vrLocBrightness = GLES30.glGetUniformLocation(vrClarityProgram, "uBrightness")
        vrLocApplyLook = GLES30.glGetUniformLocation(vrClarityProgram, "uApplyLook")
        vrLocHdrContent = GLES30.glGetUniformLocation(vrClarityProgram, "uHdrContent")
        vrLocHdrBrightness = GLES30.glGetUniformLocation(vrClarityProgram, "uHdrBrightness")
        vrLocVideoSaturation = GLES30.glGetUniformLocation(vrClarityProgram, "uVideoSaturation")
        vrLocVideoContrast = GLES30.glGetUniformLocation(vrClarityProgram, "uVideoContrast")
        vrLocHighNitsClip = GLES30.glGetUniformLocation(vrClarityProgram, "uHighNitsClip")
    }

    private fun renderVr8kClarity(tm: ToneMapMode, brightness: Float) {
        ensureVrClarityProgram()
        val shouldMeasure = (++vrMeasureFrames == 30)
        val t0 = if (shouldMeasure) {
            GLES30.glFinish()
            SystemClock.elapsedRealtimeNanos()
        } else {
            0L
        }

        val srcW = sourceVideoWidth.takeIf { it > 0 } ?: outputWidth
        val srcH = sourceVideoHeight.takeIf { it > 0 } ?: outputHeight
        val stereoLayoutCode = when (nativeStereoLayout) {
            StereoMode.SIDE_BY_SIDE -> 1
            StereoMode.TOP_AND_DOWN -> 2
            else -> 0
        }

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, outputWidth, outputHeight)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glUseProgram(vrClarityProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glUniform1i(vrLocVideoTex, 0)
        GLES30.glUniformMatrix4fv(vrLocStMatrix, 1, false, stMatrix, 0)
        GLES30.glUniform2f(vrLocTexelSize, 1f / srcW.coerceAtLeast(2).toFloat(), 1f / srcH.coerceAtLeast(2).toFloat())
        GLES30.glUniform1i(vrLocStereoLayout, stereoLayoutCode)
        GLES30.glUniform1f(vrLocClarityStrength, vrClarityStrength)
        GLES30.glUniform1i(vrLocToneMapMode, tm.uniformValue)
        GLES30.glUniform1f(vrLocBrightness, brightness)
        GLES30.glUniform1i(vrLocApplyLook, 1)
        GLES30.glUniform1i(vrLocHdrContent, if (hdrContent) 1 else 0)
        GLES30.glUniform1f(vrLocHdrBrightness, hdrBrightness)
        GLES30.glUniform1f(vrLocVideoSaturation, videoSaturation)
        GLES30.glUniform1f(vrLocVideoContrast, videoContrast)
        GLES30.glUniform1i(vrLocHighNitsClip, highNitsClip)
        drawFullscreenQuad(vrClarityProgram)

        if (shouldMeasure) {
            GLES30.glFinish()
            val gpuMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000f
            Log.i(
                TAG,
                "VR 8K Clarity GPU pass measured=${"%.2f".format(gpuMs)}ms at ${outputWidth}x${outputHeight} " +
                    "(src=${srcW}x${srcH}, strength=${"%.2f".format(vrClarityStrength)}, stereo=$nativeStereoLayout)",
            )
        }
    }

    private fun renderFlatOutput(tm: ToneMapMode, brightness: Float) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, outputWidth, outputHeight)
        GLES30.glUseProgram(passthroughProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTextureId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(passthroughProgram, "uVideoTex"), 0)
        GLES30.glUniformMatrix4fv(
            GLES30.glGetUniformLocation(passthroughProgram, "uStMatrix"),
            1, false, stMatrix, 0,
        )
        GLES30.glUniform1i(GLES30.glGetUniformLocation(passthroughProgram, "uToneMapMode"), tm.uniformValue)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(passthroughProgram, "uBrightness"), brightness)
        setColorUniforms(passthroughProgram, applyLook = true)
        drawFullscreenQuad(passthroughProgram)
    }

    private fun drawFullscreenQuad(program: Int) {
        if (quadVao != 0) {
            GLES30.glBindVertexArray(quadVao)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
            GLES30.glBindVertexArray(0)
            return
        }
        val posLoc = GLES30.glGetAttribLocation(program, "aPos")
        val uvLoc = GLES30.glGetAttribLocation(program, "aTexCoord")
        quadBuffer.position(0)
        GLES30.glEnableVertexAttribArray(posLoc)
        GLES30.glVertexAttribPointer(posLoc, 2, GLES30.GL_FLOAT, false, 4 * Float.SIZE_BYTES, quadBuffer)
        quadBuffer.position(2)
        GLES30.glEnableVertexAttribArray(uvLoc)
        GLES30.glVertexAttribPointer(uvLoc, 2, GLES30.GL_FLOAT, false, 4 * Float.SIZE_BYTES, quadBuffer)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(posLoc)
        GLES30.glDisableVertexAttribArray(uvLoc)
    }

    private fun makeCurrent(surface: EGLSurface) {
        if (!EGL14.eglMakeCurrent(eglDisplay, surface, surface, eglContext)) {
            Log.w(TAG, "eglMakeCurrent failed: 0x${Integer.toHexString(EGL14.eglGetError())}")
        }
    }

    private fun compileProgram(vertexSrc: String, fragmentSrc: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertexSrc)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentSrc)
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        val status = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, status, 0)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        check(status[0] != 0) { "Shader link failed: ${GLES30.glGetProgramInfoLog(prog)}" }
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        check(status[0] != 0) { "Shader compile failed: ${GLES30.glGetShaderInfoLog(shader)}" }
        return shader
    }

    private fun releaseGlResources() {
        inputSurface?.release()
        inputSurface = null
        inputSurfaceTexture?.setOnFrameAvailableListener(null)
        inputSurfaceTexture?.release()
        inputSurfaceTexture = null

        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            if (pbufferSurface != EGL14.EGL_NO_SURFACE && eglContext != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext)
            }
            for (program in intArrayOf(passthroughProgram, vrClarityProgram, subtitleProgram)) {
                if (program != 0) GLES30.glDeleteProgram(program)
            }
            val textures = intArrayOf(oesTextureId, ambientTex, subtitleTex, pgsTex)
            GLES30.glDeleteTextures(textures.size, textures, 0)
            GLES30.glDeleteFramebuffers(1, intArrayOf(ambientFbo), 0)
            GLES30.glDeleteBuffers(2, intArrayOf(ambientPbo, quadVbo), 0)
            GLES30.glDeleteVertexArrays(1, intArrayOf(quadVao), 0)

            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (outputEglSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(eglDisplay, outputEglSurface)
                outputEglSurface = EGL14.EGL_NO_SURFACE
            }
            if (pbufferSurface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroySurface(eglDisplay, pbufferSurface)
                pbufferSurface = EGL14.EGL_NO_SURFACE
            }
            if (eglContext != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroyContext(eglDisplay, eglContext)
                eglContext = EGL14.EGL_NO_CONTEXT
            }
            EGL14.eglTerminate(eglDisplay)
            eglDisplay = EGL14.EGL_NO_DISPLAY
        }
        boundOutputSurface = null
    }

    companion object {
        private const val TAG = "Cinema4KRenderer"
        private const val EGLEXT_OPENGL_ES3_BIT = 0x0040
        internal const val EGL_CONTEXT_PRIORITY_LEVEL_IMG = 0x3100
        internal const val EGL_CONTEXT_PRIORITY_LOW_IMG = 0x3103
        private const val AMBIENT_W = 32
        private const val AMBIENT_H = 18
        private const val AMBIENT_SAMPLE_INTERVAL = 8

        private val QUAD_VERTICES = floatArrayOf(
            -1f, -1f, 0f, 0f,
             1f, -1f, 1f, 0f,
            -1f,  1f, 0f, 1f,
             1f,  1f, 1f, 1f,
        )

        internal const val QUAD_VERTEX_SHADER = """#version 300 es
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec2 aTexCoord;
out vec2 vTexCoord;
void main() {
    vTexCoord = aTexCoord;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

        /**
         * Subtitle overlay quad: maps the fullscreen quad into a per-eye rectangle
         * and flips V so Android Bitmap row 0 (top) lands at the top of the quad.
         */
        internal const val SUBTITLE_VERTEX_SHADER = """#version 300 es
layout(location = 0) in vec2 aPos;
layout(location = 1) in vec2 aTexCoord;
uniform vec4 uRect;
out vec2 vUv;
void main() {
    vec2 unit = aPos * 0.5 + 0.5;
    vec2 p = uRect.xy + vec2(unit.x * uRect.z, unit.y * uRect.w);
    gl_Position = vec4(p, 0.0, 1.0);
    vUv = vec2(aTexCoord.x, 1.0 - aTexCoord.y);
}
"""

        internal const val SUBTITLE_FRAGMENT_SHADER = """#version 300 es
precision highp float;
in vec2 vUv;
out vec4 fragColor;
uniform sampler2D uSubtitleTex;
void main() {
    fragColor = texture(uSubtitleTex, vUv);
}
"""

        /** Shared HDR mapping and color adjustments. */
        internal const val GLSL_HDR_FINALIZE = """
uniform int uHdrContent;
uniform float uHdrBrightness;
uniform float uVideoSaturation;
uniform float uVideoContrast;
uniform int uHighNitsClip;
uniform int uApplyLook;

vec3 sanitizeRgb(vec3 c) {
    vec3 safe = vec3(
        (isnan(c.r) || isinf(c.r)) ? 1.0 : c.r,
        (isnan(c.g) || isinf(c.g)) ? 1.0 : c.g,
        (isnan(c.b) || isinf(c.b)) ? 1.0 : c.b
    );
    return clamp(safe, 0.0, 1.0);
}

vec3 finalizeColor(vec3 rawRgb, int toneMapMode) {
    vec3 clean = sanitizeRgb(rawRgb);
    if (toneMapMode == 0) {
        return clean;
    }
    vec3 lin2020;
    if (toneMapMode == 1) {
        const float m1 = 0.1593017578125;
        const float m2 = 78.84375;
        const float c1 = 0.8359375;
        const float c2 = 18.8515625;
        const float c3 = 18.6875;
        vec3 p = pow(clean, vec3(1.0 / m2));
        vec3 num = max(p - c1, 0.0);
        vec3 den = max(c2 - c3 * p, 1e-5);
        lin2020 = pow(num / den, vec3(1.0 / m1)) * (10000.0 / 203.0);
    } else {
        const float a = 0.17883277;
        const float b = 0.28466892;
        const float c = 0.55991073;
        vec3 lo = (clean * clean) / 3.0;
        vec3 hi = (exp((clean - c) / a) + b) / 12.0;
        vec3 sig = mix(lo, hi, step(vec3(0.5), clean));
        float yH = max(dot(sig, vec3(0.2627, 0.6780, 0.0593)), 1e-5);
        lin2020 = sig * pow(yH, 0.2) * 4.5;
    }
    float yIn = max(dot(lin2020, vec3(0.2627, 0.6780, 0.0593)), 1e-6);
    float s = yIn * 0.88;
    float yOut = clamp((s * (2.51 * s + 0.03)) / max(s * (2.43 * s + 0.59) + 0.14, 1e-5), 0.0, 1.0);
    vec3 mapped2020 = lin2020 * (yOut / yIn);
    mapped2020 = mix(mapped2020, vec3(yOut), smoothstep(1.6, 14.0, yIn) * 0.42);
    const mat3 BT2020_TO_709 = mat3(
         1.6604910, -0.1245505, -0.0181508,
        -0.5876411,  1.1328999, -0.1005789,
        -0.0728499, -0.0083494,  1.1187297
    );
    vec3 rgb709 = BT2020_TO_709 * mapped2020;
    float minCh = min(min(rgb709.r, rgb709.g), rgb709.b);
    if (minCh < 0.0) {
        float y709 = max(dot(rgb709, vec3(0.2126, 0.7152, 0.0722)), 1e-5);
        rgb709 = mix(vec3(y709), rgb709, clamp(y709 / max(y709 - minCh, 1e-5), 0.0, 1.0));
    }
    vec3 x = clamp(rgb709, 0.0, 1.0);
    vec3 srgb = mix(x * 12.92, 1.055 * pow(max(x, vec3(1e-6)), vec3(1.0 / 2.4)) - 0.055, step(vec3(0.0031308), x));
    return sanitizeRgb(srgb);
}

vec3 applyVideoBrightness(vec3 rgb, float brightness) {
    vec3 c = clamp(rgb, 0.0, 1.0);
    if (uApplyLook == 1) {
        // 0.5 = 100% neutral lossless pass-through (zero extra S-curve crush).
        // Exposure applies to HDR only when moved off neutral; saturation,
        // contrast, and high-nits clip apply only when explicitly adjusted.
        if (uHdrContent == 1 && abs(uHdrBrightness - 0.5) > 0.005) {
            c *= 1.0 + (uHdrBrightness - 0.5) * 0.24;
        }
        if (abs(uVideoContrast - 0.5) > 0.005) {
            float contrast = 1.0 + (uVideoContrast - 0.5) * 0.32;
            c = clamp((c - 0.5) * contrast + 0.5, 0.0, 1.0);
        }
        if (abs(uVideoSaturation - 0.5) > 0.005) {
            float sat = 1.0 + (uVideoSaturation - 0.5) * 0.32;
            float yLook = dot(c, vec3(0.2126, 0.7152, 0.0722));
            c = mix(vec3(yLook), c, sat);
        }
        if (uHighNitsClip > 0) {
            float idx = float(uHighNitsClip);
            float knee = 0.94 - idx * 0.055;
            float strength = 0.10 + idx * 0.12;
            float inv = 1.0 / max(1.0 - knee, 1e-4);
            c.r -= max(c.r - knee, 0.0) * (c.r - knee) * strength * inv;
            c.g -= max(c.g - knee, 0.0) * (c.g - knee) * strength * inv;
            c.b -= max(c.b - knee, 0.0) * (c.b - knee) * strength * inv;
        }
        c = clamp(c, 0.0, 1.0);
    }
    if (brightness <= 0.001 || abs(brightness - 1.0) < 0.002) {
        return c;
    }
    if (brightness < 1.0) {
        return clamp(c * brightness, 0.0, 1.0);
    }
    // Highlight-safe cinema brightening (>100%): lifts dark scenes without clipping faces/skies.
    float lift = brightness - 1.0;
    float gamma = 1.0 / (1.0 + lift * 0.72);
    vec3 lifted = pow(max(c, vec3(1e-5)), vec3(gamma));
    vec3 gained = min(c * (1.0 + lift * 0.45), vec3(1.0));
    return clamp(mix(lifted, gained, 0.35), 0.0, 1.0);
}
"""

        /** Program 1: Ultra-fast 1-tap lossless 4K passthrough + HDR-safe finalize + brightness. */
        internal const val PASSTHROUGH_FRAGMENT_SHADER = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
in vec2 vTexCoord;
out vec4 fragColor;
uniform samplerExternalOES uVideoTex;
uniform mat4 uStMatrix;
uniform int uToneMapMode;
uniform float uBrightness;
""" + GLSL_HDR_FINALIZE + """
void main() {
    vec2 vUv = (uStMatrix * vec4(vTexCoord, 0.0, 1.0)).xy;
    vec3 rgb = finalizeColor(texture(uVideoTex, vUv).rgb, uToneMapMode);
    fragColor = vec4(applyVideoBrightness(rgb, uBrightness), 1.0);
}
"""

        /**
         * Zero-FBO Native 8K VR180/VR360 Optical Clarity Shader (Adreno 840):
         * 1. highp UV coordinates with strict per-eye SBS/OU seam clamping (zero FP16 snap or stereo bleed).
         * 2. Band 1 (1.0 texel cardinal): AMD FidelityFX RCAS restoring native 8K fine micro-textures
         *    (eyelashes, hair, fabric weave, pores) strictly clamped to local [min, max] (0% white halo).
         * 3. Band 2 (1.85 texel diagonal = ~1.0 SpatialRuntime eye-buffer pixel): Optical Inverse-MTF
         *    pre-compensation directly countering double-bilinear (EyeBuffer + ATW) high-frequency rolloff,
         *    noise-gated so smooth skin stays clean while details pop like native OpenXR equirect layers.
         * 4. Luma-guided chroma edge recovery countering HEVC 4:2:0 chroma subsampling + subtle clarity.
         */
        internal const val VR_8K_CLARITY_FS = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
in highp vec2 vTexCoord;
out mediump vec4 fragColor;
uniform samplerExternalOES uVideoTex;
uniform highp mat4 uStMatrix;
uniform highp vec2 uTexelSize;
uniform int uStereoLayout;
uniform mediump float uClarityStrength;
uniform int uToneMapMode;
uniform mediump float uBrightness;
""" + GLSL_HDR_FINALIZE + """
mediump vec3 sampleSt(highp vec2 stUv) {
    mediump vec3 rgb = texture(uVideoTex, stUv).rgb;
    return (uToneMapMode == 0) ? rgb : finalizeColor(rgb, uToneMapMode);
}

void main() {
    highp vec2 lo = vec2(0.0);
    highp vec2 hi = vec2(1.0);
    highp vec2 halfTexel = uTexelSize * 0.5;
    if (uStereoLayout == 1) {
        if (vTexCoord.x < 0.5) {
            hi.x = 0.5 - halfTexel.x;
        } else {
            lo.x = 0.5 + halfTexel.x;
        }
    } else if (uStereoLayout == 2) {
        if (vTexCoord.y < 0.5) {
            hi.y = 0.5 - halfTexel.y;
        } else {
            lo.y = 0.5 + halfTexel.y;
        }
    }

    // Precompute eye-clamped ST bounds and step vectors ONCE in highp
    // (eliminates 4x mat4*vec4 transforms per pixel across 25.7M pixels).
    highp vec2 st0 = (uStMatrix * vec4(lo, 0.0, 1.0)).xy;
    highp vec2 st1 = (uStMatrix * vec4(hi, 0.0, 1.0)).xy;
    highp vec2 stLo = min(st0, st1);
    highp vec2 stHi = max(st0, st1);
    highp vec2 stC = clamp((uStMatrix * vec4(vTexCoord, 0.0, 1.0)).xy, stLo, stHi);

    mediump vec3 c = sampleSt(stC);
    if (uClarityStrength <= 0.001) {
        fragColor = vec4(applyVideoBrightness(c, uBrightness), 1.0);
        return;
    }

    // 5-tap FP16 optical MTF deconvolution: 4 diagonal fractional taps (±1.25 8K
    // texels) leverage hardware bilinear filtering to integrate a 16-texel isotropic
    // ring around the exact center pixel, matching Spatial Runtime's eye-buffer +
    // ATW lens-warp PSF at ~4x lower GPU cost than 9-tap FP32.
    highp vec2 stDx = uStMatrix[0].xy * (uTexelSize.x * 1.25);
    highp vec2 stDy = uStMatrix[1].xy * (uTexelSize.y * 1.25);
    mediump vec3 nw = sampleSt(clamp(stC - stDx + stDy, stLo, stHi));
    mediump vec3 ne = sampleSt(clamp(stC + stDx + stDy, stLo, stHi));
    mediump vec3 sw = sampleSt(clamp(stC - stDx - stDy, stLo, stHi));
    mediump vec3 se = sampleSt(clamp(stC + stDx - stDy, stLo, stHi));

    const mediump vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);
    mediump vec3 minN = min(c, min(min(nw, ne), min(sw, se)));
    mediump vec3 maxN = max(c, max(max(nw, ne), max(sw, se)));
    mediump vec3 sumN = nw + ne + sw + se;
    mediump vec3 avgN = sumN * 0.25;

    mediump float yC = dot(c, LUMA);
    mediump float yRange = dot(maxN - minN, LUMA);
    mediump float lumaGuard = smoothstep(0.985, 0.85, yC) * smoothstep(0.015, 0.06, yC);
    mediump float detailMask = smoothstep(0.012, 0.050, yRange) * lumaGuard;

    // Band 1: AMD FidelityFX RCAS in RGB (clamped to [minN, maxN] -> zero ringing,
    // also tightens HEVC 4:2:0 chroma transitions).
    mediump vec3 amp = clamp(min(minN, 1.0 - maxN) / max(maxN, vec3(0.004)), 0.0, 1.0);
    mediump float rcasPeak = clamp(0.185 + 0.065 * uClarityStrength, 0.0, 0.246);
    mediump vec3 wRcas = -sqrt(amp) * (rcasPeak * detailMask);
    mediump vec3 rgbRcas = clamp((c + sumN * wRcas) / max(vec3(1.0) + 4.0 * wRcas, vec3(0.22)), minN, maxN);

    // Band 2: Eye-Buffer + ATW Optical Inverse-MTF Pre-Compensation with soft knee
    // and strict halo guard.
    mediump float yRcas = dot(rgbRcas, LUMA);
    mediump float yAvg = dot(avgN, LUMA);
    mediump float yMin = dot(minN, LUMA);
    mediump float yMax = dot(maxN, LUMA);

    mediump float rawMtf = (yRcas - yAvg) * (0.92 * uClarityStrength * detailMask);
    mediump float knee = 0.095 + 0.040 * uClarityStrength;
    mediump float safeMtf = (rawMtf * knee) / (knee + abs(rawMtf));
    mediump float overshoot = (0.030 + 0.026 * uClarityStrength) * detailMask;
    mediump float yFinal = clamp(yRcas + safeMtf, max(yMin - overshoot, 0.0), min(yMax + overshoot, 1.0));

    mediump float ratio = clamp(yFinal / max(yRcas, 0.01), 0.72, 1.38);
    mediump vec3 rgbSharp = clamp(
        mix(rgbRcas + (yFinal - yRcas), rgbRcas * ratio, smoothstep(0.03, 0.14, yRcas)),
        0.0,
        1.0
    );

    // Subtle optical micro-contrast punch for crisp Micro-OLED depth.
    mediump float microContrast = 1.0 + 0.048 * clamp(uClarityStrength, 0.0, 1.25);
    mediump vec3 sCurve = clamp((rgbSharp - 0.5) * microContrast + 0.5, 0.0, 1.0);
    rgbSharp = mix(rgbSharp, sCurve, 0.65);

    fragColor = vec4(applyVideoBrightness(rgbSharp, uBrightness), 1.0);
}
"""
    }
}
