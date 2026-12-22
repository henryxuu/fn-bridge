package com.yingqiao.bridge.ui.player.stereo2d3d

import android.content.Context
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.AssetDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer
import androidx.media3.decoder.ffmpeg.StockAudioDecoder
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.text.TextOutput
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import com.yingqiao.bridge.data.remote.StreamTarget
import com.yingqiao.bridge.data.remote.UnexpectedHlsStreamException
import com.yingqiao.bridge.domain.model.AudioTrack
import com.yingqiao.bridge.domain.model.SubtitleTrack
import com.yingqiao.bridge.domain.model.StereoMode
import com.yingqiao.bridge.domain.model.SubtitleSettings
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal enum class PlaybackErrorKind {
    DECODE,
    SESSION_EXPIRED,
    HLS_MISMATCH,
    NETWORK,
    OTHER,
}

internal data class PlaybackErrorInfo(
    val kind: PlaybackErrorKind,
    val message: String,
    val httpStatusCode: Int? = null,
    val errorCodeName: String = "",
    val resolvedHlsTarget: StreamTarget? = null,
    val offlineFailure: OfflinePlaybackFailure = OfflinePlaybackFailure(),
)

@OptIn(UnstableApi::class)
internal fun classifyPlaybackException(error: PlaybackException): PlaybackErrorInfo {
    val hlsMismatch = generateSequence<Throwable>(error) { it.cause }
        .filterIsInstance<UnexpectedHlsStreamException>()
        .firstOrNull()
    if (hlsMismatch != null) {
        return PlaybackErrorInfo(
            kind = PlaybackErrorKind.HLS_MISMATCH,
            message = "检测到 HLS 播放列表，正在切换播放模式…",
            errorCodeName = error.errorCodeName,
            resolvedHlsTarget = hlsMismatch.resolvedTarget,
        )
    }
    val invalidResponse = generateSequence<Throwable>(error) { it.cause }
        .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
        .firstOrNull()
    val hasIoCause = generateSequence<Throwable>(error) { it.cause }.any { it is IOException }
    val renderer = (error as? ExoPlaybackException)?.takeIf { it.type == ExoPlaybackException.TYPE_RENDERER }
    return classifyPlaybackError(
        errorCode = error.errorCode,
        errorCodeName = error.errorCodeName,
        httpStatusCode = invalidResponse?.responseCode,
        hasIoCause = hasIoCause,
    ).copy(offlineFailure = OfflinePlaybackFailure.media3(
        error.errorCode, renderer?.rendererFormat?.sampleMimeType, renderer?.rendererFormatSupport,
    ))
}

internal fun classifyPlaybackError(
    errorCode: Int,
    errorCodeName: String,
    httpStatusCode: Int?,
    hasIoCause: Boolean,
): PlaybackErrorInfo = when {
    httpStatusCode == 410 -> PlaybackErrorInfo(
        kind = PlaybackErrorKind.SESSION_EXPIRED,
        message = "转码播放会话已失效（HTTP 410）",
        httpStatusCode = 410,
        errorCodeName = errorCodeName,
    )
    httpStatusCode != null -> PlaybackErrorInfo(
        kind = PlaybackErrorKind.NETWORK,
        message = "媒体流请求失败（HTTP $httpStatusCode）",
        httpStatusCode = httpStatusCode,
        errorCodeName = errorCodeName,
    )
    errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> PlaybackErrorInfo(
        kind = PlaybackErrorKind.DECODE,
        message = "当前封装格式暂不支持直出（$errorCodeName）",
        errorCodeName = errorCodeName,
    )
    errorCode in 3000..3999 -> PlaybackErrorInfo(
        kind = PlaybackErrorKind.DECODE,
        message = "媒体容器解析失败（$errorCodeName）",
        errorCodeName = errorCodeName,
    )
    errorCode in 2000..2999 || hasIoCause -> PlaybackErrorInfo(
        kind = PlaybackErrorKind.NETWORK,
        message = "媒体流读取失败（$errorCodeName）",
        errorCodeName = errorCodeName,
    )
    errorCode in 4000..5999 -> PlaybackErrorInfo(
        kind = PlaybackErrorKind.DECODE,
        message = "解码播放失败：$errorCodeName",
        errorCodeName = errorCodeName,
    )
    else -> PlaybackErrorInfo(
        kind = PlaybackErrorKind.OTHER,
        message = "播放失败：$errorCodeName",
        errorCodeName = errorCodeName,
    )
}

internal interface Stereo2D3DPlaybackListener {
    fun onPrepared(durationMs: Long, videoWidth: Int, videoHeight: Int)
    fun onStarted()
    fun onPaused()
    fun onCompleted()
    fun onSeekCompleted(request: Long, actualMs: Long)
    fun onVideoSizeChanged(width: Int, height: Int)
    fun onError(message: String)
    fun onError(error: PlaybackErrorInfo) {
        onError(error.message)
    }
    fun onVideoDecoderChanged(name: String) {}
    fun onAudioDecoderChanged(name: String) {}
    fun onPlaybackAudioChanged(info: PlaybackAudioInfo) {}
    fun onColorPipelineChanged(description: String)
    fun onSubtitleUnavailable() {}
    fun onEmbeddedSubtitle(text: String)
    fun onEmbeddedSubtitleBitmap(
        bitmap: android.graphics.Bitmap?,
        position: Float,
        size: Float,
        bitmapHeight: Float,
    ) {}
    fun onAmbientLight(sample: AmbientLightSample)
    fun onAudioTracksDiscovered(tracks: List<AudioTrack>, selectedIndex: Int) {}
}

@OptIn(UnstableApi::class)
private fun Format.decodedAudio(index: Int) = AudioTrack(
    guid = "$LOCAL_AUDIO_GUID_PREFIX$index",
    title = label.orEmpty(),
    language = language?.takeUnless { it.equals("und", true) }.orEmpty(),
    codecName = formatAudioCodecLabel(sampleMimeType, codecs),
    channels = channelCount.coerceAtLeast(0),
    sampleRate = sampleRate.coerceAtLeast(0),
    isDefault = selectionFlags and C.SELECTION_FLAG_DEFAULT != 0,
)

internal fun formatAudioCodecLabel(sampleMimeType: String?, codecs: String? = null): String {
    val mime = sampleMimeType.orEmpty().substringBefore(';').trim().lowercase()
    return when (mime) {
        "audio/eac3-joc" -> "EAC3 Atmos"
        "audio/eac3", "audio/e-ac-3" -> "EAC3"
        "audio/ac3", "audio/ac-3" -> "AC3"
        "audio/ac4" -> "AC4"
        "audio/true-hd", "audio/truehd" -> "TrueHD"
        "audio/vnd.dts.hd", "audio/dts-hd" -> "DTS-HD"
        "audio/vnd.dts", "audio/dts" -> "DTS"
        "audio/mp4a-latm", "audio/aac", "audio/aacp" -> "AAC"
        "audio/opus" -> "Opus"
        "audio/flac" -> "FLAC"
        "audio/vorbis" -> "Vorbis"
        "audio/mpeg-l1" -> "MP1"
        "audio/mpeg-l2" -> "MP2"
        "audio/mpeg", "audio/mp3" -> "MP3"
        // A manifest can contain both video and audio codec IDs. Do not label
        // an unknown input with the first ID or infer AAC from "mp4a" alone.
        "", "audio/x-unknown", "audio/unknown" -> when (val id = codecs.orEmpty().trim().lowercase()) {
            "mp4a.40.2", "mp4a.40.5", "mp4a.40.29" -> "AAC"
            "ac-3" -> "AC3"
            "ec-3" -> "EAC3"
            "opus", "flac", "vorbis", "mp3" -> id.uppercase()
            else -> ""
        }
        else -> if (mime.startsWith("audio/")) mime.removePrefix("audio/").removePrefix("vnd.").uppercase() else ""
    }
}

internal const val LOCAL_AUDIO_GUID_PREFIX = "local-audio-"

/** Media3 playback for flat video, native stereo and VR. */
@OptIn(UnstableApi::class)
internal class Stereo2D3DPlaybackEngine(
    context: Context,
    private val listener: Stereo2D3DPlaybackListener,
    private val startPaused: Boolean = false,
    private val forceLegacyAudio: Boolean = false,
    guardFactory: () -> SurroundGuard = { SurroundGuard() },
    private val surroundVisit: SurroundVisit = SurroundVisit(guardFactory),
    private val allowSurroundEffect: Boolean = true,
    private val cachedAudio: CachedAudioGate? = null,
    private val trustedOrbit: Boolean = false,
) {
    private var audioRoute: AudioDecodeRoute? = null
    fun surroundDiagnostics(): String = audioRoute?.diagnostics() ?: "retries=0 bypass"

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val released = AtomicBoolean(false)
    private val rendererStarted = AtomicBoolean(false)

    @Volatile
    var directSurfaceMode: Boolean = false
        private set

    @Volatile
    var vrFastPathMode: Boolean = false
        private set

    private var directOutputSurface: Surface? = null

    @Volatile
    private var boundGlOutputSurface: Surface? = null

    private val renderer: Stereo2D3DRenderer by lazy {
        Stereo2D3DRenderer { sample ->
            if (!released.get()) listener.onAmbientLight(sample)
        }
    }

    private var lightOwner: Any? = null
    private var wantsLight = false
    private var power: PowerManager? = null
    private val thermalListener = PowerManager.OnThermalStatusChangedListener { level ->
        if (!released.get() && rendererStarted.get()) renderer.thermal = level
    }

    // A late disposal of the previous scene must not turn off the next scene.
    fun showLight(owner: Any) {
        lightOwner = owner
        setAmbientEnabled(true)
    }

    fun hideLight(owner: Any) {
        if (owner !== lightOwner) return
        lightOwner = null
        setAmbientEnabled(false)
    }

    fun setAmbientEnabled(enabled: Boolean) {
        if (released.get()) return
        wantsLight = enabled
        if (rendererStarted.get() && !vrFastPathMode) renderer.setAmbientEnabled(enabled)
    }

    fun ambientDiagnostics(): String =
        if (rendererStarted.get()) renderer.ambientDiagnostics() else "bypass"

    private var exoPlayer: ExoPlayer? = null
    private var preparedNotified = false
    private var pendingSeekRequest = -1L
    private var embeddedSubtitleRequest = EmbeddedSubtitleRequest()
    @Volatile private var subtitleSettings = SubtitleSettings()
    private var pendingAudioTrack: Pair<Int, AudioTrack>? = null
    private val audioRetry = OfflineAudioRetry()
    val canRetryAudio get() = audioRetry.available
    private var debugCapturePath: String? = null
    private var debugCaptureDone = false

    @Volatile var videoWidth: Int = 0
        private set
    @Volatile var videoHeight: Int = 0
        private set

    fun start(
        mediaUrl: String,
        isHls: Boolean,
        startPositionMs: Long,
        volume: Float,
        brightness: Float = 1.0f,
        speed: Float,
        sourceColorTransferHint: String = "",
        sourceBitDepthHint: Int = 8,
        nativeStereoContent: Boolean = false,
        nativeStereoLayout: StereoMode = if (nativeStereoContent) StereoMode.SIDE_BY_SIDE else StereoMode.MONO,
        hdrBrightness: Float = 0.5f,
        videoSaturation: Float = 0.5f,
        videoContrast: Float = 0.5f,
        highNitsClip: Int = 0,
        directSurfaceMode: Boolean = false,
        vrFastPath: Boolean = false,
        vrClarityStrength: Float = 0f,
        directDataSourceFactory: DataSource.Factory? = null,
        subtitleSettings: SubtitleSettings = SubtitleSettings(),
    ) {
        this.subtitleSettings = subtitleSettings
        this.directSurfaceMode = directSurfaceMode
        this.vrFastPathMode = !directSurfaceMode && vrFastPath
        if (directSurfaceMode) {
            // Zero-copy 8K VR180/VR360 mode: MediaCodec decodes directly onto
            // PICO's SurfaceRenderTexture without any intermediate GL copy or
            // 3840x2160 cap.
            val startAction = Runnable {
                if (released.get()) return@Runnable
                startExoPlayerOnMain(
                    inputSurface = directOutputSurface,
                    mediaUrl = mediaUrl,
                    isHls = isHls,
                    startPositionMs = startPositionMs,
                    volume = volume,
                    speed = speed,
                    sourceColorTransferHint = sourceColorTransferHint,
                    sourceBitDepthHint = sourceBitDepthHint,
                    directDataSourceFactory = directDataSourceFactory,
                )
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                startAction.run()
            } else {
                mainHandler.post(startAction)
            }
            return
        }

        rendererStarted.set(true)
        if (!vrFastPath) {
            renderer.playbackSpeed = speed.coerceIn(0.5f, 2f)
            renderer.setAmbientEnabled(wantsLight)
            power = runCatching {
                appContext.getSystemService(PowerManager::class.java)?.also {
                    it.addThermalStatusListener(thermalListener)
                }
            }.getOrNull()
        }
        renderer.vrClarityStrength = if (vrFastPath) vrClarityStrength.coerceIn(0f, 1.5f) else 0f
        renderer.videoBrightness = brightness.coerceIn(0.25f, 1.60f)
        renderer.nativeStereoContent = nativeStereoContent
        renderer.nativeStereoLayout = nativeStereoLayout
        renderer.updateSubtitleSettings(subtitleSettings)
        renderer.updateColorAdjustments(hdrBrightness, videoSaturation, videoContrast, highNitsClip)
        // Only treat explicit HDR transfers (PQ/HLG/Dolby) as HDR. Plain 10-bit
        // SDR (e.g. HEVC Main10 BT.709) must stay on the clean SDR path.
        renderer.hdrContent = sourceColorTransferHint.equals("smpte2084", ignoreCase = true) ||
            sourceColorTransferHint.equals("arib-std-b67", ignoreCase = true) ||
            sourceColorTransferHint.contains("dolby", ignoreCase = true)
        // Enqueue EGL init FIFO-first on GL thread; start ExoPlayer on Main once ready (0ms UI block).
        renderer.startAsync(
            vrFastPath = vrFastPath,
            onReady = { inputSurface ->
                mainHandler.post {
                    if (released.get()) return@post
                    startExoPlayerOnMain(
                        inputSurface = inputSurface,
                        mediaUrl = mediaUrl,
                        isHls = isHls,
                        startPositionMs = startPositionMs,
                        volume = volume,
                        speed = speed,
                        sourceColorTransferHint = sourceColorTransferHint,
                        sourceBitDepthHint = sourceBitDepthHint,
                        directDataSourceFactory = directDataSourceFactory,
                    )
                }
            },
            onError = { error ->
                Log.e(TAG, "Cinema GL init failed", error)
                mainHandler.post {
                    if (!released.get()) {
                        listener.onError(
                            PlaybackErrorInfo(
                                kind = PlaybackErrorKind.DECODE,
                                message = "视频渲染引擎初始化失败：${error.message}",
                            ),
                        )
                    }
                }
            },
        )
    }

    private fun startExoPlayerOnMain(
        inputSurface: Surface?,
        mediaUrl: String,
        isHls: Boolean,
        startPositionMs: Long,
        volume: Float,
        speed: Float,
        sourceColorTransferHint: String,
        sourceBitDepthHint: Int,
        directDataSourceFactory: DataSource.Factory?,
    ) {
        if (released.get()) return
        val orbitAsset = isOrbitAsset(trustedOrbit, mediaUrl)
        // A matching URL must not let a caller-supplied source substitute different PCM.
        val dataSourceFactory: DataSource.Factory = if (orbitAsset) {
            DataSource.Factory { AssetDataSource(appContext) }
        } else {
            directDataSourceFactory ?: DefaultHttpDataSource.Factory()
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(15_000)
                .setReadTimeoutMs(30_000)
        }

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                /* minBufferMs = */ 15_000,
                /* maxBufferMs = */ 45_000,
                /* bufferForPlaybackMs = */ 500,
                /* bufferForPlaybackAfterRebufferMs = */ 1_000,
            )
            .setTargetBufferBytes(if (directSurfaceMode || vrFastPathMode) 96 * 1024 * 1024 else 48 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()

        val route = when {
            !supportsSurroundDecode(forceLegacyAudio, isHls, directSurfaceMode, vrFastPathMode) -> null
            orbitAsset && cachedAudio == null -> AudioDecodeRoute(
                surroundVisit, allowSurroundEffect, dts = false, trueHd = false,
                speed = speed.coerceIn(0.5f, 2f), orbit = true,
            )
            !trustedOrbit && GuardedDtsNative.anyAvailable -> AudioDecodeRoute(
                surroundVisit, allowSurroundEffect, GuardedDtsNative.available,
                GuardedDtsNative.trueHdAvailable, speed.coerceIn(0.5f, 2f), cachedAudio,
            )
            else -> null
        }
        audioRoute = route
        val renderersFactory = CinemaRenderersFactory(
            route = route,
            context = appContext,
            subtitleTimeUs = { subtitleSettings.cueTimeUs(it) },
            lightSeek = if (!directSurfaceMode && !vrFastPathMode) renderer.lightSeek else null,
            preserveSurfaceFrames = !directSurfaceMode && !vrFastPathMode && !renderer.nativeStereoContent,
            sourceColorTransferHint = sourceColorTransferHint,
            sourceBitDepthHint = sourceBitDepthHint,
            onToneMapResolved = { mode, description ->
                if (!directSurfaceMode && rendererStarted.get()) {
                    renderer.updateToneMapMode(mode)
                }
                mainHandler.post {
                    if (!released.get()) {
                        listener.onColorPipelineChanged(description)
                    }
                }
            },
        )

        val loadErrorPolicy = object : DefaultLoadErrorHandlingPolicy() {
            override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
                val exception = loadErrorInfo.exception
                if (exception is UnexpectedHlsStreamException) return C.TIME_UNSET
                if (exception is HttpDataSource.InvalidResponseCodeException &&
                    exception.responseCode in setOf(401, 403, 404, 410)
                ) {
                    return C.TIME_UNSET
                }
                return super.getRetryDelayMsFor(loadErrorInfo)
            }
        }

        val player = ExoPlayer.Builder(appContext, renderersFactory)
            .apply {
                if (route != null && cachedAudio != null && mediaUrl.startsWith("file:")) {
                    setTrackSelector(CachedAudioTrackSelector(appContext, cachedAudio))
                }
            }
            .setLoadControl(loadControl)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(dataSourceFactory)
                    .setLoadErrorHandlingPolicy(loadErrorPolicy)
                    .setSubtitleParserFactory(CinemaSubtitleParserFactory()),
            )
            .build()

        // Files on disk can decode up to the exact frame without another network round trip.
        player.setSeekParameters(if (mediaUrl.startsWith("file:") || mediaUrl.startsWith("asset:")) SeekParameters.EXACT else SeekParameters.CLOSEST_SYNC)
        if (inputSurface != null) {
            player.setVideoSurface(inputSurface)
        }
        player.volume = volume.coerceIn(0f, 1f)
        player.playbackParameters = PlaybackParameters(speed.coerceIn(0.5f, 2.0f))
        player.repeatMode = Player.REPEAT_MODE_OFF

        // Start with embedded text track disabled until Controller selects a track
        // (so external/HLS subtitles never double-render alongside embedded cues).
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !embeddedSubtitleRequest.enabled)
            .build()

        // Report the actual selected components, including changes after a decoder fallback.
        player.addAnalyticsListener(object : AnalyticsListener {
            private val audio = PlaybackAudioMonitor { if (!released.get()) listener.onPlaybackAudioChanged(it) }

            override fun onVideoInputFormatChanged(
                eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?,
            ) {
                if (rendererStarted.get() && !vrFastPathMode) renderer.sourceFps = format.frameRate
            }

            override fun onAudioUnderrun(
                eventTime: AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long,
            ) {
                if (released.get() || !player.isPlaying) return
                val hasRenderer = rendererStarted.get()
                route?.underrun(SystemClock.elapsedRealtime(), !hasRenderer || !renderer.lightRunning())
                if (hasRenderer) renderer.onUnderrun()
            }

            override fun onAudioInputFormatChanged(
                eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?,
            ) {
                // This callback also covers a NAS transcode, independently of the source track menu.
                val codec = if (format.sampleMimeType == MimeTypes.AUDIO_E_AC3_JOC) "E-AC-3 JOC"
                    else formatAudioCodecLabel(format.sampleMimeType, format.codecs)
                audio.input(codec, format.channelCount)
            }

            override fun onAudioTrackInitialized(
                eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig,
            ) {
                audio.outputInitialized(Util.isEncodingLinearPcm(audioTrackConfig.encoding), audioTrackConfig.channelConfig)
            }

            override fun onAudioTrackReleased(
                eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig,
            ) {
                audio.outputReleased()
            }

            override fun onAudioDisabled(eventTime: AnalyticsListener.EventTime, decoderCounters: DecoderCounters) {
                audio.disabled()
            }

            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime, decoderName: String,
                initializedTimestampMs: Long, initializationDurationMs: Long,
            ) {
                if (!released.get()) listener.onVideoDecoderChanged(decoderName)
            }

            override fun onAudioDecoderInitialized(
                eventTime: AnalyticsListener.EventTime, decoderName: String,
                initializedTimestampMs: Long, initializationDurationMs: Long,
            ) {
                if (!released.get()) listener.onAudioDecoderChanged(decoderName)
            }

            override fun onVideoDecoderReleased(eventTime: AnalyticsListener.EventTime, decoderName: String) {
                if (!released.get()) listener.onVideoDecoderChanged("")
            }

            override fun onAudioDecoderReleased(eventTime: AnalyticsListener.EventTime, decoderName: String) {
                if (!released.get()) listener.onAudioDecoderChanged("")
            }
        })

        player.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (released.get()) return
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoWidth = videoSize.width
                    videoHeight = videoSize.height
                    if (!directSurfaceMode && rendererStarted.get()) {
                        renderer.updateSourceVideoSize(videoSize.width, videoSize.height)
                    }
                    listener.onVideoSizeChanged(videoSize.width, videoSize.height)
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                if (released.get()) return
                applyPendingAudioTrack(player, tracks)
                notifyDiscoveredAudioTracks(tracks)
                applyEmbeddedSubtitleSelection(player, tracks, embeddedSubtitleRequest)
            }

            override fun onCues(cueGroup: CueGroup) {
                if (released.get()) return
                if (!embeddedSubtitleRequest.enabled) return
                val text = cueGroup.cues
                    .mapNotNull { it.text?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
                    .joinToString("\n")
                val bitmapCue = compositeBitmapCue(cueGroup.cues)
                listener.onEmbeddedSubtitle(text)
                listener.onEmbeddedSubtitleBitmap(
                    bitmap = bitmapCue?.bitmap,
                    position = bitmapCue?.position ?: 0f,
                    size = bitmapCue?.size ?: 0f,
                    bitmapHeight = bitmapCue?.bitmapHeight ?: 0f,
                )
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (released.get()) return
                when (playbackState) {
                    Player.STATE_READY -> {
                        val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
                        if (!preparedNotified) {
                            preparedNotified = true
                            listener.onPrepared(dur, videoWidth, videoHeight)
                        }
                        if (pendingSeekRequest >= 0L) {
                            val request = pendingSeekRequest
                            pendingSeekRequest = -1L
                            listener.onSeekCompleted(request, player.currentPosition.coerceAtLeast(0L))
                        }
                    }
                    Player.STATE_ENDED -> {
                        listener.onCompleted()
                    }
                    else -> Unit
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (released.get()) return
                if (rendererStarted.get()) renderer.onPlaying(isPlaying)
                if (isPlaying) {
                    listener.onStarted()
                } else if (player.playbackState == Player.STATE_READY) {
                    listener.onPaused()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (released.get()) return
                // An enhancement failure is not evidence of an unplayable file.
                // Keep the same player, source, overrides, speed and paused intent.
                // ExoPlayer retains the failing media position in IDLE. Reprepare
                // without setMediaItem or play(), including when this was a seek.
                val failedKey = route?.recover(error)
                if (failedKey != null) {
                    val selected = player.currentTracks.groups.firstNotNullOfOrNull { group ->
                        if (group.type != C.TRACK_TYPE_AUDIO) null else (0 until group.length)
                            .firstOrNull { group.isTrackSelected(it) && group.getTrackFormat(it).streamKey() == failedKey }
                            ?.let { TrackSelectionOverride(group.mediaTrackGroup, listOf(it)) }
                    }
                    // A newer manual override can precede the renderer callback.
                    // Never replace it with the old failing selection.
                    val hasOverride = player.trackSelectionParameters.overrides.keys.any { it.type == C.TRACK_TYPE_AUDIO }
                    if (selected != null && pendingAudioTrack == null && !hasOverride) {
                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                            .setOverrideForType(selected).build()
                    }
                    Log.w(TAG, "Guarded audio unavailable, retrying selected stream with stock protection")
                    player.prepare()
                    return
                }
                val info = classifyPlaybackException(error)
                if (mediaUrl.startsWith("file:") &&
                    info.offlineFailure.reason == OfflinePlaybackFailure.Reason.AUDIO) {
                    audioRetry.onFailure(player.currentTracks, (error as? ExoPlaybackException)?.rendererFormat)
                }
                Log.e(
                    TAG,
                    "Cinema ExoPlayer error: ${error.errorCodeName} kind=${info.kind} http=${info.httpStatusCode}",
                    error,
                )
                listener.onError(info)
            }
        })

        val mediaItemBuilder = MediaItem.Builder().setUri(mediaUrl)
        if (isHls) {
            mediaItemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
        }
        player.setMediaItem(mediaItemBuilder.build())
        if (startPositionMs > 0L) {
            player.seekTo(startPositionMs)
        }
        player.prepare()
        player.playWhenReady = !startPaused
        exoPlayer = player
        Log.i(
            TAG,
            "Cinema Engine started (directSurface=$directSurfaceMode, vrFastPath=$vrFastPathMode, " +
                "customSource=${directDataSourceFactory != null}, hls=$isHls) at ${startPositionMs}ms",
        )
    }

    fun bindOutputSurface(surface: Surface?, width: Int, height: Int) {
        if (directSurfaceMode) {
            val apply = Runnable {
                directOutputSurface = surface
                val player = exoPlayer ?: return@Runnable
                if (surface != null && surface.isValid) {
                    player.setVideoSurface(surface)
                    Log.i(TAG, "Bound zero-copy direct output surface ${width}x${height}")
                } else {
                    player.clearVideoSurface()
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                apply.run()
            } else {
                val latch = CountDownLatch(1)
                mainHandler.post {
                    try {
                        apply.run()
                    } finally {
                        latch.countDown()
                    }
                }
                latch.await(2, TimeUnit.SECONDS)
            }
            return
        }
        if (!rendererStarted.get()) return
        boundGlOutputSurface = surface
        renderer.setOutputSurface(surface, width, height)
        val path = debugCapturePath
        if (surface != null && !path.isNullOrBlank() && !debugCaptureDone) {
            debugCaptureDone = true
            mainHandler.postDelayed({
                runCatching { renderer.requestFrameCapture(path) }
            }, 1_500L)
        }
    }

    /**
     * Detaches [expectedSurface] only if it is still the active bound output surface.
     * Prevents a disposing Window composable from clearing a surface already bound by
     * the Stage (or vice versa) during Window <-> Stage handoffs.
     */
    fun unbindOutputSurface(expectedSurface: Surface) {
        if (directSurfaceMode) {
            val apply = Runnable {
                if (directOutputSurface === expectedSurface) {
                    directOutputSurface = null
                    exoPlayer?.clearVideoSurface(expectedSurface)
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                apply.run()
            } else {
                val latch = CountDownLatch(1)
                mainHandler.post {
                    try {
                        apply.run()
                    } finally {
                        latch.countDown()
                    }
                }
                latch.await(2, TimeUnit.SECONDS)
            }
            return
        }
        if (!rendererStarted.get()) return
        if (boundGlOutputSurface === expectedSurface) {
            boundGlOutputSurface = null
            renderer.setOutputSurface(null, 0, 0)
        }
    }

    /** Debug-only: capture after the window actually binds its output surface. */
    fun setDebugCapturePath(path: String?) {
        debugCapturePath = path
        debugCaptureDone = false
    }

    fun updateVideoBrightness(brightness: Float) {
        if (!directSurfaceMode && rendererStarted.get()) {
            renderer.updateVideoBrightness(brightness)
        }
    }

    fun updateNativeStereoLayout(layout: StereoMode) {
        if (!directSurfaceMode && rendererStarted.get()) {
            renderer.updateLayout(layout)
        }
    }

    fun updateVrClarityStrength(strength: Float) {
        if (!directSurfaceMode && rendererStarted.get()) {
            renderer.updateVrClarityStrength(strength)
        }
    }

    fun updateSubtitleBitmap(bitmap: android.graphics.Bitmap?) {
        if (!directSurfaceMode && rendererStarted.get()) {
            renderer.updateSubtitleBitmap(bitmap)
        }
    }

    fun updatePgsSubtitle(
        bitmap: android.graphics.Bitmap?,
        position: Float,
        size: Float,
        bitmapHeight: Float,
    ) {
        if (!directSurfaceMode && rendererStarted.get()) {
            renderer.updatePgsSubtitle(bitmap, position, size, bitmapHeight)
        }
    }

    fun updateSubtitleSettings(settings: SubtitleSettings) {
        subtitleSettings = settings
        if (!directSurfaceMode && rendererStarted.get()) {
            renderer.updateSubtitleSettings(settings)
        }
    }

    fun updateColorAdjustments(
        hdrBrightness: Float,
        saturation: Float,
        contrast: Float,
        highNitsClip: Int,
    ) {
        if (!directSurfaceMode && rendererStarted.get()) {
            renderer.updateColorAdjustments(hdrBrightness, saturation, contrast, highNitsClip)
        }
    }

    fun captureDebugFrame(path: String) {
        if (!directSurfaceMode && rendererStarted.get()) {
            renderer.requestFrameCapture(path)
        }
    }

    fun selectEmbeddedSubtitle(
        enabled: Boolean,
        preferredIndex: Int = -1,
        preferredLanguage: String = "",
        preferredLabel: String = "",
        preferredFormat: String = "",
        bitmap: Boolean = false,
    ) {
        val request = EmbeddedSubtitleRequest(
            enabled = enabled,
            preferredIndex = preferredIndex,
            preferredLanguage = preferredLanguage,
            preferredLabel = preferredLabel,
            preferredFormat = preferredFormat,
            bitmap = bitmap,
        )
        mainHandler.post {
            if (released.get()) return@post
            embeddedSubtitleRequest = request
            val player = exoPlayer ?: return@post
            applyEmbeddedSubtitleSelection(player, player.currentTracks, request)
            if (!enabled) {
                listener.onEmbeddedSubtitle("")
            }
        }
    }

    fun retryAudio(positionMs: Long, playWhenReady: Boolean) {
        check(!released.get() && canRetryAudio)
        pendingAudioTrack = null
        pendingSeekRequest = -1L
        preparedNotified = false
        audioRetry.retry(checkNotNull(exoPlayer), positionMs, playWhenReady)
    }

    fun selectAudioTrack(index: Int, track: AudioTrack) {
        mainHandler.post {
            if (released.get()) return@post
            // GL setup and track discovery are asynchronous. Keep early requests
            // until the audio groups arrive, including a switch during prepare.
            pendingAudioTrack = index to track
            exoPlayer?.let { applyPendingAudioTrack(it, it.currentTracks) }
        }
    }

    private fun applyPendingAudioTrack(player: ExoPlayer, tracks: Tracks) {
        val (index, track) = pendingAudioTrack ?: return
        val audio = buildList {
            for (group in tracks.groups) {
                if (group.type != C.TRACK_TYPE_AUDIO) continue
                for (i in 0 until group.length) add(group to i)
            }
        }
        if (audio.isEmpty()) return
        pendingAudioTrack = null
        val formats = audio.mapIndexed { idx, (group, i) ->
            if (group.isTrackSupported(i)) group.getTrackFormat(i).decodedAudio(idx) else null
        }
        val chosen = matchAudioTrack(formats, index, track) ?: return
        val (group, i) = audio[chosen]
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, listOf(i)))
            .build()
        Log.i(TAG, "Selected audio track idx=$chosen channels=${group.getTrackFormat(i).channelCount}")
    }

    private fun notifyDiscoveredAudioTracks(tracks: Tracks) {
        var flatIndex = 0
        var selectedPosition = -1
        val discovered = buildList {
            for (group in tracks.groups) {
                if (group.type != C.TRACK_TYPE_AUDIO) continue
                for (i in 0 until group.length) {
                    val idx = flatIndex++
                    if (!group.isTrackSupported(i)) continue
                    val fmt = group.getTrackFormat(i)
                    if (group.isTrackSelected(i) && selectedPosition < 0) selectedPosition = size
                    add(fmt.decodedAudio(idx))
                }
            }
        }
        if (discovered.isNotEmpty() && selectedPosition >= 0) {
            listener.onAudioTracksDiscovered(discovered, selectedPosition)
        }
    }

    private fun applyEmbeddedSubtitleSelection(
        player: ExoPlayer,
        tracks: Tracks,
        request: EmbeddedSubtitleRequest,
    ) {
        val builder = player.trackSelectionParameters
            .buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !request.enabled)

        if (request.enabled) {
            val textGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
            if (textGroups.isNotEmpty()) {
                val flatTracks = buildList {
                    textGroups.forEach { group ->
                        for (i in 0 until group.length) {
                            add(Triple(group, i, group.getTrackFormat(i)))
                        }
                    }
                }
                val index = request.match(flatTracks.mapIndexed { i, (group, n, fmt) ->
                    if (!group.isTrackSupported(n)) return@mapIndexed null
                    // Media3 wraps parsed SRT and PGS in the same cue MIME and stores
                    // the original MIME in codecs. Do not use the NAS row as a stream ID.
                    val type = if (fmt.sampleMimeType == MimeTypes.APPLICATION_MEDIA3_CUES) {
                        fmt.codecs.orEmpty().substringBefore(' ')
                    } else fmt.sampleMimeType.orEmpty()
                    SubtitleTrack(i.toString(), fmt.label.orEmpty(), fmt.language.orEmpty(), type)
                })
                if (index == null) {
                    builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                    listener.onSubtitleUnavailable()
                } else {
                    val chosen = flatTracks[index]
                    builder.setOverrideForType(
                        TrackSelectionOverride(chosen.first.mediaTrackGroup, listOf(chosen.second)),
                    )
                    if (chosen.first.isTrackSelected(chosen.second)) {
                        val fmt = chosen.third
                        Log.d(TAG, "Active captions idx=$index lang=" + fmt.language +
                            " codec=" + (fmt.codecs ?: fmt.sampleMimeType))
                    }
                }
            }
        }
        player.trackSelectionParameters = builder.build()
    }

    fun play() {
        mainHandler.post {
            if (!released.get()) {
                exoPlayer?.playWhenReady = true
                exoPlayer?.play()
            }
        }
    }

    fun pause() {
        mainHandler.post {
            if (!released.get()) {
                exoPlayer?.pause()
            }
        }
    }

    fun seekTo(positionMs: Long, request: Long) {
        mainHandler.post {
            if (!released.get()) {
                val player = exoPlayer ?: return@post
                pendingSeekRequest = request
                if (rendererStarted.get() && player.currentPosition != positionMs) renderer.beginSeek()
                player.seekTo(positionMs.coerceAtLeast(0L))
                if (player.playbackState == Player.STATE_READY && pendingSeekRequest == request) {
                    pendingSeekRequest = -1L
                    listener.onSeekCompleted(request, player.currentPosition.coerceAtLeast(0L))
                }
            }
        }
    }

    fun setVolume(volume: Float) {
        mainHandler.post {
            if (!released.get()) {
                exoPlayer?.volume = volume.coerceIn(0f, 1f)
            }
        }
    }

    fun setPlaybackSpeed(speed: Float) {
        mainHandler.post {
            if (!released.get()) {
                audioRoute?.speed(speed.coerceIn(0.5f, 2f))
                if (rendererStarted.get()) renderer.playbackSpeed = speed.coerceIn(0.5f, 2f)
                exoPlayer?.playbackParameters = PlaybackParameters(speed.coerceIn(0.5f, 2.0f))
            }
        }
    }

    // Read on the same main looper as the playback progress poll.
    fun bufferedMs(): Long = exoPlayer?.totalBufferedDuration?.coerceAtLeast(0L) ?: 0L
    fun loading(): Boolean = exoPlayer?.isLoading == true

    fun getCurrentPosition(): Long {
        val player = exoPlayer ?: return 0L
        return if (Looper.myLooper() == Looper.getMainLooper()) {
            player.currentPosition.coerceAtLeast(0L)
        } else {
            0L
        }
    }

    fun getDuration(): Long {
        val player = exoPlayer ?: return 0L
        return if (Looper.myLooper() == Looper.getMainLooper()) {
            player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
        } else {
            0L
        }
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        runCatching { power?.removeThermalStatusListener(thermalListener) }
        power = null
        val releaseExo = Runnable {
            runCatching {
                exoPlayer?.stop()
                exoPlayer?.clearVideoSurface()
                exoPlayer?.release()
            }
            exoPlayer = null
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            releaseExo.run()
        } else {
            val latch = CountDownLatch(1)
            mainHandler.post {
                try {
                    releaseExo.run()
                } finally {
                    latch.countDown()
                }
            }
            latch.await(2, TimeUnit.SECONDS)
        }
        directOutputSurface = null
        if (rendererStarted.get()) {
            renderer.release()
        }
    }

    /**
     * Custom RenderersFactory:
     * 1. Enables FFmpeg audio extension (EXTENSION_RENDERER_MODE_ON) so E-AC-3 / DDP 5.1 /
     *    Atmos / AC-3 / DTS / TrueHD play seamlessly without NAS transcoding.
     * 2. Routes Dolby Vision Profile 8.1/8.4 streams through hardware 10-bit HEVC Main10
     *    base layer to prevent OES RPU highlight errors.
     * 3. Uses [HdrSafeMediaCodecVideoRenderer] to coordinate Qualcomm 10-bit hardware SDR
     *    tone-mapping vs GPU BT.2390/ACES tone-mapping with zero double-mapping and zero black dots.
     */
    private class CinemaRenderersFactory(
        private val route: AudioDecodeRoute?,
        context: Context,
        private val subtitleTimeUs: (Long) -> Long,
        private val lightSeek: AmbientSeekFence?,
        private val preserveSurfaceFrames: Boolean,
        private val sourceColorTransferHint: String,
        private val sourceBitDepthHint: Int,
        private val onToneMapResolved: (ToneMapMode, String) -> Unit,
    ) : DefaultRenderersFactory(context) {
        private val output = SurroundPreview.Output()
        init {
            setExtensionRendererMode(EXTENSION_RENDERER_MODE_ON)
            setEnableDecoderFallback(true)
            setMediaCodecSelector(
                MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
                    if (mimeType.equals(MimeTypes.VIDEO_DOLBY_VISION, ignoreCase = true)) {
                        val hevcDecoders = MediaCodecSelector.DEFAULT.getDecoderInfos(
                            MimeTypes.VIDEO_H265,
                            requiresSecureDecoder,
                            requiresTunnelingDecoder,
                        )
                        if (hevcDecoders.isNotEmpty()) {
                            Log.i(TAG, "Routing Dolby Vision stream to hardware 10-bit HEVC HDR10 base layer")
                            return@MediaCodecSelector hevcDecoders
                        }
                    }
                    MediaCodecSelector.DEFAULT.getDecoderInfos(
                        mimeType,
                        requiresSecureDecoder,
                        requiresTunnelingDecoder,
                    )
                },
            )
        }

        // Shift only Media3's embedded text/PGS clock. Audio and video keep the
        // original media clock, including during seeks and speed changes.
        override fun buildTextRenderers(
            context: Context,
            output: TextOutput,
            outputLooper: Looper,
            extensionRendererMode: Int,
            out: ArrayList<Renderer>,
        ) {
            val first = out.size
            super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, out)
            for (i in first until out.size) {
                out[i] = object : ForwardingRenderer(out[i]) {
                    override fun resetPosition(positionUs: Long) {
                        super.resetPosition(subtitleTimeUs(positionUs))
                    }

                    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
                        super.render(subtitleTimeUs(positionUs), elapsedRealtimeUs)
                    }
                }
            }
        }

        override fun buildAudioRenderers(
            context: Context,
            extensionRendererMode: Int,
            mediaCodecSelector: MediaCodecSelector,
            enableDecoderFallback: Boolean,
            audioSink: AudioSink,
            eventHandler: Handler,
            eventListener: AudioRendererEventListener,
            out: ArrayList<Renderer>,
        ) {
            val first = out.size
            super.buildAudioRenderers(
                context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback,
                audioSink, eventHandler, eventListener, out,
            )
            if (route?.orbit == true) {
                // A raw stream normally bypasses decoders. Prefer the PCM renderer
                // for this asset only. The stock renderer remains for same-track retry.
                out.add(first, OrbitPcmRenderer(eventHandler, eventListener, audioSink, output, route))
                return
            }
            val index = out.indexOfFirst { it is FfmpegAudioRenderer }
            if (index < 0) return
            // One FFmpeg slot preserves the original track groups, order and default choice.
            val original = out[index] as FfmpegAudioRenderer
            val selected = if (route != null) {
                GuardedDtsRenderer(eventHandler, eventListener, audioSink, output, StockAudioDecoder(original), route::decoder)
            } else original
            out[index] = DtsCoreRenderer(selected, route)
        }

        override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioTrackPlaybackParams: Boolean,
        ): AudioSink = DefaultAudioSink.Builder(context)
            .apply {
                if (route != null) setAudioTrackProvider { config, attributes, session ->
                    val actual = if (route.processing) {
                        androidx.media3.common.AudioAttributes.Builder()
                            .setContentType(attributes.contentType).setUsage(attributes.usage)
                            .setAllowedCapturePolicy(attributes.allowedCapturePolicy).setFlags(attributes.flags)
                            .setSpatializationBehavior(C.SPATIALIZATION_BEHAVIOR_NEVER).build()
                    } else attributes
                    DefaultAudioSink.AudioTrackProvider.DEFAULT.getAudioTrack(config, actual, session)
                        .also(output::bind)
                }
            }
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            // The headset's ~320 ms PCM queue can run dry during video decode
            // stalls. Keep up to Media3's normal 750 ms maximum ready to play.
            .setAudioTrackBufferSizeProvider(
                DefaultAudioTrackBufferSizeProvider.Builder().setMinPcmBufferDurationUs(750_000).build(),
            )
            .setAudioProcessors(arrayOf(HeadsetDownmixAudioProcessor()))
            .build()

        override fun buildVideoRenderers(
            context: Context,
            extensionRendererMode: Int,
            mediaCodecSelector: MediaCodecSelector,
            enableDecoderFallback: Boolean,
            eventHandler: Handler,
            eventListener: VideoRendererEventListener,
            allowedVideoJoiningTimeMs: Long,
            out: ArrayList<Renderer>,
        ) {
            out.add(
                HdrSafeMediaCodecVideoRenderer(
                    context = context,
                    lightSeek = lightSeek,
                    preserveSurfaceFrames = preserveSurfaceFrames,
                    codecAdapterFactory = codecAdapterFactory,
                    mediaCodecSelector = mediaCodecSelector,
                    allowedJoiningTimeMs = allowedVideoJoiningTimeMs,
                    enableDecoderFallback = enableDecoderFallback,
                    eventHandler = eventHandler,
                    eventListener = eventListener,
                    sourceColorTransferHint = sourceColorTransferHint,
                    sourceBitDepthHint = sourceBitDepthHint,
                    onToneMapResolved = onToneMapResolved,
                ),
            )
        }
    }

    private class HdrSafeMediaCodecVideoRenderer(
        context: Context,
        private val lightSeek: AmbientSeekFence?,
        private val preserveSurfaceFrames: Boolean,
        codecAdapterFactory: MediaCodecAdapter.Factory,
        mediaCodecSelector: MediaCodecSelector,
        allowedJoiningTimeMs: Long,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        private val sourceColorTransferHint: String,
        private val sourceBitDepthHint: Int,
        private val onToneMapResolved: (ToneMapMode, String) -> Unit,
    ) : MediaCodecVideoRenderer(
        context,
        codecAdapterFactory,
        mediaCodecSelector,
        allowedJoiningTimeMs,
        enableDecoderFallback,
        eventHandler,
        eventListener,
        DefaultRenderersFactory.MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY,
    ) {
        override fun onPositionReset(positionUs: Long, joining: Boolean) {
            super.onPositionReset(positionUs, joining)
            lightSeek?.codecReset()
        }

        override fun renderOutputBufferV21(
            codec: MediaCodecAdapter, index: Int, presentationTimeUs: Long, releaseTimeNs: Long,
        ) {
            lightSeek?.releasing(presentationTimeUs, releaseTimeNs)
            super.renderOutputBufferV21(codec, index, presentationTimeUs, releaseTimeNs)
        }

        private var requestedHardwareSdr = false
        private var inputWasHdr = false

        override fun getMediaFormat(
            format: Format,
            codecMimeType: String,
            codecMaxValues: CodecMaxValues,
            codecOperatingRate: Float,
            deviceNeedsNoPostProcessWorkaround: Boolean,
            tunnelingAudioSessionId: Int,
        ): MediaFormat {
            val mediaFormat = super.getMediaFormat(
                format,
                codecMimeType,
                codecMaxValues,
                codecOperatingRate,
                deviceNeedsNoPostProcessWorkaround,
                tunnelingAudioSessionId,
            )
            // Keep Qualcomm VPU at real-time priority for smooth 60fps 8K VR180/4K pacing.
            mediaFormat.setInteger(MediaFormat.KEY_PRIORITY, 0)
            // Preserve the existing frame delivery policy for the flat GL output surface.
            if (preserveSurfaceFrames) {
                mediaFormat.setInteger(MediaFormat.KEY_ALLOW_FRAME_DROP, 0)
            }
            val transfer = format.colorInfo?.colorTransfer ?: Format.NO_VALUE
            val isPq = transfer == C.COLOR_TRANSFER_ST2084 ||
                sourceColorTransferHint.equals("smpte2084", ignoreCase = true)
            val isHlg = transfer == C.COLOR_TRANSFER_HLG ||
                sourceColorTransferHint.equals("arib-std-b67", ignoreCase = true)
            inputWasHdr = isPq || isHlg

            if (inputWasHdr) {
                // Request Qualcomm VPU internal 10-bit hardware HDR->SDR tone-mapping (API 33+).
                // If hardware honors it, onOutputFormatChanged reports COLOR_TRANSFER_SDR_VIDEO;
                // if not, our GPU shader activates highp BT.2390/ACES tone-mapping automatically.
                mediaFormat.setInteger(
                    MediaFormat.KEY_COLOR_TRANSFER_REQUEST,
                    MediaFormat.COLOR_TRANSFER_SDR_VIDEO,
                )
                requestedHardwareSdr = true
                Log.i(
                    TAG,
                    "HDR stream detected (pq=$isPq hlg=$isHlg bit=$sourceBitDepthHint): " +
                        "requested HW 10-bit HDR->SDR tone-mapping",
                )
            } else {
                requestedHardwareSdr = false
            }
            return mediaFormat
        }

        override fun onOutputFormatChanged(format: Format, mediaFormat: MediaFormat?) {
            super.onOutputFormatChanged(format, mediaFormat)
            val outTransfer = if (mediaFormat != null && mediaFormat.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
                mediaFormat.getInteger(MediaFormat.KEY_COLOR_TRANSFER)
            } else {
                -1
            }
            val outStandard = if (mediaFormat != null && mediaFormat.containsKey(MediaFormat.KEY_COLOR_STANDARD)) {
                mediaFormat.getInteger(MediaFormat.KEY_COLOR_STANDARD)
            } else {
                -1
            }

            val formatTransfer = format.colorInfo?.colorTransfer ?: Format.NO_VALUE
            val (mode, desc) = when {
                outTransfer == MediaFormat.COLOR_TRANSFER_ST2084 ->
                    ToneMapMode.PQ_BT2020 to "GPU BT.2390 色彩映射 (PQ HDR10)"
                outTransfer == MediaFormat.COLOR_TRANSFER_HLG ->
                    ToneMapMode.HLG_BT2020 to "GPU BT.2390 色彩映射 (HLG)"
                outTransfer == MediaFormat.COLOR_TRANSFER_SDR_VIDEO && inputWasHdr ->
                    ToneMapMode.NONE to "高通 10-bit 硬件 HDR→SDR"
                outTransfer == MediaFormat.COLOR_TRANSFER_SDR_VIDEO ->
                    ToneMapMode.NONE to "原生 SDR 直出"
                // Fallback when MediaFormat omits KEY_COLOR_TRANSFER:
                formatTransfer == C.COLOR_TRANSFER_ST2084 && !requestedHardwareSdr ->
                    ToneMapMode.PQ_BT2020 to "GPU BT.2390 色彩映射 (PQ HDR10)"
                formatTransfer == C.COLOR_TRANSFER_HLG && !requestedHardwareSdr ->
                    ToneMapMode.HLG_BT2020 to "GPU BT.2390 色彩映射 (HLG)"
                inputWasHdr ->
                    ToneMapMode.NONE to "高通 10-bit 硬件 HDR→SDR"
                else ->
                    ToneMapMode.NONE to "原生 SDR 直出"
            }

            Log.i(
                TAG,
                "Resolved color pipeline: outTransfer=$outTransfer outStandard=$outStandard " +
                    "fmtTransfer=$formatTransfer hwSdrReq=$requestedHardwareSdr -> mode=$mode ($desc)",
            )
            onToneMapResolved(mode, desc)
        }
    }

    companion object {
        private const val TAG = "Cinema4KEngine"
    }
}
