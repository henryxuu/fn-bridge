package com.yingqiao.bridge.ui.player

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.foundation.geometry.NormalizedPoint3D

internal val DockGap = 10.dp
internal val DockPaddingX = 16.dp
internal val DockPaddingY = 10.dp
internal val DockRadius = 24.dp

internal val LockSize = 52.dp
internal val UnlockGap = 12.dp
internal const val UNLOCK_HIDE_DELAY_MS = 5_000L
/** Bottom-centre anchor: the dock docks under the movie, like a conventional player. */
internal val MovieBottomCenter = NormalizedPoint3D(0.5f, 1f, 0f)

internal fun computePlayerDockWidth(windowWidthDp: Dp): Dp =
    (windowWidthDp * 0.74f).coerceIn(480.dp, 940.dp).coerceAtMost(windowWidthDp)

/** One set of placement rules for the window Augment and the cinema attachment. */
internal class PlayerToolbarLayout(val width: Dp, state: PlayerUiState) {
    val compact = width < 740.dp
    private val hasEpisodes = (state.plan?.episodes?.size ?: 0) > 1
    val episodesOnBar = hasEpisodes && !compact
    val episodesInMore = hasEpisodes && compact
    val sourcesInMore = state.canSelectSource
}

internal fun Modifier.watchPlayerControls(
    onHover: (Boolean) -> Unit,
    onInteraction: () -> Unit = {},
) = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            when (event.type) {
                PointerEventType.Enter -> onHover(true)
                PointerEventType.Exit -> onHover(false)
                else -> if (event.changes.any { it.changedToDown() }) onInteraction()
            }
        }
    }
}
