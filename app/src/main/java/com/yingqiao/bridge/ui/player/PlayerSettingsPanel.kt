package com.yingqiao.bridge.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pico.spatial.ui.design.Switch
import com.pico.spatial.ui.design.Text
import com.yingqiao.bridge.R
import com.yingqiao.bridge.data.remote.StreamRoute
import com.yingqiao.bridge.data.remote.StreamTarget
import com.yingqiao.bridge.domain.model.CloudStorageInfo
import com.yingqiao.bridge.domain.model.VrHudPosition
import com.yingqiao.bridge.ui.common.channelCountLabel
import com.yingqiao.bridge.ui.common.formatBitrate
import com.yingqiao.bridge.ui.common.receivedAudioLabel
import com.yingqiao.bridge.ui.common.sourceAudioLabel
import com.yingqiao.bridge.ui.player.stereo2d3d.GuardedDtsNative
import com.yingqiao.bridge.ui.player.stereo2d3d.SurroundPreview
import com.yingqiao.bridge.ui.theme.AppColors
import com.yingqiao.bridge.ui.theme.bridgeSwitchColors
import kotlinx.coroutines.delay

@Composable
internal fun SettingsSection(state: PlayerUiState, controller: PlayerController, close: () -> Unit) {
    if (state.inSurroundCinema && (state.plan?.isOrbit == true || GuardedDtsNative.anyAvailable)) {
        PanelRow("虚拟环绕") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FormatChip("自动", state.virtualSurroundAuto) { controller.setVirtualSurroundAuto(true) }
                FormatChip("关闭", !state.virtualSurroundAuto) { controller.setVirtualSurroundAuto(false) }
            }
        }
    }
    FormatDisclosure(state, controller, close)
    if ((state.plan?.skipStartSec ?: 0) > 0) {
        AdvancedSwitchRow(
            title = stringResource(R.string.player_switch_auto_skip_intro),
            checked = state.autoSkip,
            onCheckedChange = controller::setAutoSkip,
        )
    }
    // Keep a way to recover a misplaced VR toolbar from the window.
    if (!state.cinemaMode && state.vrHudPosition != VrHudPosition.Home) {
        FormatChip(stringResource(R.string.player_btn_reset_vr_hud), selected = false) {
            controller.resetVrHudPosition()
        }
    }
    if (state.hasCustomColors()) ResetColorButton(controller)
    PlaybackDetails(state, controller)
}

internal fun PlayerUiState.hasCustomColors(): Boolean =
    hdrBrightness != 0.5f || videoSaturation != 0.5f || videoContrast != 0.5f || highNitsClip != 0

@Composable
internal fun ResetColorButton(controller: PlayerController) {
    FormatChip(stringResource(R.string.player_btn_reset_color), selected = false) {
        controller.resetColorAdjustments()
    }
}

internal fun transportLabel(target: StreamTarget, opened: StreamRoute.Path?): Int {
    val strm = target.cloudType == CloudStorageInfo.TYPE_STRM
    return when {
        target.isCloudDirect && opened == null -> R.string.player_info_decoder_unknown
        target.isCloudDirect && opened == StreamRoute.Path.PRIMARY -> when {
            strm && target.isHlsStream -> R.string.player_transport_strm_direct_hls
            strm -> R.string.player_transport_strm_direct
            target.isHlsStream -> R.string.player_transport_cloud_direct_hls
            else -> R.string.player_transport_cloud_direct
        }
        strm -> R.string.player_transport_strm_proxy
        target.isCloudDirect || target.cloudType > 0 -> R.string.player_transport_cloud_proxy
        else -> R.string.player_transport_direct
    }
}

// The menu can contain decoder-enriched tracks. Only the original plan identifies the file's metadata.
internal fun PlayerUiState.selectedSourceAudioLabel(): String {
    val current = plan ?: return ""
    val selected = selectedAudioGuid?.takeIf { it.isNotBlank() } ?: return ""
    return current.audioTracks.singleOrNull {
        it.guid == selected && (it.mediaGuid.isBlank() || it.mediaGuid == current.playInfo.mediaGuid)
    }?.sourceAudioLabel().orEmpty()
}

@Composable
internal fun PlaybackDetails(state: PlayerUiState, controller: PlayerController) {
    val plan = state.plan ?: return
    var expanded by remember(state.backendGeneration) { mutableStateOf(false) }
    AdvancedSwitchRow(
        title = stringResource(R.string.player_switch_video_details),
        checked = expanded,
        onCheckedChange = { expanded = it },
    )
    if (!expanded) return
    val track = plan.videoTracks.getOrNull(plan.sourceIndex)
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
        DetailLine(
            stringResource(R.string.player_info_transport),
            when {
                plan.demo != null -> stringResource(R.string.player_transport_demo)
                plan.isOffline -> stringResource(R.string.player_transport_offline)
                plan.isTranscoding -> stringResource(
                    R.string.player_transport_transcode,
                    plan.transcodeResolution.ifBlank { "HLS" },
                )
                else -> key(state.backendGeneration) {
                    val opened = controller.openedRoute()?.collectAsStateWithLifecycle()?.value
                    stringResource(transportLabel(plan.target, opened))
                }
            },
        )
        val window by produceState(controller.windowInfo(), state.backendGeneration) {
            while (true) {
                value = controller.windowInfo()
                delay(1000)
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
        val unavailable = stringResource(R.string.player_info_decoder_unknown)
        DetailLine(stringResource(R.string.player_info_video_decoder), state.videoDecoderName.ifBlank { unavailable })
        DetailLine(stringResource(R.string.player_info_audio_decoder), state.audioDecoderName.ifBlank { unavailable })
        val audio = state.playbackAudio
        DetailLine("原片音轨", state.selectedSourceAudioLabel().ifBlank { unavailable })
        DetailLine("实际接收", receivedAudioLabel(audio.receivedCodec, audio.receivedChannels).ifBlank { unavailable })
        DetailLine("播放器输出", channelCountLabel(audio.outputChannels).ifBlank { unavailable })
        if (state.plan?.isOrbit == true || GuardedDtsNative.anyAvailable) {
            val status by SurroundPreview.status.collectAsStateWithLifecycle()
            DetailLine("虚拟环绕", state.surroundStatus(status))
        }
        if (track != null) {
            DetailLine(
                stringResource(R.string.player_info_resolution),
                listOf(
                    "${track.width}x${track.height}".takeIf { track.width > 0 && track.height > 0 }.orEmpty(),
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
                listOf(track.colorRangeType, track.colorTransfer, track.colorPrimaries)
                    .filter { it.isNotBlank() }.joinToString(" · "),
            )
            DetailLine(
                stringResource(R.string.player_info_dolby_vision),
                if (track.dvProfile > 0) "Profile ${track.dvProfile}" else stringResource(R.string.player_info_none),
            )
        }
        if (state.colorPipelineLabel.isNotBlank()) {
            DetailLine(stringResource(R.string.player_info_color_pipeline), state.colorPipelineLabel)
        }
        DetailLine(stringResource(R.string.player_panel_format), state.effectiveFormat().label)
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
