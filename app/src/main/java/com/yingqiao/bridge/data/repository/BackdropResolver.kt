package com.yingqiao.bridge.data.repository

import com.yingqiao.bridge.domain.model.MediaItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/** Shared only by the current session. Prefetch and a newly visible card can ask at once. */
internal class BackdropResolver(private val lookup: suspend (MediaItem) -> String?) {
    private val slots = Semaphore(3)
    private val locks = Array(16) { Mutex() }
    private val paths = LinkedHashMap<String, String>()

    fun known(item: MediaItem): String? =
        item.stillPath.ifBlank { synchronized(paths) { paths[item.guid] } }

    suspend fun resolve(item: MediaItem): String {
        known(item)?.let { return it }
        return locks[Math.floorMod(item.guid.hashCode(), locks.size)].withLock {
            known(item)?.let { return@withLock it }
            val path = try {
                slots.withPermit { lookup(item) }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                null
            }
            // A temporary outage should not permanently replace the still with the poster.
            if (path.isNullOrBlank()) return@withLock item.poster
            synchronized(paths) {
                if (paths.size >= 64) paths.remove(paths.keys.first())
                paths[item.guid] = path
            }
            path
        }
    }
}
