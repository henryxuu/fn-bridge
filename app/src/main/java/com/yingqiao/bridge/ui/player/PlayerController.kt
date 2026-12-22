package com.yingqiao.bridge.ui.player

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.media3.datasource.DataSource
import com.pico.spatial.core.ecs.video.CypressMediaPlayer
import com.pico.spatial.core.ecs.video.CypressMediaPlayerCallback
import com.pico.spatial.core.ecs.video.CypressMediaPlayerErrorCode
import com.yingqiao.bridge.data.local.ConfigStore
import com.yingqiao.bridge.data.remote.FntvApi
import com.yingqiao.bridge.data.remote.FntvOkHttpDataSource
import com.yingqiao.bridge.data.remote.LocalPlaybackProxy
import com.yingqiao.bridge.data.remote.PlaybackWindow
import com.yingqiao.bridge.data.remote.StreamRoute
import com.yingqiao.bridge.data.remote.WindowedSource
import com.yingqiao.bridge.data.repository.MediaRepository
import com.yingqiao.bridge.data.repository.PlaybackPlan
import com.yingqiao.bridge.data.repository.UpdatedHistoryFile
import com.yingqiao.bridge.data.repository.LocalDemo
import com.yingqiao.bridge.data.download.OfflineMedia
import com.yingqiao.bridge.data.progress.ResumeConflict
import com.yingqiao.bridge.data.progress.CachedProgress
import kotlinx.coroutines.CompletableDeferred
import com.yingqiao.bridge.data.download.OFFLINE_UNAVAILABLE
import com.yingqiao.bridge.data.download.OfflineOpenException
import com.yingqiao.bridge.platform.AppGraph
import com.yingqiao.bridge.domain.model.AccountConfig
import com.yingqiao.bridge.domain.model.StereoMode
import com.yingqiao.bridge.domain.model.SubtitleCue
import com.yingqiao.bridge.domain.model.SubtitleSettings
import com.yingqiao.bridge.domain.model.SubtitleTrack
import com.yingqiao.bridge.domain.model.VideoFormat
import com.yingqiao.bridge.domain.model.CinemaSettings
import com.yingqiao.bridge.domain.model.CinemaRoom
import com.yingqiao.bridge.domain.model.VrHudPosition
import com.yingqiao.bridge.domain.model.VrProjectionType
import com.yingqiao.bridge.domain.usecase.SubtitleParser
import com.yingqiao.bridge.domain.usecase.playbackStartMs
import com.yingqiao.bridge.ui.player.stereo2d3d.AmbientLightSample
import com.yingqiao.bridge.ui.player.stereo2d3d.LOCAL_AUDIO_GUID_PREFIX
import com.yingqiao.bridge.ui.player.stereo2d3d.playableAudioTracks
import com.yingqiao.bridge.ui.player.stereo2d3d.PlaybackAudioInfo
import com.yingqiao.bridge.ui.player.stereo2d3d.PlaybackErrorInfo
import com.yingqiao.bridge.ui.player.stereo2d3d.OfflinePlaybackFailure
import com.yingqiao.bridge.ui.player.stereo2d3d.PlaybackErrorKind
import com.yingqiao.bridge.ui.player.stereo2d3d.Stereo2D3DPlaybackEngine
import com.yingqiao.bridge.ui.player.stereo2d3d.Stereo2D3DPlaybackListener
import com.yingqiao.bridge.ui.player.stereo2d3d.SurroundPreview
import com.yingqiao.bridge.ui.player.stereo2d3d.CachedAudioGate
import com.yingqiao.bridge.ui.player.stereo2d3d.SurroundVisit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class PlayerPhase {
    IDLE,
    LOADING,
    PREPARED,
    PLAYING,
    PAUSED,
    ENDED,
    ERROR,
}

enum class PlayerPanel {
    CONTROLS,
    SETTINGS,
    CINEMA,
    EPISODES,
    SUBTITLES,
    SOURCES,
}

/**
 * High-frequency playback timeline state isolated from [PlayerUiState] so
 * 2.5Hz position polling only recomposes timeline/progress UI and never wakes up
 * window constraints, video surfaces, or action toolbars.
 */
data class PlayerProgressState(
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val canSkipIntro: Boolean = false,
    val canSkipOutro: Boolean = false,
)

data class PlayerUiState(
    val phase: PlayerPhase = PlayerPhase.IDLE,
    val plan: PlaybackPlan? = null,
    val formatSelection: VideoFormat = VideoFormat.AUTO,
    val playing: Boolean = false,
    val volume: Float = 0.7f,
    val brightness: Float = 1.0f,
    val hdrBrightness: Float = 0.5f,
    val videoSaturation: Float = 0.5f,
    val videoContrast: Float = 0.5f,
    val highNitsClip: Int = 0,
    val speed: Float = 1.0f,
    val error: String? = null,
    val canRetryAudio: Boolean = false,
    val canRetryOnline: Boolean = false,
    val subtitleText: String = "",
    val subtitleBitmap: android.graphics.Bitmap? = null,
    val subtitleBitmapPosition: Float = 0f,
    val subtitleBitmapSize: Float = 0f,
    val subtitleBitmapHeight: Float = 0f,
    val subtitleSettings: SubtitleSettings = SubtitleSettings(),
    val subtitleTracks: List<SubtitleTrack> = emptyList(),
    val selectedSubtitleGuid: String? = null,
    val subtitlesDisabled: Boolean = false,
    val subtitleUnavailable: Boolean = false,
    val audioTracks: List<com.yingqiao.bridge.domain.model.AudioTrack> = emptyList(),
    val selectedAudioGuid: String? = null,
    val panel: PlayerPanel = PlayerPanel.CONTROLS,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val endedWithNext: Boolean = false,
    val vrFov: Float = 180f,
    val vrScreenDistance: Float = 20f,
    val vrProjection: VrProjectionType = VrProjectionType.ERP,
    val vrHudPosition: VrHudPosition = VrHudPosition.Home,
    val cinemaMode: Boolean = false,
    val cinema: CinemaSettings = CinemaSettings(),
    val virtualSurroundAuto: Boolean = true,
    val recenterRequest: Int = 0,
    val autoSkip: Boolean = true,
    val colorPipelineLabel: String = "",
    val videoDecoderName: String = "",
    val audioDecoderName: String = "",
    val playbackAudio: PlaybackAudioInfo = PlaybackAudioInfo(),
    val locked: Boolean = false,
    val backendGeneration: Int = 0,
) {
    // Only the viewer's selection carries over to a new source. Detection belongs to its plan.
    val format: VideoFormat
        get() = if (formatSelection == VideoFormat.AUTO) plan?.format ?: VideoFormat.AUTO else formatSelection

    internal val canSelectSource: Boolean
        get() {
            val current = plan ?: return false
            val count = if (current.sourceOptions.isEmpty()) current.videoTracks.size else current.sourceOptions.size
            return !current.isOffline && count > 1
        }

    /** Direct surfaces bypass color processing and light sampling. */
    internal val supportsVideoEffects: Boolean
        get() = plan != null && usesCinemaEngine && !effectiveFormat().isImmersive

    // A closing Stage may remain attached briefly after returning to the window.
    internal val wantsCinemaLight: Boolean
        get() = cinemaMode && supportsVideoEffects && cinema.light.gain > 0f

    /** True when playback runs on our Media3 ExoPlayer engine (flat GPU cinema OR zero-copy 8K VR). */
    val usesCinemaEngine: Boolean
        get() = effectiveFormat() != VideoFormat.MV_HEVC_3D

    /** Only the host and its transient controls change during a cinema handoff. */
    internal fun withCinemaMode(enabled: Boolean): PlayerUiState =
        if (cinemaMode == enabled || (enabled && effectiveFormat().isImmersive)) this
        else copy(cinemaMode = enabled, panel = PlayerPanel.CONTROLS, cinema = cinema.copy(elevation = 0))

    internal fun clearDecoderInfo(): PlayerUiState =
        copy(videoDecoderName = "", audioDecoderName = "", playbackAudio = PlaybackAudioInfo())

    /** True when playback should run inside the unbounded Full-Space Stage. */
    val shouldUseStage: Boolean
        get() = cinemaMode || effectiveFormat().isImmersive
}

/**
 * Shared between the planar window and the immersive Stage.
 * [Stereo2D3DPlaybackEngine] handles flat and native stereo video, and renders
 * VR180/VR360 directly to a surface. MV-HEVC uses [CypressMediaPlayer].
 */
class PlayerController internal constructor(
    context: Context,
    private val repository: MediaRepository,
    private val configStore: ConfigStore,
    private val proxy: LocalPlaybackProxy,
    private val cachedProgress: CachedProgress? = null,
    private val openDownload: (String, String?, String?, Boolean) -> PlaybackPlan = OfflineMedia::plan,
    private val localSubtitle: (String, String) -> String? = OfflineMedia::readSubtitle,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prompt = MutableStateFlow<ResumeConflict?>(null)
    internal val resumePrompt = prompt.asStateFlow()
    private var answer: CompletableDeferred<Boolean>? = null

    internal fun chooseResume(conflict: ResumeConflict, useLocal: Boolean) {
        if (prompt.value === conflict) answer?.complete(useLocal)
    }

    private suspend fun askResume(conflict: ResumeConflict): Boolean {
        val reply = CompletableDeferred<Boolean>()
        answer = reply
        prompt.value = conflict
        try {
            return reply.await()
        } finally {
            if (answer === reply) {
                prompt.value = null
                answer = null
            }
        }
    }

    private val reports = OnlinePlaybackReports(scope, SystemClock::elapsedRealtime) { AppGraph.posters?.namespace }
    private var playbackOwner: String? = null
    private var lastOnlineReport: Job? = null

    internal fun recentOnlinePosition(guid: String, file: String = "") = reports.recentPosition(guid, file)

    private fun buildPersistedState(): PlayerUiState = PlayerUiState(
        volume = configStore.getPlayerVolume(),
        brightness = configStore.getPlayerBrightness(),
        hdrBrightness = configStore.getHdrBrightness(),
        videoSaturation = configStore.getVideoSaturation(),
        videoContrast = configStore.getVideoContrast(),
        highNitsClip = configStore.getHighNitsClip(),
        subtitleSettings = configStore.getSubtitleSettings(),
        cinema = configStore.getCinemaSettings(),
        virtualSurroundAuto = configStore.virtualSurroundAuto,
        vrFov = configStore.getVrFov(),
        vrScreenDistance = configStore.getVrScreenDistance(),
        vrHudPosition = configStore.getVrHudPosition(),
        autoSkip = configStore.getAutoSkip(),
    )

    private val _state = MutableStateFlow(buildPersistedState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    init {
        // Clear a stale global format left by an older build or a previous
        // VR/SBS override so the next movie auto-detects its own layout.
        if (configStore.getPreferredFormat() != VideoFormat.AUTO.name) {
            configStore.setPreferredFormat(VideoFormat.AUTO.name)
        }
    }

    private val _progress = MutableStateFlow(PlayerProgressState())
    val progress: StateFlow<PlayerProgressState> = _progress.asStateFlow()

    private val _ambientLight = MutableStateFlow(AmbientLightSample())
    val ambientLight: StateFlow<AmbientLightSample> = _ambientLight.asStateFlow()


    @Volatile
    var player: CypressMediaPlayer? = null
        private set

    @Volatile
    internal var stereoEngine: Stereo2D3DPlaybackEngine? = null
        private set

    private val attachedSurfaces = PlayerSurfaces()
    private var prepared = false
    private var startPositionMs = 0L
    private var pollJob: Job? = null
    private var episodeJob: Job? = null
    private var onlineRetryJob: Job? = null
    private var onlineRetry: VerifiedRetry? = null
    private var prepareJob: Job? = null
    private var lastReportedSec = 0
    private var lastReportAt = 0L
    private var lastEnabledSubtitleGuid: String? = null
    private var proxyUrl: String? = null
    private var directRoute: StateFlow<StreamRoute.Path?>? = null
    internal fun openedRoute() = directRoute ?: proxyUrl?.let { proxy.openedRoute(it) }
    private var readAhead: WindowedSource? = null
    internal fun windowInfo() = readAhead?.info()
    private fun clearPriority() {
        if (AppGraph.isInitialized()) AppGraph.downloadManager.traffic.prioritizePlayback(false)
    }
    private var generation = 0
    private var pendingSubtitleQuery: String? = null
    private var subtitlePlan: PlaybackPlan? = null
    private var subtitleSegments: List<HlsSubtitleSegment> = emptyList()
    private val subtitleSegmentCues = mutableMapOf<Long, List<SubtitleCue>>()
    private val subtitlePending = mutableSetOf<Long>()
    private val subtitleRetryAfterMs = mutableMapOf<Long, Long>()
    private val subtitleSegmentJobs = mutableMapOf<Long, Job>()
    private var subtitleLoadJob: Job? = null
    private var staticSubtitleCues: List<SubtitleCue> = emptyList()
    private var audioDecoderIds = emptyMap<String, String>()
    private var surroundLayout: String? = null
    // Same movie/track recovery survives surface and decoder recreation, never another visit.
    private val surroundVisits = mutableMapOf<Pair<String, String>, SurroundVisit>()
    private var embeddedSubtitleActive = false
    private var subtitleGeneration = 0
    private val seek = PlaybackSeek()
    private val playback = PlaybackIntent()
    private var allowOpeningSkip = false
    // Only used by the debug intent to check a local file without changing watch history.
    private var previewingOffline = false
    private var directPlayFallbackAttempted = false
    private var hlsUpgradeAttempted = false
    private var lastRequestedItemGuid: String? = null
    private var transcodeRecoveryCount = 0
    private var lastTranscodeRecoveryAtMs = 0L
    // A demo can be LOADING or failing before a plan is visible. Keep writes isolated
    // for the entire request and restore the unmute target as well as persisted values.
    private var preDemoUnmute: Float? = null
    private val inDemo get() = preDemoUnmute != null
    private val personalSettings get() = configStore.takeUnless { inDemo }

    private fun leaveDemo() {
        lastNonZeroVolume = preDemoUnmute ?: return
        preDemoUnmute = null
    }

    private var lastNonZeroVolume = configStore.getPlayerVolume().takeIf { it > 0.02f } ?: 0.7f
    private val releasing = AtomicBoolean(false)
    private var subtitleBitmapJob: Job? = null
    private var lastSubtitleBitmapText: String? = null
    private var lastSubtitleFontScale = 1f
    private var lastSubtitleBitmapGeneration: Int = -1
    private var lastPgsBitmap: android.graphics.Bitmap? = null
    private var lastPgsPosition: Float = 0f
    private var lastPgsSize: Float = 0f
    private var lastPgsHeight: Float = 0f
    @Volatile
    var debugFrameCapturePath: String? = null

    init {
        scope.launch {
            state.collect { current ->
                val pgs = current.subtitleBitmap
                val pgsChanged = pgs !== lastPgsBitmap ||
                    current.subtitleBitmapPosition != lastPgsPosition ||
                    current.subtitleBitmapSize != lastPgsSize ||
                    current.subtitleBitmapHeight != lastPgsHeight ||
                    current.backendGeneration != lastSubtitleBitmapGeneration
                val textChanged = current.subtitleText != lastSubtitleBitmapText ||
                    (pgs == null && current.subtitleSettings.fontScale != lastSubtitleFontScale) ||
                    current.backendGeneration != lastSubtitleBitmapGeneration
                if (!pgsChanged && !textChanged) return@collect

                lastSubtitleBitmapText = current.subtitleText
                lastSubtitleFontScale = current.subtitleSettings.fontScale
                lastSubtitleBitmapGeneration = current.backendGeneration
                if (pgs != null) {
                    lastPgsBitmap = pgs
                    lastPgsPosition = current.subtitleBitmapPosition
                    lastPgsSize = current.subtitleBitmapSize
                    lastPgsHeight = current.subtitleBitmapHeight
                    refreshPgsSubtitle(
                        pgs,
                        current.subtitleBitmapPosition,
                        current.subtitleBitmapSize,
                        current.subtitleBitmapHeight,
                    )
                } else {
                    if (lastPgsBitmap != null) {
                        lastPgsBitmap = null
                        lastPgsPosition = 0f
                        lastPgsSize = 0f
                        lastPgsHeight = 0f
                        stereoEngine?.updatePgsSubtitle(null, 0f, 0f, 0f)
                        stereoEngine?.updateSubtitleBitmap(null)
                    }
                    if (textChanged) {
                        refreshSubtitleBitmap(current.subtitleText, current.subtitleSettings.fontScale)
                    }
                }
            }
        }
    }

    private fun refreshPgsSubtitle(
        bitmap: android.graphics.Bitmap,
        position: Float,
        size: Float,
        bitmapHeight: Float,
    ) {
        subtitleBitmapJob?.cancel()
        subtitleBitmapJob = null
        val engine = stereoEngine ?: return
        engine.updateSubtitleBitmap(null)
        engine.updatePgsSubtitle(bitmap, position, size, bitmapHeight)
    }

    private fun refreshSubtitleBitmap(text: String, fontScale: Float) {
        subtitleBitmapJob?.cancel()
        val engine = stereoEngine
        if (text.isBlank() || engine == null) {
            subtitleBitmapJob = null
            engine?.updateSubtitleBitmap(null)
            return
        }
        subtitleBitmapJob = scope.launch {
            val bitmap = withContext(Dispatchers.Default) {
                runCatching { SubtitleBitmapFactory.create(text, fontScale) }.getOrNull()
            }
            if (bitmap == null) return@launch
            if (stereoEngine === engine) engine.updateSubtitleBitmap(bitmap)
        }
    }

    fun play(
        itemGuid: String,
        sourceIndex: Int = -1,
        startPositionSec: Int? = null,
        preferredFormat: VideoFormat? = null,
        subtitleGuid: String? = null,
        autoSubtitleQuery: String? = null,
        autoSubtitle: Boolean = true,
        audioGuid: String? = null,
        forceCompatibleTranscode: Boolean = false,
        preserveTranscodeRecovery: Boolean = false,
        previewOffline: Boolean = false,
        demo: LocalDemo? = null,
        sourceMediaGuid: String = "",
        bypassCache: Boolean = false,
        fromHistoryCard: Boolean = false,
    ) {
        // Preserve the source when the player reopens the same clip to change format.
        val sample = demo ?: _state.value.plan?.takeIf { it.itemGuid == itemGuid }?.demo
        val demoRequest = sample != null || LocalDemo.owns(itemGuid)
        val previousPlan = _state.value.plan?.takeIf {
            it.itemGuid == itemGuid || (!it.isOffline && it.playInfo.guid == itemGuid)
        }
        val replacing = previousPlan != null
        // A refresh may reorder files between choosing a version and reopening the stream.
        val requestedMediaGuid = sourceMediaGuid.ifBlank {
            previousPlan?.videoTracks?.getOrNull(sourceIndex)?.mediaGuid.orEmpty()
        }
        // A transcode/track reopen of this same file must also skip the failing copy.
        val retry = onlineRetry?.takeIf {
            (bypassCache || replacing) && itemGuid == it.target.itemGuid && requestedMediaGuid == it.target.fileGuid
        }
        if (bypassCache && retry == null) return
        val previousMs = _progress.value.positionMs
        val initialSec = if (replacing) (previousMs / 1000L).toInt() else startPositionSec
        playback.open(replacing)
        if (!replacing) {
            surroundVisits.clear()
            previewingOffline = previewOffline && AppGraph.debugBuild && itemGuid.startsWith(OfflineMedia.PREFIX)
            if (previewingOffline) playback.pause()
        }
        allowOpeningSkip = !replacing && !previewingOffline && !bypassCache
        audioDecoderIds = emptyMap()
        pendingSubtitleQuery = autoSubtitleQuery
        if (lastRequestedItemGuid != itemGuid) {
            lastEnabledSubtitleGuid = null
        }
        lastRequestedItemGuid = itemGuid
        prepareJob?.cancel()
        val currentGeneration = ++generation
        if (!forceCompatibleTranscode) {
            directPlayFallbackAttempted = false
            hlsUpgradeAttempted = false
        }
        if (!preserveTranscodeRecovery) {
            transcodeRecoveryCount = 0
            lastTranscodeRecoveryAtMs = 0L
        }
        releasePlayer()
        if ((inDemo || demoRequest) && (!replacing || inDemo != demoRequest)) {
            leaveDemo()
            _state.value = buildPersistedState()
            if (demoRequest) preDemoUnmute = lastNonZeroVolume
        }
        onlineRetry = retry
        playbackOwner = AppGraph.posters?.namespace
        // Opening a new item must always re-detect its format. The previous
        // item's VR/SBS override is only reused when the caller passes it
        // explicitly (next episode, source or subtitle switch).
        val requestedFormat = preferredFormat ?: VideoFormat.AUTO
        lastReportedSec = -1
        lastReportAt = 0L
        seek.reset()
        _progress.value = PlayerProgressState()
        _state.value = _state.value.copy(
            phase = PlayerPhase.LOADING,
            plan = null,
            playing = false,
            error = null,
            canRetryAudio = false,
            canRetryOnline = false,
            subtitleText = "",
            subtitleBitmap = null,
            subtitleBitmapPosition = 0f,
            subtitleBitmapSize = 0f,
            subtitleBitmapHeight = 0f,
            subtitleTracks = emptyList(),
            subtitleUnavailable = false,
            selectedSubtitleGuid = subtitleGuid,
            subtitlesDisabled = !autoSubtitle && subtitleGuid.isNullOrBlank(),
            audioTracks = emptyList(),
            selectedAudioGuid = audioGuid.orEmpty(),
            panel = PlayerPanel.CONTROLS,
            locked = false,
            endedWithNext = false,
            videoWidth = 0,
            videoHeight = 0,
            colorPipelineLabel = "",
            formatSelection = requestedFormat,
        )
        prepareJob = scope.launch {
            var actualItem = itemGuid
            var failedCachePosition: Int? = null
            var openingCache = false
            try {
                // A queued stop/seek must reach disk before a rapid return to this title.
                val resume = if (!replacing && !demoRequest && !previewingOffline &&
                    !bypassCache && !forceCompatibleTranscode && cachedProgress != null) {
                    withContext(cachedProgress.writer) { cachedProgress.target(itemGuid, requestedMediaGuid) }
                } else null
                if (resume?.cacheId != null) actualItem = OfflineMedia.PREFIX + resume.cacheId
                val requestedSec = if (resume == null) initialSec else {
                    val position = checkNotNull(cachedProgress).resume(resume, ::askResume)
                    check(playbackOwner == AppGraph.posters?.namespace) { "登录已变化，请重新打开影片" }
                    if (position > 0) allowOpeningSkip = false
                    position
                }
                val recentPositions = if (requestedSec == null && !demoRequest &&
                    !actualItem.startsWith(OfflineMedia.PREFIX)) reports.recentPositions(itemGuid) else emptyMap()
                val resolution = withContext(Dispatchers.IO) {
                    check(retry == null || retry.active()) { "无法确认原片，请返回后重试" }
                    if (demoRequest) {
                        check(sample != null && LocalDemo.owns(itemGuid))
                        check(sample.fromLibrary == (AppGraph.currentAccount() != null))
                        if (itemGuid == LocalDemo.ORBIT_ID) sample.orbitPlan()
                        else sample.plan(audioGuid, subtitleGuid, autoSubtitle)
                    } else if (actualItem.startsWith(OfflineMedia.PREFIX)) {
                        openingCache = true
                        failedCachePosition = requestedSec
                        openDownload(actualItem, audioGuid, subtitleGuid, autoSubtitle)
                    } else repository.resolvePlayback(
                        itemGuid = itemGuid,
                        sourceIndex = sourceIndex,
                        sourceMediaGuid = resume?.mark?.key?.file ?: requestedMediaGuid,
                        preferredFormat = requestedFormat,
                        subtitleGuid = subtitleGuid.orEmpty(),
                        audioGuid = audioGuid.orEmpty(),
                        autoSubtitle = autoSubtitle,
                        forceCompatibleTranscode = forceCompatibleTranscode,
                        startTimestampSec = requestedSec ?: MediaRepository.RESUME_FROM_HISTORY,
                        recentPositions = recentPositions,
                        fromHistoryCard = fromHistoryCard && resume == null && !replacing && retry == null,
                    )
                }
                if (currentGeneration != generation) return@launch
                val plan = when (resolution) {
                    is PlaybackPlan -> resolution
                    is UpdatedHistoryFile -> {
                        check(playbackOwner == AppGraph.posters?.namespace) { "登录已变化，请重新打开影片" }
                        // Re-enter exactly once as a strict file request, before opening
                        // an online stream. The corrected file may have a local copy or pending seek.
                        play(itemGuid, sourceMediaGuid = resolution.mediaGuid)
                        return@launch
                    }
                }
                if (retry != null && (!retry.active() || !retry.target.matches(plan))) {
                    plan.playLink?.let { link ->
                        scope.launch(Dispatchers.IO) {
                            if (AppGraph.authRepository.currentApi() === retry.api) runCatching { repository.releasePlayback(link) }
                        }
                    }
                    error("无法确认原片，请返回后重试")
                }
                val resolvedFormat = if (requestedFormat == VideoFormat.AUTO) plan.format else requestedFormat
                val useExoEngine = resolvedFormat != VideoFormat.MV_HEVC_3D
                val directVrMode = resolvedFormat.isImmersive
                val isHls = plan.target.isHlsStream
                // Direct Play on ExoPlayer connects straight to the NAS/cloud via
                // pooled Keep-Alive OkHttp (zero loopback hop). HLS transcode and
                // CypressMediaPlayer (MV-HEVC) use the Keep-Alive loopback proxy.
                val needsLocalProxy = (!useExoEngine || isHls) && !plan.isOffline
                val registeredUrl = if (needsLocalProxy) {
                    withContext(Dispatchers.IO) {
                        proxy.register(plan.target, plan.fallbackTarget)
                    }
                } else {
                    plan.target.url
                }
                if (currentGeneration != generation) {
                    if (needsLocalProxy) runCatching { proxy.unregister(registeredUrl) }
                    return@launch
                }
                proxyUrl = if (needsLocalProxy) registeredUrl else null
                prepared = false
                val requestedMs = when {
                    replacing -> previousMs
                    plan.isOrbit -> 0L
                    else -> (requestedSec ?: plan.startPositionSec) * 1000L
                }
                startPositionMs = playbackStartMs(requestedMs, plan.durationSec, replacing || preserveTranscodeRecovery || plan.demo != null)
                if (plan.isOffline && plan.demo == null) lastReportedSec = (startPositionMs / 1000).toInt()
                val volume = if (inDemo) _state.value.volume else configStore.getPlayerVolume()
                val initialDurationMs = plan.durationSec * 1000L
                val sourceTrack = plan.videoTracks.getOrNull(plan.sourceIndex)
                val initialWidth = sourceTrack?.width?.takeIf { it > 0 } ?: 0
                val initialHeight = sourceTrack?.height?.takeIf { it > 0 } ?: 0
                _progress.value = PlayerProgressState(
                    positionMs = startPositionMs,
                    durationMs = initialDurationMs,
                )

                if (useExoEngine) {
                    startCinemaEngine(
                        registeredUrl = registeredUrl,
                        plan = plan,
                        startPosMs = startPositionMs,
                        volume = volume,
                        currentGeneration = currentGeneration,
                        directSurfaceMode = directVrMode,
                        directDataSourceFactory = playbackDataSource(plan, isHls),
                        nativeStereoLayout = resolvedFormat.stereo,
                    )
                } else {
                    startCypressPlayer(
                        registeredUrl = registeredUrl,
                        volume = volume,
                        currentGeneration = currentGeneration,
                    )
                }

                _state.value = _state.value.copy(
                    phase = PlayerPhase.PREPARED,
                    plan = plan,
                    cinemaMode = ((!replacing && plan.isOrbit) || _state.value.cinemaMode) && !resolvedFormat.isImmersive,
                    cinema = if (!replacing && plan.isOrbit)
                        _state.value.cinema.copy(room = CinemaRoom.PRIVATE, elevation = 0)
                    else _state.value.cinema,
                    vrProjection = plan.vrProjection,
                    subtitleTracks = plan.subtitleTracks,
                    selectedSubtitleGuid = plan.selectedSubtitleGuid.takeIf { it.isNotBlank() },
                    subtitlesDisabled = if (plan.demo != null) plan.selectedSubtitleGuid.isBlank()
                        else !autoSubtitle && subtitleGuid.isNullOrBlank(),
                    audioTracks = plan.audioTracks,
                    selectedAudioGuid = plan.selectedAudioGuid.ifBlank {
                        plan.audioTracks.firstOrNull { it.isDefault }?.guid
                            ?: plan.audioTracks.firstOrNull()?.guid.orEmpty()
                    },
                    volume = volume,
                    videoWidth = initialWidth,
                    videoHeight = initialHeight,
                    backendGeneration = currentGeneration,
                )
                syncSurround()
                startPolling(currentGeneration)
                // Folder pagination is cancellable and never delays the first frame.
                if (!plan.isOffline) episodeJob = scope.launch directory@{
                    val loadedEpisodes = withContext(Dispatchers.IO) {
                        repository.loadEpisodesForPlayback(plan.playInfo)
                    }
                    if (currentGeneration != generation || loadedEpisodes.isEmpty()) return@directory
                    val currentPlan = _state.value.plan ?: return@directory
                    if (currentPlan.itemGuid != plan.itemGuid) return@directory
                    val idx = loadedEpisodes.indexOfFirst { it.guid == currentPlan.playInfo.guid }
                    if (idx < 0) return@directory
                    val updated = currentPlan.copy(episodes = loadedEpisodes, currentIndex = idx)
                    _state.value = _state.value.copy(
                        plan = updated,
                        endedWithNext = _state.value.phase == PlayerPhase.ENDED && updated.canStep(1),
                    )
                }
                val debugQuery = pendingSubtitleQuery
                pendingSubtitleQuery = null
                if (!debugQuery.isNullOrBlank()) {
                    plan.subtitleTracks
                        .firstOrNull { it.title.contains(debugQuery, ignoreCase = true) }
                        ?.let { selectSubtitle(it) }
                } else {
                    startSubtitleLoader(plan, plan.selectedSubtitleGuid)
                }
            } catch (error: Throwable) {
                if (currentGeneration != generation) return@launch
                Log.e(TAG, "prepare playback failed", error)
                _state.value = _state.value.copy(
                    phase = PlayerPhase.ERROR,
                    playing = false,
                    error = when {
                        actualItem.startsWith(OfflineMedia.PREFIX) -> (error as? OfflineOpenException)?.reason ?: OFFLINE_UNAVAILABLE
                        retry != null -> "暂时无法在线播放，本机缓存和进度已保留"
                        else -> error.message ?: "播放准备失败"
                    },
                )
                releasePlayerInternal(keepError = true)
                if (openingCache) offerOnlineRetry(currentGeneration, actualItem, failedCachePosition)
            }
        }
    }

    fun attachSurface(surfaceId: String) = attachSurface(surfaceId, Any())

    @Synchronized
    private fun attachSurface(surfaceId: String, owner: Any) {
        attachedSurfaces.attach(surfaceId, owner)
        if (surfaceId == "stage") syncSurround()
        maybeStart()
    }

    @Synchronized
    fun detachSurface(surfaceId: String) {
        attachedSurfaces.remove(surfaceId)
        if (surfaceId == "stage") syncSurround()
    }

    @Synchronized
    private fun hasAttachedSurface(): Boolean = attachedSurfaces.isNotEmpty()

    @Synchronized
    fun hasStageSurface(): Boolean = attachedSurfaces.hasStage()

    @Synchronized
    internal fun hasStageSurface(mount: StageMount): Boolean = attachedSurfaces.hasStage(mount)

    @Synchronized
    internal fun stageWasLost(): Boolean = attachedSurfaces.stageLost

    fun attachStage() = attachSurface("stage")

    internal fun attachStage(mount: StageMount) = attachSurface("stage", mount)

    fun detachStage() = detachSurface("stage")

    fun attachWindow() = attachSurface("window")

    fun detachWindow() = detachSurface("window")

    fun togglePlay() {
        val value = _state.value
        if (player == null && stereoEngine == null) return
        when (value.phase) {
            PlayerPhase.PLAYING -> pause(report = true)
            PlayerPhase.PAUSED, PlayerPhase.PREPARED, PlayerPhase.ENDED -> resume()
            else -> Unit
        }
    }

    fun resume() {
        val value = _state.value
        val cypress = player
        val cinema = stereoEngine
        if (cypress == null && cinema == null) return
        when (value.phase) {
            PlayerPhase.PAUSED, PlayerPhase.PREPARED, PlayerPhase.ENDED -> {
                if (value.phase == PlayerPhase.ENDED && value.endedWithNext) {
                    nextEpisode()
                    return
                }
                if (value.phase == PlayerPhase.ENDED) {
                    seekTo(0L)
                }
                playback.play()
                if (!playback.shouldPlay || (!prepared && cypress != null)) return
                if (cinema != null) {
                    runCatching { cinema.play() }
                } else {
                    runCatching { cypress?.play() }
                }
                _state.value = value.copy(phase = PlayerPhase.PLAYING, playing = true, endedWithNext = false)
            }
            else -> Unit
        }
    }

    fun pause(report: Boolean = false) {
        playback.pause()
        pauseBackend(report)
    }

    fun onBackground() {
        playback.background()
        if (_state.value.phase in listOf(PlayerPhase.PLAYING, PlayerPhase.PREPARED)) {
            pauseBackend(report = true)
        }
    }

    fun onForeground() {
        if (playback.foreground() && _state.value.phase == PlayerPhase.PAUSED) resume()
    }

    private fun pauseBackend(report: Boolean) {
        clearPriority()
        val cypress = player
        val cinema = stereoEngine
        if (cypress == null && cinema == null) return
        if (cinema != null) {
            runCatching { cinema.pause() }
        } else {
            runCatching { cypress?.pause() }
        }
        _state.value = _state.value.copy(phase = PlayerPhase.PAUSED, playing = false)
        if (report) reportProgress(force = true)
    }

    fun seekTo(positionMs: Long) {
        val cypress = player
        val cinema = stereoEngine
        if (cypress == null && cinema == null) return
        val duration = _progress.value.durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE
        val target = positionMs.coerceIn(0L, max(0L, duration - 500L))
        val request = seek.begin(target, SystemClock.elapsedRealtime())
        allowOpeningSkip = false
        val sent = runCatching {
            if (cinema != null) cinema.seekTo(target, request) else cypress?.seekTo(target)
        }
        if (sent.isFailure) {
            seek.reset()
            return
        }
        val prevProgress = _progress.value
        _progress.value = prevProgress.copy(positionMs = target)
        if (_state.value.phase == PlayerPhase.ENDED) {
            _state.value = _state.value.copy(phase = PlayerPhase.PAUSED, endedWithNext = false)
        }
        if (embeddedSubtitleActive) {
            _state.value = _state.value.copy(subtitleText = "", subtitleBitmap = null)
        }
        // Abort in-flight HLS subtitle segment fetches from the old position so
        // ungenerated pre-seek segments never hang NAS sockets for 12-30s.
        cancelSubtitleSegmentFetches()
        updateSubtitle(target)
        // A paused player has no periodic progress report. Reconnect must see the
        // new position even when the user never presses play again.
        if (_state.value.phase == PlayerPhase.PAUSED && _state.value.plan?.isOffline == true &&
            _state.value.plan?.demo == null) reportProgress(force = true)
    }

    fun seekBy(deltaMs: Long) {
        seekTo(_progress.value.positionMs + deltaMs)
    }

    fun setVolume(volume: Float) {
        val value = volume.coerceIn(0f, 1f)
        if (value > 0.02f) {
            lastNonZeroVolume = value
        }
        runCatching { player?.setVolume(value) }
        runCatching { stereoEngine?.setVolume(value) }
        personalSettings?.setPlayerVolume(value)
        _state.value = _state.value.copy(volume = value)
    }

    fun toggleMute() {
        val current = _state.value.volume
        if (current > 0.01f) {
            lastNonZeroVolume = current
            setVolume(0f)
        } else {
            setVolume(lastNonZeroVolume.coerceIn(0.15f, 1f))
        }
    }

    fun setBrightness(brightness: Float) {
        val value = brightness.coerceIn(0.25f, 1.60f)
        runCatching { stereoEngine?.updateVideoBrightness(value) }
        personalSettings?.setPlayerBrightness(value)
        _state.value = _state.value.copy(brightness = value)
    }

    fun setHdrBrightness(value: Float) {
        val v = value.coerceIn(0f, 1f)
        personalSettings?.setHdrBrightness(v)
        _state.value = _state.value.copy(hdrBrightness = v)
        pushColorAdjustments()
    }

    fun setVideoSaturation(value: Float) {
        val v = value.coerceIn(0f, 1f)
        personalSettings?.setVideoSaturation(v)
        _state.value = _state.value.copy(videoSaturation = v)
        pushColorAdjustments()
    }

    fun setVideoContrast(value: Float) {
        val v = value.coerceIn(0f, 1f)
        personalSettings?.setVideoContrast(v)
        _state.value = _state.value.copy(videoContrast = v)
        pushColorAdjustments()
    }

    fun setHighNitsClip(value: Int) {
        val v = value.coerceIn(0, 3)
        personalSettings?.setHighNitsClip(v)
        _state.value = _state.value.copy(highNitsClip = v)
        pushColorAdjustments()
    }

    fun setSubtitleSettings(settings: SubtitleSettings) {
        val next = settings.bounded()
        val previous = _state.value.subtitleSettings
        if (next == previous) return
        _state.value = _state.value.copy(subtitleSettings = next)
        stereoEngine?.updateSubtitleSettings(next)
        if (next.delayMs != previous.delayMs) updateSubtitle(_progress.value.positionMs)
        personalSettings?.setSubtitleSettings(next)
    }

    fun resetColorAdjustments() {
        personalSettings?.setHdrBrightness(0.5f)
        personalSettings?.setVideoSaturation(0.5f)
        personalSettings?.setVideoContrast(0.5f)
        personalSettings?.setHighNitsClip(0)
        _state.value = _state.value.copy(
            hdrBrightness = 0.5f,
            videoSaturation = 0.5f,
            videoContrast = 0.5f,
            highNitsClip = 0,
        )
        pushColorAdjustments()
    }

    private fun pushColorAdjustments() {
        val s = _state.value
        runCatching {
            stereoEngine?.updateColorAdjustments(
                hdrBrightness = s.hdrBrightness,
                saturation = s.videoSaturation,
                contrast = s.videoContrast,
                highNitsClip = s.highNitsClip,
            )
        }
    }

    fun setSpeed(speed: Float) {
        val value = speed.coerceIn(0.5f, 2.0f)
        if (_state.value.speed == value) return
        runCatching { player?.setPlaybackSpeed(value) }
        runCatching { stereoEngine?.setPlaybackSpeed(value) }
        _state.value = _state.value.copy(speed = value)
    }

    fun setFormat(format: VideoFormat) {
        // Per-playback override only. Persisting it turned every subsequent
        // movie into the last selected VR/SBS layout.
        val effectiveNext = if (format == VideoFormat.AUTO) {
            _state.value.plan?.format ?: VideoFormat.MONO_2D
        } else {
            format
        }
        val wantExoEngine = effectiveNext != VideoFormat.MV_HEVC_3D
        val wantDirectVr = effectiveNext.isImmersive
        val hasExoEngine = stereoEngine != null
        val hasDirectVr = stereoEngine?.directSurfaceMode == true

        _state.value = _state.value.copy(
            formatSelection = format,
            cinemaMode = _state.value.cinemaMode && !effectiveNext.isImmersive,
            panel = PlayerPanel.CONTROLS,
        )
        if (_state.value.plan != null &&
            (wantExoEngine != hasExoEngine || (wantExoEngine && wantDirectVr != hasDirectVr))
        ) {
            switchPlaybackBackendInPlace(
                useCinemaEngine = wantExoEngine,
                directSurfaceMode = wantDirectVr,
                nativeStereoLayout = effectiveNext.stereo,
            )
        } else if (hasExoEngine) {
            stereoEngine?.updateNativeStereoLayout(effectiveNext.stereo)
        }
    }

    fun setLocked(locked: Boolean) {
        if (_state.value.locked == locked) return
        _state.value = _state.value.copy(
            locked = locked,
            panel = if (locked) PlayerPanel.CONTROLS else _state.value.panel,
        )
    }

    fun toggleLocked() {
        setLocked(!_state.value.locked)
    }

    fun setCinemaMode(enabled: Boolean) {
        _state.value = _state.value.withCinemaMode(enabled)
        syncSurround()
    }

    internal fun setVirtualSurroundAuto(enabled: Boolean) {
        val current = _state.value
        if (!current.inSurroundCinema || current.virtualSurroundAuto == enabled) return
        personalSettings?.virtualSurroundAuto = enabled
        _state.value = current.copy(virtualSurroundAuto = enabled)
        syncSurround()
    }

    // Keep the confirmed track while moving between a window and either cinema. A new
    // stream, backend or selection must supply fresh evidence via onAudioTracksDiscovered.
    private fun syncSurround(layout: String? = surroundLayout) {
        surroundLayout = layout
        val current = _state.value
        SurroundPreview.setPresentation(current.inSurroundCinema && hasStageSurface(), current.virtualSurroundAuto, layout)
    }

    fun configureCinema(settings: CinemaSettings) {
        val next = settings.bounded()
        if (_state.value.cinema == next) return
        personalSettings?.setCinemaSettings(next)
        _state.value = _state.value.copy(cinema = next)
    }

    fun recenterCinema() {
        val current = _state.value
        if (current.cinemaMode) _state.value = current.copy(recenterRequest = current.recenterRequest + 1)
    }

    fun setVrFov(value: Float) {
        val fov = value.coerceIn(90f, 180f)
        personalSettings?.setVrFov(fov)
        _state.value = _state.value.copy(vrFov = fov)
    }

    fun setVrScreenDistance(value: Float) {
        val distance = value.coerceIn(5f, 30f)
        personalSettings?.setVrScreenDistance(distance)
        _state.value = _state.value.copy(vrScreenDistance = distance)
    }

    fun setVrProjection(projection: VrProjectionType) {
        if (_state.value.vrProjection == projection) return
        _state.value = _state.value.copy(vrProjection = projection)
    }

    fun setVrHudPosition(position: VrHudPosition) {
        if (!position.isFinite || position == _state.value.vrHudPosition) return
        personalSettings?.setVrHudPosition(position)
        _state.value = _state.value.copy(vrHudPosition = position)
    }

    fun resetVrHudPosition() = setVrHudPosition(VrHudPosition.Home)

    fun setAutoSkip(value: Boolean) {
        personalSettings?.setAutoSkip(value)
        _state.value = _state.value.copy(autoSkip = value)
    }

    fun setPanel(panel: PlayerPanel) {
        _state.value = _state.value.copy(panel = if (_state.value.panel == panel) PlayerPanel.CONTROLS else panel)
    }

    fun selectEpisode(index: Int) {
        val plan = _state.value.plan ?: return
        val episode = plan.episodes.getOrNull(index) ?: return
        if (index == plan.currentIndex || episode.guid.isBlank()) return
        if (plan.isOffline && !episode.guid.startsWith(OfflineMedia.PREFIX)) return
        reportProgress(force = true)
        play(
            itemGuid = episode.guid,
            sourceIndex = if (plan.isOffline) 0 else -1,
            // The episode list may predate the last seek or the last visit to this item.
            startPositionSec = null,
            preferredFormat = _state.value.formatSelection,
            autoSubtitle = !plan.isOffline || !_state.value.subtitlesDisabled,
        )
    }

    fun nextEpisode() {
        val plan = _state.value.plan ?: return
        if (plan.canStep(1)) {
            selectEpisode(plan.currentIndex + 1)
        }
    }

    fun previousEpisode() {
        val plan = _state.value.plan ?: return
        if (plan.canStep(-1)) {
            selectEpisode(plan.currentIndex - 1)
        }
    }

    fun selectSource(index: Int) {
        val plan = _state.value.plan ?: return
        if (!_state.value.canSelectSource || index == plan.sourceIndex) return
        if (plan.sourceOptions.isEmpty()) {
            if (index !in plan.videoTracks.indices) return
        } else if (plan.sourceOptions.none { it.index == index }) return
        play(
            itemGuid = plan.playInfo.guid.ifBlank { plan.itemGuid },
            sourceIndex = index,
            autoSubtitle = !_state.value.subtitlesDisabled,
            startPositionSec = (_progress.value.positionMs / 1000L).toInt(),
            preferredFormat = _state.value.formatSelection,
        )
    }

    fun setSubtitlesEnabled(enabled: Boolean) {
        val state = _state.value
        if (!enabled) {
            state.selectedSubtitleGuid?.takeIf { it.isNotBlank() }?.let { lastEnabledSubtitleGuid = it }
            selectSubtitle(null, closePanel = false)
            return
        }
        val tracks = state.subtitleTracks
        if (tracks.isEmpty()) return
        val restored = lastEnabledSubtitleGuid
            ?.let { guid -> tracks.firstOrNull { it.guid == guid } }
            ?: tracks.firstOrNull { !it.isBitmap }
            ?: tracks.first()
        selectSubtitle(restored, closePanel = false)
    }

    fun selectSubtitle(track: SubtitleTrack?, closePanel: Boolean = true) {
        val plan = _state.value.plan ?: return
        val onDirectCinemaEngine = stereoEngine != null && !plan.isTranscoding

        if (track == null) {
            _state.value.selectedSubtitleGuid?.takeIf { it.isNotBlank() }?.let { lastEnabledSubtitleGuid = it }
            _state.value = _state.value.copy(
                selectedSubtitleGuid = null,
                subtitleUnavailable = false,
                subtitlesDisabled = true,
                subtitleText = "",
                panel = if (closePanel) PlayerPanel.CONTROLS else _state.value.panel,
            )
            if (onDirectCinemaEngine) {
                clearSubtitlesInPlace()
            } else {
                play(
                    itemGuid = plan.itemGuid,
                    sourceIndex = plan.sourceIndex,
                    startPositionSec = (_progress.value.positionMs / 1000L).toInt(),
                    preferredFormat = _state.value.formatSelection,
                    autoSubtitle = false,
                    audioGuid = _state.value.selectedAudioGuid,
                )
            }
            return
        }

        lastEnabledSubtitleGuid = track.guid
        _state.value = _state.value.copy(
            selectedSubtitleGuid = track.guid,
            subtitleUnavailable = false,
            subtitlesDisabled = false,
            subtitleText = "",
            subtitleBitmap = null,
            panel = if (closePanel) PlayerPanel.CONTROLS else _state.value.panel,
        )

        // Direct Play: Media3 exposes both text and PGS bitmap tracks. Switch
        // live without restarting the 4K stream; onCues carries PGS bitmaps.
        if (onDirectCinemaEngine) {
            startSubtitleLoader(plan, track.guid)
            return
        }

        // HLS/transcode: the subtitle rendition is fixed by play/play, so
        // re-open with the selected subtitle_guid and resume at the position.
        play(
            itemGuid = plan.itemGuid,
            sourceIndex = plan.sourceIndex,
            startPositionSec = (_progress.value.positionMs / 1000L).toInt(),
            preferredFormat = _state.value.formatSelection,
            subtitleGuid = track.guid,
            autoSubtitle = false,
            audioGuid = _state.value.selectedAudioGuid,
        )
    }

    fun selectAudio(track: com.yingqiao.bridge.domain.model.AudioTrack) {
        val plan = _state.value.plan ?: return
        if (_state.value.selectedAudioGuid == track.guid) return
        if (stereoEngine != null && !plan.isTranscoding) {
            val index = _state.value.audioTracks.indexOfFirst { it.guid == track.guid }
            if (index < 0) return
            val local = audioDecoderIds[track.guid]?.let { track.copy(guid = it) } ?: track
            // onTracksChanged confirms the selection. Never check a row just because
            // an override was requested: the decoder may retain the prior stream.
            _state.value = _state.value.copy(panel = PlayerPanel.CONTROLS)
            syncSurround(null)
            stereoEngine?.selectAudioTrack(index, local)
            return
        }
        _state.value = _state.value.copy(selectedAudioGuid = track.guid, panel = PlayerPanel.CONTROLS)
        // A NAS transcode muxes exactly one audio stream, so a live Media3
        // track override cannot change it. Re-open the stream with the chosen
        // audio_guid and resume at the current position.
        play(
            itemGuid = plan.itemGuid,
            sourceIndex = plan.sourceIndex,
            startPositionSec = (_progress.value.positionMs / 1000L).toInt(),
            preferredFormat = _state.value.formatSelection,
            subtitleGuid = _state.value.selectedSubtitleGuid,
            autoSubtitle = !_state.value.subtitlesDisabled,
            audioGuid = track.guid,
            forceCompatibleTranscode = plan.isTranscoding,
        )
    }

    private fun findTextSubtitleFallback(
        plan: PlaybackPlan,
        bitmapTrack: SubtitleTrack,
    ): SubtitleTrack? {
        val textTracks = plan.subtitleTracks.filter { !it.isBitmap }
        if (textTracks.isEmpty()) return null
        val title = bitmapTrack.title
        val wantsTraditional = title.contains("繁") ||
            title.contains("Traditional", ignoreCase = true) ||
            title.contains("繁體")
        val wantsSimplified = title.contains("简") ||
            title.contains("Simplified", ignoreCase = true) ||
            title.contains("簡體") ||
            title.contains("简体")
        val wantsEnglish = title.contains("英") ||
            title.contains("English", ignoreCase = true)
        val preferred = when {
            wantsTraditional -> textTracks.firstOrNull {
                it.title.contains("Traditional", ignoreCase = true) ||
                    it.title.contains("繁") || it.title.contains("繁體")
            }
            wantsSimplified -> textTracks.firstOrNull {
                it.title.contains("Simplified", ignoreCase = true) ||
                    it.title.contains("简") || it.title.contains("簡")
            }
            wantsEnglish -> textTracks.firstOrNull {
                it.title.contains("English", ignoreCase = true) || it.title.contains("英")
            }
            else -> null
        }
        return preferred
            ?: textTracks.firstOrNull {
                it.language.isNotBlank() &&
                    it.language.equals(bitmapTrack.language, ignoreCase = true)
            }
            ?: textTracks.firstOrNull()
    }

    fun skipIntro() {
        val plan = _state.value.plan ?: return
        val target = plan.skipStartSec ?: return
        seekTo(target * 1000L)
    }

    fun skipOutro() {
        val plan = _state.value.plan ?: return
        if (plan.canStep(1)) {
            nextEpisode()
            return
        }
        val end = _progress.value.durationMs
        if (end > 0L) seekTo(end - 1000L) else seekTo(plan.durationSec * 1000L)
    }

    fun stop() {
        surroundVisits.clear()
        playback.reset()
        reportProgress(force = true)
        previewingOffline = false
        generation++
        prepareJob?.cancel()
        lastRequestedItemGuid = null
        synchronized(this) { attachedSurfaces.clear() }
        releasePlayerInternal()
        leaveDemo()
        _progress.value = PlayerProgressState()
        _state.value = buildPersistedState()
    }

    fun onStageDisposed() = onStageDisposed(null)

    internal fun onStageDisposed(mount: StageMount?) {
        when (synchronized(this) { attachedSurfaces.disposeStage(mount, _state.value) }) {
            StageRemoval.IGNORE -> Unit
            StageRemoval.RETURN_TO_WINDOW -> {
                onBackground()
                setCinemaMode(false)
            }
            StageRemoval.STOP -> stop()
        }
    }

    fun onWindowDisposed() {
        detachWindow()
    }

    private fun startCypressPlayer(
        registeredUrl: String,
        volume: Float,
        currentGeneration: Int,
    ) {
        val newPlayer = CypressMediaPlayer()
        player = newPlayer
        registerPlayerCallbacks(newPlayer, currentGeneration)
        newPlayer.setVolume(volume)
        newPlayer.setPlaybackSpeed(_state.value.speed)
        newPlayer.setLoop(false)
        val dataSourceOk = newPlayer.setDataSource(registeredUrl)
        if (!dataSourceOk) {
            throw IllegalStateException("无法设置视频地址")
        }
        newPlayer.prepareAsync()
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun playbackDataSource(plan: PlaybackPlan, isHls: Boolean): DataSource.Factory? = when {
        plan.demo != null -> DataSource.Factory { androidx.media3.datasource.AssetDataSource(appContext) }
        plan.isOffline -> androidx.media3.datasource.FileDataSource.Factory()
        isHls -> null
        else -> {
            val factory = FntvOkHttpDataSource.Factory(
                client = proxy.sharedRelayClient(), cloudProbeClient = proxy.cloudProbeClient(),
                primary = plan.target, fallback = plan.fallbackTarget,
            )
            directRoute = factory.sessionState.route.opened
            val file = plan.originalFile
            val session = AppGraph.currentAccount()
            val allowSavedPrefix = onlineRetry == null
            if (file == null || session == null || plan.target.isCloudDirect || plan.isTranscoding) factory
            else readAhead ?: WindowedSource(plan.target.url, factory) {
                PlaybackWindow(
                    directory = appContext.cacheDir, total = file.size, duration = plan.durationSec,
                    client = proxy.sharedRelayClient(),
                    traffic = AppGraph.downloadManager.traffic,
                    route = {
                        val auth = AppGraph.authRepository
                        val current = auth.currentAccount()
                        check(!AppGraph.offline.value && current?.domain == session.domain && current.token == session.token)
                        auth.routes.mediaSegment(checkNotNull(auth.currentApi()), file)
                    },
                    space = { AppGraph.downloadManager.availableForPlayback(appContext.cacheDir.usableSpace) },
                    prefix = {
                        if (allowSavedPrefix && AppGraph.currentAccount()?.token == session.token)
                            OfflineMedia.savedPrefix(plan.itemGuid, file) else null
                    },
                )
            }.also { readAhead = it }
        }
    }

    private fun startCinemaEngine(
        registeredUrl: String,
        plan: PlaybackPlan,
        startPosMs: Long,
        volume: Float,
        currentGeneration: Int,
        directSurfaceMode: Boolean = false,
        directDataSourceFactory: androidx.media3.datasource.DataSource.Factory? = null,
        nativeStereoLayout: StereoMode = plan.format.stereo,
        audioGuid: String = plan.selectedAudioGuid,
    ) {
        val isHls = plan.target.isHlsStream
        val track = plan.videoTracks.getOrNull(plan.sourceIndex)
        val startPaused = !playback.shouldPlay
        val file = track?.mediaGuid?.takeIf { it.isNotBlank() }
            ?: plan.playInfo.mediaGuid.ifBlank { "source-${plan.sourceIndex}" }
        val surround = plan.surroundPathVerified()
        val engine = Stereo2D3DPlaybackEngine(
            context = appContext,
            startPaused = startPaused,
            forceLegacyAudio = !surround,
            allowSurroundEffect = surround,
            cachedAudio = if (surround && plan.isOffline && !plan.isOrbit) CachedAudioGate(plan) else null,
            trustedOrbit = plan.isOrbit,
            surroundVisit = surroundVisits.getOrPut(plan.itemGuid to file) { SurroundVisit() },
            listener = object : Stereo2D3DPlaybackListener {
                override fun onPrepared(durationMs: Long, videoWidth: Int, videoHeight: Int) {
                    scope.launch {
                        if (currentGeneration != generation) return@launch
                        prepared = true
                        if (durationMs > 0L) {
                            _progress.value = _progress.value.copy(durationMs = durationMs)
                        }
                        _state.value = _state.value.copy(
                            phase = if (playback.shouldPlay) PlayerPhase.PLAYING else PlayerPhase.PAUSED,
                            playing = playback.shouldPlay,
                            videoWidth = if (videoWidth > 0) videoWidth else _state.value.videoWidth,
                            videoHeight = if (videoHeight > 0) videoHeight else _state.value.videoHeight,
                        )
                        if (!playback.shouldPlay) stereoEngine?.pause()
                        else if (startPaused) stereoEngine?.play()
                        if (plan.isTranscoding && !plan.playLink.isNullOrBlank()) {
                            reportProgress(force = false, keepAlive = true)
                        }
                    }
                }

                override fun onStarted() {
                    scope.launch {
                        if (currentGeneration != generation) return@launch
                        if (!playback.shouldPlay) {
                            pauseBackend(report = false)
                            return@launch
                        }
                        _state.value = _state.value.copy(phase = PlayerPhase.PLAYING, playing = true)
                    }
                }

                override fun onPaused() {
                    scope.launch {
                        if (currentGeneration != generation) return@launch
                        if (_state.value.phase == PlayerPhase.PLAYING) {
                            _state.value = _state.value.copy(phase = PlayerPhase.PAUSED, playing = false)
                        }
                    }
                }

                override fun onCompleted() {
                    scope.launch {
                        if (currentGeneration != generation) return@launch
                        playback.pause()
                        seek.reset()
                        reportProgress(force = true, ended = true)
                        val hasNext = _state.value.plan?.canStep(1) == true
                        _state.value = _state.value.copy(
                            phase = PlayerPhase.ENDED,
                            playing = false,
                            endedWithNext = hasNext,
                            panel = PlayerPanel.CONTROLS,
                        )
                    }
                }

                override fun onSeekCompleted(request: Long, actualMs: Long) {
                    scope.launch {
                        if (currentGeneration != generation || !seek.complete(request)) return@launch
                        _progress.value = _progress.value.copy(positionMs = actualMs)
                        updateSubtitle(actualMs)
                    }
                }

                override fun onVideoSizeChanged(width: Int, height: Int) {
                    scope.launch {
                        if (currentGeneration != generation) return@launch
                        if (width <= 0 || height <= 0) return@launch
                        if (_state.value.videoWidth != width || _state.value.videoHeight != height) {
                            _state.value = _state.value.copy(videoWidth = width, videoHeight = height)
                        }
                    }
                }

                override fun onError(message: String) {
                    handleCinemaError(
                        currentGeneration = currentGeneration,
                        error = PlaybackErrorInfo(PlaybackErrorKind.OTHER, message),
                    )
                }

                override fun onError(error: PlaybackErrorInfo) {
                    handleCinemaError(
                        currentGeneration = currentGeneration,
                        error = error,
                    )
                }

                override fun onVideoDecoderChanged(name: String) {
                    scope.launch {
                        if (currentGeneration == generation) _state.value = _state.value.copy(videoDecoderName = name)
                    }
                }

                override fun onAudioDecoderChanged(name: String) {
                    scope.launch {
                        if (currentGeneration == generation) _state.value = _state.value.copy(audioDecoderName = name)
                    }
                }

                override fun onPlaybackAudioChanged(info: PlaybackAudioInfo) {
                    scope.launch {
                        if (currentGeneration == generation) _state.value = _state.value.copy(playbackAudio = info)
                    }
                }

                override fun onColorPipelineChanged(description: String) {
                    scope.launch {
                        if (currentGeneration != generation) return@launch
                        if (_state.value.colorPipelineLabel != description) {
                            _state.value = _state.value.copy(colorPipelineLabel = description)
                        }
                    }
                }

                override fun onSubtitleUnavailable() {
                    scope.launch {
                        if (currentGeneration != generation || !embeddedSubtitleActive) return@launch
                        _state.value = _state.value.copy(subtitlesDisabled = true,
                            subtitleUnavailable = true, selectedSubtitleGuid = null)
                        clearSubtitlesInPlace()
                    }
                }

                override fun onEmbeddedSubtitle(text: String) {
                    scope.launch {
                        if (currentGeneration != generation) return@launch
                        Log.i(
                            TAG,
                            "onEmbeddedSubtitle len=${text.length} active=$embeddedSubtitleActive " +
                                "static=${staticSubtitleCues.size} segs=${subtitleSegments.size}",
                        )
                        if (embeddedSubtitleActive && staticSubtitleCues.isEmpty() && subtitleSegments.isEmpty()) {
                            setSubtitleText(text)
                        }
                    }
                }

                override fun onEmbeddedSubtitleBitmap(
                    bitmap: android.graphics.Bitmap?,
                    position: Float,
                    size: Float,
                    bitmapHeight: Float,
                ) {
                    scope.launch {
                        if (currentGeneration != generation || !embeddedSubtitleActive) return@launch
                        if (bitmap != null) {
                            Log.i(
                                TAG,
                                "onEmbeddedSubtitleBitmap ${bitmap.width}x${bitmap.height} " +
                                    "pos=$position size=$size h=$bitmapHeight",
                            )
                            if (_state.value.subtitleBitmap !== bitmap ||
                                _state.value.subtitleBitmapPosition != position ||
                                _state.value.subtitleBitmapHeight != bitmapHeight ||
                                _state.value.subtitleBitmapSize != size
                            ) {
                                _state.value = _state.value.copy(
                                    subtitleText = "",
                                    subtitleBitmap = bitmap,
                                    subtitleBitmapPosition = position,
                                    subtitleBitmapSize = size,
                                    subtitleBitmapHeight = bitmapHeight,
                                )
                            }
                        } else if (_state.value.subtitleBitmap != null) {
                            _state.value = _state.value.copy(
                                subtitleBitmap = null,
                                subtitleBitmapPosition = 0f,
                                subtitleBitmapSize = 0f,
                                subtitleBitmapHeight = 0f,
                            )
                        }
                    }
                }

                override fun onAmbientLight(sample: AmbientLightSample) {
                    if (currentGeneration != generation) return
                    _ambientLight.value = sample
                }

                override fun onAudioTracksDiscovered(
                    tracks: List<com.yingqiao.bridge.domain.model.AudioTrack>,
                    selectedIndex: Int,
                ) {
                    scope.launch {
                        if (currentGeneration != generation) return@launch
                        val currentPlan = _state.value.plan ?: return@launch
                        if (currentPlan.isTranscoding) return@launch
                        val visible = playableAudioTracks(currentPlan.audioTracks, tracks)
                        val active = visible.getOrNull(selectedIndex) ?: return@launch
                        audioDecoderIds = visible.indices.associate { visible[it].guid to tracks[it].guid }
                        if (_state.value.selectedAudioGuid != active.guid) syncSurround(null)
                        syncSurround(currentPlan.confirmedSurroundLayout(tracks, selectedIndex, active.guid))
                        if (_state.value.audioTracks != visible || _state.value.selectedAudioGuid != active.guid) {
                            _state.value = _state.value.copy(audioTracks = visible, selectedAudioGuid = active.guid)
                        }
                    }
                }
            },
        )
        stereoEngine = engine
        // A direct source contains all tracks. The NAS only applies audio_guid
        // itself when transcoding, so also pass the plan to the local player.
        if (!plan.isTranscoding && plan.audioTracks.size > 1 && audioGuid.isNotBlank()) {
            val index = plan.audioTracks.indexOfFirst { it.guid == audioGuid }
            if (index >= 0) engine.selectAudioTrack(index, plan.audioTracks[index])
        }
        engine.start(
            mediaUrl = registeredUrl,
            isHls = isHls,
            startPositionMs = startPosMs,
            volume = volume,
            brightness = _state.value.brightness,
            speed = _state.value.speed,
            sourceColorTransferHint = track?.colorTransfer.orEmpty(),
            sourceBitDepthHint = track?.bitDepth ?: 8,
            nativeStereoContent = nativeStereoLayout != StereoMode.MONO,
            nativeStereoLayout = nativeStereoLayout,
            hdrBrightness = _state.value.hdrBrightness,
            videoSaturation = _state.value.videoSaturation,
            videoContrast = _state.value.videoContrast,
            highNitsClip = _state.value.highNitsClip,
            subtitleSettings = _state.value.subtitleSettings,
            directSurfaceMode = directSurfaceMode,
            directDataSourceFactory = directDataSourceFactory,
        )
        debugFrameCapturePath?.takeIf { it.isNotBlank() }?.let { path ->
            Log.i(TAG, "debug frame capture armed until window bind -> $path")
            engine.setDebugCapturePath(path)
        }
    }

    /**
     * Switches live between CypressMediaPlayer (MV-HEVC), zero-copy 8K VR
     * ExoPlayer, and the unified GPU 4K Cinema Engine while keeping subtitles
     * and playback timestamp.
     */
    private fun switchPlaybackBackendInPlace(
        useCinemaEngine: Boolean,
        directSurfaceMode: Boolean = false,
        nativeStereoLayout: StereoMode = _state.value.effectiveFormat().stereo,
    ) {
        val plan = _state.value.plan ?: return
        val resumePosMs = _progress.value.positionMs.coerceAtLeast(0L)
        val volume = _state.value.volume
        clearPriority()
        val nextGen = ++generation
        directRoute = null
        syncSurround(null)
        _state.value = _state.value.clearDecoderInfo().copy(colorPipelineLabel = "")
        val isHls = plan.target.isHlsStream
        if (!useCinemaEngine) {
            readAhead?.close()
            readAhead = null
        }

        runCatching { player?.pause() }
        runCatching { player?.unregisterCypressMediaPlayerCallback() }
        runCatching { player?.close() }
        player = null
        runCatching { stereoEngine?.release() }
        stereoEngine = null
        _ambientLight.value = AmbientLightSample()
        prepared = false
        startPositionMs = resumePosMs
        seek.reset()

        try {
            if (useCinemaEngine) {
                val url = if (isHls) {
                    proxyUrl ?: proxy.register(plan.target, plan.fallbackTarget).also { proxyUrl = it }
                } else {
                    plan.target.url
                }
                startCinemaEngine(
                    registeredUrl = url,
                    plan = plan,
                    startPosMs = resumePosMs,
                    volume = volume,
                    currentGeneration = nextGen,
                    directSurfaceMode = directSurfaceMode,
                    directDataSourceFactory = playbackDataSource(plan, isHls),
                    nativeStereoLayout = nativeStereoLayout,
                    audioGuid = _state.value.selectedAudioGuid ?: plan.selectedAudioGuid,
                )
            } else {
                val url = if (plan.isOffline) plan.target.url else proxyUrl ?: proxy.register(plan.target, plan.fallbackTarget).also { proxyUrl = it }
                startCypressPlayer(
                    registeredUrl = url,
                    volume = volume,
                    currentGeneration = nextGen,
                )
            }
            _state.value = _state.value.copy(
                phase = PlayerPhase.PREPARED,
                error = null,
                backendGeneration = nextGen,
            )
            startPolling(nextGen)
            // A new engine starts with embedded text tracks disabled. Re-apply the
            // user's selected subtitle after every backend switch (2D <-> 3D,
            // Cypress <-> Cinema) or embedded subtitles silently disappear.
            startSubtitleLoader(plan, _state.value.selectedSubtitleGuid.orEmpty())
        } catch (error: Throwable) {
            Log.e(TAG, "Failed to switch playback backend", error)
            _state.value = _state.value.copy(
                phase = PlayerPhase.ERROR,
                playing = false,
                error = if (plan.isOffline) OFFLINE_UNAVAILABLE else error.message ?: "切换播放引擎失败",
            )
            if (plan.isOffline) offerOnlineRetry(nextGen, plan.itemGuid, (resumePosMs / 1000).toInt())
        }
    }

    private fun maybeStart() {
        if (!hasAttachedSurface() || !prepared) return
        if (_state.value.phase != PlayerPhase.PREPARED) return
        val current = player ?: return
        val startGen = generation
        scope.launch {
            if (startGen != generation) return@launch
            if (startPositionMs > 0L) {
                runCatching { current.seekTo(startPositionMs) }
                delay(120)
            }
            if (startGen != generation) return@launch
            if (!playback.shouldPlay) {
                _state.value = _state.value.copy(phase = PlayerPhase.PAUSED, playing = false)
                return@launch
            }
            runCatching {
                current.play()
                _state.value = _state.value.copy(phase = PlayerPhase.PLAYING, playing = true)
            }
        }
    }

    private fun registerPlayerCallbacks(current: CypressMediaPlayer, currentGeneration: Int) {
        current.registerCypressMediaPlayerCallback(object : CypressMediaPlayerCallback {
            override fun onPrepared() {
                scope.launch {
                    if (currentGeneration != generation) return@launch
                    prepared = true
                    val duration = runCatching { current.getDuration() }.getOrDefault(0L)
                    val vw = runCatching { current.getVideoWidth() }.getOrDefault(0)
                    val vh = runCatching { current.getVideoHeight() }.getOrDefault(0)
                    Log.i(TAG, "onPrepared duration=$duration size=${vw}x$vh")
                    if (duration > 0L) {
                        _progress.value = _progress.value.copy(durationMs = duration)
                    }
                    _state.value = _state.value.copy(
                        phase = PlayerPhase.PREPARED,
                        videoWidth = if (vw > 0) vw else _state.value.videoWidth,
                        videoHeight = if (vh > 0) vh else _state.value.videoHeight,
                    )
                    if (_state.value.plan?.let { it.isTranscoding && !it.playLink.isNullOrBlank() } == true) {
                        reportProgress(force = false, keepAlive = true)
                    }
                    maybeStart()
                    if (!hasAttachedSurface() && startPositionMs > 0L) {
                        runCatching { current.seekTo(startPositionMs) }
                    }
                }
            }

            override fun onStarted() {
                scope.launch {
                    if (currentGeneration != generation) return@launch
                    if (!playback.shouldPlay) {
                        pauseBackend(report = false)
                        return@launch
                    }
                    _state.value = _state.value.copy(phase = PlayerPhase.PLAYING, playing = true)
                }
            }

            override fun onCompleted() {
                scope.launch {
                    if (currentGeneration != generation) return@launch
                    playback.pause()
                    seek.reset()
                    reportProgress(force = true, ended = true)
                    val hasNext = _state.value.plan?.canStep(1) == true
                    _state.value = _state.value.copy(
                        phase = PlayerPhase.ENDED,
                        playing = false,
                        endedWithNext = hasNext,
                        panel = PlayerPanel.CONTROLS,
                    )
                }
            }

            override fun onSeekToCompleted() {
                scope.launch {
                    if (currentGeneration != generation) return@launch
                    // Cypress cannot identify a seek callback. Trust only a matching playhead.
                    val raw = runCatching { current.getCurrentPosition() }.getOrNull() ?: return@launch
                    val position = seek.position(raw, SystemClock.elapsedRealtime())
                    _progress.value = _progress.value.copy(positionMs = position)
                    updateSubtitle(position)
                }
            }

            override fun onPaused() {
                scope.launch {
                    if (currentGeneration != generation) return@launch
                    _state.value = _state.value.copy(phase = PlayerPhase.PAUSED, playing = false)
                }
            }

            override fun onStopped() {
                scope.launch {
                    if (currentGeneration != generation) return@launch
                    _state.value = _state.value.copy(playing = false)
                }
            }

            override fun onVideoSizeChanged(width: Int, height: Int) {
                scope.launch {
                    if (currentGeneration != generation) return@launch
                    if (width <= 0 || height <= 0) return@launch
                    Log.i(TAG, "onVideoSizeChanged ${width}x$height")
                    if (_state.value.videoWidth != width || _state.value.videoHeight != height) {
                        _state.value = _state.value.copy(videoWidth = width, videoHeight = height)
                    }
                }
            }

            override fun onError(error: CypressMediaPlayerErrorCode) {
                scope.launch {
                    if (currentGeneration != generation) return@launch
                    Log.e(TAG, "Cypress player error: ${error.code} (${error.name})")
                    val activePlan = _state.value.plan
                    if (activePlan != null && !activePlan.isOffline && !activePlan.isTranscoding && !directPlayFallbackAttempted) {
                        directPlayFallbackAttempted = true
                        Log.w(TAG, "Cypress direct play failed (${error.code}); retrying with compatible transcode")
                        val resumeSec = (_progress.value.positionMs / 1000L).toInt()
                        play(
                            itemGuid = activePlan.itemGuid,
                            sourceIndex = activePlan.sourceIndex,
                            startPositionSec = resumeSec,
                            preferredFormat = _state.value.formatSelection,
                            subtitleGuid = _state.value.selectedSubtitleGuid,
                            autoSubtitle = !_state.value.subtitlesDisabled,
                            audioGuid = _state.value.selectedAudioGuid,
                            forceCompatibleTranscode = true,
                        )
                        return@launch
                    }
                    if (activePlan?.isOffline == true) {
                        // Cypress error categories do not establish codec or container support.
                        showOfflineFailure(currentGeneration, activePlan, OfflinePlaybackFailure(error.code))
                    } else {
                        _state.value = _state.value.copy(
                            phase = PlayerPhase.ERROR, playing = false, error = "播放失败（错误码 ${error.code}）",
                        )
                    }
                }
            }
        })
    }

    private fun handleCinemaError(currentGeneration: Int, error: PlaybackErrorInfo) {
        scope.launch {
            if (currentGeneration != generation) return@launch
            syncSurround(null)
            Log.e(
                TAG,
                "Cinema4K engine error: ${error.message} (kind=${error.kind}, http=${error.httpStatusCode})",
            )
            val activePlan = _state.value.plan
            if (activePlan != null && !activePlan.isOffline &&
                error.kind == PlaybackErrorKind.HLS_MISMATCH &&
                error.resolvedHlsTarget != null &&
                !hlsUpgradeAttempted
            ) {
                hlsUpgradeAttempted = true
                Log.i(TAG, "Direct stream resolved to HLS playlist; switching engine to HLS mode in place")
                val updatedPlan = activePlan.copy(target = error.resolvedHlsTarget)
                proxyUrl?.let { runCatching { proxy.unregister(it) } }
                proxyUrl = withContext(Dispatchers.IO) {
                    proxy.register(updatedPlan.target, updatedPlan.fallbackTarget)
                }
                if (currentGeneration != generation) return@launch
                _state.value = _state.value.copy(plan = updatedPlan, error = null)
                val effectiveFormat = _state.value.effectiveFormat()
                switchPlaybackBackendInPlace(
                    useCinemaEngine = effectiveFormat != VideoFormat.MV_HEVC_3D,
                    directSurfaceMode = effectiveFormat.isImmersive,
                    nativeStereoLayout = effectiveFormat.stereo,
                )
                return@launch
            }
            val now = System.currentTimeMillis()
            if (activePlan != null &&
                lastTranscodeRecoveryAtMs > 0L &&
                now - lastTranscodeRecoveryAtMs >= TRANSCODE_RECOVERY_RESET_MS
            ) {
                transcodeRecoveryCount = 0
            }
            if (activePlan != null && !activePlan.isOffline &&
                shouldRecoverTranscodeSession(
                    isTranscoding = activePlan.isTranscoding,
                    errorKind = error.kind,
                    recentRecoveries = transcodeRecoveryCount,
                    maxRecoveries = MAX_TRANSCODE_RECOVERIES,
                )
            ) {
                transcodeRecoveryCount++
                lastTranscodeRecoveryAtMs = now
                val resumeSec = (_progress.value.positionMs / 1000L).toInt()
                Log.w(
                    TAG,
                    "Transcode session expired (HTTP ${error.httpStatusCode}); " +
                        "reopening play_link at ${resumeSec}s (attempt $transcodeRecoveryCount/$MAX_TRANSCODE_RECOVERIES)",
                )
                play(
                    itemGuid = activePlan.itemGuid,
                    sourceIndex = activePlan.sourceIndex,
                    startPositionSec = resumeSec,
                    preferredFormat = _state.value.formatSelection,
                    subtitleGuid = _state.value.selectedSubtitleGuid,
                    autoSubtitle = !_state.value.subtitlesDisabled,
                    audioGuid = _state.value.selectedAudioGuid,
                    forceCompatibleTranscode = true,
                    preserveTranscodeRecovery = true,
                )
                return@launch
            }
            // An interrupted network or a rejected media response is not a decoder incompatibility.
            if (activePlan != null && !activePlan.isOffline && !activePlan.isTranscoding &&
                error.kind == PlaybackErrorKind.DECODE && !directPlayFallbackAttempted) {
                directPlayFallbackAttempted = true
                Log.w(TAG, "Direct play failed (${error.message}); retrying with 4K compatible transcode")
                val resumeSec = (_progress.value.positionMs / 1000L).toInt()
                play(
                    itemGuid = activePlan.itemGuid,
                    sourceIndex = activePlan.sourceIndex,
                    startPositionSec = resumeSec,
                    preferredFormat = _state.value.formatSelection,
                    subtitleGuid = _state.value.selectedSubtitleGuid,
                    autoSubtitle = !_state.value.subtitlesDisabled,
                    audioGuid = _state.value.selectedAudioGuid,
                    forceCompatibleTranscode = true,
                )
                return@launch
            }
            clearPriority()
            readAhead?.close()
            readAhead = null
            if (activePlan?.isOffline == true) {
                showOfflineFailure(currentGeneration, activePlan, error.offlineFailure)
            } else {
                _state.value = _state.value.copy(phase = PlayerPhase.ERROR, playing = false, error = error.message)
            }
        }
    }

    private suspend fun showOfflineFailure(
        currentGeneration: Int, plan: PlaybackPlan, failure: OfflinePlaybackFailure,
    ) {
        // The engine is now idle and may report zero. Preserve the last confirmed position.
        if (prepared) reportProgress(force = true)
        prepared = false
        if (plan.demo != null) {
            _state.value = _state.value.copy(
                phase = PlayerPhase.ERROR, playing = false, error = "暂时无法播放这部短片",
                canRetryAudio = false, canRetryOnline = false,
            )
            return
        }
        val fileIssue = withContext(Dispatchers.IO) {
            runCatching { OfflineMedia.playbackFileIssue(plan.itemGuid) }.getOrNull()
        }
        if (currentGeneration != generation) return
        val canRetry = fileIssue == null && failure.reason == OfflinePlaybackFailure.Reason.AUDIO &&
            stereoEngine?.canRetryAudio == true
        _state.value = _state.value.copy(
            phase = PlayerPhase.ERROR, playing = false, canRetryAudio = canRetry,
            error = failure.message(fileIssue, canRetry),
        )
        if (!canRetry) offerOnlineRetry(currentGeneration, plan.itemGuid, (_progress.value.positionMs / 1000).toInt())
    }

    internal fun retryOfflineAudio() {
        val current = _state.value
        if (!current.canRetryAudio || current.phase != PlayerPhase.ERROR || current.plan?.isOffline != true) return
        val engine = stereoEngine ?: return
        seek.reset()
        // An alternative local track must establish its own layout after the retry.
        syncSurround(null)
        _state.value = current.copy(phase = PlayerPhase.PREPARED, error = null, canRetryAudio = false)
        try {
            engine.retryAudio(_progress.value.positionMs, playback.shouldPlay)
        } catch (failed: RuntimeException) {
            Log.w(TAG, "Offline audio retry failed", failed)
            _state.value = current.copy(error = OFFLINE_UNAVAILABLE, canRetryAudio = false)
            offerOnlineRetry(generation, current.plan.itemGuid, (_progress.value.positionMs / 1000).toInt())
        }
    }

    private class VerifiedRetry(val target: OnlineRetry, private val owner: AccountConfig, val api: FntvApi) {
        fun active(): Boolean = Companion.active(owner, api)

        companion object {
            fun active(owner: AccountConfig, api: FntvApi): Boolean =
                AppGraph.currentAccount() === owner && AppGraph.authRepository.currentApi() === api &&
                    api.currentToken == owner.token && !AppGraph.offline.value && !AppGraph.configStore.offlineMode &&
                    AppGraph.canConnect()
        }
    }

    private fun offerOnlineRetry(currentGeneration: Int, key: String, positionSec: Int?) {
        if (!key.startsWith(OfflineMedia.PREFIX) || previewingOffline || !AppGraph.isInitialized()) return
        onlineRetryJob?.cancel()
        onlineRetryJob = scope.launch {
            combine(AppGraph.connectivity, AppGraph.offline, AppGraph.authRepository.account) { connected, offline, owner ->
                owner?.takeIf { connected && !offline }
            }.collectLatest { owner ->
                if (generation != currentGeneration || _state.value.phase != PlayerPhase.ERROR) return@collectLatest
                onlineRetry = null
                _state.value = _state.value.copy(canRetryOnline = false)
                if (owner == null || configStore.offlineMode) return@collectLatest
                val api = AppGraph.authRepository.currentApi() ?: return@collectLatest
                val copy = AppGraph.downloadManager.entries.value.singleOrNull { OfflineMedia.PREFIX + it.id == key }
                val target = withContext(Dispatchers.IO) {
                    onlineRetryFor(key, copy, owner, VerifiedRetry.active(owner, api), positionSec) {
                        api.getStreamList(it, forDownload = true)
                    }
                } ?: return@collectLatest
                val verified = VerifiedRetry(target, owner, api)
                if (generation != currentGeneration || _state.value.phase != PlayerPhase.ERROR || !verified.active()) {
                    return@collectLatest
                }
                onlineRetry = verified
                _state.value = _state.value.copy(canRetryOnline = true)
            }
        }
    }

    internal fun retryOnline() {
        val current = _state.value
        val verified = onlineRetry ?: return
        if (!current.canRetryOnline || current.phase != PlayerPhase.ERROR) return
        val target = verified.target
        if (!verified.active() || AppGraph.downloadManager.entries.value.none {
                OfflineMedia.PREFIX + it.id == target.key && it.bytesTotal == target.size
            }) {
            _state.value = current.copy(canRetryOnline = false)
            return
        }
        play(
            itemGuid = target.itemGuid, sourceMediaGuid = target.fileGuid, startPositionSec = target.positionSec,
            preferredFormat = current.formatSelection, autoSubtitle = !current.subtitlesDisabled,
            subtitleGuid = current.selectedSubtitleGuid, bypassCache = true,
        )
    }

    private fun cancelSubtitleSegmentFetches() {
        subtitleSegmentJobs.values.forEach { it.cancel() }
        subtitleSegmentJobs.clear()
        subtitlePending.clear()
    }

    private fun cancelAllSubtitleJobs() {
        subtitleLoadJob?.cancel()
        subtitleLoadJob = null
        cancelSubtitleSegmentFetches()
        subtitleRetryAfterMs.clear()
    }

    private fun clearSubtitlesInPlace() {
        subtitleGeneration++
        cancelAllSubtitleJobs()
        subtitleSegments = emptyList()
        subtitleSegmentCues.clear()
        staticSubtitleCues = emptyList()
        embeddedSubtitleActive = false
        _state.value = _state.value.copy(
            subtitleBitmap = null,
            subtitleBitmapPosition = 0f,
            subtitleBitmapSize = 0f,
            subtitleBitmapHeight = 0f,
        )
        stereoEngine?.selectEmbeddedSubtitle(enabled = false)
        setSubtitleText("")
    }

    private fun startSubtitleLoader(plan: PlaybackPlan, guid: String) {
        cancelAllSubtitleJobs()
        subtitlePlan = plan
        subtitleSegments = emptyList()
        subtitleSegmentCues.clear()
        staticSubtitleCues = emptyList()
        embeddedSubtitleActive = false
        _state.value = _state.value.copy(
            subtitleBitmap = null,
            subtitleBitmapPosition = 0f,
            subtitleBitmapSize = 0f,
            subtitleBitmapHeight = 0f,
        )
        val effectiveGuid = guid.ifBlank {
            if (_state.value.subtitlesDisabled) {
                ""
            } else {
                plan.subtitleTracks.firstOrNull { !it.isBitmap }?.guid.orEmpty()
            }
        }
        if (effectiveGuid.isBlank()) {
            subtitleGeneration++
            stereoEngine?.selectEmbeddedSubtitle(enabled = false)
            setSubtitleText("")
            return
        }
        val track = plan.subtitleTracks.firstOrNull { it.guid == effectiveGuid }
        val gen = ++subtitleGeneration
        val isHlsTarget = plan.target.isHlsStream
        // Native direct playback uses the same media clock for video and embedded
        // subtitles. Only external files and HLS renditions need a separate request.
        setSubtitleText("")
        if (track != null && !track.isExternal && !isHlsTarget &&
            !plan.isTranscoding && stereoEngine != null) {
            selectContainerSubtitle(plan, track)
            return
        }
        stereoEngine?.selectEmbeddedSubtitle(enabled = false)

        subtitleLoadJob = scope.launch {
            // 1. Only inspect the HLS master playlist for embedded tracks. An
            //    external VTT/ASS sidecar is always more reliable than the NAS
            //    transcode session's subtitle.m3u8 (whose segments can expire).
            val subtitlePlaylistUrl = if (isHlsTarget && (track == null || !track.isExternal)) {
                val master = withContext(Dispatchers.IO) {
                    repository.fetchText(plan.target.url, plan.target.headers)
                }
                if (gen != subtitleGeneration) return@launch
                master?.let { findSubtitlePlaylistUrl(it, plan.target.url, track) }
            } else {
                null
            }

            if (subtitlePlaylistUrl != null) {
                val playlist = withContext(Dispatchers.IO) {
                    repository.fetchText(subtitlePlaylistUrl, plan.target.headers)
                }
                if (gen != subtitleGeneration) return@launch
                subtitleSegments = playlist
                    ?.let { parseSubtitleSegments(it, subtitlePlaylistUrl) }
                    .orEmpty()
                updateSubtitle(_progress.value.positionMs)
                return@launch
            }

            // Never resolve a server track from a local playback plan.
            val parsedSidecar = withContext(Dispatchers.IO) {
                val text = when {
                    plan.demo != null && plan.itemGuid == LocalDemo.ID -> runCatching {
                        appContext.assets.open(LocalDemo.SUBTITLES).bufferedReader().use { it.readText() }
                    }.getOrNull()
                    plan.demo != null -> null
                    plan.isOffline && track?.isExternal == true -> localSubtitle(plan.itemGuid, effectiveGuid)
                    plan.isOffline -> null
                    else -> runCatching { repository.downloadSubtitle(effectiveGuid) }.getOrNull()
                }
                text?.takeIf { it.isNotBlank() }?.let { SubtitleParser.parse(it.toByteArray()) }.orEmpty()
            }
            if (gen != subtitleGeneration) return@launch
            if (parsedSidecar.isNotEmpty()) {
                staticSubtitleCues = parsedSidecar
                embeddedSubtitleActive = false
                stereoEngine?.selectEmbeddedSubtitle(enabled = false)
                Log.i(TAG, "subtitle sidecar cues=${staticSubtitleCues.size}")
                updateSubtitle(_progress.value.positionMs)
                return@launch
            }

            if (track != null && !track.isExternal && stereoEngine != null) {
                selectContainerSubtitle(plan, track)
            } else {
                stereoEngine?.selectEmbeddedSubtitle(enabled = false)
                setSubtitleText("")
            }
        }
    }

    private fun selectContainerSubtitle(plan: PlaybackPlan, track: SubtitleTrack) {
        embeddedSubtitleActive = true
        stereoEngine?.selectEmbeddedSubtitle(
            enabled = true,
            preferredIndex = plan.subtitleTracks.filterNot { it.isExternal }.indexOfFirst { it.guid == track.guid },
            preferredLanguage = track.language,
            preferredLabel = track.title,
            preferredFormat = track.format,
            bitmap = track.isBitmap,
        )
    }

    private fun ensureSubtitleSegment(plan: PlaybackPlan, index: Int) {
        if (index !in subtitleSegments.indices) return
        val segment = subtitleSegments[index]
        val key = segment.startMs
        if (subtitleSegmentCues.containsKey(key)) return
        val nowElapsed = SystemClock.elapsedRealtime()
        if (nowElapsed < (subtitleRetryAfterMs[key] ?: 0L)) return
        if (!subtitlePending.add(key)) return
        val gen = subtitleGeneration
        val job = scope.launch {
            val text = repository.fetchText(segment.url, plan.target.headers)
            if (gen != subtitleGeneration) return@launch
            subtitlePending.remove(key)
            subtitleSegmentJobs.remove(key)
            if (text != null) {
                subtitleRetryAfterMs.remove(key)
                subtitleSegmentCues[key] = text
                    .takeIf { it.isNotBlank() }
                    ?.toByteArray(Charsets.UTF_8)
                    ?.let { SubtitleParser.parse(it) }
                    .orEmpty()
                Log.i(
                    TAG,
                    "subtitle segment index=$index len=${text.length} " +
                        "cues=${subtitleSegmentCues[key]?.size}",
                )
                updateSubtitle(_progress.value.positionMs)
            } else {
                subtitleRetryAfterMs[key] = SystemClock.elapsedRealtime() + SUBTITLE_RETRY_COOLDOWN_MS
                Log.w(TAG, "subtitle segment index=$index fetch failed; will retry after cooldown")
            }
        }
        subtitleSegmentJobs[key] = job
    }

    private fun updateSubtitle(mediaTimeMs: Long) {
        val positionMs = _state.value.subtitleSettings.cueTimeMs(mediaTimeMs)
        if (staticSubtitleCues.isNotEmpty()) {
            setSubtitleText(SubtitleParser.cueAt(staticSubtitleCues, positionMs))
            return
        }
        val plan = subtitlePlan ?: return
        val segments = subtitleSegments
        if (segments.isEmpty()) return
        val match = segments.binarySearchBy(positionMs) { it.startMs }
        val index = if (match >= 0) match else (-match - 2).coerceAtLeast(0)
        // Never proactively fetch `index - 1`: after a seek, fnOS transcodes
        // forward from `index`, so `index - 1` does not exist and hangs until
        // timeout. Sequential playback already caches `index - 1` beforehand.
        for (fetchIdx in nextHlsSubtitlePrefetchIndices(index, segments.size)) {
            ensureSubtitleSegment(plan, fetchIdx)
        }
        fun cuesIn(i: Int) = segments.getOrNull(i)?.let { subtitleSegmentCues[it.startMs] }.orEmpty()
        setSubtitleText(SubtitleParser.cueAt(cuesIn(index), positionMs, cuesIn(index - 1), cuesIn(index + 1)))
    }

    private fun setSubtitleText(text: String) {
        if (text != _state.value.subtitleText) {
            _state.value = if (text.isNotBlank() && _state.value.subtitleBitmap != null) {
                _state.value.copy(
                    subtitleText = text,
                    subtitleBitmap = null,
                    subtitleBitmapPosition = 0f,
                    subtitleBitmapSize = 0f,
                    subtitleBitmapHeight = 0f,
                )
            } else {
                _state.value.copy(subtitleText = text)
            }
        }
    }

    private fun updateNetwork(value: PlayerUiState) {
        val plan = value.plan
        val cinema = stereoEngine
        if (plan == null || plan.isOffline || cinema == null ||
            (value.phase != PlayerPhase.PLAYING && value.phase != PlayerPhase.PREPARED)) {
            clearPriority()
            return
        }
        val traffic = AppGraph.downloadManager.traffic
        val snapshot = windowInfo()
        val fetching = snapshot?.needsNetwork ?: (readAhead == null && cinema.loading())
        val buffered = PlaybackNetwork.bufferMs(cinema.bufferedMs(), snapshot, value.speed)
        traffic.prioritizePlayback(PlaybackNetwork.priority(traffic.state.value.yieldDownload, fetching, buffered))
    }

    private fun startPolling(currentGeneration: Int) {
        pollJob?.cancel()
        pollJob = scope.launch {
            var lastProgressMs = 0L
            var lastNetworkMs = 0L
            while (currentGeneration == generation) {
                // Resolve 100 ms subtitle adjustments without driving the toolbar at 20 Hz.
                val pollCues = _state.value.playing &&
                    (staticSubtitleCues.isNotEmpty() || subtitleSegments.isNotEmpty())
                delay(if (pollCues) 50L else 200L)
                val cypress = player
                val cinema = stereoEngine
                val value = _state.value
                val networkMs = SystemClock.elapsedRealtime()
                if (networkMs - lastNetworkMs >= 400L) {
                    lastNetworkMs = networkMs
                    updateNetwork(value)
                }
                if (cypress == null && cinema == null) continue
                // The engine reports zero until its player exists. Keep the requested
                // position across slow GL initialization and paused backend changes.
                if (!prepared || value.phase == PlayerPhase.PREPARED ||
                    value.phase == PlayerPhase.IDLE || value.phase == PlayerPhase.ERROR) continue
                val currentProgress = _progress.value
                val activePlan = value.plan
                val needsTranscodeHeartbeat = activePlan != null &&
                    activePlan.isTranscoding &&
                    !activePlan.playLink.isNullOrBlank()
                if (value.phase == PlayerPhase.PAUSED && !seek.pending && currentProgress.durationMs > 0L) {
                    if (needsTranscodeHeartbeat &&
                        System.currentTimeMillis() - lastReportAt >= TRANSCODE_HEARTBEAT_INTERVAL_MS
                    ) {
                        reportProgress(force = false, keepAlive = true)
                    }
                    continue
                }
                val rawPosition = if (cinema != null) {
                    runCatching { cinema.getCurrentPosition() }.getOrDefault(currentProgress.positionMs)
                } else {
                    runCatching { cypress?.getCurrentPosition() ?: currentProgress.positionMs }
                        .getOrDefault(currentProgress.positionMs)
                }
                val now = System.currentTimeMillis()
                val elapsedMs = SystemClock.elapsedRealtime()
                val position = seek.position(rawPosition, elapsedMs)
                if (pollCues && elapsedMs - lastProgressMs < 200L) {
                    updateSubtitle(position)
                    continue
                }
                lastProgressMs = elapsedMs
                val duration = (if (cinema != null) {
                    runCatching { cinema.getDuration() }.getOrDefault(0L)
                } else {
                    runCatching { cypress?.getDuration() ?: 0L }.getOrDefault(0L)
                }).takeIf { it > 0L } ?: currentProgress.durationMs
                val plan = value.plan
                val skipStart = plan?.skipStartSec ?: 0
                val skipEnd = plan?.skipEndSec ?: 0
                val canSkipIntro = skipStart > 0 && position < skipStart * 1000L &&
                    (duration == 0L || skipStart * 1000L < duration * 0.95)
                val canSkipOutro = skipEnd > 0 && skipEnd < (duration / 1000L).toInt() &&
                    position >= skipEnd * 1000L && position < duration - 1000L
                if (allowOpeningSkip && value.playing && value.autoSkip && canSkipIntro && position < 2000L) {
                    seekTo(skipStart * 1000L)
                    continue
                }
                val nextProgress = PlayerProgressState(
                    positionMs = position,
                    durationMs = duration,
                    canSkipIntro = canSkipIntro,
                    canSkipOutro = canSkipOutro,
                )
                if (nextProgress != currentProgress) {
                    _progress.value = nextProgress
                }
                updateSubtitle(position)
                if (value.phase == PlayerPhase.PLAYING) {
                    val elapsedSinceReport = now - lastReportAt
                    val positionChanged = (position / 1000L).toInt() != lastReportedSec
                    if (elapsedSinceReport >= TRANSCODE_HEARTBEAT_INTERVAL_MS &&
                        (needsTranscodeHeartbeat || positionChanged)
                    ) {
                        reportProgress(force = false, keepAlive = needsTranscodeHeartbeat)
                    }
                }
            }
        }
    }

    private fun reportProgress(force: Boolean, keepAlive: Boolean = false, ended: Boolean = _state.value.phase == PlayerPhase.ENDED) {
        val plan = _state.value.plan ?: return
        val currentProgress = _progress.value
        val durationSec = (currentProgress.durationMs / 1000L).toInt().takeIf { it > 0 } ?: plan.durationSec
        val positionSec = if (ended && durationSec > 0) durationSec else (currentProgress.positionMs / 1000L).toInt()
        if (plan.demo != null) {
            if (prepared && plan.itemGuid == LocalDemo.ID) {
                val state = _state.value
                plan.demo.rememberPosition(positionSec, state.selectedAudioGuid, !state.subtitlesDisabled)
            }
            return
        }
        if (plan.isOffline) {
            if (previewingOffline) return
            val cache = cachedProgress ?: return
            if (prepared && (ended || positionSec != lastReportedSec)) {
                lastReportedSec = positionSec
                lastReportAt = System.currentTimeMillis()
                val id = plan.itemGuid.removePrefix(OfflineMedia.PREFIX)
                scope.launch(cache.writer) {
                    val pending = try {
                        cache.remember(id, positionSec, durationSec, ended)
                    } catch (_: java.io.IOException) {
                        // If internal storage fills up, still preserve the cache's own position.
                        runCatching { cache.saveFallback(id, if (ended) 0 else positionSec) }
                        null
                    }
                    if (pending != null) scope.launch(Dispatchers.IO) {
                        cache.upload(pending)
                    }
                }
            }
            return
        }
        val isTranscodeKeepAlive = keepAlive && plan.isTranscoding && !plan.playLink.isNullOrBlank()
        if (!prepared || playbackOwner != AppGraph.posters?.namespace) return
        if (positionSec < 2 && !isTranscodeKeepAlive) return
        if (!force && !isTranscodeKeepAlive && positionSec == lastReportedSec) return
        lastReportedSec = positionSec
        lastReportAt = System.currentTimeMillis()
        val subtitlesDisabled = _state.value.subtitlesDisabled
        val selectedSubtitleGuid = _state.value.selectedSubtitleGuid
        val selectedVideo = plan.videoTracks.getOrNull(plan.sourceIndex)
        val mediaGuid = selectedVideo?.mediaGuid?.ifBlank { null } ?: plan.playInfo.mediaGuid
        val videoGuid = selectedVideo?.guid?.ifBlank { null } ?: plan.playInfo.videoGuid
        val audioGuid = _state.value.selectedAudioGuid?.takeUnless { it.startsWith(LOCAL_AUDIO_GUID_PREFIX) }
            ?.ifBlank { null } ?: plan.selectedAudioGuid.ifBlank { plan.playInfo.audioGuid }
        val resolution = if (plan.isTranscoding) {
            plan.transcodeResolution
        } else {
            selectedVideo?.resolutionType.orEmpty()
        }
        val bitrate = if (plan.isTranscoding) {
            plan.transcodeBitrate
        } else {
            selectedVideo?.bitrate ?: 0L
        }
        val playLink = plan.playLink?.takeIf { plan.isTranscoding && it.isNotBlank() }
        val speed = _state.value.speed
        val guid = plan.playInfo.guid.ifBlank { plan.itemGuid }
        val resumeSec = if (ended) 0 else positionSec
        val owner = playbackOwner
        lastOnlineReport = reports.submit(guid, resumeSec, mediaGuid) {
            runCatching {
                withContext(Dispatchers.IO) {
                    if (owner != AppGraph.posters?.namespace) return@withContext
                    repository.recordProgress(
                        owner = owner,
                        itemGuid = guid,
                        mediaGuid = mediaGuid,
                        videoGuid = videoGuid,
                        audioGuid = audioGuid,
                        subtitleGuid = if (subtitlesDisabled) {
                            "no_display"
                        } else {
                            selectedSubtitleGuid ?: plan.playInfo.subtitleGuid
                        },
                        positionSec = positionSec,
                        durationSec = durationSec,
                        speed = speed,
                        playLink = playLink,
                        resolution = resolution,
                        bitrate = bitrate,
                    )
                }
            }
        }
    }

    private fun releasePlayerInternal(keepError: Boolean = false) {
        onlineRetryJob?.cancel()
        onlineRetryJob = null
        onlineRetry = null
        episodeJob?.cancel()
        episodeJob = null
        clearPriority()
        readAhead?.close()
        readAhead = null
        val playLink = _state.value.plan?.playLink
        val owner = playbackOwner
        val pendingReport = lastOnlineReport
        playbackOwner = null
        lastOnlineReport = null
        if (!playLink.isNullOrBlank()) {
            scope.launch(Dispatchers.IO) {
                pendingReport?.join()
                if (owner == AppGraph.posters?.namespace) runCatching { repository.releasePlayback(playLink) }
            }
        }
        pollJob?.cancel()
        pollJob = null
        runCatching { player?.pause() }
        runCatching { player?.unregisterCypressMediaPlayerCallback() }
        runCatching { player?.close() }
        player = null
        runCatching { stereoEngine?.release() }
        stereoEngine = null
        _ambientLight.value = AmbientLightSample()
        prepared = false
        seek.reset()
        proxyUrl?.let { runCatching { proxy.unregister(it) } }
        proxyUrl = null
        directRoute = null
        subtitleGeneration++
        cancelAllSubtitleJobs()
        subtitlePlan = null
        subtitleSegments = emptyList()
        subtitleSegmentCues.clear()
        staticSubtitleCues = emptyList()
        embeddedSubtitleActive = false
        if (keepError) {
            _state.value = _state.value.clearDecoderInfo()
        } else {
            _progress.value = PlayerProgressState()
            _state.value = _state.value.clearDecoderInfo().copy(
                phase = PlayerPhase.IDLE,
                plan = null,
                virtualSurroundAuto = if (inDemo) _state.value.virtualSurroundAuto else configStore.virtualSurroundAuto,
                playing = false,
                subtitleText = "",
                endedWithNext = false,
                videoWidth = 0,
                videoHeight = 0,
                colorPipelineLabel = "",
                locked = false,
            )
        }
        syncSurround(null)
    }

    private fun releasePlayer() {
        if (!releasing.compareAndSet(false, true)) return
        try {
            releasePlayerInternal()
        } finally {
            releasing.set(false)
        }
    }

    companion object {
        private const val TAG = "FntvPlayer"
        private const val TRANSCODE_HEARTBEAT_INTERVAL_MS = 15_000L
        private const val MAX_TRANSCODE_RECOVERIES = 2
        private const val TRANSCODE_RECOVERY_RESET_MS = 60_000L
        private const val SUBTITLE_RETRY_COOLDOWN_MS = 5_000L

        internal fun shouldRecoverTranscodeSession(
            isTranscoding: Boolean,
            errorKind: PlaybackErrorKind,
            recentRecoveries: Int,
            maxRecoveries: Int = MAX_TRANSCODE_RECOVERIES,
        ): Boolean = isTranscoding &&
            errorKind == PlaybackErrorKind.SESSION_EXPIRED &&
            recentRecoveries < maxRecoveries

        internal fun nextHlsSubtitlePrefetchIndices(index: Int, segmentCount: Int): List<Int> {
            if (segmentCount <= 0) return emptyList()
            return listOf(index, index + 1).filter { it in 0 until segmentCount }
        }
    }
}
