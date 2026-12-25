package com.yingqiao.bridge.ui.player.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pico.spatial.core.ecs.AccessibilityComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.content.panelSize
import com.pico.spatial.ui.foundation.content.setAccessibilityActions
import com.yingqiao.bridge.domain.model.VrHudPosition
import com.yingqiao.bridge.ui.player.CinemaPose

@Composable
internal fun StageLoading(
    error: String?,
    onClose: () -> Unit,
    onRetryAudio: (() -> Unit)? = null,
    onRetryOnline: (() -> Unit)? = null,
    cinemaEye: CinemaPose? = null,
) {
    if (!showPreparation(error)) return
    val entity = remember { Entity() }
    val size = panelSize(640.dp, 300.dp)
    val loadingStatus = error ?: "正在准备"
    // Keep the retry and exit buttons reachable after a system recenter during a slow load.
    fun place() {
        val eye = cinemaEye ?: CinemaPose(0f, VrHudPosition.EYE_HEIGHT, 0f, 0f)
        val q = eye.orientation()
        entity.components[TransformComponent::class.java]?.apply {
            setPosition(Vector3(eye.x, eye.y, eye.z))
            setQuaternion(Quat(q[0], q[1], q[2], q[3]))
        }
    }
    DisposableEffect(Unit) {
        onDispose { entity.destroy() }
    }
    SpatialView(
        attachments = {
            AttachmentPanel(id = "stage-loading", size = size) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    PreparationContent(error, onClose, onRetryAudio, onRetryOnline)
                }
            }
        },
        initial = { content, attachments ->
            val loadingPanel = attachments.entity("stage-loading")
            if (loadingPanel != null) {
                loadingPanel.components[TransformComponent::class.java]?.setPosition(Vector3(0f, 0f, -1.2f))
                entity.components.set(TransformComponent())
                place()
                entity.addChild(loadingPanel)
                content.addEntity(entity)
                loadingPanel.components.set(
                    AccessibilityComponent(label = "空间影院加载状态", value = loadingStatus).apply {
                        isAccessibilityElement = true
                    },
                )
                // The return button remains a native Compose control.
                content.setAccessibilityActions(loadingPanel, "player.stage.loading") {}
            }
        },
        update = { _, attachments ->
            place()
            val loadingPanel = attachments.entity("stage-loading")
            loadingPanel?.components?.get(AccessibilityComponent::class.java)?.let {
                if (it.value != loadingStatus) it.value = loadingStatus
            }
        },
    )
}
