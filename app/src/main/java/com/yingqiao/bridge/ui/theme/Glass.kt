package com.yingqiao.bridge.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Frosted-glass material for the product's own surfaces.
 *
 * Real backdrop blur is not used on purpose: a spatial window already sits on the system's
 * frosted material, and per-frame `RenderEffect` blurs are expensive at headset refresh
 * rates. The material is therefore *simulated* — translucent fill, a vertical sheen, a
 * hairline stroke and a bright top edge. That reads as glass at headset distance while
 * costing nothing per frame.
 */
enum class GlassTier(
    /** Base translucency over the dark canvas. */
    val fill: Color,
    /** Outline that separates the pane from artwork behind it. */
    val stroke: Color,
    /** Opacity of the 1px top highlight. */
    val sheen: Float,
) {
    /** Barely-there wash: inline chips, secondary rows. */
    Thin(Color(0xC718181B), Color(0x1FFFFFFF), 0.03f),

    /** Default pane: floating dock, login card, list containers. */
    Regular(Color(0xD618181B), Color(0x1FFFFFFF), 0.05f),

    /** Heavy pane that must stay readable over bright video. */
    Thick(Color(0xEB18181B), Color(0x1FFFFFFF), 0.06f),
}

val GlassShapeSmall = RoundedCornerShape(12.dp)
val GlassShapeMedium = RoundedCornerShape(18.dp)
val GlassShapeLarge = RoundedCornerShape(24.dp)
val GlassShapePill = RoundedCornerShape(50)

/**
 * Paints the glass material: fill, a top-lit vertical sheen, hairline stroke and a bright
 * one-pixel top edge. Apply before content, after the shape clip.
 */
fun Modifier.glassSurface(
    tier: GlassTier,
    shape: RoundedCornerShape,
    strokeWidth: Dp = 1.dp,
): Modifier = this
    .clip(shape)
    .background(tier.fill)
    .background(
        Brush.verticalGradient(
            0f to Color.White.copy(alpha = tier.sheen),
            0.42f to Color.Transparent,
            1f to Color.Transparent,
        ),
    )
    .border(strokeWidth, tier.stroke, shape)
    .drawWithContent {
        drawContent()
        // Bright top edge — the single cue that sells "glass" over "grey box".
        drawLine(
            color = Color.White.copy(alpha = tier.sheen * 1.6f),
            start = Offset(0f, strokeWidth.toPx() * 0.5f),
            end = Offset(size.width, strokeWidth.toPx() * 0.5f),
            strokeWidth = strokeWidth.toPx(),
        )
    }

/** A glass pane with the product's default inner padding. */
@Composable
fun GlassPanel(
    modifier: Modifier = Modifier,
    tier: GlassTier = GlassTier.Regular,
    shape: RoundedCornerShape = GlassShapeMedium,
    padding: Dp = 20.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier
            .glassSurface(tier, shape)
            .padding(padding),
        content = content,
    )
}

/**
 * Scrim gradient used behind text that sits on artwork. Mirrors the hero treatment so
 * every surface that overlays media shares one falloff.
 */
val MediaScrim: Brush = Brush.verticalGradient(
    0f to Color(0x00000000),
    0.55f to Color(0x59000000),
    1f to Color(0xD9000000),
)

/** Width-constrained pane used for dialogs and popups so they never span the whole window. */
@Composable
fun GlassDialogSurface(
    modifier: Modifier = Modifier,
    tier: GlassTier = GlassTier.Thick,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier
            .fillMaxWidth()
            .glassSurface(tier, GlassShapeLarge)
            .padding(horizontal = 22.dp, vertical = 18.dp),
        content = content,
    )
}

/** SpatialPopup hosts switch off the light system backing when using this surface. */
@Composable
internal fun Modifier.menuSurface(): Modifier = if (BrowseColors.light) {
    clip(GlassShapeLarge).background(BrowseColors.surfaceElevated)
        .border(1.dp, Color.White, GlassShapeLarge)
} else glassSurface(GlassTier.Thick, GlassShapeLarge)

@Composable
internal fun bridgeSwitchColors() = com.pico.spatial.ui.design.SwitchDefaults.switchColors(
    checkedThumbColor = BrowseColors.onAccent,
    checkedTrackColor = BrowseColors.brandBlue,
    uncheckedThumbColor = BrowseColors.textSecondary,
    uncheckedTrackColor = BrowseColors.surfaceControl,
)
