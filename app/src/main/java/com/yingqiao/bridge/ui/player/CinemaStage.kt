package com.yingqiao.bridge.ui.player

import android.graphics.Bitmap
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.yingqiao.bridge.domain.model.CinemaRoom
import com.pico.spatial.core.ecs.BoundingBox
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MaterialCullingMode
import com.pico.spatial.core.ecs.resource.MeshIndexSizeType
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.MeshVertexAttribute
import com.pico.spatial.core.ecs.resource.MeshVertexAttributeType
import com.pico.spatial.core.ecs.resource.RawMesh
import com.pico.spatial.core.ecs.resource.RawMeshDescriptorBuilder
import com.pico.spatial.core.ecs.resource.RawMeshStreamAttribute
import com.pico.spatial.core.ecs.resource.RawMeshStreamLayout
import com.pico.spatial.core.ecs.resource.TextureResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Vector3
import com.yingqiao.bridge.domain.model.CinemaLayout
import com.yingqiao.bridge.domain.model.CinemaSettings
import com.yingqiao.bridge.ui.player.stereo2d3d.AmbientLightSample
import com.yingqiao.bridge.ui.player.stereo2d3d.ScreenLight
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun CinemaGeometry.upload(name: String): MeshResource {
    val extent = Vector3(
        vertices.maxOf { abs(it.x) } + .002f,
        vertices.maxOf { abs(it.y) } + .002f,
        vertices.maxOf { abs(it.z) } + .002f,
    )
    require(vertices.size < 65536)
    // Unlit materials multiply the texture by vertex tint. Always supply opaque white
    // instead of relying on a missing COLOR stream being white on every renderer.
    val stride = 36
    val builder = RawMeshDescriptorBuilder()
        .streamLayout(RawMeshStreamLayout(bufferSlot = 0, baseOffset = 0, stride = stride))
        .streamAttribute(RawMeshStreamAttribute(MeshVertexAttribute.POSITION, MeshVertexAttributeType.FLOAT3, false, 0, 0))
        .streamAttribute(RawMeshStreamAttribute(MeshVertexAttribute.NORMAL, MeshVertexAttributeType.FLOAT3, false, 12, 0))
        .streamAttribute(RawMeshStreamAttribute(MeshVertexAttribute.UV0, MeshVertexAttributeType.FLOAT2, false, 24, 0))
        .streamAttribute(RawMeshStreamAttribute(MeshVertexAttribute.COLOR, MeshVertexAttributeType.UBYTE4, true, 32, 0))
        .indexType(MeshIndexSizeType.UNSIGNED_SHORT)
        .vertexCount(vertices.size).indexCount(indices.size).isDynamic(false)
        .boundingBox(BoundingBox(center = Vector3.ZERO, halfExtent = extent))
        .addSubMesh(0, indices.size, 0, "main")
    val descriptor = try { builder.build() } finally { builder.close() }
    val raw = RawMesh.create(descriptor)
    raw.populateVertexBuffer(0) { buffer ->
        vertices.forEachIndexed { i, v ->
            val offset = i * stride
            buffer.putFloat(offset, v.x).putFloat(offset + 4, v.y).putFloat(offset + 8, v.z)
            buffer.putFloat(offset + 12, v.nx).putFloat(offset + 16, 0f).putFloat(offset + 20, v.nz)
            buffer.putFloat(offset + 24, v.u).putFloat(offset + 28, v.v)
            buffer.putInt(offset + 32, -1) // RGBA 255,255,255,255
        }
        true
    }
    raw.populateIndicesBuffer { buffer ->
        indices.forEach { buffer.putShort(it.toShort()) }
        true
    }
    return MeshResource.createWithRawMesh(raw, name)
}

/** One captured viewing pose. Native VR domes and the continuously tracked wake target stay outside. */
internal class CinemaStage(initialRoom: CinemaRoom, visit: CinemaVisit) {
    val rig = CinemaRig(visit)
    var requested by mutableStateOf(initialRoom.takeUnless { it == CinemaRoom.DARK })
        private set
    var displayed by mutableStateOf(CinemaRoom.DARK)
        private set
    var notice by mutableStateOf("")
    var mounted by mutableStateOf(false)

    fun select(room: CinemaRoom) {
        Log.i("FnCinema", "room requested=$room")
        requested = room.takeUnless { it == displayed }
        notice = ""
    }

    private val layers = mutableMapOf<CinemaPart, Entity>()
    private val materials = mutableMapOf<CinemaPart, UnlitMaterial>()
    private val textures = mutableMapOf<CinemaFinish, TextureResource>()
    private val meshes = mutableMapOf<CinemaPart, MeshResource>()
    private var active = true
    var lightAvailable by mutableStateOf(true)
        private set
    private var lightLayout: CinemaLayout? = null
    private var lastSample = AmbientLightSample()
    private var lastBrightness = 1f
    private var lastGain: Float? = null
    private var placedReduced: Boolean? = null
    private val shown = mutableMapOf<CinemaPart, ScreenLight>()
    private var reportedRoom: CinemaRoom? = null

    /** Prepare hidden layers first. A cancelled request must not partially switch rooms. */
    suspend fun place(layout: CinemaLayout, settings: CinemaSettings, withLight: Boolean): CinemaRoom {
        val room = settings.room
        // Room resources and light resources have separate failure domains. Finish
        // the former even if a particular additive material could not be allocated.
        try {
            for (part in CinemaPart.entries) {
                if (!part.visible(room, false)) continue
                val layer = layers[part] ?: buildLayer(part)
                if (!active) throw CancellationException("Stage closed")
                layer.position(layout.placement(part))
            }
            layers.forEach { (part, entity) ->
                if (!part.lightLayer) entity.enabled = part.visible(room, false)
            }
            displayed = room
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (e: Exception) {
            layers.values.forEach { runCatching { it.enabled = false } }
            displayed = CinemaRoom.DARK
            notice = if (room == CinemaRoom.PRIVATE) "影厅加载失败，已返回暗场。点私人影厅重试" else "映光暂不可用"
            Log.w("FnCinema", "room failed=$room actual=$displayed", e)
        }
        hideLight()
        if (reportedRoom != displayed || !withLight) reportedRoom = null
        if (withLight) {
            try {
                for (part in CinemaPart.entries) {
                    if (part.lightLayer && part.visible(displayed, true) && part !in layers) buildLayer(part)
                }
                if (!active) throw CancellationException("Stage closed")
                lightLayout = layout
                lightAvailable = true
                // A paused movie may have delivered its only sample before upload completed.
                light(lastSample, lastGain ?: settings.light.gain, lastBrightness)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                failLight(e)
            }
        } else {
            lastSample = AmbientLightSample()
            lastGain = null
        }
        requested = null
        Log.i("FnCinema", "room applied=$displayed seat=${settings.seat} light=${withLight && lightAvailable}")
        return displayed
    }

    private fun Entity.position(pos: CinemaPlacement) {
        val transform = checkNotNull(components[TransformComponent::class.java])
        transform.setPosition(Vector3(pos.x, pos.y, pos.z))
        transform.setScaleVector(Vector3(pos.width, pos.height, pos.depth))
    }

    private suspend fun buildLayer(part: CinemaPart): Entity {
        val finish = part.finish()
        if (textures[finish] == null) {
            val pixels = withContext(Dispatchers.Default) { finish.pixels() }
            if (!active) throw CancellationException("Stage closed")
            val bitmap = Bitmap.createBitmap(pixels, finish.width, finish.height, Bitmap.Config.ARGB_8888)
            textures[finish] = TextureResource.create(bitmap)
        }
        val material = materials.getOrPut(part) {
            UnlitMaterial.create(if (part.lightLayer) BlendingMode.ADD else BlendingMode.OPAQUE)
        }
        material.setCullingMode(MaterialCullingMode.NONE)
        // These are authored SDR maps, independent of tone mapping on the video.
        material.setApplyToneMapping(false)
        material.setBaseColorTexture(textures.getValue(finish))
        material.setBaseColor(if (part.lightLayer) Color4(0f, 0f, 0f, 1f) else Color4(1f, 1f, 1f, 1f))
        if (part.lightLayer) {
            material.setOpacity(1f)
            material.setDepthTest(true)
            material.setDepthWrite(false)
        }
        val mesh = meshes.getOrPut(part) { part.mesh().upload("FnCinema_" + part.name) }
        val entity = Entity()
        try {
            entity.enabled = false
            entity.components.set(TransformComponent())
            entity.components.set(ModelComponent(mesh, material))
            rig.eye.addChild(entity)
            layers[part] = entity
        } catch (e: Exception) {
            runCatching { entity.destroy() }
            throw e
        }
        return entity
    }

    fun light(sample: AmbientLightSample, gain: Float, brightness: Float) {
        if (!active) return
        lastSample = sample
        lastBrightness = brightness
        lastGain = gain
        val layout = lightLayout ?: return
        try {
            for (part in CinemaPart.entries) {
                if (!part.lightLayer || !part.visible(displayed, true)) continue
                val layer = layers.getValue(part)
                if (placedReduced != sample.reduced) {
                    layer.position(layout.placement(part, displayed, sample.reduced))
                }
                val rgb = part.reflectedLight(sample, displayed, gain, brightness)
                val old = shown[part]
                if (rgb.peak < .0001f) {
                    if (old != null) {
                        layer.enabled = false
                        // Forget the submitted colour too. Identical light after a
                        // black frame still needs to turn the entity back on.
                        shown.remove(part)
                    }
                    continue
                }
                if (old != null && abs(rgb.r - old.r) < .0001f && abs(rgb.g - old.g) < .0001f &&
                    abs(rgb.b - old.b) < .0001f) continue
                materials.getValue(part).setBaseColor(Color4(rgb.r, rgb.g, rgb.b, 1f))
                if (old == null) layer.enabled = true
                shown[part] = rgb
            }
            placedReduced = sample.reduced
            if (shown.isNotEmpty() && reportedRoom != displayed) {
                reportedRoom = displayed
                Log.i("FnCinema", "light submitted room=$displayed gain=$gain reduced=${sample.reduced} layers=${shown.keys}")
            }
        } catch (e: Exception) {
            failLight(e)
        }
    }

    private fun hideLight() {
        lightLayout = null
        placedReduced = null
        shown.clear()
        for ((part, layer) in layers) {
            if (part.lightLayer) runCatching { layer.enabled = false }
        }
    }

    private fun failLight(cause: Exception) {
        hideLight()
        lightAvailable = false
        lastSample = AmbientLightSample()
        lastGain = null
        reportedRoom = null
        for (part in CinemaPart.entries) {
            if (!part.lightLayer) continue
            runCatching { layers.remove(part)?.destroy() }
            runCatching { materials.remove(part)?.close() }
        }
        runCatching { textures.remove(CinemaFinish.FALLOFF)?.close() }
        notice = "映光暂不可用"
        Log.w("FnCinema", "Light disabled for $displayed", cause)
    }

    fun dispose() {
        active = false
        layers.values.forEach { runCatching { it.destroy() } }
        runCatching { rig.dispose() }
        meshes.values.forEach { runCatching { it.close() } }
        materials.values.forEach { runCatching { it.close() } }
        textures.values.forEach { runCatching { it.close() } }
    }
}
