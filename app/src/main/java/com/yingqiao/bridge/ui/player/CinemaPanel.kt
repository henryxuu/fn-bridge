package com.yingqiao.bridge.ui.player

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.yingqiao.bridge.ui.common.Glyphs
import com.yingqiao.bridge.ui.theme.AppColors
import com.yingqiao.bridge.ui.theme.GlassShapeLarge
import com.yingqiao.bridge.ui.theme.GlassTier
import com.yingqiao.bridge.ui.theme.glassSurface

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

/** Only More has a second level. A selection dismisses the menu, Back pops one level. */
internal fun cinemaBackTarget(panel: PlayerPanel, page: MorePage?): PlayerPanel =
    if (panel == PlayerPanel.SETTINGS && page != null) PlayerPanel.SETTINGS else PlayerPanel.CONTROLS

/** The menu opens above the dock in the same Stage attachment. The timeline never moves. */
@Composable
internal fun CinemaControls(
    state: PlayerUiState,
    controller: PlayerController,
    stage: CinemaStage,
    onLock: () -> Unit,
    onHide: () -> Unit,
    onExit: () -> Unit,
    onScrubbing: (Boolean) -> Unit,
    modifier: Modifier,
) {
    var page by remember(state.panel, state.backendGeneration) { mutableStateOf<MorePage?>(null) }
    val close = { controller.setPanel(PlayerPanel.CONTROLS) }
    val back: () -> Unit = {
        if (cinemaBackTarget(state.panel, page) == PlayerPanel.SETTINGS) page = null else close()
    }
    if (state.panel != PlayerPanel.CONTROLS && LocalOnBackPressedDispatcherOwner.current != null) {
        BackHandler(onBack = back)
    }

    // Keep the actions within the visible area of the Stage attachment.
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val layout = PlayerToolbarLayout(maxWidth, state)
        Column(
            modifier = Modifier.fillMaxWidth().height((CinemaDock.HEIGHT_DP - 40).dp).then(modifier),
            verticalArrangement = Arrangement.spacedBy(DockGap, Alignment.Bottom),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (state.panel == PlayerPanel.CONTROLS) {
                CinemaShortcuts(controller, stage)
            } else {
                val menuAlignment = when (state.panel) {
                    PlayerPanel.CINEMA, PlayerPanel.EPISODES -> Alignment.Start
                    else -> Alignment.End
                }
                Column(
                    Modifier.weight(1f, fill = false).align(menuAlignment)
                        .widthIn(max = 560.dp).fillMaxWidth()
                        .glassSurface(GlassTier.Thick, GlassShapeLarge)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (state.panel == PlayerPanel.CINEMA) {
                        CinemaRow {
                            Heading("影院调节", Modifier.weight(1.2f))
                            CinemaChoice("左右换边", weight = 1.25f) { stage.rig.switchSide() }
                            CinemaChoice("收起") {
                                close()
                                onHide()
                            }
                            CinemaChoice("完成", onClick = close)
                        }
                    } else {
                        val title = when (state.panel) {
                            PlayerPanel.SUBTITLES -> "音轨与字幕"
                            PlayerPanel.EPISODES -> "选集"
                            PlayerPanel.SOURCES -> "片源"
                            else -> page?.title ?: state.plan?.title.orEmpty().ifBlank { "更多" }
                        }
                        PanelHeader(title, back)
                    }
                    key(state.panel, page) {
                        Column(
                            Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            when (state.panel) {
                                PlayerPanel.CINEMA -> CinemaPanel(state, controller, stage)
                                PlayerPanel.SUBTITLES -> SubtitleSection(controller, close)
                                PlayerPanel.EPISODES -> EpisodeSection(controller, close)
                                PlayerPanel.SOURCES -> SourceSection(controller, showTitle = false, close = close)
                                PlayerPanel.SETTINGS -> MoreSection(
                                    state, controller, layout, page, { page = it }, close,
                                    onLock = onLock, onEndCinemaPlayback = onExit,
                                )
                                PlayerPanel.CONTROLS -> Unit
                            }
                        }
                    }
                }
            }
            Column(
                Modifier.fillMaxWidth()
                    .glassSurface(GlassTier.Regular, GlassShapeLarge)
                    .padding(horizontal = DockPaddingX, vertical = DockPaddingY),
            ) {
                ToolbarTimelineSection(controller, state.plan != null, fineSeek = true, onScrubbingChanged = onScrubbing)
                val spacing = Arrangement.spacedBy(if (layout.compact) 2.dp else 8.dp)
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Row(Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = spacing) {
                        DockIconButton(Glyphs.Window, "返回窗口", size = 52.dp) {
                            controller.setCinemaMode(false)
                        }
                        ToolbarActionButton("影院调节", Glyphs.Fullscreen, state.panel == PlayerPanel.CINEMA, compact = true) {
                            controller.setPanel(PlayerPanel.CINEMA)
                        }
                        if (layout.episodesOnBar) {
                            ToolbarActionButton("选集", Glyphs.Episodes, state.panel == PlayerPanel.EPISODES, compact = true) {
                                controller.setPanel(PlayerPanel.EPISODES)
                            }
                        }
                    }
                    PlayerTransport(state, controller, layout.compact)
                    Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = spacing) {
                        ToolbarActionButton("音轨与字幕", Glyphs.Subtitles, state.panel == PlayerPanel.SUBTITLES, layout.compact) {
                            controller.setPanel(PlayerPanel.SUBTITLES)
                        }
                        ToolbarActionButton("更多", Glyphs.Settings, state.panel == PlayerPanel.SETTINGS, compact = true) {
                            controller.setPanel(PlayerPanel.SETTINGS)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CinemaShortcuts(controller: PlayerController, stage: CinemaStage) {
    val progress by controller.progress.collectAsStateWithLifecycle()
    val notice = stage.requested?.let { "正在切换到${it.label}…" } ?: stage.notice
    if (notice.isBlank() && !progress.canSkipIntro && !progress.canSkipOutro) return
    Row(
        Modifier.widthIn(max = 520.dp).fillMaxWidth().glassSurface(GlassTier.Regular, GlassShapeLarge)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (notice.isNotBlank()) CinemaLabel(notice) else {
            if (progress.canSkipIntro) CinemaChoice("跳过片头") { controller.skipIntro() }
            if (progress.canSkipOutro) CinemaChoice("跳过片尾") { controller.skipOutro() }
        }
    }
}

@Composable
private fun CinemaPanel(state: PlayerUiState, controller: PlayerController, stage: CinemaStage) {
    val value = state.cinema
    val update = controller::configureCinema
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        CinemaRow {
            CinemaRoom.entries.forEach { room ->
                CinemaChoice(room.label, stage.displayed == room) { stage.select(room) }
            }
        }
        val pending = stage.requested
        CinemaLabel(if (pending != null) "正在切换到${pending.label}…" else stage.notice.ifBlank {
            "${stage.displayed.label}   ·   ${value.seat.label}   ·   ${value.seat.metres} 米"
        })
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
        if (state.supportsVideoEffects) {
            CinemaRow {
                CinemaLabel("映光")
                CinemaLight.entries.forEach { light ->
                    CinemaChoice(light.label, value.light == light) { update(value.copy(light = light)) }
                }
            }
        }
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(AppColors.border))
        CinemaRow {
            CinemaChoice("恢复默认") {
                stage.select(CinemaRoom.DARK)
                val defaults = CinemaSettings()
                update(if (state.supportsVideoEffects) defaults else defaults.copy(light = value.light))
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
        modifier = Modifier.weight(weight).height(48.dp).semantics {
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
