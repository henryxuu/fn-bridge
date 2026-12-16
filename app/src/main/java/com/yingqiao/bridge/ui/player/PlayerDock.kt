package com.yingqiao.bridge.ui.player

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.IconButton
import com.pico.spatial.ui.design.IconButtonDefaults
import com.pico.spatial.ui.design.Switch
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.windows.SpatialPopup
import com.pico.spatial.ui.design.windows.popup.HorizontalPlacement
import com.pico.spatial.ui.design.windows.popup.VerticalPlacement
import com.pico.spatial.ui.design.windows.rememberSpatialPopupPositionProvider
import com.pico.spatial.ui.foundation.geometry.DpOffset3D
import com.pico.spatial.ui.foundation.geometry.NormalizedPoint3D
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.foundation.window.Augment
import com.pico.spatial.ui.foundation.window.AugmentContentAlignment
import com.yingqiao.bridge.R
import com.yingqiao.bridge.domain.model.CloudStorageInfo
import com.yingqiao.bridge.domain.model.DecoderMode
import com.yingqiao.bridge.domain.model.DepthModel
import com.yingqiao.bridge.domain.model.Stereo3DLevel
import com.yingqiao.bridge.domain.model.SubtitleSettings
import com.yingqiao.bridge.domain.model.SuperResolutionMode
import com.yingqiao.bridge.domain.model.VideoFormat
import com.yingqiao.bridge.domain.model.VrHudPosition
import com.yingqiao.bridge.ui.common.Glyph
import com.yingqiao.bridge.ui.common.Glyphs
import com.yingqiao.bridge.ui.common.Pill
import com.yingqiao.bridge.ui.common.formatFileSize
import com.yingqiao.bridge.ui.common.formatPosition
import com.yingqiao.bridge.ui.player.stereo2d3d.DepthAccelerator
import com.yingqiao.bridge.ui.player.stereo2d3d.SrAccelerator
import com.yingqiao.bridge.ui.theme.AppColors
import com.yingqiao.bridge.ui.theme.GlassTier
import com.yingqiao.bridge.ui.theme.glassSurface
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

@Composable
internal fun PlayerUnlockButton(onUnlock: () -> Unit) {
    var visible by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        PlayerInputBus.taps.onStart { emit(Unit) }.collectLatest {
            visible = true
            delay(UNLOCK_HIDE_DELAY_MS)
            visible = false
        }
    }
    if (!visible) return

    Augment(
        anchor = MovieBottomCenter,
        alignment = AugmentContentAlignment.TopCenter,
        offset = DpOffset3D(0.dp, UnlockGap, 0.dp),
        cornerRadius = LockSize / 2f,
        enableMaterialBackground = false,
    ) {
        PlayerLockButton(locked = true, onToggleLock = onUnlock)
    }
}

/** One glass bar below the movie while playback controls are unlocked. */
@Composable
internal fun PlayerToolbar(
    controller: PlayerController,
    windowWidthDp: Dp,
    canLock: Boolean,
    onExit: () -> Unit,
    onHide: () -> Unit,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val dockWidth = computePlayerDockWidth(windowWidthDp)

    var interactionTick by remember { mutableIntStateOf(0) }
    var openPopups by remember { mutableIntStateOf(0) }
    var isHovered by remember { mutableStateOf(false) }
    var isScrubbing by remember { mutableStateOf(false) }

    val onPopupOpenChanged: (Boolean) -> Unit = remember {
        { opened ->
            openPopups = (openPopups + if (opened) 1 else -1).coerceAtLeast(0)
            interactionTick++
        }
    }

    LaunchedEffect(state.playing, state.panel, interactionTick, openPopups, isHovered, isScrubbing) {
        if (state.playing &&
            state.panel == PlayerPanel.CONTROLS &&
            openPopups == 0 &&
            !isHovered &&
            !isScrubbing
        ) {
            delay(5500)
            onHide()
        }
    }

    val plan = state.plan
    val hasEpisodes = (plan?.episodes?.size ?: 0) > 1
    val hasMultipleSources = (plan?.sourceOptions?.size ?: 0) > 1 || (plan?.videoTracks?.size ?: 0) > 1
    val compact = dockWidth < 740.dp

    Augment(
        anchor = MovieBottomCenter,
        alignment = AugmentContentAlignment.TopCenter,
        offset = DpOffset3D(0.dp, DockGap, 0.dp),
        cornerRadius = DockRadius,
        enableMaterialBackground = false,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(0.dp),
            modifier = Modifier
                .width(dockWidth)
                .glassSurface(GlassTier.Regular, RoundedCornerShape(DockRadius))
                .watchPlayerControls({ isHovered = it }, { interactionTick++ })
                .padding(horizontal = DockPaddingX, vertical = DockPaddingY),
        ) {
            ToolbarTimelineSection(controller, plan != null, fineSeek = true) { isScrubbing = it }
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Row(Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 8.dp)) {
                    DockIconButton(Glyphs.Back, "返回影库", size = 52.dp, onClick = onExit)
                    if (dockWidth >= 460.dp) {
                        DockIconButton(Glyphs.Fullscreen, "沉浸观影", size = 52.dp) {
                            controller.setCinemaMode(true)
                        }
                    }
                    if (hasEpisodes && !compact) {
                        ToolbarPopupAction("选集", Glyphs.Episodes, compact = true, popupWidth = 560.dp,
                            alignStart = true, onOpenChanged = onPopupOpenChanged) { close ->
                            EpisodeSection(controller, close)
                        }
                    }
                }
                PlayerTransport(state, controller, compact)
                Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 8.dp)) {
                    ToolbarPopupAction("音轨与字幕", Glyphs.Subtitles, compact = compact, popupWidth = minOf(dockWidth, 540.dp),
                        onOpenChanged = onPopupOpenChanged) { close ->
                        SubtitleSection(controller, close)
                    }
                    ToolbarPopupAction("更多", Glyphs.Settings, compact = true, popupWidth = minOf(dockWidth, 560.dp),
                        onOpenChanged = onPopupOpenChanged) { close ->
                        var section by remember { mutableStateOf("") }
                        if (section.isNotEmpty()) {
                            PanelSelectRow("‹   返回更多", selected = false) { section = "" }
                            when (section) {
                                "播放设置" -> SettingsSection(controller, close)
                                "音量" -> VolumePopupSection(controller)
                                "亮度" -> BrightnessPopupSection(controller)
                                "画质" -> QualitySection(controller, close)
                                "片源" -> SourceSection(controller, close)
                                "选集" -> EpisodeSection(controller, close)
                                "超分辨率" -> SuperResolutionSection(controller)
                                "手动校正" -> FormatSections(controller) {}
                            }
                        } else {
                            PopupTitle(plan?.title.orEmpty().ifBlank { "更多" }.take(38))
                            if (dockWidth < 460.dp) PanelSelectRow("沉浸观影", selected = false) {
                                close()
                                controller.setCinemaMode(true)
                            }
                            PlaybackSpeedSection(state, controller, close)
                            if (canLock) PanelSelectRow("锁定屏幕", selected = false) {
                                close()
                                controller.toggleLocked()
                            }
                            val options = buildList {
                                if (hasEpisodes && compact) add("选集")
                                add("音量")
                                add("亮度")
                                if (plan != null && !plan.isOffline && plan.qualityOptions.size > 1) add("画质")
                                if (hasMultipleSources) add("片源")
                                add("超分辨率")
                                add("手动校正")
                                add("播放设置")
                            }
                            options.forEach { option ->
                                PanelSelectRow(option, detail = "", selected = false) { section = option }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PlayerLockButton(locked: Boolean, onToggleLock: () -> Unit) {
    Box(
        modifier = Modifier
            .size(LockSize)
            .clip(CircleShape)
            .background(if (locked) AppColors.brandBlue else AppColors.glassStrong)
            .border(1.dp, if (locked) AppColors.brandBlue else AppColors.border, CircleShape),
    ) {
        IconButton(
            onClick = onToggleLock,
            size = IconButtonDefaults.iconButtonSize(LockSize),
            colors = IconButtonDefaults.iconButtonColors(
                containerColor = Color.Transparent,
                contentColor = if (locked) AppColors.onAccent else AppColors.textPrimary,
            ),
        ) {
            Glyph(
                symbol = if (locked) Glyphs.Lock else Glyphs.Unlock,
                contentDescription = if (locked) "解除锁定" else "锁定屏幕",
                size = 20.dp,
                color = if (locked) AppColors.onAccent else AppColors.textPrimary,
            )
        }
    }
}

@Composable
internal fun ToolbarTimelineSection(
    controller: PlayerController,
    hasPlan: Boolean,
    fineSeek: Boolean = false,
    onScrubbingChanged: (Boolean) -> Unit,
) {
    val progress by controller.progress.collectAsStateWithLifecycle()
    var scrubPreviewMs by remember(controller) { mutableStateOf<Long?>(null) }
    val seekEnabled = hasPlan && progress.durationMs > 0L
    val displayPositionMs = scrubPreviewMs ?: progress.positionMs

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = formatPosition(displayPositionMs),
            style = TextStyle(
                color = if (scrubPreviewMs != null) AppColors.brandBlue else AppColors.textPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp,
                fontFeatureSettings = "tnum",
            ),
            textAlign = TextAlign.End,
            modifier = Modifier.widthIn(min = 88.dp),
        )
        PrecisionSeekBar(
            positionMs = progress.positionMs,
            durationMs = progress.durationMs,
            enabled = seekEnabled,
            fineSeek = fineSeek,
            onScrubPreview = { preview ->
                scrubPreviewMs = preview
                onScrubbingChanged(preview != null)
            },
            onSeekCommit = { targetMs ->
                controller.seekTo(targetMs)
            },
            modifier = Modifier.weight(1f),
        )
        Text(
            text = formatPosition(progress.durationMs),
            style = TextStyle(
                color = AppColors.textSecondary,
                fontWeight = FontWeight.Medium,
                fontSize = 16.sp,
                fontFeatureSettings = "tnum",
            ),
            textAlign = TextAlign.Start,
            modifier = Modifier.widthIn(min = 88.dp),
        )
    }
}

/**
 * Spatial-first precision seek bar:
 * - Single [awaitEachGesture] pipeline: locks immediately on [awaitFirstDown]
 *   with zero horizontal-slop delay and full immunity to VR hand vertical arc.
 * - Reads live `size.width` and latest `durationMs` without restarting gestures
 *   when HLS duration adjusts.
 * - Commits a single clean seek on pointer release so the decoder and loopback
 *   proxy are never flooded mid-drag.
 */
