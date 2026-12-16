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
import com.yingqiao.bridge.ui.theme.menuSurface
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

@Composable
internal fun PrecisionSeekBar(
    positionMs: Long,
    durationMs: Long,
    enabled: Boolean,
    onScrubPreview: (Long?) -> Unit,
    onSeekCommit: (Long) -> Unit,
    fineSeek: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val latestDuration by rememberUpdatedState(durationMs.coerceAtLeast(1L))
    val latestOnPreview by rememberUpdatedState(onScrubPreview)
    val latestPosition by rememberUpdatedState(positionMs)
    val latestOnCommit by rememberUpdatedState(onSeekCommit)

    var isScrubbing by remember { mutableStateOf(false) }
    var scrubFraction by remember { mutableFloatStateOf(0f) }
    var previewMs by remember { mutableStateOf(0L) }
    var originMs by remember { mutableStateOf(0L) }

    val activeFraction = if (isScrubbing) {
        scrubFraction
    } else {
        (positionMs.toFloat() / latestDuration.toFloat()).coerceIn(0f, 1f)
    }

    val trackHeightDp by animateDpAsState(
        targetValue = if (isScrubbing) 6.dp else 4.dp,
        animationSpec = tween(140),
        label = "seek-track-height",
    )
    val thumbRadiusDp by animateDpAsState(
        targetValue = if (isScrubbing) 9.dp else 7.dp,
        animationSpec = tween(140),
        label = "seek-thumb-radius",
    )

    BoxWithConstraints(
        modifier = modifier
            .height(78.dp)
            .semantics {
                contentDescription = "播放进度"
                progressBarRangeInfo = ProgressBarRangeInfo(activeFraction, 0f..1f)
                stateDescription = "${formatPosition(if (isScrubbing) previewMs else positionMs)} / ${formatPosition(durationMs)}"
                if (enabled) {
                    setProgress { fraction ->
                        if (!fraction.isFinite() || isScrubbing) return@setProgress false
                        latestOnCommit((fraction.coerceIn(0f, 1f) * latestDuration).toLong())
                        true
                    }
                } else {
                    disabled()
                }
            }
            .pointerInput(enabled, fineSeek) {
                if (!enabled) {
                    if (isScrubbing) {
                        isScrubbing = false
                        latestOnPreview(null)
                    }
                    return@pointerInput
                }
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (!down.position.x.isFinite()) return@awaitEachGesture
                    down.consume()
                    val insetPx = 18.dp.toPx()

                    fun fractionFor(x: Float): Float {
                        val usableWidth = (size.width - insetPx * 2f).coerceAtLeast(1f)
                        return ((x - insetPx) / usableWidth).coerceIn(0f, 1f)
                    }

                    val initial = fractionFor(down.position.x)
                    val active = (latestPosition.toFloat() / latestDuration).coerceIn(0f, 1f)
                    val grabbedHandle = abs(initial - active) * (size.width - 2 * insetPx) <= 18.dp.toPx()
                    val start = if (grabbedHandle) active else initial
                    val downX = down.position.x
                    originMs = latestPosition.coerceIn(0L, latestDuration)
                    val gesture = if (fineSeek) WindowSeekGesture(
                        originMs, latestDuration, (size.width - 2 * insetPx).coerceAtLeast(1f) / density,
                        (downX - insetPx) / density,
                    ) else null
                    isScrubbing = true
                    scrubFraction = start
                    previewMs = gesture?.preview((downX - insetPx) / density) ?: (start * latestDuration).toLong()
                    latestOnPreview(previewMs)
                    var commit: Long? = null
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.position.x.isFinite() || change.isConsumed) break
                            val width = (size.width - insetPx * 2f).coerceAtLeast(1f)
                            // Pinching the handle should not jump to the edge of the gaze target.
                            val fraction = if (grabbedHandle) {
                                (start + (change.position.x - downX) / width).coerceIn(0f, 1f)
                            } else fractionFor(change.position.x)
                            val target = gesture?.preview((change.position.x - insetPx) / density)
                                ?.coerceAtMost(latestDuration) ?: (fraction * latestDuration).toLong()
                            previewMs = target
                            scrubFraction = target.toFloat() / latestDuration
                            change.consume()
                            if (!change.pressed) {
                                val moved = if (gesture != null) target != originMs
                                    else !grabbedHandle || abs(change.position.x - downX) > 1.dp.toPx()
                                if (change.previousPressed && moved) {
                                    commit = target
                                }
                                break
                            }
                            latestOnPreview(target)
                        }
                    } finally {
                        isScrubbing = false
                        latestOnPreview(null)
                    }
                    commit?.let { latestOnCommit(it) }
                }
            },
    ) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }
        val insetPx = with(density) { 18.dp.toPx() }
        val usableWidth = (widthPx - insetPx * 2f).coerceAtLeast(1f)
        val centerY = with(density) { maxHeight.toPx() * 0.5f }
        val thumbX = insetPx + usableWidth * activeFraction
        val trackHeight = with(density) { trackHeightDp.toPx() }
        val thumbRadius = with(density) { thumbRadiusDp.toPx() }
        val handleSize = 64.dp
        val handleHalfPx = with(density) { handleSize.toPx() } / 2f

        Canvas(Modifier.fillMaxSize()) {
            // Base track: a quiet white band, so the bar never draws a grey line
            // over the picture. Only the filled portion carries the accent.
            drawRoundRect(
                color = if (isScrubbing) Color(0x4DFFFFFF) else Color(0x33FFFFFF),
                topLeft = Offset(insetPx, centerY - trackHeight / 2f),
                size = Size(usableWidth, trackHeight),
                cornerRadius = CornerRadius(trackHeight / 2f),
            )
            // Active progress fill
            val filledWidth = (usableWidth * activeFraction).coerceAtLeast(0f)
            if (filledWidth > 0f) {
                drawRoundRect(
                    color = AppColors.brandBlue,
                    topLeft = Offset(insetPx, centerY - trackHeight / 2f),
                    size = Size(filledWidth, trackHeight),
                    cornerRadius = CornerRadius(trackHeight / 2f),
                )
            }

            // Scrub tooltip only while actively scrubbing; gaze feedback lives
            // exclusively on the handle node below.
            if (isScrubbing) {
                val delta = (previewMs - originMs) / 1000L
                val label = if (fineSeek && abs(delta) in 1L..60L) {
                    formatPosition(previewMs) + "   " + (if (delta > 0) "+" else "") + delta + " 秒"
                } else formatPosition(previewMs)
                val textPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    color = android.graphics.Color.WHITE
                    textSize = 14f * density.density
                    typeface = android.graphics.Typeface.create(
                        android.graphics.Typeface.DEFAULT,
                        android.graphics.Typeface.NORMAL,
                    )
                    textAlign = android.graphics.Paint.Align.CENTER
                }
                val padH = 12.dp.toPx()
                val padV = 6.dp.toPx()
                val textWidth = textPaint.measureText(label)
                val boxW = textWidth + padH * 2f
                val boxH = textPaint.textSize + padV * 2f
                val margin = minOf(insetPx + boxW / 2f, size.width / 2f)
                val boxCenterX = thumbX.coerceIn(margin, size.width - margin)
                val boxBottom = centerY - thumbRadius - 5.dp.toPx()
                drawRoundRect(
                    color = AppColors.glassStrong,
                    topLeft = Offset(boxCenterX - boxW / 2f, boxBottom - boxH),
                    size = Size(boxW, boxH),
                    cornerRadius = CornerRadius(boxH / 2f),
                )
                drawContext.canvas.nativeCanvas.drawText(
                    label,
                    boxCenterX,
                    boxBottom - boxH / 2f - (textPaint.descent() + textPaint.ascent()) / 2f,
                    textPaint,
                )
            }
        }

        // Gaze target contains only the knob, so SpatialHoverEffect scales the
        // handle and its halo — never the track.
        Box(
            modifier = Modifier
                .offset {
                    IntOffset(
                        (thumbX - handleHalfPx).roundToInt(),
                        (centerY - handleHalfPx).roundToInt(),
                    )
                }
                .size(handleSize)
                .sliderHandleHover(activeScale = 1.35f),
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val center = Offset(size.width / 2f, size.height / 2f)
                drawCircle(
                    color = AppColors.brandBlue.copy(alpha = 0.22f),
                    radius = thumbRadius + 8.dp.toPx(),
                    center = center,
                )
                drawCircle(color = AppColors.brandBlue, radius = thumbRadius, center = center)
                drawCircle(color = Color.White, radius = thumbRadius * 0.62f, center = center)
            }
        }
    }
}

@Composable
internal fun DockIconButton(
    symbol: String,
    label: String,
    size: Dp = 48.dp,
    iconSize: Dp = 24.dp,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        size = IconButtonDefaults.iconButtonSize(size),
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = Color.Transparent,
            contentColor = AppColors.textPrimary,
        ),
    ) {
        Glyph(symbol, label, size = iconSize)
    }
}

@Composable
internal fun ToolbarTextAction(
    label: String,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        size = ButtonDefaults.Small,
        colors = ButtonDefaults.buttonColors(
            containerColor = AppColors.brandBlue.copy(alpha = 0.16f),
            contentColor = AppColors.brandBlueLight,
        ),
    ) {
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun DockPopupIconButton(
    symbol: String,
    label: String,
    active: Boolean = false,
    enabled: Boolean = true,
    popupWidth: Dp,
    onOpenChanged: (Boolean) -> Unit = {},
    content: @Composable ColumnScope.(close: () -> Unit) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val highlighted = open || active
    Box {
        IconButton(
            onClick = {
                val next = !open
                open = next
                onOpenChanged(next)
            },
            enabled = enabled,
            size = IconButtonDefaults.iconButtonSize(48.dp),
            colors = IconButtonDefaults.iconButtonColors(
                containerColor = if (highlighted) AppColors.brandBlue else Color.Transparent,
                contentColor = if (highlighted) AppColors.onAccent else AppColors.textPrimary,
            ),
        ) {
            Glyph(
                symbol = symbol,
                contentDescription = label,
                size = 22.dp,
                color = if (highlighted) AppColors.onAccent else AppColors.textPrimary,
            )
        }
        if (open) {
            SpatialPopup(
                disableMaterialBackground = true,
                onDismissRequest = {
                    open = false
                    onOpenChanged(false)
                },
                cornerRadius = 24.dp,
                defaultMinHeight = 64.dp,
                defaultMinWidth = 200.dp,
                popupPositionProvider = rememberSpatialPopupPositionProvider(
                    horizontalPlacement = HorizontalPlacement.center(),
                    verticalPlacement = VerticalPlacement.above(offset = 18.dp),
                ),
            ) {
                Column(
                    modifier = Modifier
                        .width(popupWidth)
                        .menuSurface()
                        .padding(horizontal = 22.dp, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    content {
                        open = false
                        onOpenChanged(false)
                    }
                }
            }
        }
    }
}

/**
 * Spatial-first precision slider using the same zero-slop [awaitEachGesture] drag
 * pipeline as [PrecisionSeekBar], so PICO eye-hand pinch and controller ray dragging
 * never drops on vertical hand arc.
 */
@Composable
internal fun PrecisionSlider(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(1e-4f)
    val latestOnChange by rememberUpdatedState(onValueChange)
    val latestOnFinished by rememberUpdatedState(onValueChangeFinished)
    var isDragging by remember { mutableStateOf(false) }
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)

    val trackHeightDp by animateDpAsState(
        targetValue = if (isDragging) 6.dp else 4.dp,
        animationSpec = tween(140),
        label = "slider-track-height",
    )
    val thumbRadiusDp by animateDpAsState(
        targetValue = if (isDragging) 9.dp else 7.dp,
        animationSpec = tween(140),
        label = "slider-thumb-radius",
    )

    BoxWithConstraints(
        modifier = modifier
            .height(44.dp)
            .pointerInput(valueRange) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    val insetPx = 15.dp.toPx()

                    fun valueFor(x: Float): Float {
                        val usableWidth = (size.width - insetPx * 2f).coerceAtLeast(1f)
                        val f = ((x - insetPx) / usableWidth).coerceIn(0f, 1f)
                        return valueRange.start + f * span
                    }

                    isDragging = true
                    try {
                        latestOnChange(valueFor(down.position.x))
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.position.x.isFinite()) break
                            latestOnChange(valueFor(change.position.x))
                            change.consume()
                            if (!change.pressed) {
                                if (change.previousPressed) latestOnFinished?.invoke()
                                break
                            }
                        }
                    } finally {
                        isDragging = false
                    }
                }
            },
    ) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }
        val insetPx = with(density) { 15.dp.toPx() }
        val usableWidth = (widthPx - insetPx * 2f).coerceAtLeast(1f)
        val centerY = with(density) { 22.dp.toPx() }
        val thumbX = insetPx + usableWidth * fraction
        val trackHeight = with(density) { trackHeightDp.toPx() }
        val thumbRadius = with(density) { thumbRadiusDp.toPx() }
        val handleSize = 48.dp
        val handleHalfPx = with(density) { handleSize.toPx() } / 2f

        Canvas(Modifier.fillMaxSize()) {
            drawRoundRect(
                color = Color(0x33FFFFFF),
                topLeft = Offset(insetPx, centerY - trackHeight / 2f),
                size = Size(usableWidth, trackHeight),
                cornerRadius = CornerRadius(trackHeight / 2f),
            )
            val filledWidth = (usableWidth * fraction).coerceAtLeast(0f)
            if (filledWidth > 0f) {
                drawRoundRect(
                    color = AppColors.brandBlue,
                    topLeft = Offset(insetPx, centerY - trackHeight / 2f),
                    size = Size(filledWidth, trackHeight),
                    cornerRadius = CornerRadius(trackHeight / 2f),
                )
            }
        }

        Box(
            modifier = Modifier
                .offset {
                    IntOffset(
                        (thumbX - handleHalfPx).roundToInt(),
                        (centerY - handleHalfPx).roundToInt(),
                    )
                }
                .size(handleSize)
                .sliderHandleHover(activeScale = 1.35f),
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val center = Offset(size.width / 2f, size.height / 2f)
                drawCircle(
                    color = AppColors.brandBlue.copy(alpha = 0.22f),
                    radius = thumbRadius + 6.dp.toPx(),
                    center = center,
                )
                drawCircle(color = AppColors.brandBlue, radius = thumbRadius, center = center)
                drawCircle(color = Color.White, radius = thumbRadius * 0.62f, center = center)
            }
        }
    }
}

@Composable
internal fun BrightnessPopupSection(controller: PlayerController) {
    val state by controller.state.collectAsStateWithLifecycle()
    val pct = (state.brightness * 100f).roundToInt()

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Glyph(Glyphs.Brightness, "亮度", size = 20.dp, color = AppColors.brandBlue)
            Text(
                stringResource(R.string.player_slider_brightness),
                color = AppColors.textPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
            )
        }
        Text(
            text = "$pct%",
            color = AppColors.brandBlue,
            fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp,
            style = TextStyle(fontFeatureSettings = "tnum"),
        )
    }

    PrecisionSlider(
        value = state.brightness,
        valueRange = 0.25f..1.60f,
        onValueChange = { controller.setBrightness(it) },
        modifier = Modifier.fillMaxWidth(),
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        listOf(
            stringResource(R.string.player_brightness_preset_night) to 0.65f,
            stringResource(R.string.player_brightness_preset_standard) to 1.00f,
            stringResource(R.string.player_brightness_preset_bright) to 1.30f,
        ).forEach { (presetLabel, presetVal) ->
            val selected = abs(state.brightness - presetVal) < 0.03f
            Button(
                onClick = { controller.setBrightness(presetVal) },
                size = ButtonDefaults.Small,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (selected) AppColors.brandBlue else AppColors.surfaceControl,
                    contentColor = if (selected) AppColors.onAccent else AppColors.textPrimary,
                ),
                modifier = Modifier.weight(1f),
            ) {
                Text(presetLabel, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            }
        }
    }
    if (state.effectiveFormat() != VideoFormat.MV_HEVC_3D) {
        AdvancedSwitchRow(
            title = stringResource(R.string.player_switch_ambient_light),
            description = stringResource(R.string.player_switch_ambient_light_desc),
            checked = state.ambientLightEnabled,
            onCheckedChange = controller::setAmbientLightEnabled,
        )
    }
}

@Composable
internal fun VolumePopupSection(controller: PlayerController) {
    val state by controller.state.collectAsStateWithLifecycle()
    val muted = state.volume <= 0.01f
    val pct = (state.volume * 100f).roundToInt()

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            stringResource(R.string.player_slider_volume),
            color = AppColors.textPrimary,
            fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp,
        )
        Text(
            text = if (muted) stringResource(R.string.player_volume_muted) else "$pct%",
            color = if (muted) AppColors.textSecondary else AppColors.brandBlue,
            fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp,
            style = TextStyle(fontFeatureSettings = "tnum"),
        )
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        IconButton(
            onClick = { controller.toggleMute() },
            size = IconButtonDefaults.iconButtonSize(42.dp),
            colors = IconButtonDefaults.iconButtonColors(
                containerColor = if (muted) AppColors.brandBlue else AppColors.surfaceControl,
                contentColor = if (muted) AppColors.onAccent else AppColors.textPrimary,
            ),
        ) {
            Glyph(
                symbol = if (muted) Glyphs.VolumeMuted else Glyphs.Volume,
                contentDescription = if (muted) "取消静音" else "静音",
                size = 20.dp,
                color = if (muted) AppColors.onAccent else AppColors.textPrimary,
            )
        }
        PrecisionSlider(
            value = state.volume,
            valueRange = 0f..1f,
            onValueChange = { controller.setVolume(it) },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
internal fun ToolbarPopupAction(
    label: String,
    symbol: String? = null,
    active: Boolean = false,
    enabled: Boolean = true,
    compact: Boolean = false,
    alignStart: Boolean = false,
    popupWidth: Dp,
    onOpenChanged: (Boolean) -> Unit = {},
    content: @Composable ColumnScope.(close: () -> Unit) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val highlighted = open || active
    val toggle = {
        open = !open
        onOpenChanged(open)
    }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { if (open) onOpenChanged(false) }
    }
    Box {
        if (compact && symbol != null) {
            IconButton(onClick = toggle, enabled = enabled, size = IconButtonDefaults.iconButtonSize(52.dp),
                colors = IconButtonDefaults.iconButtonColors(
                    containerColor = if (highlighted) AppColors.brandBlue else Color.Transparent,
                    contentColor = if (highlighted) AppColors.onAccent else AppColors.textPrimary)) {
                Glyph(symbol, label, size = 23.dp, color = if (highlighted) AppColors.onAccent else AppColors.textPrimary)
            }
        } else {
            Button(onClick = toggle, enabled = enabled, size = ButtonDefaults.Regular,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (highlighted) AppColors.brandBlue else Color.Transparent,
                    contentColor = if (highlighted) AppColors.onAccent else AppColors.textPrimary)) {
                if (symbol != null) {
                    Glyph(symbol, null, size = 21.dp, color = if (highlighted) AppColors.onAccent else AppColors.textPrimary)
                    Spacer(Modifier.width(7.dp))
                }
                Text(label, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        if (open) {
            SpatialPopup(
                disableMaterialBackground = true,
                onDismissRequest = {
                    open = false
                    onOpenChanged(false)
                },
                cornerRadius = 24.dp,
                defaultMinHeight = 64.dp,
                defaultMinWidth = 200.dp,
                popupPositionProvider = rememberSpatialPopupPositionProvider(
                    horizontalPlacement = if (alignStart) HorizontalPlacement.alignStart() else HorizontalPlacement.alignEnd(),
                    verticalPlacement = VerticalPlacement.above(offset = 18.dp),
                ),
            ) {
                Column(
                    modifier = Modifier
                        .width(popupWidth)
                        .heightIn(max = 560.dp)
                        .menuSurface()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 24.dp, vertical = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    content {
                        open = false
                        onOpenChanged(false)
                    }
                }
            }
        }
    }
}

@Composable
internal fun PopupTitle(title: String) {
    Text(
        text = title,
        color = AppColors.textPrimary,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        maxLines = 2,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
    )
}
