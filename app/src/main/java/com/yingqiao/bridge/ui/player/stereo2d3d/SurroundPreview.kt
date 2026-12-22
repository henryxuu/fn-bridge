package com.yingqiao.bridge.ui.player.stereo2d3d

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioTrack
import java.lang.ref.WeakReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Only the current decoder may publish results. A route is the actual playing
 * AudioTrack's output, not the list of devices available to the system. */
internal object SurroundPreview {
    enum class Route { UNKNOWN, SPEAKER, HEADPHONES }

    data class Presentation(val cinema: Boolean, val enabled: Boolean, val layout: String?) {
        fun accepts(map: Int) = cinema && enabled && when (map) {
            1 -> layout == "7.1"
            2 -> layout == "5.1(side)"
            else -> false
        }
    }

    private const val IDLE = "未启用 · 等待核实解码布局"
    private const val WAIT_OUTPUT = "待确认 · 等待实际输出"
    private val display = MutableStateFlow(IDLE)
    val status: StateFlow<String> get() = display
    @Volatile var presentation = Presentation(false, true, null)
        private set
    @Volatile private var active: Session? = null

    private fun pending(reason: String = IDLE) = if (presentation.enabled) reason else "已关闭"

    @Synchronized
    fun setPresentation(cinema: Boolean, enabled: Boolean, sourceLayout: String?) {
        val next = Presentation(cinema, enabled, sourceLayout)
        if (next == presentation) return
        presentation = next
        display.value = pending()
    }

    @Synchronized
    fun begin(output: Output): Session = Session(output).also {
        active = it
        display.value = pending()
    }

    @Synchronized
    fun end(session: Session) {
        if (active !== session) return
        active = null
        display.value = pending()
    }

    @Synchronized
    fun publish(session: Session, mode: Presentation, message: String) {
        if (active === session && presentation === mode && session.output.playing) {
            display.value = pending(message)
        }
    }

    // Presentation identity also fences in-flight PCM. Refreshing it makes the next
    // render recheck the actual device even when layout and preferences are unchanged.
    @Synchronized
    private fun invalidate(output: Output, reason: String) {
        if (active?.output !== output) return
        presentation = presentation.copy()
        display.value = pending(reason)
    }

    @Synchronized
    fun awaitingPcm(session: Session) {
        if (active !== session || session.map == 0) return
        session.map = 0
        session.route = Route.UNKNOWN
        invalidate(session.output, IDLE)
    }

    fun isDecoding() = active != null
    fun diagnostics() = active?.summary() ?: "idle"

    class Output {
        @Volatile private var track = WeakReference<AudioTrack>(null)
        var playing = false
            private set

        fun playback(started: Boolean) {
            synchronized(SurroundPreview) {
                if (playing == started) return
                playing = started
                if (active?.output !== this) return
                // On pause only withdraw the label. Leave queued audio untouched.
                // Resume must force a fresh probe before accepting a result.
                if (started) invalidate(this, WAIT_OUTPUT)
                else display.value = pending(WAIT_OUTPUT)
            }
        }

        fun flushed() {
            // DefaultAudioSink releases this track asynchronously on a seek.
            track.clear()
            invalidate(this, IDLE)
        }

        fun bind(value: AudioTrack) {
            // A shared sink can retain an ordinary stereo AudioTrack across a
            // codec switch. Never layer our directional mix over system spatialization.
            val safe = runCatching {
                value.audioAttributes.spatializationBehavior == AudioAttributes.SPATIALIZATION_BEHAVIOR_NEVER
            }.getOrDefault(false)
            track = WeakReference(if (safe) value else null)
            invalidate(this, WAIT_OUTPUT)
        }
        fun route(): Route {
            val device = runCatching { track.get()?.routedDevice?.type }.getOrNull()
            return when (device) {
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> Route.SPEAKER
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET -> Route.HEADPHONES
                else -> Route.UNKNOWN
            }
        }
    }

    class Session(val output: Output) {
        @Volatile var map = 0
        @Volatile var route = Route.UNKNOWN
        @Volatile var full = 0L
        @Volatile var core = 0L
        @Volatile var virtual = 0L
        @Volatile var frames = 0L
        @Volatile var fallback = 0
        @Volatile var lastCode = 0
        fun summary() = "layout=$map full=$full core=$core virtual=$virtual route=${route.name.lowercase()} " +
            "frames=$frames fallback=$fallback code=$lastCode"
    }
}
