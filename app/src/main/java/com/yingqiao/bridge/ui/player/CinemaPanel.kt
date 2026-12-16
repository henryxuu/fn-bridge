package com.yingqiao.bridge.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.Text
import com.yingqiao.bridge.domain.model.CinemaLight
import com.yingqiao.bridge.domain.model.CinemaRoom
import com.yingqiao.bridge.domain.model.CinemaSeat
import com.yingqiao.bridge.domain.model.CinemaSettings
import com.yingqiao.bridge.ui.theme.AppColors

private val seats = listOf(CinemaSeat.BACK, CinemaSeat.MIDDLE, CinemaSeat.FRONT)

@Composable
private fun CinemaRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically, content = content)
}

@Composable
private fun Seats(choice: CinemaSeat, controller: PlayerController) {
    CinemaRow {
        for (seat in seats) {
            CinemaChoice(seat.label, choice == seat) {
                controller.configureCinema(controller.state.value.cinema.copy(seat = seat))
            }
        }
    }
}

/** A narrow remote. All first-level actions keep their position across room and seat changes. */
@Composable
internal fun CinemaControls(
    state: PlayerUiState,
    controller: PlayerController,
    stage: CinemaStage,
    onLock: () -> Unit,
    onHide: () -> Unit,
    onExit: () -> Unit,
) {
    val choice = state.cinema
    val plan = state.plan
    val progress by controller.progress.collectAsStateWithLifecycle()
    val pending = stage.requested
    val episodes = (plan?.episodes?.size ?: 0) > 1
    val sources = (plan?.sourceOptions?.size ?: 0) > 1 || (plan?.videoTracks?.size ?: 0) > 1
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
        CinemaRow {
            Heading("影院", Modifier.weight(1.3f))
            CinemaChoice("左右换边", weight = 1.2f) { stage.rig.switchSide() }
            CinemaChoice("收起") { onHide() }
        }
        CinemaRow {
            CinemaRoom.entries.forEach { room ->
                CinemaChoice(room.label, stage.displayed == room) { stage.select(room) }
            }
        }
        Seats(choice.seat, controller)
        CinemaRow {
            CinemaChoice("银幕调节  ${choice.widthPercent}%", weight = 1.7f, description = "银幕调节") {
                controller.setPanel(PlayerPanel.CINEMA)
            }
            CinemaChoice("回正") { controller.recenterCinema() }
        }
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(AppColors.border))
        Box(Modifier.fillMaxWidth().height(70.dp), contentAlignment = Alignment.Center) {
            when {
                pending != null -> CinemaLabel("正在切换到${pending.label}…")
                stage.notice.isNotBlank() -> CinemaLabel(stage.notice)
                else -> ToolbarTimelineSection(controller, plan != null, fineSeek = true) {}
            }
        }
        CinemaRow {
            Spacer(Modifier.weight(1f))
            PlayerTransport(state, controller)
            Spacer(Modifier.weight(1f))
        }
        if (episodes || sources || progress.canSkipIntro || progress.canSkipOutro) {
            CinemaRow {
                if (episodes) CinemaChoice("选集") { controller.setPanel(PlayerPanel.EPISODES) }
                if (sources) CinemaChoice("片源") { controller.setPanel(PlayerPanel.SOURCES) }
                if (progress.canSkipIntro) CinemaChoice("跳过片头", weight = 1.5f) { controller.skipIntro() }
                if (progress.canSkipOutro) CinemaChoice("跳过片尾", weight = 1.5f) { controller.skipOutro() }
            }
        }
        CinemaRow {
            CinemaChoice("音轨与字幕", weight = 1.65f) { controller.setPanel(PlayerPanel.SUBTITLES) }
            CinemaChoice("锁定") { onLock() }
            CinemaChoice("更多") { controller.setPanel(PlayerPanel.SETTINGS) }
        }
        CinemaRow {
            CinemaChoice("返回窗口") { controller.setCinemaMode(false) }
            CinemaChoice("结束播放") { onExit() }
        }
    }
}

@Composable
internal fun CinemaPanel(value: CinemaSettings, controller: PlayerController, stage: CinemaStage) {
    val update = controller::configureCinema
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
        CinemaRow {
            Heading("银幕调节", Modifier.weight(2f))
            CinemaChoice("完成") { controller.setPanel(PlayerPanel.CONTROLS) }
        }
        CinemaLabel(stage.notice.ifBlank { "${stage.displayed.label}   ·   ${value.seat.label}   ·   ${value.seat.metres} 米" })
        Seats(value.seat, controller)
        CinemaRow {
            CinemaChoice("平面", !value.curved) { update(value.copy(curved = false)) }
            CinemaChoice("微曲", value.curved) { update(value.copy(curved = true)) }
        }
        CinemaAdjust("大小", "${value.widthPercent}%", value.widthPercent > 80, value.widthPercent < 120) {
            update(value.copy(widthPercent = value.widthPercent + it * 5))
        }
        CinemaAdjust("高度", "${value.elevation}°", value.elevation > -3, value.elevation < 15) {
            update(value.copy(elevation = value.elevation + it * 3))
        }
        CinemaRow {
            CinemaLabel("映光")
            CinemaLight.entries.forEach { light ->
                CinemaChoice(light.label, value.light == light) { update(value.copy(light = light)) }
            }
        }
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(AppColors.border))
        CinemaRow {
            CinemaChoice("恢复默认") {
                stage.select(CinemaRoom.DARK)
                update(CinemaSettings())
                controller.recenterCinema()
            }
            CinemaChoice("回正") { controller.recenterCinema() }
        }
    }
}

@Composable
private fun Heading(label: String, modifier: Modifier) {
    Text(label, modifier = modifier, color = AppColors.textPrimary, fontSize = 23.sp,
        fontWeight = FontWeight.SemiBold, maxLines = 1)
}

@Composable
private fun CinemaLabel(label: String) {
    Text(label, color = AppColors.textSecondary, fontSize = 17.sp, maxLines = 1)
}

@Composable
private fun CinemaAdjust(name: String, display: String, less: Boolean, more: Boolean, adjust: (Int) -> Unit) {
    CinemaRow {
        CinemaLabel(name)
        Text(display, modifier = Modifier.weight(1.35f), color = AppColors.textPrimary,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, fontSize = 19.sp, maxLines = 1)
        CinemaChoice("−", enabled = less, description = if (name == "大小") "缩小银幕" else "降低银幕") { adjust(-1) }
        CinemaChoice("＋", enabled = more, description = if (name == "大小") "放大银幕" else "升高银幕") { adjust(1) }
    }
}

@Composable
private fun RowScope.CinemaChoice(
    label: String, chosen: Boolean? = null, enabled: Boolean = true, description: String? = null,
    weight: Float = 1f, onClick: () -> Unit,
) {
    val ink = if (chosen == true) AppColors.onAccent else AppColors.textPrimary
    Button(
        modifier = Modifier.weight(weight).height(54.dp).semantics {
            if (description != null && label.length == 1) contentDescription = description
            if (chosen != null) selected = chosen
        },
        onClick = {
            android.util.Log.i("FnCinema", "control=${description ?: label}")
            onClick()
        },
        enabled = enabled,
        size = ButtonDefaults.Small,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (chosen == true) AppColors.brandBlue else AppColors.surfaceControl,
            contentColor = ink,
        ),
    ) {
        Text(if (chosen == true) "✓ $label" else label, color = ink,
            fontSize = if (label.length == 1) 21.sp else 17.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}
