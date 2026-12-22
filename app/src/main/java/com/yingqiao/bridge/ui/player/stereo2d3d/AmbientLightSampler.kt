package com.yingqiao.bridge.ui.player.stereo2d3d

import com.yingqiao.bridge.domain.model.StereoMode
import kotlin.math.exp
import kotlin.math.pow

/** Smoothed display RGB. A new or unavailable video source emits no light. */
data class ScreenLight(val r: Float = 0f, val g: Float = 0f, val b: Float = 0f) {
    val luma: Float get() = r * 0.2126f + g * 0.7152f + b * 0.0722f
    val peak: Float get() = maxOf(r, g, b)
}

data class AmbientLightSample(
    val left: ScreenLight = ScreenLight(),
    val right: ScreenLight = ScreenLight(),
    val top: ScreenLight = ScreenLight(),
    val bottom: ScreenLight = ScreenLight(),
    val topZones: List<ScreenLight> = List(4) { top },
    val bottomZones: List<ScreenLight> = List(4) { bottom },
    val leftZones: List<ScreenLight> = List(3) { left },
    val rightZones: List<ScreenLight> = List(3) { right },
    val reduced: Boolean = false,
)

/**
 * Single-worker, display-referred sampler. The renderer already applied the video's HDR mapping.
 * Integrate in linear light and return display RGB, leaving global brightness to the consumer.
 */
internal class AmbientLightSampler(private val width: Int, private val height: Int) {
    private val rgb = FloatArray(width * height * 3)
    private val peak = FloatArray(width * height)
    private val zones = Array(14) { Zone() }
    private val horizontalBars = Bars(height)
    private val verticalBars = Bars(width)
    private var lastLayout: StereoMode? = null
    private var lastTime: Long? = null
    private var lastReduced = false
    private var wasBright = false

    fun reset() {
        lastLayout = null
        lastTime = null
        wasBright = false
        horizontalBars.reset()
        verticalBars.reset()
        for (zone in zones) zone.previous = BLACK
    }

    fun sample(
        rgba: ByteArray,
        layout: StereoMode,
        nowMs: Long = System.nanoTime() / 1_000_000L,
        reduced: Boolean = false,
    ): AmbientLightSample {
        if (layout != lastLayout || reduced != lastReduced) reset()
        if (layout == StereoMode.MULTIPLE_VIEW) return AmbientLightSample(reduced = reduced)
        lastLayout = layout
        lastReduced = reduced
        val w = if (layout == StereoMode.SIDE_BY_SIDE) width / 2 else width
        val h = if (layout == StereoMode.TOP_AND_DOWN) height / 2 else height
        val otherEye = when (layout) {
            StereoMode.SIDE_BY_SIDE -> w * 4
            StereoMode.TOP_AND_DOWN -> h * width * 4
            else -> 0
        }
        // Fold in eye coordinates before filtering. GL row zero is the bottom of an eye.
        for (y in 0 until h) for (x in 0 until w) {
            val src = (y * width + x) * 4
            val i = y * w + x
            for (c in 0..2) {
                val a = linear[rgba[src + c].toInt() and 255]
                rgb[3 * i + c] = if (otherEye == 0) a else {
                    (a + linear[rgba[src + otherEye + c].toInt() and 255]) * 0.5f
                }
            }
            peak[i] = maxOf(rgb[3 * i], rgb[3 * i + 1], rgb[3 * i + 2])
        }

        horizontalBars.clear()
        verticalBars.clear()
        var active = 0
        var picture = 0
        var darkMin = 1f
        var darkMax = 0f
        var bright = 0
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            val p = peak[i]
            if (p <= linear[7] || isSpeckOrText(i, x, y, w, h)) {
                rgb[3 * i] = 0f
                rgb[3 * i + 1] = 0f
                rgb[3 * i + 2] = 0f
                continue
            }
            active++
            if (p > linear[200]) bright++
            val low = minOf(rgb[3 * i], rgb[3 * i + 1], rgb[3 * i + 2])
            // Hardware SDR mapping and contrast adjustments can lift neutral black.
            // Dark coloured scenery is still picture, even below the neutral bar threshold.
            if (p > linear[24] || low < p * 0.55f) {
                picture++
                val clear = p > linear[40]
                horizontalBars.add(y, clear, p >= linear[48] && low >= p * 0.72f)
                verticalBars.add(x, clear, false)
            } else {
                darkMin = minOf(darkMin, p)
                darkMax = maxOf(darkMax, p)
            }
        }
        val dt = lastTime?.let { (nowMs - it).coerceAtLeast(0L) }
        lastTime = nowMs
        if (active == 0 || (picture == 0 && active * 5 >= w * h * 4 && darkMax - darkMin <= linear[8])) {
            // A real black frame needs to go dark even when seek leaves it paused.
            for (zone in zones) zone.previous = BLACK
            wasBright = false
            return AmbientLightSample(reduced = reduced)
        }
        val enoughPicture = picture >= w * h / 3
        val dx = verticalBars.update(w, h, enoughPicture)
        val dy = horizontalBars.update(h, w, enoughPicture)
        val isBright = bright * 2 > (w - 2 * dx) * (h - 2 * dy)
        val flash = isBright && !wasBright
        wasBright = isBright

        val count = if (reduced) 4 else 14
        for (i in 0 until count) zones[i].clear()
        for (y in dy until h - dy) {
            val v = (y - dy + 0.5f) / (h - 2 * dy)
            for (x in dx until w - dx) {
                val u = (x - dx + 0.5f) / (w - 2 * dx)
                val i = (y * w + x) * 3
                // A bounded lift for highlights. Keep the dark background in the denominator.
                val weight = 1f + 1.25f * maxOf(rgb[i], rgb[i + 1], rgb[i + 2])
                if (reduced) {
                    val left = ((0.625f - u) * 4f).coerceIn(0f, 1f)
                    val top = ((v - 0.375f) * 4f).coerceIn(0f, 1f)
                    zones[0].add(i, weight * left * top)
                    zones[1].add(i, weight * (1f - left) * top)
                    zones[2].add(i, weight * left * (1f - top))
                    zones[3].add(i, weight * (1f - left) * (1f - top))
                } else {
                    spread(0, 4, u, i, weight * edge(v))
                    spread(4, 4, u, i, weight * edge(1f - v))
                    spread(8, 3, 1f - v, i, weight * edge(1f - u))
                    spread(11, 3, 1f - v, i, weight * edge(u))
                }
            }
        }
        fun response(ms: Float) = if (dt == null) 1f else 1f - exp(-dt.toFloat() / ms)
        val rise = if (dt != null && flash) minOf(0.42f, response(80f)) else response(80f)
        val fade = response(150f)
        val cut = response(50f)
        for (i in 0 until count) zones[i].finish(rise, fade, cut)
        return snapshot(reduced)
    }

    /** Test spatial support in the original folded image, independent of traversal order. */
    private fun isSpeckOrText(i: Int, x: Int, y: Int, w: Int, h: Int): Boolean {
        val above = y + 1 < h && peak[i + w] > linear[25]
        val below = y > 0 && peak[i - w] > linear[25]
        if (peak[i] > linear[100] && !above && !below &&
            (x == 0 || peak[i - 1] <= linear[25]) &&
            (x + 1 == w || peak[i + 1] <= linear[25])
        ) return true

        // Burned-in subtitles can survive as one or two bright rows in a dark lower third.
        val low = minOf(rgb[i * 3], rgb[i * 3 + 1], rgb[i * 3 + 2])
        if (y >= h * 0.4f || low < linear[48] || low < peak[i] * 0.72f) return false
        if (h < 12) return !above && !below
        val supportedAbove = above && y + 2 < h && peak[i + 2 * w] > linear[25]
        val supportedBelow = below && y >= 2 && peak[i - 2 * w] > linear[25]
        return !(supportedAbove || supportedBelow || (above && below))
    }

    private fun edge(value: Float): Float {
        val squared = value * value
        return squared * squared
    }

    // Blend between adjacent zone centres. Clamp the outer half-zones to the endpoints.
    private fun spread(start: Int, count: Int, axis: Float, pixel: Int, weight: Float) {
        val pos = (axis * count - 0.5f).coerceIn(0f, count - 1f)
        val index = pos.toInt()
        val fraction = pos - index
        zones[start + index].add(pixel, weight * (1f - fraction))
        if (fraction > 0f) zones[start + index + 1].add(pixel, weight * fraction)
    }

    private fun snapshot(reduced: Boolean): AmbientLightSample {
        fun zone(i: Int) = zones[i].previous
        val top = if (reduced) List(4) { zone(it / 2) } else List(4) { zone(it) }
        val bottom = if (reduced) List(4) { zone(2 + it / 2) } else List(4) { zone(4 + it) }
        fun side(index: Int) = if (reduced) {
            val a = zone(index)
            val b = zone(index + 2)
            listOf(a, average(listOf(a, b)), b)
        } else List(3) { zone(8 + index * 3 + it) }
        val left = side(0)
        val right = side(1)
        return AmbientLightSample(
            average(left), average(right), average(top), average(bottom),
            top, bottom, left, right, reduced,
        )
    }

    private fun average(colors: List<ScreenLight>): ScreenLight {
        var r = 0f
        var g = 0f
        var b = 0f
        for (c in colors) {
            r += c.r
            g += c.g
            b += c.b
        }
        return ScreenLight(r / colors.size, g / colors.size, b / colors.size)
    }

    private inner class Zone {
        private var red = 0f
        private var green = 0f
        private var blue = 0f
        private var total = 0f
        var previous = BLACK

        fun clear() {
            red = 0f
            green = 0f
            blue = 0f
            total = 0f
        }

        fun add(i: Int, weight: Float) {
            red += rgb[i] * weight
            green += rgb[i + 1] * weight
            blue += rgb[i + 2] * weight
            total += weight
        }

        fun finish(rise: Float, fade: Float, cut: Float) {
            val r = display(red)
            val g = display(green)
            val b = display(blue)
            val gray = (r + g + b) / 3f
            fun channel(value: Float) = (gray + 1.18f * (value - gray)).coerceIn(0f, 1f)
            val tr = channel(r)
            val tg = channel(g)
            val tb = channel(b)
            // Keep hue changes on a single RGB trajectory. Blend the time constants
            // continuously so nearby drops cannot straddle a visible speed threshold.
            val drop = previous.peak - maxOf(tr, tg, tb)
            val alpha = fade + (rise - fade) * (1f - drop / 0.08f).coerceIn(0f, 1f) +
                (cut - fade) * ((drop - 0.10f) / 0.35f).coerceIn(0f, 1f)
            fun smooth(old: Float, value: Float) = old + (value - old) * alpha
            previous = ScreenLight(smooth(previous.r, tr), smooth(previous.g, tg), smooth(previous.b, tb))
        }

        private fun display(sum: Float): Float {
            if (total == 0f) return 0f
            val value = sum / total
            return if (value <= 0.0031308f) value * 12.92f else 1.055f * value.pow(1f / 2.4f) - 0.055f
        }
    }

    /** Look for matching bands on opposite edges, allowing sparse noise and lower captions. */
    private class Bars(capacity: Int) {
        private val signal = IntArray(capacity)
        private val strong = IntArray(capacity)
        private val white = IntArray(capacity)
        private var crop = 0
        private var candidate = 0
        private var consecutive = 0

        fun reset() {
            crop = 0
            consecutive = 0
        }

        fun clear() {
            signal.fill(0)
            strong.fill(0)
            white.fill(0)
        }

        fun add(index: Int, clear: Boolean, neutralWhite: Boolean) {
            signal[index]++
            if (clear) strong[index]++
            if (neutralWhite) white[index]++
        }

        fun update(lines: Int, length: Int, enoughPicture: Boolean): Int {
            val noise = maxOf(1, length / 16)
            var size = 0
            while (size < lines / 4) {
                val opposite = lines - 1 - size
                if (signal[opposite] > noise) break
                val caption = signal[size] - white[size] <= noise && signal[size] * 5 <= length * 3
                if (signal[size] > noise && !caption) break
                size++
            }
            // Reveal a wider image immediately. A few stray points do not unlock the crop.
            crop = minOf(crop, size)
            val opposite = lines - 1 - size
            val boundary = minOf(signal[size], signal[opposite])
            if (size != candidate || !enoughPicture || boundary * 6 < length) consecutive = 0
            candidate = size
            if (size > crop && enoughPicture && boundary * 6 >= length) {
                // A paused seek may only supply one frame. Trust a strong two-sided step.
                val confident = minOf(strong[size], strong[opposite]) * 2 >= length
                if (confident || ++consecutive >= 3) crop = size
            }
            return crop
        }
    }

    private companion object {
        val BLACK = ScreenLight()
        val linear = FloatArray(256) {
            val s = it / 255f
            if (s <= 0.04045f) s / 12.92f else ((s + 0.055f) / 1.055f).pow(2.4f)
        }
    }
}
