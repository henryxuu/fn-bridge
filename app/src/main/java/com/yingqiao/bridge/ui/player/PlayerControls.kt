package com.yingqiao.bridge.ui.player

import android.os.SystemClock
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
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
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.windows.SpatialPopup
import com.pico.spatial.ui.design.windows.popup.HorizontalPlacement
import com.pico.spatial.ui.design.windows.popup.VerticalPlacement
import com.pico.spatial.ui.design.windows.rememberSpatialPopupPositionProvider
import com.yingqiao.bridge.R
import com.yingqiao.bridge.ui.common.Glyph
import com.yingqiao.bridge.ui.common.Glyphs
import com.yingqiao.bridge.ui.common.formatPosition
import com.yingqiao.bridge.ui.theme.AppColors
import com.yingqiao.bridge.ui.theme.menuSurface
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** Spatial-first precision seek bar:
 * - Single [awaitEachGesture] pipeline: locks immediately on [awaitFirstDown]
 *   with zero horizontal-slop delay and full immunity to VR hand vertical arc.
 * - Freeze the scale during a pinch and clamp to the latest duration if HLS adjusts.
 * - Commits a single clean seek on pointer release so the decoder and loopback
 *   proxy are never flooded mid-drag.
 */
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
    var previewMs by remember { mutableStateOf(0L) }
    var fineAnchorMs by remember { mutableStateOf<Long?>(null) }

    val shownMs = if (isScrubbing) previewMs else positionMs
    val activeFraction = (shownMs.toFloat() / latestDuration).coerceIn(0f, 1f)
    val adjustment = fineAnchorMs?.let { anchor ->
        val seconds = shownMs / 1000 - anchor / 1000
        val sign = if (seconds > 0) "+" else ""
        "精调   ${formatPosition(shownMs)}   $sign$seconds 秒"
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
                stateDescription = adjustment ?: "${formatPosition(shownMs)} / ${formatPosition(durationMs)}"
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
                    val gesture = WindowSeekGesture(
                        latestPosition.coerceIn(0L, latestDuration), latestDuration,
                        (size.width - 2 * insetPx).coerceAtLeast(1f) / density,
                        (down.position.x - insetPx) / density, down.uptimeMillis, fineSeek,
                    )
                    isScrubbing = true
                    fineAnchorMs = gesture.fineAnchorMs
                    previewMs = gesture.targetMs
                    latestOnPreview(previewMs)
                    var commit: Long? = null
                    try {
                        while (true) {
                            // A motionless pinch may send no events at all. Wake the
                            // tooltip at the deadline without starting another gesture.
                            val pending = gesture.remainingMs(SystemClock.uptimeMillis())
                            val event = when {
                                pending == null -> awaitPointerEvent()
                                pending == 0L -> null
                                else -> withTimeoutOrNull(pending) { awaitPointerEvent() }
                            }
                            if (event == null) {
                                gesture.lockIfReady(SystemClock.uptimeMillis())
                                fineAnchorMs = gesture.fineAnchorMs
                                continue
                            }
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (change.isConsumed || !change.position.x.isFinite()) break
                            change.consume()
                            if (!change.pressed) {
                                if (change.previousPressed) commit = gesture.commit(latestDuration)
                                break
                            }
                            gesture.move((change.position.x - insetPx) / density, change.uptimeMillis)
                            fineAnchorMs = gesture.fineAnchorMs
                            val next = gesture.targetMs.coerceAtMost(latestDuration)
                            if (previewMs != next) {
                                previewMs = next
                                latestOnPreview(next)
                            }
                        }
                    } finally {
                        isScrubbing = false
                        fineAnchorMs = null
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
        val handleSize = WindowSeekGesture.HANDLE_DP.dp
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
                val label = adjustment ?: formatPosition(previewMs)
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
                val boxBottom = maxOf(boxH, centerY - thumbRadius - 5.dp.toPx())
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
    val maxBrightness = if (state.supportsVideoEffects) 1.60f else 1f
    val brightness = state.brightness.coerceAtMost(maxBrightness)
    val pct = (brightness * 100f).roundToInt()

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
        value = brightness,
        valueRange = 0.25f..maxBrightness,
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
            if (presetVal > maxBrightness) return@forEach
            val isCurrent = abs(brightness - presetVal) < 0.03f
            Button(
                onClick = { controller.setBrightness(presetVal) },
                size = ButtonDefaults.Small,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isCurrent) AppColors.brandBlue else AppColors.surfaceControl,
                    contentColor = if (isCurrent) AppColors.onAccent else AppColors.textPrimary,
                ),
                modifier = Modifier.weight(1f).semantics { this.selected = isCurrent },
            ) {
                Text(presetLabel, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
            }
        }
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
internal fun ToolbarActionButton(
    label: String,
    symbol: String?,
    highlighted: Boolean,
    compact: Boolean,
    enabled: Boolean = true,
    toggle: () -> Unit,
) {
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
    scrollKey: Any? = Unit,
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
        ToolbarActionButton(label, symbol, highlighted, compact, enabled, toggle)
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
                        .verticalScroll(key(scrollKey) { rememberScrollState() })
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
