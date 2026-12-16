package com.yingqiao.bridge.domain.model

import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

enum class CinemaRoom(val label: String) { DARK("暗场巨幕"), PRIVATE("私人影厅") }

enum class CinemaSeat(val label: String, val metres: Float) {
    FRONT("前排", 7.2f), MIDDLE("中排", 8.5f), BACK("后排", 10.4f),
}

enum class CinemaLight(val label: String, val gain: Float) {
    OFF("关闭", 0f), SOFT("柔和", 0.55f), NORMAL("标准", 1f),
}

/** Static preferences only. A headset pose is valid for the current visit, never the next one. */
data class CinemaSettings(
    val room: CinemaRoom = CinemaRoom.DARK,
    val seat: CinemaSeat = CinemaSeat.MIDDLE,
    val light: CinemaLight = CinemaLight.SOFT,
    val curved: Boolean = false,
    val widthPercent: Int = 100,
    val elevation: Int = 0,
) {
    fun bounded() = copy(widthPercent = widthPercent.coerceIn(80, 120), elevation = elevation.coerceIn(-3, 15))

    fun layout(eyeAspect: Float): CinemaLayout {
        val aspect = eyeAspect.takeIf { it.isFinite() && it > 0f } ?: (16f / 9f)
        val distance = seat.metres
        // Fit the whole frame, including tall videos. Width is arc length on a curved screen.
        val selected = bounded()
        val width = min(12f, 6.75f * aspect) * selected.widthPercent / 100f
        val height = width / aspect
        val center = distance * tan(Math.toRadians(selected.elevation.toDouble())).toFloat()
        return CinemaLayout(distance, width, height, center, curved)
    }
}

/** Eye-relative metres. The cinema frame is sampled once, never attached to the moving gaze. */
data class CinemaLayout(
    val distance: Float,
    val width: Float,
    val height: Float,
    val center: Float,
    val curved: Boolean,
) {
    val bottom get() = center - height * 0.5f
    val halfArc get() = if (curved) 0.34f else 0f
    val rise get() = screenZ(1f)
    val lowerAngle get() = atan(bottom / (distance - rise))
    fun screenX(u: Float): Float = if (curved) sin((2f * u - 1f) * halfArc) * width / (2f * halfArc)
        else (u - 0.5f) * width
    fun screenZ(u: Float): Float = if (curved) (1f - cos((2f * u - 1f) * halfArc)) * width / (2f * halfArc)
        else 0f

    fun captionOffset(fraction: Float): Float {
        val fractionInFrame = 0.105f + 0.79f * fraction.coerceIn(0f, 1f)
        return (bottom + height * fractionInFrame) * CAPTION_DISTANCE / distance
    }

    companion object { const val CAPTION_DISTANCE = 1.4f }
}
