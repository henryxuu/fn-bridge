package com.yingqiao.bridge.ui

import android.content.Intent
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yingqiao.bridge.data.repository.AuthRepositoryImpl
import com.yingqiao.bridge.data.repository.MediaRepository
import com.yingqiao.bridge.domain.model.AccountConfig
import com.yingqiao.bridge.domain.model.Stereo3DLevel
import com.yingqiao.bridge.domain.model.SuperResolutionMode
import com.yingqiao.bridge.platform.AppGraph
import com.yingqiao.bridge.ui.player.PlayerController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** Data work runs in the caller's lifecycle. The window owns navigation and Activity effects. */
internal class AppViewModel(
    private val auth: AuthRepositoryImpl,
    private val media: MediaRepository,
    val player: PlayerController,
) : ViewModel() {
    val account = auth.account
    val playback = player.state.map { state ->
        AppUiState(
            hasPlan = state.plan != null,
            shouldUseStage = state.shouldUseStage,
            phase = state.phase,
        )
    }.distinctUntilChanged()

    suspend fun restoreAccount(reconnect: Boolean = false): Boolean {
        val local = withContext(Dispatchers.IO) {
            val manual = !reconnect && AppGraph.configStore.offlineMode
            val fallback = if (manual || !AppGraph.canConnect()) {
                auth.currentAccount() != null || auth.restoreLocal()
            } else {
                AppGraph.http.localOnly(false)
                try {
                    auth.restore() != null && auth.unreachable
                } catch (cancel: kotlinx.coroutines.CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    auth.currentAccount() != null || auth.restoreLocal()
                }
            }
            if (!fallback) AppGraph.configStore.offlineMode = false
            if (fallback) auth.routes.clear()
            // Keep transfers and the bounded validation request usable after a temporary outage.
            // Only a deliberate offline switch blocks all HTTP and cancels existing calls.
            AppGraph.http.localOnly(fallback && AppGraph.configStore.offlineMode)
            AppGraph.offline.value = fallback
            // A sleeping headset may never start lifecycle-aware UI collection after an update.
            if (!fallback && auth.currentAccount() != null && AppGraph.canConnect()) {
                com.yingqiao.bridge.data.download.OfflineMedia.recover()
            }
            fallback
        }
        Log.i("FntvDebug", "account restored: ${auth.currentAccount() != null}")
        return local
    }

    suspend fun restoreWhenReachable(): Boolean {
        val ok = try {
            withContext(Dispatchers.IO) { auth.verifyForReturn() }
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            throw cancel
        } catch (_: Exception) { false }
        if (!ok || AppGraph.configStore.offlineMode || !AppGraph.canConnect()) return false
        AppGraph.offline.value = false
        return true
    }

    suspend fun handleDebugPlayback(
        debugIntent: Intent?,
        account: AccountConfig?,
        onOpen: (String, Int, String?) -> Unit,
    ) {
        if (!AppGraph.debugBuild) return
        var guid = debugIntent?.getStringExtra("debug_play_guid").orEmpty()
        val activeAccount = account ?: auth.currentAccount()
        // Debug-only: "continue:N" plays the N-th continue-watching item (headset automation).
        if (activeAccount != null && guid.startsWith("continue:")) {
            val index = guid.removePrefix("continue:").toIntOrNull() ?: 0
            val items = runCatching {
                withContext(Dispatchers.IO) { media.continueWatching() }
            }.getOrDefault(emptyList())
            guid = items.getOrNull(index)?.guid.orEmpty()
        }
        if (activeAccount != null && guid.isNotBlank()) {
            val debug3dLevel = debugIntent?.getStringExtra("debug_3d_level").orEmpty()
            val enableAi2d3d = debugIntent?.getBooleanExtra("debug_ai_2d3d", false) == true
            if (debug3dLevel.isNotBlank()) {
                player.setStereo3DLevel(Stereo3DLevel.fromStored(debug3dLevel))
            } else if (enableAi2d3d) {
                player.setStereo3DLevel(Stereo3DLevel.STANDARD)
            }
            val debugSr = debugIntent?.getStringExtra("debug_sr").orEmpty()
            if (debugSr.isNotBlank()) {
                player.setSuperResolutionMode(SuperResolutionMode.fromStored(debugSr))
            }
            val debugStartSec = debugIntent?.getIntExtra("debug_start_sec", 0)?.coerceAtLeast(0) ?: 0
            debugIntent?.getFloatExtra("debug_hdr_brightness", -1f)
                ?.takeIf { it >= 0f }
                ?.let { player.setHdrBrightness(it) }
            debugIntent?.getFloatExtra("debug_saturation", -1f)
                ?.takeIf { it >= 0f }
                ?.let { player.setVideoSaturation(it) }
            debugIntent?.getFloatExtra("debug_contrast", -1f)
                ?.takeIf { it >= 0f }
                ?.let { player.setVideoContrast(it) }
            debugIntent?.getIntExtra("debug_high_nits_clip", -1)
                ?.takeIf { it >= 0 }
                ?.let { player.setHighNitsClip(it) }
            player.debugFrameCapturePath =
                debugIntent?.getStringExtra("debug_frame_path")
            onOpen(guid, debugStartSec, debugIntent?.getStringExtra("debug_subtitle"))
        }
    }

    companion object {
        val Factory = viewModelFactory {
            initializer { AppViewModel(AppGraph.authRepository, AppGraph.mediaRepository, AppGraph.playerController) }
        }
    }
}
