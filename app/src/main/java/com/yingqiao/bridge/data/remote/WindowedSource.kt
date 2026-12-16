package com.yingqiao.bridge.data.remote

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException

/** One factory belongs to one movie, not to a window/stage composition or a seek. */
@OptIn(UnstableApi::class)
internal class WindowedSource(
    private val url: String,
    private val fallback: DataSource.Factory,
    private val makeWindow: () -> PlaybackWindow,
) : DataSource.Factory, Closeable {
    @Volatile private var cache: PlaybackWindow? = null
    private var bypass = false
    private var released = false

    fun info() = cache?.info()

    @Synchronized private fun acquire(): PlaybackWindow? {
        if (released) throw InterruptedIOException()
        if (bypass) return null
        return try { cache ?: makeWindow().also { cache = it } }
        catch (_: IOException) { bypass = true; null }
    }

    @Synchronized private fun disable() {
        bypass = true
        cache?.close()
        cache = null
    }

    @Synchronized override fun close() {
        released = true
        disable()
    }

    override fun createDataSource(): DataSource = Reader()

    private inner class Reader : BaseDataSource(true) {
        private var direct: DataSource? = null
        private var window: PlaybackWindow? = null
        private var spec: DataSpec? = null
        private var consumed = 0L
        private var count = 0L

        private fun useDirect(request: DataSpec): Long {
            window = null
            val original = fallback.createDataSource().also { direct = it }
            return original.open(request)
        }

        override fun open(dataSpec: DataSpec): Long {
            transferInitializing(dataSpec)
            consumed = 0
            val local = if (dataSpec.httpMethod == DataSpec.HTTP_METHOD_GET &&
                dataSpec.uri.toString() == url) acquire() else null
            count = if (local == null || dataSpec.position > local.total) {
                useDirect(dataSpec)
            } else {
                window = local
                val rest = local.total - dataSpec.position
                if (dataSpec.length == C.LENGTH_UNSET.toLong()) rest else minOf(rest, dataSpec.length)
            }
            spec = dataSpec
            transferStarted(dataSpec)
            return count
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            val request = checkNotNull(spec)
            if (count >= 0 && consumed >= count) return C.RESULT_END_OF_INPUT
            val n = if (count >= 0) minOf(length.toLong(), count - consumed).toInt() else length
            val received = try {
                window?.readAt(request.position + consumed, buffer, offset, n) ?: checkNotNull(direct).read(buffer, offset, n)
            } catch (_: BypassWindow) {
                // Storage pressure or lack of Range support must not stop ordinary playback.
                disable()
                useDirect(request.subrange(consumed))
                checkNotNull(direct).read(buffer, offset, n)
            }
            if (received > 0) {
                consumed += received
                bytesTransferred(received)
            }
            return received
        }

        override fun getUri(): Uri? = direct?.uri ?: spec?.uri
        override fun getResponseHeaders(): Map<String, List<String>> = direct?.responseHeaders ?: emptyMap()

        override fun close() {
            try { direct?.close() } finally {
                direct = null
                window = null
                if (spec != null) {
                    spec = null
                    transferEnded()
                }
            }
        }
    }
}
