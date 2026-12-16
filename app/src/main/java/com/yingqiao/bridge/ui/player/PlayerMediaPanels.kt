package com.yingqiao.bridge.ui.player

import com.yingqiao.bridge.ui.player.stereo2d3d.trackLanguage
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

internal fun trackTitle(name: String, code: String, fallback: String): String {
    val language = when (code.lowercase().substringBefore('-').substringBefore('_')) {
        "zh", "chi", "zho", "chs", "cht", "cmn" -> "中文"
        "yue" -> "粤语"
        "ja", "jpn" -> "日语"
        "ko", "kor" -> "韩语"
        "en", "eng" -> "英语"
        "de", "deu", "ger" -> "德语"
        "fr", "fra", "fre" -> "法语"
        "es", "spa" -> "西班牙语"
        "und", "mul", "" -> ""
        else -> code
    }
    val title = when (val raw = name.trim()) {
        "Simplified Chinese", "Chinese (Simplified)" -> return "简体中文"
        "Traditional Chinese", "Chinese (Traditional)" -> return "繁体中文"
        else -> raw
    }
    val languageOnly = title.length in 2..3 && trackLanguage(title) == trackLanguage(code)
    return when {
        title.isBlank() || title.equals(code, true) || languageOnly -> language.ifBlank { fallback }
        language.isBlank() || title.contains(language, true) -> title
        else -> "$language  ·  $title"
    }
}

internal fun audioDescription(track: com.yingqiao.bridge.domain.model.AudioTrack): String =
    listOfNotNull(
        track.codecName.uppercase().takeIf { it.isNotBlank() },
        when {
            track.channels == 2 -> "立体声"
            track.channels == 1 -> "单声道"
            track.channels == 6 && track.layout.startsWith("5.1") -> "5.1 声道"
            track.channels == 8 && track.layout.startsWith("7.1") -> "7.1 声道"
            track.channels > 0 -> "${track.channels} 声道"
            else -> null
        },
        if (track.isDefault) "默认" else null,
    ).joinToString("  ·  ")

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EpisodeSection(
    controller: PlayerController,
    close: () -> Unit,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val plan = state.plan
    if (plan == null || plan.episodes.isEmpty()) {
        PanelSection {
            Text(
                stringResource(R.string.player_msg_no_episodes),
                color = AppColors.textSecondary,
                fontSize = 14.sp,
            )
        }
        return
    }
    PanelSection(
        title = stringResource(R.string.player_panel_episodes),
        hint = if (plan.isOffline) plan.localEpisodeHint else stringResource(
            R.string.player_episodes_hint,
            plan.episodes.size,
            plan.currentIndex + 1,
        ),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (plan.isOffline) {
                if (plan.canStep(-1)) FormatChip("上一集", false) { controller.previousEpisode(); close() }
                if (plan.canStep(1)) FormatChip("下一集", false) { controller.nextEpisode(); close() }
            }
            plan.episodes.forEachIndexed { index, episode ->
                val label = if (episode.episodeNumber > 0) {
                    stringResource(R.string.detail_episode_number, episode.episodeNumber)
                } else {
                    episode.title
                }
                FormatChip(
                    label = label,
                    selected = index == plan.currentIndex,
                ) {
                    controller.selectEpisode(index)
                    close()
                }
            }
        }
    }
}

@Composable
internal fun QualitySection(
    controller: PlayerController,
    close: () -> Unit,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val plan = state.plan
    val options = plan?.qualityOptions.orEmpty()
    if (plan == null || options.isEmpty()) {
        PanelSection {
            Text(
                stringResource(R.string.player_msg_no_quality),
                color = AppColors.textSecondary,
                fontSize = 14.sp,
            )
        }
        return
    }
    PanelSection(
        title = stringResource(R.string.detail_metric_resolution),
        hint = if (options.size == 1) {
            stringResource(R.string.player_quality_hint_single)
        } else {
            stringResource(R.string.player_quality_hint_multi)
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { option ->
                PanelSelectRow(
                    title = option.label,
                    detail = option.detail,
                    selected = option.id == plan.selectedQualityId,
                ) {
                    controller.selectQuality(option)
                    close()
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SourceSection(
    controller: PlayerController,
    close: () -> Unit,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val plan = state.plan
    if (plan == null || (plan.sourceOptions.isEmpty() && plan.videoTracks.isEmpty())) {
        PanelSection {
            Text(
                stringResource(R.string.player_msg_no_sources),
                color = AppColors.textSecondary,
                fontSize = 14.sp,
            )
        }
        return
    }
    val options = plan.sourceOptions
    if (options.isNotEmpty()) {
        val current = options.firstOrNull { it.index == plan.sourceIndex } ?: options.firstOrNull()
        val location = current?.filePath?.ifBlank { current.fileName }.orEmpty()
        val sizeText = current?.let { formatFileSize(it.fileSize) }.orEmpty()
        val detail = listOfNotNull(
            location.takeIf { it.isNotBlank() }?.let { stringResource(R.string.player_source_file, it) },
            sizeText.takeIf { it.isNotBlank() }?.let { stringResource(R.string.player_source_size, it) },
        ).joinToString("\n")
        val selectHint = stringResource(R.string.player_source_hint_select)
        PanelSection(
            title = stringResource(R.string.player_panel_source),
            hint = detail.ifBlank { selectHint },
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                options.forEach { option ->
                    FormatChip(
                        label = option.label,
                        selected = option.index == plan.sourceIndex,
                    ) {
                        controller.selectSource(option.index)
                        close()
                    }
                }
            }
        }
        return
    }
    PanelSection(title = stringResource(R.string.player_panel_source)) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            plan.videoTracks.forEachIndexed { index, track ->
                val label = listOf(
                    track.resolutionType.ifBlank { "${track.width}x${track.height}" },
                    track.codecName.uppercase(),
                ).filter { it.isNotBlank() }.joinToString(" · ")
                val versionLabel = stringResource(R.string.player_source_version, index + 1)
                FormatChip(
                    label = label.ifBlank { versionLabel },
                    selected = index == plan.sourceIndex,
                ) {
                    controller.selectSource(index)
                    close()
                }
            }
        }
    }
}

@Composable
internal fun FormatChip(format: VideoFormat, selected: Boolean, onClick: () -> Unit) {
    FormatChip(label = format.label, selected = selected, onClick = onClick)
}

@Composable
internal fun FormatChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        size = ButtonDefaults.Regular,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (selected) AppColors.brandBlue else AppColors.surfaceControl,
            contentColor = if (selected) AppColors.onAccent else AppColors.textPrimary,
        ),
    ) {
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

internal fun VideoFormat.shortLabel(): String = when (this) {
    VideoFormat.AUTO -> "自动"
    VideoFormat.MONO_2D -> "2D"
    VideoFormat.SBS_3D -> "左右 3D"
    VideoFormat.TB_3D -> "上下 3D"
    VideoFormat.MV_HEVC_3D -> "MV 3D"
    VideoFormat.VR180_2D -> "180°"
    VideoFormat.VR180_3D -> "180° 3D"
    VideoFormat.VR180_3D_TB -> "180° 3D"
    VideoFormat.VR360_2D -> "360°"
    VideoFormat.VR360_3D -> "360° 3D"
    VideoFormat.VR360_3D_TB -> "360° 3D"
}
