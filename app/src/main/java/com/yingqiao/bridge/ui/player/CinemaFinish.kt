package com.yingqiao.bridge.ui.player

import com.yingqiao.bridge.domain.model.CinemaRoom
import com.yingqiao.bridge.ui.player.stereo2d3d.AmbientLightSample
import com.yingqiao.bridge.ui.player.stereo2d3d.ScreenLight
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** One atlas shared by all chairs, including the sides of the stepped aisle. */
internal enum class SeatTrim {
    BACK, HEAD, PAD, ARM, STEP;

    // Two inset pixels on either side keep bilinear filtering within the selected tile.
    fun u(fraction: Float) = (ordinal + .016f + .968f * fraction) / entries.size
}

/** A small, local set of material maps. Kept separate from the movie's HDR pipeline. */
internal enum class CinemaFinish(val width: Int, val height: Int) {
    RIBS(1024, 192), SOFFIT(512, 256), VELVET(SeatTrim.entries.size * 128, 256), FALLOFF(128, 96);

    fun pixels(): IntArray {
        val data = IntArray(width * height)
        for (y in 0 until height) for (x in 0 until width) {
            val u = x.toFloat() / (width - 1)
            val v = y.toFloat() / (height - 1)
            val edge = abs(2f * u - 1f)
            val shade = abs(2f * v - 1f)
            val grain = (((x * 1973 + y * 9277 + x * y * 37) xor (x * 217 + y)) and 7) * .28f
            data[y * width + x] = when (this) {
                RIBS -> {
                    val rib = when (x % 8) { 0, 1 -> .23f; 2 -> .49f; 3 -> 1f; else -> .74f }
                    val wash = bell((1f - shade) * 3.6f) * (.05f + .95f * bell((1f - edge) * 3.2f))
                    val strip = if (shade > .989f) .38f else 0f
                    val warm = (wash + strip) * rib
                    val fabric = rib * (10f + 10f * edge) + grain
                    rgb(fabric + 123 * warm, fabric + 1 + 76 * warm, fabric + 3 + 42 * warm)
                }
                SOFFIT -> {
                    val x0 = minOf(abs(u - .19f), abs(u - .50f), abs(u - .81f))
                    val y0 = minOf(abs(v - .18f), abs(v - .50f), abs(v - .82f))
                    val radius = sqrt(x0 * x0 + y0 * y0)
                    val glow = 34f * bell(radius * 8f) + 168f * bell(radius * 150f) +
                        97f * bell((1f - edge) * 8f)
                    val base = 10f + grain
                    rgb(base + glow, base + .72f * glow, base + 2f + .49f * glow)
                }
                VELVET -> {
                    val panel = SeatTrim.entries[x / 128]
                    val t = ((x % 128 + .5f) / 128f - .016f) / .968f
                    upholstery(panel, t, shade, grain)
                }
                FALLOFF -> {
                    // A broad centre with a smooth, black perimeter. Shared by the two
                    // apron and two wall meshes, whose UVs position the local peaks.
                    val f = 255f * wash(edge) * wash(shade)
                    rgb(f, f, f)
                }
            }
        }
        return data
    }

    /** U follows the rolled profile; V goes across the seat. No runtime lights or extra passes. */
    private fun upholstery(panel: SeatTrim, t: Float, side: Float, grain: Float): Int {
        if (panel == SeatTrim.STEP) {
            val light = bell((t - .71f) * 6f) * bell(side)
            return rgb(9f + 123f * light, 8f + 76f * light, 10f + 32f * light)
        }
        val falloff = 1f - .66f * side * side * side * side
        val welt = bell((side - .86f) * 24f)
        val stitch = if ((side * 52).toInt() % 2 == 0) 1f else .2f
        val nap = grain - .95f
        val level = when (panel) {
            SeatTrim.HEAD -> {
                // Rolled seam across the back, two recessed gathers and light on the upper bevel.
                val seam = bell((t - .205f) * 43f)
                val gather = bell((side - .715f) * 15f) * bell((t - .32f) * 4.8f)
                val crown = 28f * bell((t - .554f) * 4f) + 20f * bell((t - .565f) * 22f)
                20f + 11f * bell((t - .36f) * 3.8f) + crown - 8f * gather -
                    12f * seam + 13f * welt * stitch + 9f * bell((t - .225f) * 45f) * stitch
            }
            SeatTrim.BACK -> {
                val channel = bell((side - .74f) * 14f) * bell((t - .19f) * 4f)
                12f + 14f * bell((t - .20f) * 4.8f) - 7f * channel +
                    20f * bell((t - .52f) * 7f) + 14f * welt * stitch
            }
            SeatTrim.PAD -> 10f + 20f * bell((t - .53f) * 3.2f) + 10f * welt * stitch
            SeatTrim.ARM -> {
                val ring = sqrt(side * side + (t - .535f) * (t - .535f) * 2450f)
                10f + 27f * bell((t - .49f) * 5f) + 22f * bell((t - .415f) * 22f) +
                    30f * bell((ring - .77f) * 7f) - 27f * bell(ring * 1.45f)
            }
            SeatTrim.STEP -> error("Handled separately")
        }
        val c = level * falloff + nap
        // Charcoal with a restrained wine tint and a neutral, screen-lit top edge.
        val warm = if (panel == SeatTrim.ARM) 0f else minOf(6f, .17f * c)
        return rgb(c + warm, c - warm * .36f, c + 1f)
    }

    private fun bell(radius: Float): Float {
        val k = (1f - radius * radius).coerceAtLeast(0f)
        return k * k
    }

    private fun wash(t: Float): Float {
        val t2 = t * t
        return 1f - t2 * t2 * (3f - 2f * t2)
    }

    private fun channel(x: Float) = x.roundToInt().coerceIn(0, 255)
    private fun rgb(r: Float, g: Float, b: Float): Int =
        (255 shl 24) or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
}

internal fun CinemaPart.finish() = when (this) {
    CinemaPart.WALLS -> CinemaFinish.RIBS
    CinemaPart.CEILING -> CinemaFinish.SOFFIT
    CinemaPart.FRONT_ROW, CinemaPart.BACK_ROW -> CinemaFinish.VELVET
    CinemaPart.LEFT_POOL, CinemaPart.RIGHT_POOL, CinemaPart.LEFT_SPILL, CinemaPart.RIGHT_SPILL -> CinemaFinish.FALLOFF
}

/** Preserve a local highlight even when the adjacent zone is dark. Never mix across the centre. */
private fun List<ScreenLight>.pool(first: Int, fallback: ScreenLight): ScreenLight {
    if (size != 4) return fallback
    val a = this[first]
    val b = this[first + 1]
    fun blend(x: Float, y: Float) = sqrt((x * x + y * y) * .5f)
    return ScreenLight(blend(a.r, b.r), blend(a.g, b.g), blend(a.b, b.b))
}

private fun List<ScreenLight>.wall(fallback: ScreenLight): ScreenLight {
    if (size != 3) return fallback
    val (a, b, c) = this
    fun blend(x: Float, y: Float, z: Float) = sqrt(.29f * x * x + .42f * y * y + .29f * z * z)
    return ScreenLight(blend(a.r, b.r, c.r), blend(a.g, b.g, c.g), blend(a.b, b.b, c.b))
}

/** Return linear additive material RGB. Apply the grade after conversion to linear light. */
internal fun CinemaPart.reflectedLight(
    sample: AmbientLightSample,
    room: CinemaRoom,
    gain: Float,
    brightness: Float,
): ScreenLight {
    if (!visible(room, gain > 0f && brightness > 0f)) return ScreenLight()
    val edge = when (this) {
        CinemaPart.LEFT_POOL -> sample.bottomZones.pool(0, sample.left)
        CinemaPart.RIGHT_POOL -> sample.bottomZones.pool(2, sample.right)
        CinemaPart.LEFT_SPILL -> if (sample.reduced) return ScreenLight() else sample.leftZones.wall(sample.left)
        CinemaPart.RIGHT_SPILL -> if (sample.reduced) return ScreenLight() else sample.rightZones.wall(sample.right)
        else -> return ScreenLight()
    }
    // Additive materials need their own exposure. Squaring the window's capped
    // opacity here used to erase most midtones before the falloff map was applied.
    val energy = (.58f * edge.luma + .42f * edge.peak - .035f) * brightness
    if (energy <= 0f || edge.peak <= 0f) return ScreenLight()
    val square = energy * energy
    val response = (1.22f * square / (square + .18f * energy + .055f)).coerceAtMost(1f)
    val limit = when {
        room == CinemaRoom.DARK -> .095f
        this == CinemaPart.LEFT_SPILL || this == CinemaPart.RIGHT_SPILL -> .17f
        else -> .20f
    }
    val scale = response * limit * gain.coerceIn(0f, 1f) / (edge.peak * edge.peak)
    return ScreenLight(edge.r * edge.r * scale, edge.g * edge.g * scale, edge.b * edge.b * scale)
}
