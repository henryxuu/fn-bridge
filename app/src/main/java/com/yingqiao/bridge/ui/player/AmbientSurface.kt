package com.yingqiao.bridge.ui.player

import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.LifecycleStartEffect
import com.yingqiao.bridge.ui.player.stereo2d3d.Stereo2D3DPlaybackEngine

/** Only the visible, enabled destination may request GPU readback. */
@Composable
internal fun AmbientSurface(engine: Stereo2D3DPlaybackEngine?, enabled: Boolean) {
    if (!enabled || engine == null || engine.directSurfaceMode || engine.vrFastPathMode) return
    LifecycleStartEffect(engine) {
        val owner = Any()
        engine.showLight(owner)
        onStopOrDispose { engine.hideLight(owner) }
    }
}
