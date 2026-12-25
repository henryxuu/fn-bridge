package com.yingqiao.bridge.ui.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.edit
import androidx.core.graphics.createBitmap
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.TextureResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Vector3
import com.yingqiao.bridge.ui.theme.AppColors

/** The demo and the library share one introduction. No account, clip or pose is stored. */
internal class CinemaHintHistory(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("cinema_hints", Context.MODE_PRIVATE)
    val count get() = prefs.getInt("recenter", 0)
    fun recordDisplay() = prefs.edit { putInt("recenter", count + 1) }
}

/** A short-lived visual only. No input component, attachment panel, or continuous camera anchor. */
internal class CinemaHint : AutoCloseable {
    private var frame: Entity? = null
    private var plane: Entity? = null
    private var mesh: MeshResource? = null
    private var image: TextureResource? = null
    private var material: UnlitMaterial? = null

    fun create(root: Entity, above: Boolean): Entity {
        val parent = Entity().also { frame = it }
        parent.enabled = false
        parent.components.set(TransformComponent())
        root.addChild(parent)
        val texture = TextureResource.create(drawRecenterHint()).also { image = it }
        val surface = UnlitMaterial.create(BlendingMode.TRANSPARENT).also { material = it }
        surface.setApplyToneMapping(false)
        surface.setBaseColor(Color4(1f, 1f, 1f, 1f))
        surface.setBaseColorTexture(texture)
        surface.setOpacity(1f)
        surface.setDepthWrite(false)
        val quad = MeshResource.createPlane(.55f, .088f).also { mesh = it }
        val visual = Entity().also { plane = it }
        visual.components.set(TransformComponent().apply {
            // About 5° off-axis on the side away from the picture and its captions.
            setPosition(Vector3(0f, if (above) .105f else -.105f, -1.20f))
        })
        visual.components.set(ModelComponent(quad, surface))
        parent.addChild(visual)
        return parent
    }

    override fun close() {
        runCatching { plane?.destroy() }
        runCatching { frame?.destroy() }
        runCatching { material?.close() }
        runCatching { image?.close() }
        runCatching { mesh?.close() }
        plane = null
        frame = null
        material = null
        image = null
        mesh = null
    }
}

/** A downward press on a knurled dial. Draw once at texture resolution. */
internal fun drawRecenterHint(): Bitmap {
    val bitmap = createBitmap(800, 128)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.color = AppColors.background.toArgb()
    canvas.drawRoundRect(2f, 2f, 798f, 126f, 62f, 62f, paint)
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 2f
    paint.color = AppColors.border.toArgb()
    canvas.drawRoundRect(2f, 2f, 798f, 126f, 62f, 62f, paint)
    paint.strokeWidth = 4.5f
    paint.strokeCap = Paint.Cap.ROUND
    paint.strokeJoin = Paint.Join.ROUND
    paint.color = AppColors.brandBlue.toArgb()
    canvas.drawPath(Path().apply {
        moveTo(84f, 25f)
        lineTo(84f, 51f)
        moveTo(72f, 40f)
        lineTo(84f, 52f)
        lineTo(96f, 40f)
        moveTo(54f, 72f)
        lineTo(54f, 89f)
        cubicTo(54f, 103f, 114f, 103f, 114f, 89f)
        lineTo(114f, 72f)
    }, paint)
    canvas.drawOval(54f, 62f, 114f, 82f, paint)
    for (x in 64..104 step 10) canvas.drawLine(x.toFloat(), 85f, x.toFloat(), 91f, paint)
    paint.style = Paint.Style.FILL
    paint.color = AppColors.textPrimary.toArgb()
    paint.textSize = 49f
    val text = "长按头显旋钮，调整观影视角"
    canvas.drawText(text, 448f - paint.measureText(text) / 2, 64f - (paint.ascent() + paint.descent()) / 2, paint)
    return bitmap
}
