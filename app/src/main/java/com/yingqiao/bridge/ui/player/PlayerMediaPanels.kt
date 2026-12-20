package com.yingqiao.bridge.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.Text
import com.yingqiao.bridge.R
import com.yingqiao.bridge.ui.common.Glyph
import com.yingqiao.bridge.ui.common.Glyphs
import com.yingqiao.bridge.ui.common.formatFileSize
import com.yingqiao.bridge.ui.player.stereo2d3d.trackLanguage
import com.yingqiao.bridge.ui.theme.AppColors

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
                    if (index != plan.currentIndex) controller.selectEpisode(index)
                    close()
                }
            }
        }
    }
}

@Composable
internal fun SourceSection(
    controller: PlayerController,
    showTitle: Boolean = true,
    close: () -> Unit,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val plan = state.plan
    if (plan == null || !state.canSelectSource) {
        Text(stringResource(R.string.player_msg_no_sources), color = AppColors.textSecondary, fontSize = 14.sp)
        return
    }

    fun select(index: Int) {
        if (index != plan.sourceIndex) controller.selectSource(index)
        close()
    }

    val options = plan.sourceOptions
    val current = options.firstOrNull { it.index == plan.sourceIndex }
    val location = current?.filePath?.ifBlank { current.fileName }.orEmpty()
    val size = current?.let { formatFileSize(it.fileSize) }.orEmpty()
    val details = listOfNotNull(
        location.takeIf { it.isNotBlank() }?.let { stringResource(R.string.player_source_file, it) },
        size.takeIf { it.isNotBlank() }?.let { stringResource(R.string.player_source_size, it) },
    ).joinToString("\n")
    PanelSection(
        title = if (showTitle) stringResource(R.string.player_panel_source) else null,
        hint = details.ifBlank { stringResource(R.string.player_source_hint_select) },
    ) {
        if (options.isNotEmpty()) {
            options.forEach { option ->
                PanelSelectRow(option.label, selected = option.index == plan.sourceIndex) {
                    select(option.index)
                }
            }
        } else {
            plan.videoTracks.forEachIndexed { index, track ->
                val label = listOf(
                    track.resolutionType.ifBlank {
                        if (track.width > 0 && track.height > 0) "${track.width}×${track.height}" else ""
                    },
                    track.codecName.uppercase(),
                ).filter { it.isNotBlank() }.joinToString(" · ")
                PanelSelectRow(
                    title = label.ifBlank { stringResource(R.string.player_source_version, index + 1) },
                    selected = index == plan.sourceIndex,
                ) { select(index) }
            }
        }
    }
}

@Composable
internal fun FormatChip(label: String, selected: Boolean, compact: Boolean = false, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        size = if (compact) ButtonDefaults.Small else ButtonDefaults.Regular,
        modifier = if (selected) Modifier.semantics { this.selected = true } else Modifier,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (selected) AppColors.brandBlue else AppColors.surfaceControl,
            contentColor = if (selected) AppColors.onAccent else AppColors.textPrimary,
        ),
    ) {
        if (selected) Glyph(Glyphs.Check, null, size = 15.dp, color = AppColors.onAccent)
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
