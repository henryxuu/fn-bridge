package com.yingqiao.bridge.ui.player

/** One identity per composition, even if PICO reuses the Stage's ViewModelStore. */
internal class StageMount

internal enum class StageRemoval { IGNORE, RETURN_TO_WINDOW, STOP }

/** Accessed under the controller's surface lock. Old disposals cannot remove a newer host. */
internal class PlayerSurfaces {
    private val owners = mutableMapOf<String, Any>()
    var stageLost = false
        private set

    fun attach(id: String, owner: Any = Any()) {
        if (id == "stage") stageLost = false
        owners[id] = owner
    }

    fun remove(id: String) { owners.remove(id) }
    fun isNotEmpty() = owners.isNotEmpty()
    // A lost VR Stage stops playback before the root window can observe the loss.
    // Keep that reason until the next Stage attaches.
    fun clear() = owners.clear()

    fun hasStage(mount: StageMount? = null): Boolean {
        val active = owners["stage"] ?: return false
        return mount == null || active === mount
    }

    fun disposeStage(mount: StageMount?, state: PlayerUiState): StageRemoval {
        if (!hasStage(mount)) return StageRemoval.IGNORE
        remove("stage")
        if (state.phase == PlayerPhase.IDLE || (state.plan != null && !state.shouldUseStage)) {
            return StageRemoval.IGNORE
        }
        stageLost = true
        return if (state.plan != null && state.cinemaMode && !state.effectiveFormat().isImmersive) {
            StageRemoval.RETURN_TO_WINDOW
        } else {
            // A dome needs a Stage. Also cancel pending opens with no usable plan.
            StageRemoval.STOP
        }
    }
}
