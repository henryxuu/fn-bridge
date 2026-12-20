package com.yingqiao.bridge.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pico.spatial.ui.design.Switch
import com.yingqiao.bridge.ui.theme.bridgeSwitchColors
import com.pico.spatial.ui.design.Text
import com.yingqiao.bridge.R
import com.yingqiao.bridge.domain.model.SubtitleSettings
import com.yingqiao.bridge.ui.theme.AppColors
import kotlin.math.abs
import kotlin.math.roundToInt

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
internal fun PlaybackSpeedSection(
    state: PlayerUiState, controller: PlayerController, close: () -> Unit, compact: Boolean = false,
) {
    PanelSection(title = "倍速") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0.75f, 1f, 1.25f, 1.5f, 2f).forEach { rate ->
                FormatChip(playbackSpeedLabel(rate), state.speed == rate, compact = compact) {
                    if (state.speed != rate) controller.setSpeed(rate)
                    close()
                }
            }
        }
    }
}

internal fun playbackSpeedLabel(rate: Float): String = rate.toString().removeSuffix(".0") + "×"

@Composable
internal fun SubtitleSection(controller: PlayerController, close: () -> Unit) {
    val state by controller.state.collectAsStateWithLifecycle()
    val audio = state.audioTracks
    val subs = state.subtitleTracks
    val enabled = !state.subtitlesDisabled && !state.selectedSubtitleGuid.isNullOrBlank()
    if (audio.isEmpty() && subs.isEmpty()) {
        val message = if (state.plan == null) "正在读取音轨与字幕" else "本片没有可选音轨或字幕"
        Text(message, color = AppColors.textSecondary, fontSize = 16.sp)
        return
    }
    var tab by remember(state.backendGeneration, subs.isEmpty(), audio.isEmpty()) {
        mutableStateOf(if (subs.isNotEmpty()) "字幕" else "音轨")
    }
    if (subs.isNotEmpty()) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        FormatChip("字幕", tab == "字幕") { tab = "字幕" }
        if (audio.isNotEmpty()) FormatChip("音轨", tab == "音轨") { tab = "音轨" }
        FormatChip("字幕调节", tab == "字幕调节") { tab = "字幕调节" }
        Spacer(Modifier.weight(1f))
        if (tab == "字幕") {
            Switch(colors = bridgeSwitchColors(), checked = enabled,
                onCheckedChange = controller::setSubtitlesEnabled,
                modifier = Modifier.semantics { contentDescription = "字幕开关" })
        }
    }
    when (tab) {
        "字幕调节" -> SubtitleAdjustments(state.subtitleSettings, controller)
        "音轨" -> {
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
