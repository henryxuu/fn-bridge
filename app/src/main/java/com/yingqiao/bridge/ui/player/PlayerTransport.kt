package com.yingqiao.bridge.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.IconButton
import com.pico.spatial.ui.design.IconButtonDefaults
import com.yingqiao.bridge.ui.common.Glyph
import com.yingqiao.bridge.ui.common.Glyphs
import com.yingqiao.bridge.ui.theme.AppColors

/** Share the same gaze targets and actions in the window and the full-space cinema. */
@Composable
internal fun PlayerTransport(state: PlayerUiState, controller: PlayerController, compact: Boolean = false) {
    val enabled = state.plan != null && state.phase != PlayerPhase.LOADING && state.phase != PlayerPhase.ERROR
    val (icon, label) = when {
        state.phase == PlayerPhase.ENDED && state.endedWithNext -> Glyphs.Next to "下一集"
        state.phase == PlayerPhase.ENDED -> Glyphs.Refresh to "重新播放"
        state.playing -> Glyphs.Pause to "暂停"
        else -> Glyphs.Play to "播放"
    }
    Row(verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 20.dp)) {
        DockIconButton(Glyphs.Rewind, "后退 10 秒", size = 52.dp, enabled = enabled) {
            controller.seekBy(-10_000L)
        }
        IconButton(
            onClick = controller::togglePlay, enabled = enabled,
            size = IconButtonDefaults.iconButtonSize(60.dp),
            colors = IconButtonDefaults.iconButtonColors(
                containerColor = AppColors.brandBlue, contentColor = AppColors.onAccent),
        ) {
            Glyph(icon, label, size = 26.dp, color = AppColors.onAccent)
        }
        DockIconButton(Glyphs.FastForward, "前进 10 秒", size = 52.dp, enabled = enabled) {
            controller.seekBy(10_000L)
        }
    }
}
