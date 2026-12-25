package com.yingqiao.bridge.ui.player

import android.os.SystemClock
import android.util.Log
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pico.spatial.core.ecs.AccessibilityComponent
import com.pico.spatial.core.ecs.AnchorComponent
import com.pico.spatial.core.ecs.AttachmentPanelComponent
import com.pico.spatial.core.ecs.CollisionComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.HoverEffectComponent
import com.pico.spatial.core.ecs.InteractableComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.VideoComponent
import com.pico.spatial.core.ecs.VideoPlayerComponent
import com.pico.spatial.core.ecs.anchor.AnchorTarget
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.PhysicsMaterialResource
import com.pico.spatial.core.ecs.resource.ShapeResource
import com.pico.spatial.core.ecs.resource.SurfaceRenderTexture
import com.pico.spatial.core.ecs.simulation.CollisionResponseMode
import com.pico.spatial.core.ecs.video.DisplayMode
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.content.panelSize
import com.pico.spatial.ui.foundation.content.setAccessibilityActions
import com.pico.spatial.ui.foundation.gesture.SpatialDragValue
import com.pico.spatial.ui.foundation.gesture.TargetEntity
import com.pico.spatial.ui.foundation.gesture.detectSpatialDragGesture
import com.pico.spatial.ui.foundation.gesture.detectSpatialPointerEvent
import com.pico.spatial.ui.foundation.gesture.detectSpatialTapGesture
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter
import com.pico.spatial.ui.platform.LocalSpatialContainerRecenterManager
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import com.yingqiao.bridge.domain.model.StereoMode
import com.yingqiao.bridge.domain.model.VrHudPosition
import com.yingqiao.bridge.ui.player.components.StageLoading
import kotlin.math.hypot
import kotlinx.coroutines.delay

const val PLAYER_STAGE_ID = "YqPlayerStage"

private const val TAG = "FntvVrStage"

// The Stage origin is aligned to the user's feet; PICO's SpatialVideo sample
// uses 1.65m as the eye height.
private const val STAGE_EYE_HEIGHT = VrHudPosition.EYE_HEIGHT
private const val ANCHOR_COLLIDER_Z_OFFSET = 0.006f
private const val ANCHOR_COLLIDER_DEPTH = 0.024f
private val HUD_WIDTH_DP = 960.dp
private val HUD_HEIGHT_DP = 260.dp
private val DEFAULT_ANCHOR_BOUNDS = AnchorBounds(
    normCenterX = 0.388f,
    normCenterY = 0.338f,
    normWidth = 48f / 960f,
    normHeight = 48f / 260f,
)
private val DEFAULT_LOCK_BOUNDS = AnchorBounds(
    normCenterX = 0.45f,
    normCenterY = 0.338f,
    normWidth = 48f / 960f,
    normHeight = 48f / 260f,
)

private fun Entity.placeFacingViewer(position: VrHudPosition) = placeAt(computeVrHudPose(position))

private fun Entity.placeAt(pose: VrHudPose, position: VrHudPosition = pose.position) {
    val transform = components[TransformComponent::class.java]
        ?: TransformComponent().also { components.set(it) }
    transform.setPosition(Vector3(position.x, position.y, position.z))
    transform.setQuaternion(Quat(pose.qx, pose.qy, pose.qz, pose.qw))
}

// A full-space host can have a separate composition from the Activity window.
@Composable
private fun stageModelOwner(): ViewModelStoreOwner {
    LocalViewModelStoreOwner.current?.let { return it }
    val owner = remember {
        object : ViewModelStoreOwner {
            override val viewModelStore = ViewModelStore()
        }
    }
    DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
    return owner
}

@Composable
fun PlayerStageScreen() {
    val model: PlayerStageViewModel = viewModel(
        viewModelStoreOwner = stageModelOwner(),
        factory = PlayerStageViewModel.Factory,
    )
    val controller = model.controller
    val state by model.state.collectAsStateWithLifecycle()
    val navigator = LocalSpatialNavigator.current
    val activity = LocalActivity.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Attach before registering the observer: ON_RESUME can be delivered synchronously.
    val mount = remember(model) { StageMount() }
    DisposableEffect(mount) {
        model.onEvent(PlayerStageEvent.Attached, mount)
        if (controller.hasStageSurface(mount)) {
            runCatching { navigator.minimizeWindowContainer("YqMainWindow") }
        }
        onDispose { model.onEvent(PlayerStageEvent.Detached, mount) }
    }
    DisposableEffect(lifecycleOwner, mount) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) model.onEvent(PlayerStageEvent.Paused, mount)
            if (event == Lifecycle.Event.ON_RESUME) model.onEvent(PlayerStageEvent.Resumed, mount)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(activity) {
        activity?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            activity?.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // AppRoot owns navigation for both cinema and VR, including restoring the window.
    val closeStage = { model.onEvent(PlayerStageEvent.Close, mount) }

    // A window handoff may recompose this Stage once before the navigator closes it.
    if (state.plan != null && !state.shouldUseStage) return
    val visit = remember(state.cinemaMode) { CinemaVisit(state.recenterRequest) }
    if (state.cinemaMode) CinemaCalibration(visit, controller, state.recenterRequest)
    val hasBackend = controller.stereoEngine != null || controller.player != null
    if (state.plan != null && hasBackend && state.error == null) {
        // Switching a dome to a flat movie changes the reference frame, not the playback session.
        key(state.effectiveFormat().isImmersive) { PlayerScene(state, controller, closeStage, visit) }
    } else {
        StageLoading(
            state.error, closeStage,
            if (state.canRetryAudio) controller::retryOfflineAudio else null,
            if (state.canRetryOnline) controller::retryOnline else null,
            visit.eye,
        )
    }
}

/** Keep requests and stable capture alive through loading, errors and player replacement. */
@Composable
private fun CinemaCalibration(visit: CinemaVisit, controller: PlayerController, appRequest: Int) {
    val manager = LocalSpatialContainerRecenterManager.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by lifecycle.currentStateAsState()
    val resumed = state.isAtLeast(Lifecycle.State.RESUMED)
    val context = LocalContext.current
    val request = visit.request(appRequest)
    DisposableEffect(manager, visit) {
        val unsubscribe = visit.subscribe(manager)
        onDispose { unsubscribe() }
    }
    DisposableEffect(visit, resumed) {
        if (resumed) visit.tracking.start()
        onDispose { visit.tracking.stop() }
    }
    LaunchedEffect(visit, resumed, request) {
        if (!resumed || !visit.needsPlacement(request)) return@LaunchedEffect
        val settle = visit.settleMs(request)
        val sample = visit.tracking.capture(settle)
        // An incoming callback can precede the recomposition that cancels this effect.
        val current = controller.state.value
        if (!current.cinemaMode || request != visit.request(current.recenterRequest) ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
        val pose = visit.finish(request, sample)
        if (pose != null) {
            Log.i("FnCinema", "centered horizontal=${pose.pitch == 0f} roll=0 settleMs=$settle")
        } else if (visit.eye == null) {
            android.widget.Toast.makeText(context, "影院定位暂不可用，请保持头部稳定后重新进入", android.widget.Toast.LENGTH_SHORT).show()
            controller.setCinemaMode(false)
        } else {
            Log.w("FnCinema", "No settled pose; previous placement retained")
        }
    }
}

@Composable
private fun PlayerScene(state: PlayerUiState, controller: PlayerController, onClose: () -> Unit, visit: CinemaVisit) {
    val player = controller.player
    val stereoEngine = controller.stereoEngine
    val plan = state.plan ?: return
    if (stereoEngine == null && player == null) return

    val context = LocalContext.current
    val density = LocalDensity.current
    val converter = LocalPhysicalLengthConverter.current
    val latestController by rememberUpdatedState(controller)

    val isVr = state.effectiveFormat().isImmersive
    val cinema = remember { if (isVr) null else CinemaStage(state.cinema.room, visit) }
    val layout = if (isVr) null else state.cinema.layout(state.eyeAspect())
    val videoEntity = remember { Entity() }
    val hudEntity = remember { Entity() }
    val hudAnchorColliderEntity = remember { Entity() }
    // Only the native VR dome uses the draggable mesh, its lights and its collider.
    val lockOrbRig = remember { if (isVr) StageLockOrbFactory.create(Entity()) else null }
    val lockOrbEntity = lockOrbRig?.rootEntity
    val tapCatcherEntity = remember { Entity() }
    val subtitleEntity = remember { Entity() }
    var hudPanelEntityRef by remember { mutableStateOf<Entity?>(null) }
    var anchorPanelEntityRef by remember { mutableStateOf<Entity?>(null) }
    var hudVisible by remember { mutableStateOf(!state.locked) }
    var hudInteraction by remember { mutableStateOf(0) }
    var hudPressed by remember { mutableStateOf(false) }
    var anchorDragging by remember { mutableStateOf(false) }
    var lockVisible by remember { mutableStateOf(state.locked) }
    var lockInteraction by remember { mutableStateOf(0) }
    var lockOrbDragging by remember { mutableStateOf(false) }
    var anchorBounds by remember { mutableStateOf(DEFAULT_ANCHOR_BOUNDS) }
    var lockBounds by remember { mutableStateOf(DEFAULT_LOCK_BOUNDS) }

    val metresPerPixel = converter.dpToLength(with(density) { 1f.toDp() }, LengthUnit.Meters)

    val lockOrbDragDistancePx = remember { floatArrayOf(0f) }
    val lastOverlayHideAtMs = remember { longArrayOf(0L) }
    val lastLockEnteredAtMs = remember { longArrayOf(0L) }
    val latestLocked by rememberUpdatedState(state.locked)
    val latestHudVisible by rememberUpdatedState(hudVisible)
    val latestState by rememberUpdatedState(state)
    val latestLockVisible by rememberUpdatedState(lockVisible)
    val metresPerDp = converter.dpToLength(1.dp, LengthUnit.Meters)
    val hudSize = if (isVr) panelSize(HUD_WIDTH_DP, HUD_HEIGHT_DP) else {
        val width = CinemaDock.widthDp(metresPerDp)
        panelSize(width.dp, CinemaDock.HEIGHT_DP.dp)
    }
    var hovering by remember { mutableStateOf(false) }
    val lastWake = remember { longArrayOf(0L) }
    val anchorSize = panelSize(52.dp, 52.dp)
    val hudWidthM = converter.dpToLength(HUD_WIDTH_DP, LengthUnit.Meters)
    val hudHeightM = converter.dpToLength(HUD_HEIGHT_DP, LengthUnit.Meters)
    // Only the native VR dome owns a draggable HUD.
    val home = state.vrHudPosition
    val hudDrag = remember { VrHudDrag(home) }
    var lockOrbPosition by remember { mutableStateOf(home) }
    val unlockTapSlopPx = with(density) { 14.dp.toPx() }
    // Leave space for two languages wrapping to four lines at the largest size.
    val subtitleSize = panelSize(CinemaDock.CAPTION_WIDTH_DP.dp, 340.dp)
    val spatialCaptions = useSpatialCaptions(stereoEngine?.directSurfaceMode == true,
        state.effectiveFormat().stereo != StereoMode.MONO, stereoEngine != null)
    val hasSubtitle = spatialCaptions && (state.subtitleText.isNotBlank() || state.subtitleBitmap != null)
    // The dome has no frame edges. Move the panel through the central field of view,
    // keeping it above the default HUD at its lowest setting.
    val subtitleY = layout?.captionOffset(state.subtitleSettings.heightFraction)
        ?: (STAGE_EYE_HEIGHT + (state.subtitleSettings.heightFraction - 0.5f) * 0.64f)
    val hudShown = hudVisible && !state.locked
    val lockShown = state.locked && lockVisible
    val anchorColliderActive = isVr && hudShown && state.panel == PlayerPanel.CONTROLS
    val hudStatus = if (state.locked) "已锁定" else when (state.panel) {
        PlayerPanel.CONTROLS -> if (state.playing) "正在播放" else "已暂停"
        PlayerPanel.CINEMA -> "${state.cinema.room.label} · ${state.cinema.seat.label}"
        PlayerPanel.SETTINGS -> if (isVr) "播放设置" else "更多"
        PlayerPanel.EPISODES -> "选集"
        PlayerPanel.SUBTITLES -> "音轨与字幕"
        PlayerPanel.SOURCES -> "片源"
    }
    val anchorStatus = if (anchorDragging) "正在拖动" else "按住拖动播放栏"
    val subtitleStatus = when {
        state.subtitleBitmap != null -> "图像字幕"
        hasSubtitle -> "文字字幕"
        else -> "无字幕"
    }

    fun alignAnchorInput() {
        if (anchorDragging) return
        val pose = hudDrag.inputPose
        val centre = pose.localPoint(
            anchorBounds.normCenterX * hudWidthM,
            anchorBounds.normCenterY * hudHeightM,
            ANCHOR_COLLIDER_Z_OFFSET,
        )
        hudAnchorColliderEntity.placeAt(pose, centre)
    }

    fun endAnchorDrag(source: AnchorSource? = null) {
        if (!hudDrag.end(source)) return
        anchorDragging = false
        alignAnchorInput()
        if (isVr) latestController.setVrHudPosition(hudDrag.position)
        hudInteraction++
    }

    fun hideHud() {
        if (hudVisible) {
            lastOverlayHideAtMs[0] = SystemClock.elapsedRealtime()
        }
        hudVisible = false
        hovering = false
        hudPressed = false
        endAnchorDrag()
    }

    fun hideLock() {
        if (lockVisible) {
            lastOverlayHideAtMs[0] = SystemClock.elapsedRealtime()
        }
        lockVisible = false
        lockOrbDragging = false
        lockOrbRig?.setDraggingVisual(false)
    }

    fun setLockOrbPosition(position: VrHudPosition) {
        lockOrbPosition = position
        lockOrbEntity?.placeFacingViewer(position)
    }

    fun spawnLockOrb() {
        if (!isVr) return
        // Start at the actual lock button, including the bar's new depth.
        setLockOrbPosition(
            computeVrHudPose(hudDrag.position).localPoint(
                lockBounds.normCenterX * hudWidthM,
                lockBounds.normCenterY * hudHeightM,
                0.02f,
            ),
        )
    }

    fun enterLockedMode() {
        spawnLockOrb()
        lockOrbRig?.setDraggingVisual(false)
        lockOrbDragging = false
        lastLockEnteredAtMs[0] = SystemClock.elapsedRealtime()
        lockVisible = true
        lockInteraction++
        hideHud()
        latestController.setLocked(true)
        Log.i(TAG, "stage entered locked mode vr=$isVr")
    }

    fun unlockControls(source: String) {
        if (!latestLocked || !latestLockVisible) return
        if (SystemClock.elapsedRealtime() - lastLockEnteredAtMs[0] < 250L) return
        Log.i(TAG, "stage unlock source=$source")
        lockOrbDragging = false
        lockOrbRig?.setDraggingVisual(false)
        lockVisible = false
        latestController.setLocked(false)
        hudVisible = true
        hudInteraction++
    }

    fun wakeOverlayOnTap(source: String) {
        if (SystemClock.elapsedRealtime() - lastOverlayHideAtMs[0] < 180L) return
        if (latestLocked) {
            if (!latestLockVisible || cinema?.rig?.recall(onlyIfLost = true) == true) {
                if (!latestLockVisible) cinema?.rig?.recall()
                Log.i(TAG, "stage wake unlock control source=$source")
                lockVisible = true
                lockInteraction++
            }
            return
        }
        if (cinema != null && latestHudVisible && source == "inputBus" &&
            cinema.rig.recall(onlyIfLost = true)) {
            lastWake[0] = SystemClock.elapsedRealtime()
            latestController.setPanel(PlayerPanel.CONTROLS)
            hudInteraction++
        }
        if (!latestHudVisible) {
            lastWake[0] = SystemClock.elapsedRealtime()
            cinema?.rig?.recall()
            Log.i(TAG, "stage wake HUD source=$source")
            hudVisible = true
            hudInteraction++
        }
    }

    fun applyAnchorCollider(bounds: AnchorBounds) {
        val boxW = (bounds.normWidth * hudWidthM * 1.45f).coerceAtLeast(0.07f)
        val boxH = (bounds.normHeight * hudHeightM * 1.45f).coerceAtLeast(0.07f)
        alignAnchorInput()
        hudAnchorColliderEntity.components.set(
            CollisionComponent(
                collisionShape = listOf(
                    ShapeResource.createBox(Vector3(boxW, boxH, ANCHOR_COLLIDER_DEPTH)),
                ),
                physicsMaterial = PhysicsMaterialResource(),
                collisionResponseMode = CollisionResponseMode.TRIGGER_LITE,
            ),
        )
    }

    fun syncInteractionTargets(shown: Boolean, showLock: Boolean, anchorActive: Boolean) {
        // The cinema swaps the dock contents in place. VR keeps its separate, draggable lock.
        val panelVisible = shown || (cinema != null && showLock)
        hudEntity.enabled = panelVisible
        hudPanelEntityRef?.enabled = panelVisible
        hudAnchorColliderEntity.enabled = anchorActive
        anchorPanelEntityRef?.enabled = anchorActive
        if (anchorActive) {
            if (!hudAnchorColliderEntity.components.has(InteractableComponent::class.java)) {
                hudAnchorColliderEntity.components.set(InteractableComponent())
            }
            if (!hudAnchorColliderEntity.components.has(HoverEffectComponent::class.java)) {
                hudAnchorColliderEntity.components.set(HoverEffectComponent())
            }
        } else {
            hudAnchorColliderEntity.components.remove(HoverEffectComponent::class.java)
            hudAnchorColliderEntity.components.remove(InteractableComponent::class.java)
        }

        if (lockOrbRig != null) {
            val orb = lockOrbRig.rootEntity
            lockOrbRig.setVisible(showLock)
            if (showLock) {
                if (!orb.components.has(InteractableComponent::class.java)) {
                    orb.components.set(InteractableComponent())
                }
                if (!orb.components.has(HoverEffectComponent::class.java)) {
                    orb.components.set(HoverEffectComponent())
                }
            } else {
                orb.components.remove(HoverEffectComponent::class.java)
                orb.components.remove(InteractableComponent::class.java)
            }
        }

        // The room's background lies behind the dock. A pinch there can recover a lost dock.
        val tapCatcherActive = cinema != null || (!showLock && !shown)
        tapCatcherEntity.enabled = tapCatcherActive
        if (tapCatcherActive) {
            if (!tapCatcherEntity.components.has(InteractableComponent::class.java)) {
                tapCatcherEntity.components.set(InteractableComponent())
            }
        } else {
            tapCatcherEntity.components.remove(InteractableComponent::class.java)
        }
    }

    fun beginAnchorDrag(source: AnchorSource) {
        if (latestLocked || !latestHudVisible || !hudDrag.begin(source)) return
        anchorDragging = true
        hudInteraction++
    }

    fun moveAnchor(source: AnchorSource, value: SpatialDragValue) {
        if (latestLocked || !anchorDragging) return
        val delta = value.dragAmount
        if (hudDrag.move(source, delta.x, delta.y, delta.z, metresPerPixel)) {
            hudEntity.placeFacingViewer(hudDrag.position)
        }
    }

    val isDirectVr = stereoEngine?.directSurfaceMode == true
    val surface = remember(
        isDirectVr, state.videoWidth, state.videoHeight,
    ) { state.stageSurface(isDirectVr) }
    val (surfaceW, surfaceH) = surface
    val effectiveFormat = state.effectiveFormat()
    val dimensionMode = effectiveFormat.toDimensionMode()
    val stereoDisplay = effectiveFormat.stereo != StereoMode.MONO
    var lastAppliedMeshKey by remember { mutableStateOf("") }
    val ownedMesh = remember { arrayOfNulls<MeshResource>(1) }
    val currentMeshKey = if (isVr) {
        "${effectiveFormat.name}:${state.vrProjection.name}:${state.vrFov}:${state.vrScreenDistance}"
    } else "screen:${state.cinema.curved}"

    fun placeScreen(transform: TransformComponent) {
        if (layout == null) {
            transform.setPosition(Vector3(0f, STAGE_EYE_HEIGHT, 0f))
        } else {
            transform.setPosition(Vector3(0f, layout.center, -layout.distance))
            transform.setScaleVector(Vector3(layout.width, layout.height, layout.width))
        }
    }

    // Compose disposes effects in reverse order. Detach the output surface before the entity.
    DisposableEffect(Unit) {
        onDispose {
            videoEntity.destroy()
            hudAnchorColliderEntity.destroy()
            lockOrbRig?.dispose()
            hudEntity.destroy()
            tapCatcherEntity.destroy()
            subtitleEntity.destroy()
            cinema?.dispose()
        }
    }

    val ready = cinema?.mounted == true
    val lifecycleOwner = LocalLifecycleOwner.current
    val lifecycleState by lifecycleOwner.lifecycle.currentStateAsState()
    val active = ready && lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val centerRequest = visit.request(state.recenterRequest)
    val placement = visit.placement
    LaunchedEffect(ready, placement) {
        if (ready && placement != null) {
            cinema.rig.position(placement.pose)
            hudInteraction++
        }
    }
    LaunchedEffect(visit.failed) {
        if (cinema != null && visit.failed != null) {
            cinema.notice = "暂时无法回正，请保持头部稳定后重试"
            visit.failed = null
        }
    }
    // A parked controller can hover over the bar even when its owner looks at the ceiling.
    val allowHint = active && !state.locked && !hudPressed &&
        (state.panel == PlayerPanel.CONTROLS || state.panel == PlayerPanel.CINEMA)
    LaunchedEffect(allowHint, centerRequest, state.cinema.elevation, placement) {
        if (allowHint && placement != null && !visit.needsPlacement(centerRequest)) {
            cinema?.rig?.suggestRecenter(centerRequest, state.cinema.elevation, CinemaHintHistory(context))
        }
    }
    LaunchedEffect(cinema?.notice) {
        if (cinema != null && cinema.notice.isNotEmpty()) {
            delay(3200)
            cinema.notice = ""
        }
    }
    LaunchedEffect(layout) {
        videoEntity.components[TransformComponent::class.java]?.let { placeScreen(it) }
    }
    val request = cinema?.requested
    val illuminate = state.wantsCinemaLight && stereoEngine?.directSurfaceMode == false
    AmbientSurface(stereoEngine, ready && illuminate && cinema?.lightAvailable == true)
    // One effect per target. Publishing the result must not start the same switch twice.
    val targetRoom = request ?: cinema?.displayed
    LaunchedEffect(ready, layout, targetRoom, illuminate) {
        if (!ready || layout == null || targetRoom == null) return@LaunchedEffect
        val settings = latestController.state.value.cinema.copy(room = targetRoom)
        val actual = cinema.place(layout, settings, illuminate)
        val current = latestController.state.value.cinema
        if (current.room != actual) latestController.configureCinema(current.copy(room = actual))
    }
    LaunchedEffect(ready, cinema?.displayed, state.cinema.light, state.brightness, illuminate, layout) {
        if (ready && illuminate) {
            controller.ambientLight.collect { cinema.light(it, state.cinema.light.gain, state.brightness) }
        }
    }

    DisposableEffect(
        state.backendGeneration,
        player,
        stereoEngine,
        plan.itemGuid,
        isVr,
        dimensionMode,
        stereoDisplay,
        surface.surfaceKeyW,
        surface.surfaceKeyH,
    ) {
        val spec = buildVideoSpec(state)
        lastAppliedMeshKey = currentMeshKey
        ownedMesh[0] = spec.mesh
        videoEntity.components.set(TransformComponent().also { placeScreen(it) })
        var ownedSrt: SurfaceRenderTexture? = null
        var ownedSurface: android.view.Surface? = null

        if (stereoEngine != null) {
            Log.i(
                TAG,
                "Stage bind VideoComponent directVr=$isDirectVr surface=${surfaceW}x${surfaceH} " +
                    "format=$effectiveFormat proj=${state.vrProjection} fov=${state.vrFov} dim=$dimensionMode",
            )
            val srt = SurfaceRenderTexture(surfaceW, surfaceH, 3)
            srt.toGlobal()
            ownedSrt = srt
            spec.material.bindSurfaceRenderTexture(srt)
            val outSurface = if (srt.valid) srt.acquireSurface() else null
            ownedSurface = outSurface
            if (outSurface != null) {
                stereoEngine.bindOutputSurface(outSurface, surfaceW, surfaceH)
            }
            val component = VideoComponent(spec.mesh, spec.material)
            videoEntity.components.remove(VideoPlayerComponent::class.java)
            videoEntity.components.set(component)
            // Leave VR spheres on DisplayMode.NONE (default) so VideoDimensionMode
            // provides the stereo split, matching PICO's official SpatialVideo sample.
            if (!isVr) {
                component.setDisplayMode(if (spec.stereo) DisplayMode.STEREO else DisplayMode.MONO)
            }
        } else if (player != null) {
            val component = VideoPlayerComponent(player, spec.mesh, spec.material)
            videoEntity.components.remove(VideoComponent::class.java)
            videoEntity.components.set(component)
            if (!isVr) {
                component.setDisplayMode(if (spec.stereo) DisplayMode.STEREO else DisplayMode.MONO)
            }
        }

        onDispose {
            if (ownedSurface != null) {
                stereoEngine?.unbindOutputSurface(ownedSurface)
                runCatching { ownedSurface.release() }
            }
            runCatching { videoEntity.components.remove(VideoComponent::class.java) }
            runCatching { videoEntity.components.remove(VideoPlayerComponent::class.java) }
            runCatching { ownedSrt?.close() }
            runCatching { spec.material.close() }
            runCatching { ownedMesh[0]?.close() }
            ownedMesh[0] = null
        }
    }

    // A projection or curve change only needs a new mesh. Sizing uses its transform.
    LaunchedEffect(currentMeshKey) {
        if (currentMeshKey == lastAppliedMeshKey) return@LaunchedEffect
        val newMesh = buildVideoMesh(state)
        val swapped = videoEntity.components[VideoComponent::class.java]?.let {
            it.setMesh(newMesh)
            true
        } ?: videoEntity.components[VideoPlayerComponent::class.java]?.let {
            it.setMesh(newMesh)
            true
        } ?: false
        if (!swapped) {
            newMesh.close()
        } else {
            val oldMesh = ownedMesh[0]
            ownedMesh[0] = newMesh
            runCatching { oldMesh?.close() }
            lastAppliedMeshKey = currentMeshKey
            Log.i(
                TAG,
                "Stage hot-swapped mesh format=$effectiveFormat proj=${state.vrProjection} " +
                    "fov=${state.vrFov} dist=${state.vrScreenDistance}",
            )
        }
    }

    LaunchedEffect(state.locked) {
        if (state.locked) {
            hideHud()
        } else {
            lockVisible = false
            lockOrbDragging = false
            lockOrbRig?.setDraggingVisual(false)
        }
    }

    LaunchedEffect(hasSubtitle) {
        subtitleEntity.enabled = hasSubtitle
    }

    LaunchedEffect(state.phase) {
        if (!state.locked && (state.phase == PlayerPhase.ENDED || state.phase == PlayerPhase.PAUSED)) hudVisible = true
    }

    LaunchedEffect(hudVisible, state.locked, anchorDragging, hudInteraction, hudPressed, hovering, state.playing, state.panel, request) {
        if (hudVisible &&
            !state.locked &&
            !anchorDragging && !hudPressed && !hovering && request == null &&
            state.playing &&
            state.panel == PlayerPanel.CONTROLS
        ) {
            delay(5000)
            hideHud()
        }
    }

    LaunchedEffect(state.locked, lockVisible, lockOrbDragging, lockInteraction) {
        if (state.locked && lockVisible && !lockOrbDragging) {
            delay(5000)
            hideLock()
        }
    }

    LaunchedEffect(Unit) {
        PlayerInputBus.taps.collect {
            wakeOverlayOnTap("inputBus")
        }
    }

    LaunchedEffect(hudShown, lockShown, anchorColliderActive, state.panel, hudPanelEntityRef) {
        if (cinema != null && hudPanelEntityRef != null) {
            Log.i("FnCinema", "controls visible=$hudShown lock=$lockShown panel=${state.panel}")
        }
        syncInteractionTargets(
            shown = hudShown,
            showLock = lockShown,
            anchorActive = anchorColliderActive,
        )
    }

    LaunchedEffect(anchorBounds, hudWidthM, hudHeightM, anchorDragging) {
        if (isVr && !anchorDragging) applyAnchorCollider(anchorBounds)
    }

    LaunchedEffect(home) {
        if (!isVr) return@LaunchedEffect
        hudDrag.sync(home)
        if (!anchorDragging) {
            hudEntity.placeFacingViewer(hudDrag.position)
            alignAnchorInput()
        }
    }

    LaunchedEffect(subtitleY) {
        subtitleEntity.components[TransformComponent::class.java]?.setPosition(Vector3(0f, subtitleY, -1.40f))
    }

    SpatialView(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(context, hudAnchorColliderEntity) {
                detectSpatialDragGesture(
                    context = context,
                    targetedToEntity = TargetEntity.hit(hudAnchorColliderEntity),
                    onDragStart = { _, _ -> beginAnchorDrag(AnchorSource.COLLIDER) },
                    onDragEnd = { endAnchorDrag(AnchorSource.COLLIDER) },
                    onDragCancel = { endAnchorDrag(AnchorSource.COLLIDER) },
                ) { moveAnchor(AnchorSource.COLLIDER, it) }
            }
            .pointerInput(context, lockOrbEntity) {
                if (lockOrbEntity == null) return@pointerInput
                detectSpatialTapGesture(
                    context = context,
                    targetedToEntity = TargetEntity.hit(lockOrbEntity),
                ) { tapValue ->
                    unlockControls("orb-tap-${tapValue.interactionKind}")
                }
            }
            .pointerInput(context, lockOrbEntity) {
                if (lockOrbRig == null || lockOrbEntity == null) return@pointerInput
                detectSpatialDragGesture(
                    context = context,
                    targetedToEntity = TargetEntity.hit(lockOrbEntity),
                    onDragStart = { _, dragValue ->
                        if (!latestLocked || !latestLockVisible) return@detectSpatialDragGesture
                        lockOrbDragDistancePx[0] = 0f
                        lockOrbDragging = true
                        lockOrbRig.setDraggingVisual(true)
                        lockInteraction++
                        Log.i(TAG, "3D lock orb drag start kind=${dragValue.interactionKind}")
                    },
                    onDragEnd = {
                        if (!lockOrbDragging) return@detectSpatialDragGesture
                        val movedPx = lockOrbDragDistancePx[0]
                        lockOrbDragging = false
                        lockOrbRig.setDraggingVisual(false)
                        lockInteraction++
                        if (movedPx < unlockTapSlopPx) {
                            unlockControls("orb-short-pinch")
                        } else {
                            Log.i(TAG, "3D lock orb moved to $lockOrbPosition")
                        }
                    },
                    onDragCancel = {
                        lockOrbDragging = false
                        lockOrbRig.setDraggingVisual(false)
                        lockInteraction++
                    },
                ) { dragValue ->
                    if (!latestLocked || !lockOrbDragging) return@detectSpatialDragGesture
                    val stepPx = hypot(dragValue.dragAmount.x, dragValue.dragAmount.y)
                    if (!stepPx.isFinite()) return@detectSpatialDragGesture
                    lockOrbDragDistancePx[0] += stepPx
                    // Ignore tiny sub-slop hand tremor until user genuinely begins dragging.
                    if (lockOrbDragDistancePx[0] >= unlockTapSlopPx * 0.5f) {
                        val dx = dragValue.dragAmount.x * metresPerPixel
                        val dy = -dragValue.dragAmount.y * metresPerPixel
                        setLockOrbPosition(computeVrHudPose(lockOrbPosition).localPoint(dx, dy, 0f))
                    }
                }
            }
            .pointerInput(context, tapCatcherEntity) {
                detectSpatialPointerEvent(
                    context = context,
                    targetedToEntity = TargetEntity.hit(tapCatcherEntity),
                ) { pointers ->
                    val overlayVisible = if (latestLocked) latestLockVisible else latestHudVisible
                    if (overlayVisible) {
                        false
                    } else if (pointers.any { it.isUpEvent() }) {
                        wakeOverlayOnTap("pointerUp-cube")
                        true
                    } else {
                        false
                    }
                }
            }
            .pointerInput(context) {
                detectSpatialPointerEvent(
                    context = context,
                    targetedToEntity = TargetEntity.any(),
                ) { pointers ->
                    val overlayVisible = if (latestLocked) latestLockVisible else latestHudVisible
                    if (overlayVisible) {
                        false
                    } else if (pointers.any { it.isUpEvent() }) {
                        wakeOverlayOnTap("pointerUp-any")
                        true
                    } else {
                        false
                    }
                }
            }
            .pointerInput(context, tapCatcherEntity) {
                detectSpatialTapGesture(
                    context = context,
                    targetedToEntity = TargetEntity.hit(tapCatcherEntity),
                ) { tapValue ->
                    if (cinema != null && latestHudVisible && !latestLocked) {
                        // A press can also reach the global input bridge. Only one action per pinch.
                        if (SystemClock.elapsedRealtime() - lastWake[0] > 350L) {
                            if (cinema.rig.recall(onlyIfLost = true)) {
                                latestController.setPanel(PlayerPanel.CONTROLS)
                                hudInteraction++
                            } else {
                                latestController.setPanel(PlayerPanel.CONTROLS)
                                hideHud()
                            }
                        }
                    } else wakeOverlayOnTap("tap-${tapValue.interactionKind}")
                }
            }
            .pointerInput(context, tapCatcherEntity) {
                detectSpatialDragGesture(
                    context = context,
                    targetedToEntity = TargetEntity.hit(tapCatcherEntity),
                    onDragEnd = { dragValue ->
                        wakeOverlayOnTap("dragEnd-${dragValue.interactionKind}")
                    },
                    onDragCancel = {
                        wakeOverlayOnTap("dragCancel")
                    },
                ) { _ -> }
            },
        attachments = {
            AttachmentPanel(
                id = "player-hud",
                size = hudSize,
                alignment = AttachmentPanelComponent.Alignment.CENTER,
            ) {
                if (cinema != null && latestLocked) {
                    CinemaUnlockButton { unlockControls("cinema-button") }
                } else PlayerHud(
                    cinema = cinema,
                    onHover = { hovering = it },
                    onHide = { hideHud() },
                    state = latestState,
                    controller = controller,
                    onExit = onClose,
                    onInteraction = { pressed ->
                        // Seek previews arrive throughout a pinch. Only its edges affect auto-hide.
                        if (hudPressed != pressed) {
                            hudPressed = pressed
                            hudInteraction++
                        }
                    },
                    isAnchorDragging = anchorDragging,
                    onAnchorBoundsChanged = { bounds ->
                        anchorBounds = bounds
                    },
                    onToggleLock = { if (!latestLocked) enterLockedMode() },
                    onLockBoundsChanged = { bounds ->
                        lockBounds = bounds
                    },
                )
            }
            if (isVr) AttachmentPanel(
                id = "player-hud-anchor",
                size = anchorSize,
                alignment = AttachmentPanelComponent.Alignment.CENTER,
            ) {
                HudAnchorInput(
                    dragging = anchorDragging,
                    onStart = { beginAnchorDrag(AnchorSource.PANEL) },
                    onDrag = { moveAnchor(AnchorSource.PANEL, it) },
                    onEnd = { endAnchorDrag(AnchorSource.PANEL) },
                )
            }
            AttachmentPanel(
                id = "player-subtitle",
                size = subtitleSize,
                alignment = AttachmentPanelComponent.Alignment.CENTER,
            ) {
                val bitmap = state.subtitleBitmap
                val scale = state.subtitleSettings.fontScale
                if (bitmap != null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Image(
                            bitmap.asImageBitmap(), contentDescription = null,
                            modifier = Modifier.size(1080.dp * scale, 96.dp * scale),
                        )
                    }
                } else {
                    SubtitleOverlay(state.subtitleText, scale)
                }
            }
        },
        initial = { content, attachments ->
            fun attach(entity: Entity, control: Boolean = false) {
                if (cinema == null) content.addEntity(entity)
                else if (control) cinema.rig.controls.addChild(entity)
                else cinema.rig.eye.addChild(entity)
            }
            if (cinema != null) content.addEntity(cinema.rig.root)
            videoEntity.components[TransformComponent::class.java]?.let { placeScreen(it) }
            attach(videoEntity)
            if (isVr) hudEntity.placeFacingViewer(hudDrag.position)
            else hudEntity.components.set(TransformComponent().apply {
                setPosition(Vector3(0f, 0f, -CinemaDock.distance(metresPerDp)))
            })
            val hudPanel = attachments.entity("player-hud")
            if (hudPanel != null) {
                hudPanelEntityRef = hudPanel
                hudEntity.addChild(hudPanel)
                hudPanel.components.set(
                    AccessibilityComponent(label = "空间播放控制栏", value = hudStatus).apply {
                        isAccessibilityElement = true
                    },
                )
                // Button actions belong to the native PlayerHud controls.
                content.setAccessibilityActions(hudPanel, "player.stage.controls") {}
            }
            attach(hudEntity, control = true)
            if (isVr) {
                // A moving parent feeds its inverse motion back into local drag events.
                // Keep the grip in Stage space, independent of the moving visual HUD.
                applyAnchorCollider(anchorBounds)
                val anchorPanel = attachments.entity("player-hud-anchor")
                if (anchorPanel != null) {
                    anchorPanelEntityRef = anchorPanel
                    hudAnchorColliderEntity.addChild(anchorPanel)
                    anchorPanel.components.set(
                        AccessibilityComponent(label = "播放栏锚点", value = anchorStatus).apply {
                            isAccessibilityElement = true
                        },
                    )
                    // The grip stays fixed while a pinch moves its separate visual HUD.
                    content.setAccessibilityActions(anchorPanel, "player.stage.anchor") {}
                }
                attach(hudAnchorColliderEntity)
            }

            if (lockOrbEntity != null) {
                spawnLockOrb()
                lockOrbEntity.components.set(
                    CollisionComponent(
                        collisionShape = listOf(
                            ShapeResource.createSphere(StageLockOrbFactory.COLLIDER_RADIUS_M),
                        ),
                        physicsMaterial = PhysicsMaterialResource(),
                        collisionResponseMode = CollisionResponseMode.TRIGGER_LITE,
                    ),
                )
                content.addEntity(lockOrbEntity)
            }

            // 6-face closed 360° camera-centered cube guarantees any ray in any
            // direction (hand pinch, eye+pinch, controller trigger, looking up/sideways/back)
            // wakes the HUD when unlocked or only the unlock control when locked.
            tapCatcherEntity.components.set(TransformComponent())
            tapCatcherEntity.components.set(
                AnchorComponent(
                    AnchorTarget.createCameraTarget(),
                    AnchorComponent.TrackingMode.CONTINUOUS,
                ),
            )
            val wallSpan = 4.4f
            val wallThick = 0.08f
            val wallDist = 2.0f
            tapCatcherEntity.components.set(
                CollisionComponent(
                    collisionShape = listOf(
                        ShapeResource.createBox(Vector3(wallSpan, wallSpan, wallThick))
                            .offsetByTranslation(Vector3(0f, 0f, -wallDist)),
                        ShapeResource.createBox(Vector3(wallSpan, wallSpan, wallThick))
                            .offsetByTranslation(Vector3(0f, 0f, wallDist)),
                        ShapeResource.createBox(Vector3(wallThick, wallSpan, wallSpan))
                            .offsetByTranslation(Vector3(-wallDist, 0f, 0f)),
                        ShapeResource.createBox(Vector3(wallThick, wallSpan, wallSpan))
                            .offsetByTranslation(Vector3(wallDist, 0f, 0f)),
                        ShapeResource.createBox(Vector3(wallSpan, wallThick, wallSpan))
                            .offsetByTranslation(Vector3(0f, wallDist, 0f)),
                        ShapeResource.createBox(Vector3(wallSpan, wallThick, wallSpan))
                            .offsetByTranslation(Vector3(0f, -wallDist, 0f)),
                    ),
                    physicsMaterial = PhysicsMaterialResource(),
                    collisionResponseMode = CollisionResponseMode.TRIGGER_LITE,
                ),
            )
            content.addEntity(tapCatcherEntity)
            val subtitlePanel = attachments.entity("player-subtitle")
            if (subtitlePanel != null) {
                subtitleEntity.components.set(
                    TransformComponent().apply {
                        setPosition(Vector3(0f, subtitleY, -1.40f))
                    },
                )
                subtitleEntity.addChild(subtitlePanel)
                attach(subtitleEntity)
                subtitlePanel.components.set(
                    AccessibilityComponent(label = "空间字幕", value = subtitleStatus).apply {
                        isAccessibilityElement = true
                    },
                )
                content.setAccessibilityActions(subtitlePanel, "player.stage.subtitles") {}
            }
            cinema?.mounted = true
            syncInteractionTargets(
                shown = hudShown,
                showLock = lockShown,
                anchorActive = anchorColliderActive,
            )
        },
        update = { _, attachments ->
            val hudPanel = attachments.entity("player-hud")
            if (hudPanel != null) hudPanelEntityRef = hudPanel
            val anchorPanel = if (isVr) attachments.entity("player-hud-anchor") else null
            if (anchorPanel != null) anchorPanelEntityRef = anchorPanel
            val subtitlePanel = attachments.entity("player-subtitle")
            subtitlePanel?.enabled = hasSubtitle
            hudPanel?.updateAccessibilityValue(hudStatus)
            anchorPanel?.updateAccessibilityValue(anchorStatus)
            subtitlePanel?.updateAccessibilityValue(subtitleStatus)
            syncInteractionTargets(
                shown = hudShown,
                showLock = lockShown,
                anchorActive = anchorColliderActive,
            )
        },
    )
}

private fun Entity.updateAccessibilityValue(status: String) {
    components[AccessibilityComponent::class.java]?.let {
        if (it.value != status) it.value = status
    }
}

@Composable
internal fun SubtitleOverlay(text: String, fontScale: Float) {
    Box(
        Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        if (text.isNotBlank()) {
            Text(
                text = text,
                style = TextStyle(
                    color = Color.White,
                    fontSize = 30.sp * fontScale,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    lineHeight = 40.sp * fontScale,
                    shadow = Shadow(
                        color = Color.Black.copy(alpha = 0.92f),
                        offset = Offset(0f, 2.5f),
                        blurRadius = 7f,
                    ),
                ),
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp),
            )
        }
    }
}
