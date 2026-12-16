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

/** Keep listening while hidden, but remove the Augment so it cannot intercept a wake tap. */
