package com.yingqiao.bridge.ui.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yingqiao.bridge.platform.AppGraph

/** The Stage owns its lifecycle callbacks. Playback itself belongs to both hosts. */
internal class PlayerStageViewModel(val controller: PlayerController) : ViewModel() {
    val state = controller.state

    fun onEvent(event: PlayerStageEvent) {
        when (event) {
            PlayerStageEvent.Attached -> controller.attachStage()
            PlayerStageEvent.Detached -> controller.onStageDisposed()
            PlayerStageEvent.Paused -> if (controller.hasStageSurface() && controller.state.value.shouldUseStage) controller.onBackground()
            PlayerStageEvent.Close -> controller.stop()
        }
    }

    companion object {
        val Factory = viewModelFactory {
            initializer { PlayerStageViewModel(AppGraph.playerController) }
        }
    }
}
