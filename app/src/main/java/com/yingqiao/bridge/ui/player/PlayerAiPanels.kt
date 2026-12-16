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
internal fun Stereo2D3DSection(controller: PlayerController) {
    val state by controller.state.collectAsStateWithLifecycle()
    val tel by controller.depthTelemetry.collectAsStateWithLifecycle()

    val statusText = when (tel.accelerator) {
        DepthAccelerator.LOADING, DepthAccelerator.UNINITIALIZED ->
            stringResource(R.string.player_ai_npu_initializing)
        DepthAccelerator.FAILED -> tel.error ?: stringResource(R.string.player_ai_model_unavailable)
        else -> "${tel.accelerator.displayName} · ${tel.inferenceMs.roundToInt().coerceAtLeast(1)}ms"
    }

    PanelSection(
        title = stringResource(R.string.player_panel_3d_depth),
        hint = when (state.stereo3DLevel) {
            Stereo3DLevel.OFF -> stringResource(R.string.player_3d_hint_off)
            Stereo3DLevel.LIGHT -> stringResource(R.string.player_3d_hint_light)
            Stereo3DLevel.STANDARD -> stringResource(R.string.player_3d_hint_standard)
            Stereo3DLevel.STRONG -> stringResource(R.string.player_3d_hint_strong)
        },
        trailing = if (state.ai2dTo3dActive) {
            {
                Text(
                    statusText,
                    color = AppColors.brandBlue,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        } else {
            null
        },
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Stereo3DLevel.entries.forEach { level ->
                val selected = state.stereo3DLevel == level
                Button(
                    onClick = { controller.setStereo3DLevel(level) },
                    size = ButtonDefaults.Regular,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (selected) AppColors.brandBlue else Color.Transparent,
                        contentColor = if (selected) AppColors.onAccent else AppColors.textPrimary,
                    ),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(level.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }
    }

    PanelSectionGap()
    PanelSection(
        title = stringResource(R.string.player_panel_depth_model),
        hint = when (state.depthModel) {
            DepthModel.EDGEPAD -> stringResource(R.string.player_depth_model_edgepad)
            DepthModel.ZIPDEPTH -> stringResource(R.string.player_depth_model_zipdepth)
            DepthModel.DA3_SMALL -> stringResource(R.string.player_depth_model_da3)
        } + " " + stringResource(R.string.player_depth_model_switch_note),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DepthModel.entries.forEach { model ->
                val selected = state.depthModel == model
                Button(
                    onClick = { controller.setDepthModel(model) },
                    size = ButtonDefaults.Regular,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (selected) AppColors.brandBlue else Color.Transparent,
                        contentColor = if (selected) AppColors.onAccent else AppColors.textPrimary,
                    ),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(model.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }
    }
}

@Composable
internal fun SuperResolutionSection(controller: PlayerController) {
    val state by controller.state.collectAsStateWithLifecycle()
    val srTel by controller.srTelemetry.collectAsStateWithLifecycle()
    val runtimeStatus = when {
        !state.superResolutionMode.isEnabled ->
            stringResource(R.string.player_sr_status_native_desc)
        srTel.accelerator == SrAccelerator.LOADING || srTel.accelerator == SrAccelerator.UNINITIALIZED ->
            stringResource(R.string.player_sr_status_compiling)
        srTel.accelerator == SrAccelerator.GPU_NATIVE_4K ->
            stringResource(R.string.player_sr_status_native_4k, srTel.accelerator.displayName)
        srTel.accelerator == SrAccelerator.FAILED ->
            stringResource(R.string.player_sr_status_fallback, state.smartSrProfile.label)
        else -> {
            val resPart = if (srTel.inputWidth > 0 && srTel.outputWidth > 0) {
                "${srTel.inputWidth}×${srTel.inputHeight} → ${srTel.outputWidth}×${srTel.outputHeight}"
            } else {
                state.smartSrProfile.label
            }
            val msPart = if (srTel.inferenceMs > 0f) " ${srTel.inferenceMs.roundToInt().coerceAtLeast(1)}ms" else ""
            stringResource(
                R.string.player_sr_status_running,
                srTel.accelerator.modelLabel,
                srTel.accelerator.displayName,
                msPart,
                resPart,
            )
        }
    }

    PanelSection(title = stringResource(R.string.player_panel_ai_sr)) {
        AdvancedSwitchRow(
            title = stringResource(R.string.player_switch_smart_sr),
            description = runtimeStatus,
            checked = state.superResolutionMode.isEnabled,
            onCheckedChange = { enabled ->
                controller.setSuperResolutionMode(
                    if (enabled) SuperResolutionMode.SMART else SuperResolutionMode.OFF,
                )
            },
        )
        Text(
            stringResource(R.string.player_hint_sr_enable),
            color = AppColors.textSecondary,
            fontSize = 12.sp,
            lineHeight = 18.sp,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FormatSections(
    controller: PlayerController,
    close: () -> Unit,
) {
    val state by controller.state.collectAsStateWithLifecycle()

    PanelSection(
        title = stringResource(R.string.player_panel_format),
        hint = stringResource(R.string.player_hint_format),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PanelRow(label = stringResource(R.string.player_row_planar_formats))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    VideoFormat.AUTO,
                    VideoFormat.MONO_2D,
                    VideoFormat.SBS_3D,
                    VideoFormat.TB_3D,
                    VideoFormat.MV_HEVC_3D,
                ).forEach { format ->
                    FormatChip(format, state.format == format) {
                        controller.setFormat(format)
                        close()
                    }
                }
            }
        }
    }
}
