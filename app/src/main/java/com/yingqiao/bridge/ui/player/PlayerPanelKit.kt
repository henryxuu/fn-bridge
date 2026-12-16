package com.yingqiao.bridge.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Text
import com.yingqiao.bridge.R
import com.yingqiao.bridge.ui.theme.AppColors
import com.yingqiao.bridge.ui.theme.GlassShapeSmall
import androidx.compose.foundation.layout.heightIn
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.yingqiao.bridge.ui.theme.GlassShapeMedium

/**
 * Shared panel building blocks.
 *
 * Every player panel (settings, subtitles, AI, episodes, sources, quality) is a stack of
 * sections, and each section is a run of "label — value" rows. Before this kit those rows
 * were hand-written per panel with three different type sizes (13/14/15sp) and ad-hoc
 * spacing, which is why the panels read as unrelated screens.
 *
 * Rule of thumb for new work: a panel is `PanelSection`s; a section holds `PanelRow`s,
 * `PanelSlider`s and chips. No panel should hand-roll a label/value row again.
 */

private val PanelGap = 8.dp      // between sections
private val RowGap = 12.dp        // between rows inside a section
private val SectionPadding = 16.dp

/** A titled glass card. Pass a null [title] for an untitled group. */
@Composable
internal fun PanelSection(
    title: String? = null,
    hint: String = "",
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(GlassShapeMedium)
            .background(Color.White.copy(alpha = 0.045f))
            .padding(SectionPadding),
        verticalArrangement = Arrangement.spacedBy(RowGap),
    ) {
        if (title != null && trailing != null) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title,
                    color = AppColors.textPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                )
                trailing()
            }
        } else if (title != null) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    title,
                    color = AppColors.textPrimary,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                )
            }
        } else if (trailing != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { trailing() }
        }
        if (hint.isNotBlank()) {
            Text(
                hint,
                color = AppColors.textSecondary,
                fontSize = 14.sp,
                lineHeight = 20.sp,
            )
        }
        content()
    }
}

/** Spacer that separates consecutive sections without a divider line. */
@Composable
internal fun PanelSectionGap() {
    Spacer(Modifier.height(PanelGap))
}

/**
 * Label on the left, value on the right. Values are the only place the brand accent is
 * allowed inside a panel — everything else stays neutral so the accent keeps meaning.
 */
@Composable
internal fun PanelRow(
    label: String,
    value: String = "",
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = AppColors.textSecondary, fontSize = 14.sp)
        if (trailing != null) {
            trailing()
        } else if (value.isNotBlank()) {
            Text(
                value,
                color = AppColors.brandBlue,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

/** Label + value row followed by the slider it describes. */
@Composable
internal fun PanelSlider(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    valueText: String,
    onValueChange: (Float) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PanelRow(label = label, value = valueText)
        PrecisionSlider(
            value = value,
            valueRange = valueRange,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Full-width selectable row for single-choice lists (quality, source, track).
 *
 * Selection is expressed by a brand hairline plus a faint tint, never by a solid brand
 * fill — the filled treatment is reserved for buttons that perform an action.
 */
@Composable
internal fun PanelSelectRow(
    title: String,
    detail: String = "",
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = GlassShapeSmall
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clip(shape)
            .background(if (selected) AppColors.brandBlue.copy(alpha = 0.16f) else AppColors.surfaceHover)
            .border(
                width = 1.dp,
                color = if (selected) AppColors.brandBlue else Color.Transparent,
                shape = shape,
            )
            .spatialHoverEffect()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                color = if (selected) AppColors.brandBlue else AppColors.textPrimary,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                fontSize = 15.sp,
            )
            if (detail.isNotBlank()) {
                Text(detail, color = AppColors.textSecondary, fontSize = 14.sp)
            }
        }
        if (selected) {
            Text(
                stringResource(R.string.player_badge_current),
                modifier = Modifier.padding(start = 10.dp),
                color = AppColors.brandBlue,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}
