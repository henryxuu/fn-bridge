package com.yingqiao.bridge.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.IconButton
import com.pico.spatial.ui.design.IconButtonDefaults
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.gesture.SpatialDragValue
import com.pico.spatial.ui.foundation.gesture.detectSpatialDragGesture
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.yingqiao.bridge.R
import com.yingqiao.bridge.domain.model.ProjectionMode
import com.yingqiao.bridge.domain.model.VrProjectionType
import com.yingqiao.bridge.ui.common.Glyph
import com.yingqiao.bridge.ui.common.Glyphs
import com.yingqiao.bridge.ui.theme.AppColors
import kotlin.math.roundToInt

/**
 * Normalized bounds of the active VR HUD anchor drag handle relative to the
 * centered `PlayerHud` panel root (`+X` right, `+Y` up in 3D).
 */
data class AnchorBounds(
    val normCenterX: Float,
    val normCenterY: Float,
    val normWidth: Float,
    val normHeight: Float,
)

@Composable
internal fun PlayerHud(
    cinema: CinemaStage?,
    onHover: (Boolean) -> Unit,
    onHide: () -> Unit,
    state: PlayerUiState,
    controller: PlayerController,
    onExit: () -> Unit = {},
    onInteraction: (Boolean) -> Unit = {},
    isAnchorDragging: Boolean = false,
    onAnchorBoundsChanged: (AnchorBounds) -> Unit = {},
    onToggleLock: () -> Unit = {},
    onLockBoundsChanged: (AnchorBounds) -> Unit = {},
) {
    var rootSizePx by remember { mutableStateOf(IntSize.Zero) }
    val latestOnBounds by rememberUpdatedState(onAnchorBoundsChanged)
    val latestOnLockBounds by rememberUpdatedState(onLockBoundsChanged)

    val input = Modifier.pointerInput(cinema) {
        awaitPointerEventScope {
            var wasPressed = false
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (cinema != null) {
                    if (event.type == PointerEventType.Enter) onHover(true)
                    if (event.type == PointerEventType.Exit) onHover(false)
                }
                val pressed = event.changes.any { it.pressed }
                if (pressed != wasPressed) onInteraction(pressed)
                wasPressed = pressed
            }
        }
    }
    if (cinema != null) {
        CinemaControls(state, controller, cinema, onToggleLock, onHide, onExit, onInteraction, input)
        return
    }

    Box(
        Modifier
            .fillMaxSize()
            .onSizeChanged { rootSizePx = it }
            .then(input)
            .clip(RoundedCornerShape(24.dp))
            .background(AppColors.glassStrong)
            .border(1.dp, AppColors.border, RoundedCornerShape(24.dp))
            .padding(horizontal = 24.dp, vertical = 16.dp),
    ) {
        when (state.panel) {
            PlayerPanel.CONTROLS -> Controls(
                state = state,
                controller = controller,
                rootSizePx = rootSizePx,
                isAnchorDragging = isAnchorDragging,
                onExit = onExit,
                onAnchorBoundsChanged = { latestOnBounds(it) },
                onToggleLock = onToggleLock,
                onLockBoundsChanged = { latestOnLockBounds(it) },
            )
            PlayerPanel.CINEMA -> Unit
            PlayerPanel.SETTINGS -> Settings(state, controller)
            PlayerPanel.EPISODES -> Episodes(state, controller)
            PlayerPanel.SUBTITLES -> ScrollPanel(stringResource(R.string.player_panel_audio_subtitle), controller) {
                SubtitleSection(controller) { controller.setPanel(PlayerPanel.CONTROLS) }
            }
            PlayerPanel.SOURCES -> ScrollPanel(stringResource(R.string.player_panel_source), controller) {
                SourceSection(controller, showTitle = false) { controller.setPanel(PlayerPanel.CONTROLS) }
            }
        }
    }
}

@Composable
internal fun HudAnchorInput(
    dragging: Boolean,
    onStart: () -> Unit,
    onDrag: (SpatialDragValue) -> Unit,
    onEnd: () -> Unit,
) {
    val context = LocalContext.current
    val start by rememberUpdatedState(onStart)
    val move by rememberUpdatedState(onDrag)
    val end by rememberUpdatedState(onEnd)
    // Keep the input node in place for the entire pinch. The moving bar draws
    // the active cross so this stationary panel can stop drawing during drag.
    Box(
        Modifier.fillMaxSize()
            .spatialHoverEffect()
            .semantics { contentDescription = "锚点，按住拖动播放栏" }
            .pointerInput(context) {
                detectSpatialDragGesture(
                    context = context,
                    onDragStart = { _, _ -> start() },
                    onDragEnd = { end() },
                    onDragCancel = { end() },
                ) { move(it) }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (!dragging) HudAnchorFace(isDragging = false)
    }
}

@Composable
private fun Controls(
    state: PlayerUiState,
    controller: PlayerController,
    rootSizePx: IntSize,
    isAnchorDragging: Boolean,
    onExit: () -> Unit,
    onAnchorBoundsChanged: (AnchorBounds) -> Unit,
    onToggleLock: () -> Unit,
    onLockBoundsChanged: (AnchorBounds) -> Unit,
) {
    val progress by controller.progress.collectAsStateWithLifecycle()
    val plan = state.plan

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            IconButton(
                onClick = onExit,
                size = IconButtonDefaults.iconButtonSize(48.dp),
                colors = IconButtonDefaults.iconButtonColors(
                    containerColor = Color.Transparent,
                    contentColor = AppColors.textPrimary,
                ),
            ) {
                Glyph(Glyphs.Close, contentDescription = "结束播放", size = 22.dp)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = plan?.title ?: stringResource(R.string.player_status_preparing),
                    color = AppColors.textPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val context = listOfNotNull(
                    plan?.subtitle?.takeIf { it.isNotBlank() },
                    if (state.speed != 1f) playbackSpeedLabel(state.speed) else null,
                    if (state.phase == PlayerPhase.PAUSED) "已暂停" else null,
                    if (state.phase == PlayerPhase.ENDED) "已播完" else null,
                ).joinToString("  ·  ")
                if (context.isNotBlank()) Text(context, color = AppColors.textSecondary, fontSize = 14.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (progress.canSkipIntro) {
                HudPrimaryAction(stringResource(R.string.player_btn_skip_intro)) { controller.skipIntro() }
            }
            if (progress.canSkipOutro) {
                HudPrimaryAction(stringResource(R.string.player_btn_skip_outro)) { controller.skipOutro() }
            }
            Box(
                Modifier.size(48.dp).onGloballyPositioned { coords ->
                    reportAnchorBounds(coords.boundsInRoot(), rootSizePx, onAnchorBoundsChanged)
                },
            ) {
                if (isAnchorDragging) HudAnchorFace(isDragging = true)
            }
            HudLockButton(
                locked = state.locked,
                rootSizePx = rootSizePx,
                onClick = onToggleLock,
                onBoundsChanged = onLockBoundsChanged,
            )
        }

        ToolbarTimelineSection(controller, plan != null) {}
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Row(Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if ((plan?.episodes?.size ?: 0) > 1) {
                    HudButton(Glyphs.Episodes, "选集") { controller.setPanel(PlayerPanel.EPISODES) }
                }
                if (state.canSelectSource) {
                    HudButton(Glyphs.Source, "片源") { controller.setPanel(PlayerPanel.SOURCES) }
                }
            }
            PlayerTransport(state, controller)
            Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HudButton(Glyphs.Subtitles, "音轨与字幕") { controller.setPanel(PlayerPanel.SUBTITLES) }
                HudButton(Glyphs.Settings, "更多") { controller.setPanel(PlayerPanel.SETTINGS) }
            }
        }
    }
}

/** Keep the way back visible even when the short VR panel is scrolled to the last option. */
@Composable
private fun ScrollPanel(title: String, controller: PlayerController, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PanelHeader(title) { controller.setPanel(PlayerPanel.CONTROLS) }
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

@Composable
private fun Settings(state: PlayerUiState, controller: PlayerController) {
    ScrollPanel(stringResource(R.string.player_panel_settings_title), controller) {
        val close = { controller.setPanel(PlayerPanel.CONTROLS) }
        // The VR toolbar has room side by side but only 260 dp of height.
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(22.dp)) {
            Box(Modifier.weight(1.7f)) { PlaybackSpeedSection(state, controller, close) }
            Box(Modifier.weight(1f)) { PlaybackSliders(state, controller) }
        }
        FormatDisclosure(state, controller, close)
        if (state.effectiveFormat().projection == ProjectionMode.VR180) {
            Vr180Settings(state, controller)
        }
        if (state.supportsVideoEffects && state.hasCustomColors()) ResetColorButton(controller)
        PlaybackDetails(state, controller)
    }
}

@Composable
private fun PlaybackSliders(state: PlayerUiState, controller: PlayerController) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PanelSlider(
            label = stringResource(R.string.player_slider_volume),
            value = state.volume,
            valueRange = 0f..1f,
            valueText = "${(state.volume * 100).roundToInt()}%",
            onValueChange = controller::setVolume,
        )
        if (state.supportsVideoEffects) {
            PanelSlider(
                label = stringResource(R.string.player_slider_brightness),
                value = state.brightness,
                valueRange = 0.25f..1.60f,
                valueText = "${(state.brightness * 100).roundToInt()}%",
                onValueChange = controller::setBrightness,
            )
        }
        if ((state.plan?.skipStartSec ?: 0) > 0) {
            AdvancedSwitchRow(
                title = stringResource(R.string.player_switch_auto_skip_intro),
                checked = state.autoSkip,
                onCheckedChange = controller::setAutoSkip,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Vr180Settings(state: PlayerUiState, controller: PlayerController) {
    // Commit only at release. A change recreates the hemisphere mesh.
    var fov by remember(state.vrFov) { mutableFloatStateOf(state.vrFov) }
    var distance by remember(state.vrScreenDistance) { mutableFloatStateOf(state.vrScreenDistance) }
    PanelRow(label = stringResource(R.string.player_row_vr_projection))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        VrProjectionType.entries.forEach { projection ->
            HudChip(projection.label, state.vrProjection == projection) {
                controller.setVrProjection(projection)
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(22.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PanelRow(
                label = stringResource(R.string.player_slider_vr_fov),
                value = "${fov.roundToInt()}°",
            )
            PrecisionSlider(
                value = fov,
                onValueChange = { fov = it },
                onValueChangeFinished = { controller.setVrFov(fov) },
                valueRange = 90f..180f,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                stringResource(R.string.player_hint_vr_fov),
                color = AppColors.textSecondary,
                fontSize = 12.sp,
                lineHeight = 17.sp,
            )
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PanelRow(
                label = stringResource(R.string.player_slider_vr_distance),
                value = "${distance.roundToInt()} m",
            )
            PrecisionSlider(
                value = distance,
                onValueChange = { distance = it },
                onValueChangeFinished = { controller.setVrScreenDistance(distance) },
                valueRange = 5f..30f,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun Episodes(state: PlayerUiState, controller: PlayerController) {
    val plan = state.plan
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PanelHeader(stringResource(R.string.player_header_episodes, plan?.title.orEmpty())) {
            controller.setPanel(PlayerPanel.CONTROLS)
        }
        if (plan == null || plan.episodes.isEmpty()) {
            Text(
                stringResource(R.string.player_msg_no_episodes),
                color = AppColors.textSecondary,
                fontSize = 14.sp,
            )
        } else {
            if (plan.isOffline) Text(plan.localEpisodeHint, color = AppColors.textSecondary, fontSize = 14.sp)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (plan.isOffline && plan.canStep(-1)) item {
                    HudChip(label = "上一集", selected = false) { controller.previousEpisode() }
                }
                if (plan.isOffline && plan.canStep(1)) item {
                    HudChip(label = "下一集", selected = false) { controller.nextEpisode() }
                }
                itemsIndexed(plan.episodes) { index, episode ->
                    HudChip(
                        label = if (episode.episodeNumber > 0) {
                            stringResource(R.string.detail_episode_number, episode.episodeNumber)
                        } else {
                            episode.title
                        },
                        selected = index == plan.currentIndex,
                    ) {
                        if (index == plan.currentIndex) controller.setPanel(PlayerPanel.CONTROLS)
                        else controller.selectEpisode(index)
                    }
                }
            }
        }
    }
}

@Composable
internal fun PanelHeader(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(
            onClick = onBack,
            size = IconButtonDefaults.Regular,
            colors = IconButtonDefaults.iconButtonColors(
                containerColor = Color.Transparent,
                contentColor = AppColors.textPrimary,
            ),
        ) {
            Glyph(Glyphs.Back, "返回", size = 22.dp)
        }
        Spacer(Modifier.width(10.dp))
        Text(title, color = AppColors.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun HudChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Button(
        modifier = Modifier.semantics { this.selected = selected },
        onClick = onClick,
        size = ButtonDefaults.Small,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (selected) AppColors.brandBlue else AppColors.surfaceControl,
            contentColor = if (selected) AppColors.onAccent else AppColors.textPrimary,
        ),
    ) {
        Text(if (selected) "✓ $label" else label, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun HudButton(
    symbol: String,
    label: String,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        size = ButtonDefaults.Regular,
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.Transparent,
            contentColor = AppColors.textPrimary,
        ),
    ) {
        Glyph(symbol, null, size = 20.dp)
        Spacer(Modifier.width(6.dp))
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun HudAnchorFace(isDragging: Boolean) {
    Box(
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(
                if (isDragging) AppColors.brandBlue
                else AppColors.glassStrong,
            )
            .border(
                width = if (isDragging) 2.dp else 1.dp,
                color = if (isDragging) Color.White else AppColors.border,
                shape = CircleShape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        AnchorCrossLogo(
            size = 22.dp,
            color = if (isDragging) AppColors.onAccent else AppColors.textSecondary,
        )
    }
}

/** A larger pinch target surrounds the visible button. Only the button can unlock playback. */
@Composable
internal fun CinemaUnlockButton(onUnlock: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(112.dp)
                .clip(CircleShape)
                .spatialHoverEffect()
                .clickable(role = Role.Button, onClick = onUnlock),
            contentAlignment = Alignment.Center,
        ) {
            // The graphite rim separates the silver face from bright movie frames.
            Box(
                Modifier.size(84.dp)
                    .background(AppColors.glassStrong, CircleShape)
                    .border(1.dp, AppColors.border, CircleShape)
                    .padding(7.dp)
                    .background(AppColors.brandBlue, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(Glyphs.Lock, contentDescription = "解除锁定", size = 36.dp, color = AppColors.onAccent)
            }
        }
    }
}

@Composable
private fun HudLockButton(
    locked: Boolean,
    rootSizePx: IntSize,
    onClick: () -> Unit,
    onBoundsChanged: (AnchorBounds) -> Unit,
) {
    Box(
        Modifier
            .size(48.dp)
            .onGloballyPositioned { coords ->
                reportAnchorBounds(coords.boundsInRoot(), rootSizePx, onBoundsChanged)
            }
            .clip(CircleShape)
            .background(
                if (locked) AppColors.brandBlue
                else AppColors.glassStrong,
            )
            .border(
                width = 1.dp,
                color = if (locked) AppColors.brandBlue else AppColors.border,
                shape = CircleShape,
            )
            .spatialHoverEffect()
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(
            symbol = if (locked) Glyphs.Lock else Glyphs.Unlock,
            contentDescription = if (locked) "解除锁定" else "锁定控制条",
            size = 21.dp,
            color = if (locked) AppColors.onAccent else AppColors.textPrimary,
        )
    }
}

@Composable
private fun AnchorCrossLogo(
    size: androidx.compose.ui.unit.Dp,
    color: Color,
) {
    Canvas(Modifier.size(size)) {
        val c = center
        val arm = this.size.minDimension * 0.40f
        val head = this.size.minDimension * 0.16f
        val stroke = 2.1.dp.toPx()
        drawLine(color, Offset(c.x - arm, c.y), Offset(c.x + arm, c.y), stroke, StrokeCap.Round)
        drawLine(color, Offset(c.x, c.y - arm), Offset(c.x, c.y + arm), stroke, StrokeCap.Round)
        drawLine(color, Offset(c.x + arm, c.y), Offset(c.x + arm - head, c.y - head), stroke, StrokeCap.Round)
        drawLine(color, Offset(c.x + arm, c.y), Offset(c.x + arm - head, c.y + head), stroke, StrokeCap.Round)
        drawLine(color, Offset(c.x - arm, c.y), Offset(c.x - arm + head, c.y - head), stroke, StrokeCap.Round)
        drawLine(color, Offset(c.x - arm, c.y), Offset(c.x - arm + head, c.y + head), stroke, StrokeCap.Round)
        drawLine(color, Offset(c.x, c.y - arm), Offset(c.x - head, c.y - arm + head), stroke, StrokeCap.Round)
        drawLine(color, Offset(c.x, c.y - arm), Offset(c.x + head, c.y - arm + head), stroke, StrokeCap.Round)
        drawLine(color, Offset(c.x, c.y + arm), Offset(c.x - head, c.y + arm - head), stroke, StrokeCap.Round)
        drawLine(color, Offset(c.x, c.y + arm), Offset(c.x + head, c.y + arm - head), stroke, StrokeCap.Round)
    }
}

private fun reportAnchorBounds(
    rect: androidx.compose.ui.geometry.Rect,
    rootSizePx: IntSize,
    onBoundsChanged: (AnchorBounds) -> Unit,
) {
    if (rootSizePx.width <= 0 || rootSizePx.height <= 0) return
    if (rect.width <= 0f || rect.height <= 0f) return
    onBoundsChanged(
        AnchorBounds(
            normCenterX = (rect.center.x - rootSizePx.width / 2f) / rootSizePx.width,
            normCenterY = (rootSizePx.height / 2f - rect.center.y) / rootSizePx.height,
            normWidth = rect.width / rootSizePx.width,
            normHeight = rect.height / rootSizePx.height,
        ),
    )
}

@Composable
private fun HudPrimaryAction(label: String, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        size = ButtonDefaults.Regular,
        colors = ButtonDefaults.buttonColors(
            containerColor = AppColors.brandBlue,
            contentColor = AppColors.onAccent,
        ),
    ) {
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}
