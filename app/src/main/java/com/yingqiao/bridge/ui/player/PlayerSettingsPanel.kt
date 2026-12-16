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
import com.yingqiao.bridge.ui.common.formatBitrate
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsSection(
    controller: PlayerController,
    close: () -> Unit,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    // 播放器面板按"必要控制优先"收敛：解码/HDR/网络这类一次性配置默认收起，
    // 展开后仍是同一批控件，不删功能。
    var advancedOpen by remember { mutableStateOf(false) }

    PanelSection(title = stringResource(R.string.player_panel_playback)) {
        PanelSlider(
            label = stringResource(R.string.player_slider_brightness),
            value = state.brightness,
            valueRange = 0.25f..1.60f,
            valueText = "${(state.brightness * 100).roundToInt()}%",
            onValueChange = { controller.setBrightness(it) },
        )
        PanelSlider(
            label = stringResource(R.string.player_slider_volume),
            value = state.volume,
            valueRange = 0f..1f,
            valueText = "${(state.volume * 100).roundToInt()}%",
            onValueChange = { controller.setVolume(it) },
        )
        AdvancedSwitchRow(
            title = stringResource(R.string.player_switch_auto_skip_intro),
            checked = state.autoSkip,
            onCheckedChange = { controller.setAutoSkip(it) },
        )
    }

    PanelSectionGap()
    // No section title: SubtitleAdjustments renders its own "字幕调节" heading with the
    // reset action, so a wrapper title would read as a duplicate.
    PanelSection {
        SubtitleAdjustments(state.subtitleSettings, controller)
    }

    PanelSectionGap()
    PanelSection {
        AdvancedSwitchRow(
            title = stringResource(R.string.player_panel_advanced),
            description = stringResource(R.string.player_advanced_desc),
            checked = advancedOpen,
            onCheckedChange = { advancedOpen = it },
        )
    }

    if (advancedOpen) {
    PanelSectionGap()
        PanelSection(title = stringResource(R.string.player_panel_advanced)) {
            if (state.vrHudPosition != VrHudPosition.Home) {
                FormatChip(
                    stringResource(R.string.player_btn_reset_vr_hud),
                    selected = false,
                ) { controller.resetVrHudPosition() }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PanelRow(label = stringResource(R.string.player_row_decoder_mode))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    DecoderOption(
                        title = stringResource(R.string.player_decoder_hardware_title),
                        description = stringResource(R.string.player_decoder_hardware_desc),
                        selected = state.decoderMode == DecoderMode.HARDWARE,
                        modifier = Modifier.weight(1f),
                    ) { controller.setDecoderMode(DecoderMode.HARDWARE) }
                    DecoderOption(
                        title = stringResource(R.string.player_decoder_software_title),
                        description = stringResource(R.string.player_decoder_software_desc),
                        selected = state.decoderMode == DecoderMode.SOFTWARE,
                        modifier = Modifier.weight(1f),
                    ) { controller.setDecoderMode(DecoderMode.SOFTWARE) }
                }
            }
            if (state.decoderMode == DecoderMode.SOFTWARE) {
                Text(
                    stringResource(R.string.player_hint_software_hdr),
                    color = AppColors.textSecondary,
                    fontSize = 14.sp,
                    lineHeight = 17.sp,
                )
            }
        }
    
        PanelSectionGap()
        PanelSection(
            title = stringResource(R.string.player_panel_hdr_color),
            hint = stringResource(R.string.player_hint_hdr_neutral),
        ) {
            PanelSlider(
                label = stringResource(R.string.player_slider_hdr_brightness),
                value = state.hdrBrightness,
                valueRange = 0f..1f,
                valueText = "${(state.hdrBrightness * 100).roundToInt()}%",
                onValueChange = { controller.setHdrBrightness(it) },
            )
            PanelSlider(
                label = stringResource(R.string.player_slider_saturation),
                value = state.videoSaturation,
                valueRange = 0f..1f,
                valueText = "${(state.videoSaturation * 100).roundToInt()}%",
                onValueChange = { controller.setVideoSaturation(it) },
            )
            PanelSlider(
                label = stringResource(R.string.player_slider_contrast),
                value = state.videoContrast,
                valueRange = 0f..1f,
                valueText = "${(state.videoContrast * 100).roundToInt()}%",
                onValueChange = { controller.setVideoContrast(it) },
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PanelRow(label = stringResource(R.string.player_row_highlight_clip))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(
                        stringResource(R.string.player_value_off),
                        stringResource(R.string.player_clip_weak),
                        stringResource(R.string.player_clip_medium),
                        stringResource(R.string.player_clip_strong),
                    ).forEachIndexed { index, label ->
                        FormatChip(
                            label = label,
                            selected = state.highNitsClip == index,
                        ) { controller.setHighNitsClip(index) }
                    }
                    FormatChip(
                        label = stringResource(R.string.player_btn_reset_color),
                        selected = false,
                    ) { controller.resetColorAdjustments() }
                }
            }
        }
    
        PanelSectionGap()
        PanelSection(title = stringResource(R.string.player_panel_other)) {
            AdvancedSwitchRow(
                title = stringResource(R.string.player_switch_video_details),
                checked = state.showVideoDetails,
                onCheckedChange = { controller.setShowVideoDetails(it) },
            )
            if (state.plan?.let { !it.isOffline && !it.isTranscoding && it.originalFile != null &&
                    it.qualityOptions.any(PlaybackNetwork::isTier) } == true) {
                AdvancedSwitchRow(
                    title = "本片弱网自动降画质",
                    description = "原画持续卡顿时尝试一次较低码率的 NAS 转码，下载保留原画",
                    checked = state.weakNetworkEnabled,
                    onCheckedChange = controller::setWeakNetworkEnabled,
                )
            }
            if (state.showVideoDetails) {
                VideoDetails(state, controller)
            }
            AdvancedSwitchRow(
                title = stringResource(R.string.player_switch_dolby_vision),
                checked = state.dolbyVision,
                onCheckedChange = { controller.setDolbyVision(it) },
            )
            AdvancedSwitchRow(
                title = stringResource(R.string.player_switch_nas_proxy),
                description = stringResource(R.string.player_switch_nas_proxy_desc),
                checked = state.useNasLocal,
                onCheckedChange = { controller.setUseNasLocal(it) },
            )
        }
    }
}

@Composable
internal fun DecoderOption(
    title: String,
    description: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(
                if (selected) {
                    AppColors.brandBlue.copy(alpha = 0.12f)
                } else {
                    AppColors.surfaceControl
                },
            )
            .border(
                width = 1.dp,
                color = if (selected) {
                    AppColors.brandBlue
                } else {
                    Color.Transparent
                },
                shape = shape,
            )
            .spatialHoverEffect()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = title,
            color = if (selected) AppColors.brandBlue else AppColors.textPrimary,
            fontWeight = FontWeight.Bold,
            fontSize = 15.sp,
        )
        Text(
            text = description,
            color = AppColors.textSecondary,
            fontSize = 14.sp,
            lineHeight = 20.sp,
        )
    }
}

@Composable
internal fun VideoDetails(state: PlayerUiState, controller: PlayerController) {
    val plan = state.plan ?: return
    val track = plan.videoTracks.getOrNull(plan.sourceIndex) ?: return
    val tel by controller.depthTelemetry.collectAsStateWithLifecycle()
    val srTel by controller.srTelemetry.collectAsStateWithLifecycle()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(AppColors.surfaceControl)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            stringResource(R.string.player_info_title),
            color = AppColors.textPrimary,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
        )
        val window by androidx.compose.runtime.produceState(controller.windowInfo(), plan) {
            while (true) {
                value = controller.windowInfo()
                kotlinx.coroutines.delay(1000)
            }
        }
        window?.let { snapshot ->
            DetailLine("读取来源", snapshot.label)
            val seconds = if (snapshot.averageBps > 0) " · 约 ${snapshot.aheadMs / 1000} 秒" else ""
            DetailLine("临时预读", "${snapshot.ahead / 1048576} MiB$seconds · 退出清理")
            if (snapshot.averageBps > 0) DetailLine("原片均码率", formatBitrate(snapshot.averageBps))
            if (snapshot.receivedBps > 0) {
                val demand = snapshot.averageBps * state.speed.toDouble()
                val hint = when {
                    demand <= 0 -> ""
                    snapshot.receivedBps < demand -> " · 低于播放所需，可能卡顿"
                    snapshot.receivedBps < demand * 1.25 -> " · 带宽余量较小"
                    else -> " · 高于平均需求"
                }
                DetailLine("近期接收", formatBitrate(snapshot.receivedBps) + hint)
            } else if (snapshot.needsNetwork) DetailLine("近期接收", "正在测量")
        }
        DetailLine(
            stringResource(R.string.player_info_resolution),
            listOf(
                "${track.width}x${track.height}",
                track.resolutionType,
            ).filter { it.isNotBlank() }.joinToString(" · "),
        )
        DetailLine(
            stringResource(R.string.player_info_codec),
            listOf(
                track.codecName.uppercase(),
                track.profile,
                track.bitDepth.takeIf { it > 0 }?.let { "${it}bit" }.orEmpty(),
            ).filter { it.isNotBlank() }.joinToString(" · "),
        )
        DetailLine(
            stringResource(R.string.player_info_color_source),
            listOf(
                track.colorRangeType,
                track.colorTransfer,
                track.colorPrimaries,
            ).filter { it.isNotBlank() }.joinToString(" · "),
        )
        if (state.colorPipelineLabel.isNotBlank()) {
            DetailLine(stringResource(R.string.player_info_color_pipeline), state.colorPipelineLabel)
        }
        DetailLine(
            stringResource(R.string.player_info_dolby_vision),
            if (track.dvProfile > 0) {
                "Profile ${track.dvProfile}"
            } else {
                stringResource(R.string.player_info_none)
            },
        )
        DetailLine(
            stringResource(R.string.player_info_3d_level),
            if (state.ai2dTo3dActive) {
                val suffix = if (tel.inferenceMs > 0f) {
                    "${tel.accelerator.displayName} ${tel.inferenceMs.roundToInt()}ms"
                } else {
                    tel.accelerator.displayName
                }
                stringResource(
                    R.string.player_info_3d_level_value,
                    state.stereo3DLevel.label,
                    suffix,
                )
            } else {
                state.effectiveFormat().label
            },
        )
        DetailLine(
            stringResource(R.string.player_info_super_resolution),
            if (state.superResolutionMode.isEnabled) {
                if (srTel.accelerator != SrAccelerator.UNINITIALIZED && srTel.accelerator != SrAccelerator.LOADING) {
                    val msPart = if (srTel.inferenceMs > 0f) " ${srTel.inferenceMs.roundToInt().coerceAtLeast(1)}ms" else ""
                    "${srTel.accelerator.modelLabel} (${srTel.accelerator.displayName}$msPart)"
                } else {
                    stringResource(R.string.player_info_sr_smart_on, state.smartSrProfile.label)
                }
            } else {
                stringResource(R.string.player_value_off)
            },
        )
        DetailLine(
            stringResource(R.string.player_info_transport),
            when {
                plan.isTranscoding -> stringResource(
                    R.string.player_transport_transcode,
                    plan.transcodeResolution.ifBlank { "HLS" },
                )
                plan.target.isCloudDirect && plan.target.cloudType == CloudStorageInfo.TYPE_STRM ->
                    if (plan.target.isHlsStream) {
                        stringResource(R.string.player_transport_strm_direct_hls)
                    } else {
                        stringResource(R.string.player_transport_strm_direct)
                    }
                plan.target.isCloudDirect ->
                    if (plan.target.isHlsStream) {
                        stringResource(R.string.player_transport_cloud_direct_hls)
                    } else {
                        stringResource(R.string.player_transport_cloud_direct)
                    }
                plan.target.cloudType == CloudStorageInfo.TYPE_STRM ->
                    stringResource(R.string.player_transport_strm_proxy)
                plan.target.cloudType > 0 -> stringResource(R.string.player_transport_cloud_proxy)
                else -> stringResource(R.string.player_transport_direct_lossless)
            },
        )
    }
}

@Composable
internal fun DetailLine(label: String, value: String) {
    Text(
        text = stringResource(R.string.player_info_line, label, value.ifBlank { "--" }),
        color = AppColors.textSecondary,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    )
}

@Composable
internal fun AdvancedSwitchRow(
    title: String,
    description: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                color = AppColors.textPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
            )
            if (!description.isNullOrBlank()) {
                Text(
                    text = description,
                    color = AppColors.textSecondary,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            colors = bridgeSwitchColors(),
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.semantics { contentDescription = title },
        )
    }
}
