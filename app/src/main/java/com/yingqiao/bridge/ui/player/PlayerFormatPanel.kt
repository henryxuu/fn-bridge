package com.yingqiao.bridge.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yingqiao.bridge.R
import com.yingqiao.bridge.domain.model.VideoFormat

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FormatDisclosure(
    state: PlayerUiState,
    controller: PlayerController,
    close: () -> Unit,
) {
    var expanded by remember(state.backendGeneration) { mutableStateOf(false) }
    val current = if (state.formatSelection == VideoFormat.AUTO) {
        "自动识别 · ${state.effectiveFormat().label}"
    } else {
        state.formatSelection.label
    }
    PanelSelectRow(
        title = stringResource(R.string.player_panel_format),
        detail = "$current  ·  ${if (expanded) "收起" else "手动校正"}",
        selected = false,
    ) { expanded = !expanded }
    if (!expanded) return

    fun choose(format: VideoFormat) {
        if (state.formatSelection != format) controller.setFormat(format)
        close()
    }
    PanelSection(hint = stringResource(R.string.player_hint_format)) {
        FormatChip(VideoFormat.AUTO.label, state.formatSelection == VideoFormat.AUTO) {
            choose(VideoFormat.AUTO)
        }
        for (immersive in listOf(false, true)) {
            PanelRow(
                label = stringResource(
                    if (immersive) R.string.player_section_vr_formats else R.string.player_section_planar_3d,
                ),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (format in VideoFormat.entries) {
                    if (format == VideoFormat.AUTO || format.isImmersive != immersive) continue
                    FormatChip(format.label, state.formatSelection == format) { choose(format) }
                }
            }
        }
    }
}
