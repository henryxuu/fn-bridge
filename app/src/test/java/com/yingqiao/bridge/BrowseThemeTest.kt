package com.yingqiao.bridge

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import com.yingqiao.bridge.ui.theme.AppColors
import com.yingqiao.bridge.ui.theme.windowPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseThemeTest {
    @Test fun playbackTemporarilyOverridesLightBrowsing() {
        val browse = windowPalette(light = true, playerRequested = false)
        val playback = windowPalette(light = true, playerRequested = true)
        assertTrue(browse.light)
        assertFalse(playback.light)
        assertEquals(AppColors.surface, playback.surface)
        assertSame(browse, windowPalette(light = true, playerRequested = false))
    }

    @Test fun darkBrowsingAndPlaybackShareTheDarkPalette() {
        val browse = windowPalette(light = false, playerRequested = false)
        assertFalse(browse.light)
        assertSame(browse, windowPalette(light = false, playerRequested = true))
        assertSame(browse, windowPalette(light = true, playerRequested = true))
    }

    @Test fun detailTextAndControlsStayReadableOverBrightAndDarkStills() {
        for (light in listOf(true, false)) {
            val palette = windowPalette(light, playerRequested = false)
            readable(palette.onAccent, palette.brandBlue)
            for (still in listOf(Color.White, Color.Black)) {
                // The area reserved for detail text has at least this much coverage.
                val surface = palette.surface.compositeOver(still)
                for (ink in listOf(palette.textPrimary, palette.textSecondary, palette.danger, palette.success)) {
                    readable(ink, surface)
                }
                val chip = if (light) palette.surfaceControl else palette.glassStrong
                readable(palette.textSecondary, chip.compositeOver(surface))
            }
        }
    }

    private fun readable(foreground: Color, background: Color) {
        val fg = foreground.compositeOver(background).luminance()
        val bg = background.luminance()
        val ratio = (maxOf(fg, bg) + 0.05f) / (minOf(fg, bg) + 0.05f)
        assertTrue("Contrast $ratio for $foreground over $background", ratio >= 4.5f)
    }
}
