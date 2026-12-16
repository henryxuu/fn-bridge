package com.yingqiao.bridge.data.download

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Call

/** A change of default network matters even if there was no intervening offline event. */
internal class TransferGate {
    data class State(val epoch: Long = 0, val online: Boolean = true, val yieldDownload: Boolean = false) {
        val allowed get() = online && !yieldDownload
        val message get() = when {
            !online -> "等待网络恢复，联网后自动续传"
            yieldDownload -> "播放优先，缓冲充足后自动续传"
            else -> ""
        }
    }
    private val current = MutableStateFlow(State())
    val state = current.asStateFlow()
    private val calls = mutableMapOf<Call, Boolean>()

    @Synchronized fun networkChanged(online: Boolean) {
        current.value = current.value.copy(epoch = current.value.epoch + 1, online = online)
        calls.keys.toList().forEach { it.cancel() }
    }

    @Synchronized fun prioritizePlayback(needed: Boolean) {
        if (current.value.yieldDownload == needed) return
        current.value = current.value.copy(yieldDownload = needed)
        if (needed) calls.filterValues { !it }.keys.forEach { it.cancel() }
    }

    // Register atomically with respect to invalidation, including a switch during route selection.
    @Synchronized fun begin(call: Call, epoch: Long, playback: Boolean): Boolean {
        val s = current.value
        if (epoch != s.epoch || !s.online || !playback && s.yieldDownload) return false
        calls[call] = playback
        return true
    }
    @Synchronized fun keepUntilNetworkChange(call: Call) { if (call in calls) calls[call] = true }
    @Synchronized fun end(call: Call) { calls.remove(call) }
}
