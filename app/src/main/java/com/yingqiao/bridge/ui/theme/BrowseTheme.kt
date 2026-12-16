package com.yingqiao.bridge.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** The default outside a browse window (including cinema and video overlays) stays dark. */
@Immutable
internal class BrowsePalette(val light: Boolean) {
    val textPrimary = if (light) Color(0xFF1E2024) else AppColors.textPrimary
    val textSecondary = if (light) Color(0xFF51545B) else AppColors.textSecondary
    val textTertiary = if (light) Color(0xFF61646A) else AppColors.textTertiary
    val brandBlue = if (light) Color(0xFF26292D) else AppColors.brandBlue
    val onAccent = if (light) Color.White else AppColors.onAccent
    val surface = if (light) Color(0xEDF7F7F8) else AppColors.surface
    val surfaceElevated = if (light) Color(0xF9FAFAFB) else AppColors.surfaceElevated
    val surfaceControl = if (light) Color(0x110F1521) else AppColors.surfaceControl
    val surfaceHover = if (light) Color(0x190F1521) else AppColors.surfaceHover
    val surfaceSubtle = if (light) Color(0x0D101420) else AppColors.surfaceSubtle
    val glass = if (light) Color(0x96FFFFFF) else AppColors.glass
    val glassStrong = if (light) Color(0xDCFFFFFF) else AppColors.glassStrong
    val border = if (light) Color(0x20161923) else AppColors.border
    val divider = if (light) Color(0x18171C26) else AppColors.divider
    val scrim = if (light) Color(0x610D1017) else AppColors.scrim
    val success = if (light) Color(0xFF185A3B) else AppColors.success
    val warning = if (light) Color(0xFF844400) else AppColors.warning
    val danger = if (light) Color(0xFFAB2828) else AppColors.danger
}

private val Night = BrowsePalette(false)
private val Day = BrowsePalette(true)
private val LocalPalette = staticCompositionLocalOf { Night }

internal val BrowseColors: BrowsePalette
    @Composable @ReadOnlyComposable get() = LocalPalette.current

/** Navigation between browse pages, including offline details, never changes the palette. */
internal fun windowPalette(light: Boolean, playerRequested: Boolean): BrowsePalette =
    if (light && !playerRequested) Day else Night

@Composable
internal fun BrowseTheme(
    light: Boolean,
    playerRequested: Boolean = false,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalPalette provides windowPalette(light, playerRequested), content = content)
}
