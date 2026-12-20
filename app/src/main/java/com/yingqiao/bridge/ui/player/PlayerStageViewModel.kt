package com.yingqiao.bridge.ui.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yingqiao.bridge.platform.AppGraph

/** The Stage owns its lifecycle callbacks. Playback itself belongs to both hosts. */
internal class PlayerStageViewModel(val controller: PlayerController) : ViewModel() {
    val state = controller.state
    private val defaultMount = StageMount()

    fun onEvent(event: PlayerStageEvent, mount: StageMount = defaultMount) {
        val current = state.value
        val needsStage = current.phase != PlayerPhase.IDLE && (current.plan == null || current.shouldUseStage)
        when (event) {
            PlayerStageEvent.Attached -> if (needsStage) controller.attachStage(mount)
            PlayerStageEvent.Detached -> controller.onStageDisposed(mount)
            PlayerStageEvent.Paused -> if (needsStage && controller.hasStageSurface(mount)) controller.onBackground()
            PlayerStageEvent.Resumed -> if (needsStage && controller.hasStageSurface(mount)) controller.onForeground()
            PlayerStageEvent.Close -> if (needsStage && controller.hasStageSurface(mount)) controller.stop()
        }
    }

    companion object {
        val Factory = viewModelFactory {
            initializer { PlayerStageViewModel(AppGraph.playerController) }
        }
    }
}
