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
import com.yingqiao.bridge.ui.theme.bridgeSwitchColors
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
internal fun SubtitleAdjustments(settings: SubtitleSettings, controller: PlayerController) {
    val delaySteps = settings.delayMs / SubtitleSettings.STEP_MS
    val limit = SubtitleSettings.MAX_DELAY_MS / SubtitleSettings.STEP_MS
    val seconds = "${abs(delaySteps) / 10}.${abs(delaySteps) % 10}"
    val delayLabel = when {
        delaySteps < 0 -> stringResource(R.string.player_subtitle_delay_early, seconds)
        delaySteps > 0 -> stringResource(R.string.player_subtitle_delay_late, seconds)
        else -> stringResource(R.string.player_subtitle_delay_synced)
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                stringResource(R.string.player_panel_subtitle_adjust),
                color = AppColors.textPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
            )
            FormatChip(
                stringResource(R.string.player_btn_restore_default),
                selected = false,
            ) { controller.setSubtitleSettings(SubtitleSettings()) }
        }
        SubtitleAdjustmentRow(
            label = stringResource(R.string.player_row_subtitle_font_size),
            valueLabel = "${settings.fontSizePercent}%",
            value = settings.fontSizePercent,
            range = SubtitleSettings.MIN_FONT_SIZE..SubtitleSettings.MAX_FONT_SIZE,
            step = SubtitleSettings.FONT_SIZE_STEP,
            less = stringResource(R.string.player_btn_smaller),
            more = stringResource(R.string.player_btn_larger),
        ) { controller.setSubtitleSettings(settings.copy(fontSizePercent = it)) }
        SubtitleAdjustmentRow(
            label = stringResource(R.string.player_row_subtitle_height),
            valueLabel = when (settings.heightPercent) {
                0 -> stringResource(R.string.player_subtitle_position_bottom)
                100 -> stringResource(R.string.player_subtitle_position_top)
                else -> "${settings.heightPercent}%"
            },
            value = settings.heightPercent,
            range = 0..100,
            less = stringResource(R.string.player_btn_move_down),
            more = stringResource(R.string.player_btn_move_up),
        ) { controller.setSubtitleSettings(settings.copy(heightPercent = it)) }
        SubtitleAdjustmentRow(
            label = stringResource(R.string.player_row_subtitle_delay),
            valueLabel = delayLabel,
            value = delaySteps,
            range = -limit..limit,
            less = stringResource(R.string.player_btn_delay_minus),
            more = stringResource(R.string.player_btn_delay_plus),
        ) { controller.setSubtitleSettings(settings.copy(delayMs = it * SubtitleSettings.STEP_MS)) }
    }
}

@Composable
internal fun SubtitleAdjustmentRow(
    label: String,
    valueLabel: String,
    value: Int,
    range: IntRange,
    less: String,
    more: String,
    step: Int = 1,
    onChange: (Int) -> Unit,
) {
    val sliderRange = range.first.toFloat()..range.last.toFloat()
    fun snap(target: Float) = ((target / step).roundToInt() * step).coerceIn(range)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = AppColors.textSecondary, fontSize = 14.sp)
        Text(
            valueLabel,
            color = AppColors.brandBlue,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            style = TextStyle(fontFeatureSettings = "tnum"),
        )
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FormatChip(less, selected = false) { onChange((value - step).coerceIn(range)) }
        PrecisionSlider(
            value = value.toFloat(),
            valueRange = sliderRange,
            onValueChange = { onChange(snap(it)) },
            modifier = Modifier.weight(1f).semantics {
                contentDescription = label
                stateDescription = valueLabel
                progressBarRangeInfo = ProgressBarRangeInfo(
                    value.toFloat(), sliderRange, (range.last - range.first) / step - 1,
                )
                setProgress { target ->
                    val next = snap(target)
                    if (next != value) onChange(next)
                    next != value
                }
            },
        )
        FormatChip(more, selected = false) { onChange((value + step).coerceIn(range)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlaybackSpeedSection(state: PlayerUiState, controller: PlayerController, close: () -> Unit) {
    PanelSection(title = "播放速度") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0.75f, 1f, 1.25f, 1.5f, 2f).forEach { rate ->
                FormatChip(if (rate == 1f) "正常" else "$rate×", state.speed == rate) {
                    controller.setSpeed(rate)
                    close()
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SubtitleSection(controller: PlayerController, close: () -> Unit) {
    val state by controller.state.collectAsStateWithLifecycle()
    val audio = state.audioTracks
    val subs = state.subtitleTracks
    val enabled = !state.subtitlesDisabled && !state.selectedSubtitleGuid.isNullOrBlank()
    var tab by remember(state.backendGeneration, subs.isEmpty()) {
        mutableStateOf(if (subs.isNotEmpty()) "字幕" else "音轨")
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        listOf("字幕", "音轨", "字幕调节").forEach { name ->
            if (name != "字幕调节" || subs.isNotEmpty()) FormatChip(name, tab == name) { tab = name }
        }
        Spacer(Modifier.weight(1f))
        if (tab == "字幕" && subs.isNotEmpty()) {
            Switch(colors = bridgeSwitchColors(), checked = enabled,
                onCheckedChange = controller::setSubtitlesEnabled,
                modifier = Modifier.semantics { contentDescription = "字幕开关" })
        }
    }
    when (tab) {
        "字幕调节" -> SubtitleAdjustments(state.subtitleSettings, controller)
        "音轨" -> {
            if (audio.isEmpty()) Text("片源未提供可选音轨", color = AppColors.textSecondary, fontSize = 16.sp)
            audio.forEachIndexed { i, track ->
                val selected = state.selectedAudioGuid == track.guid
                PanelSelectRow(title = trackTitle(track.title, track.language, "音轨 ${i+1}"),
                    detail = audioDescription(track), selected = selected) {
                    if (!selected) controller.selectAudio(track)
                    close()
                }
            }
        }
        else -> {
            if (state.subtitleUnavailable) {
                Text("这条字幕无法解码，请换一条", color = AppColors.textSecondary, fontSize = 16.sp)
            }
            if (subs.isEmpty()) Text("本片没有可选字幕", color = AppColors.textSecondary, fontSize = 16.sp)
            subs.forEachIndexed { i, track ->
                val selected = enabled && state.selectedSubtitleGuid == track.guid
                PanelSelectRow(title = trackTitle(track.title, track.language, "字幕 ${i+1}"),
                    detail = listOf(if (track.isExternal) "外挂" else "内嵌", track.format.uppercase())
                        .filter { it.isNotBlank() }.joinToString("  ·  "), selected = selected) {
                    if (!selected) controller.selectSubtitle(track)
                    close()
                }
            }
        }
    }
}
