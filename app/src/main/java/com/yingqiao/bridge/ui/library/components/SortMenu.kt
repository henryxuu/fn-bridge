package com.yingqiao.bridge.ui.library.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.windows.SpatialPopup
import com.pico.spatial.ui.design.windows.popup.HorizontalPlacement
import com.pico.spatial.ui.design.windows.popup.VerticalPlacement
import com.pico.spatial.ui.design.windows.rememberSpatialPopupPositionProvider
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.yingqiao.bridge.R
import com.yingqiao.bridge.ui.common.AppIcon
import com.yingqiao.bridge.ui.common.Glyph
import com.yingqiao.bridge.ui.common.Glyphs
import com.yingqiao.bridge.ui.theme.BrowseColors
import com.yingqiao.bridge.ui.theme.GlassShapeSmall
import com.yingqiao.bridge.ui.theme.menuSurface

@Composable
internal fun LibraryTool(icon: Int, label: String, active: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.size(52.dp).clip(CircleShape)
            .background(if (active) BrowseColors.brandBlue else BrowseColors.surfaceControl)
            .spatialHoverEffect().clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        AppIcon(icon, label, size = 24.dp, tint = if (active) BrowseColors.onAccent else BrowseColors.textPrimary)
    }
}

@Composable
internal fun SortMenu(
    sortColumn: String, sortType: String, onSort: (String) -> Unit,
    onToggleOrder: () -> Unit, onRefresh: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        LibraryTool(R.drawable.ic_yq_sort, "排序", open) { open = !open }
        if (open) SpatialPopup(
            onDismissRequest = { open = false }, disableMaterialBackground = true,
            cornerRadius = 24.dp, defaultMinWidth = 250.dp, defaultMinHeight = 0.dp,
            popupPositionProvider = rememberSpatialPopupPositionProvider(
                horizontalPlacement = HorizontalPlacement.alignEnd(),
                verticalPlacement = VerticalPlacement.below(offset = 12.dp),
            ),
        ) {
            Column(Modifier.width(250.dp).heightIn(max = 450.dp).menuSurface()
                .verticalScroll(rememberScrollState()).padding(12.dp)) {
                for ((column, name) in sortOptions) {
                    SortChoice(stringResource(name), sortColumn == column) {
                        open = false
                        onSort(column)
                    }
                }
                Divider()
                SortChoice("升序", sortType == "ASC") { open = false; if (sortType != "ASC") onToggleOrder() }
                SortChoice("降序", sortType == "DESC") { open = false; if (sortType != "DESC") onToggleOrder() }
                Divider()
                SortChoice("刷新", false) { open = false; onRefresh() }
            }
        }
    }
}

private val sortOptions = listOf(
    "create_time" to R.string.library_sort_created, "sort_title" to R.string.library_sort_title,
    "vote_average" to R.string.library_sort_rating, "release_date" to R.string.library_sort_year,
)

@Composable
private fun Divider() {
    Box(Modifier.padding(horizontal = 12.dp, vertical = 5.dp).fillMaxWidth().height(1.dp).background(BrowseColors.divider))
}

@Composable
private fun SortChoice(label: String, chosen: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(54.dp).clip(GlassShapeSmall).spatialHoverEffect()
        .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f), color = BrowseColors.textPrimary, fontSize = 17.sp,
            fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Medium)
        if (chosen) Glyph(Glyphs.Check, "已选", size = 19.dp, color = BrowseColors.textPrimary)
    }
}
