package com.yingqiao.bridge.data.progress

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class ResumeConflict(val mark: Bookmark, val remote: Int)
internal data class ResumeResult(val seconds: Int, val conflict: ResumeConflict? = null, val verified: Boolean = false)

/**
 * Network operations for one item are ordered. Local playback never waits for a network lock
 * when saving. A choice is accepted only for the exact pair the viewer saw.
 */
internal class ProgressSync(
    val book: ProgressBook,
    private val cacheExists: (ProgressKey) -> Boolean,
    private val saveLocal: (ProgressKey, Int) -> Unit,
) {
    private val locks = Array(32) { Mutex() }

    fun remember(key: ProgressKey, position: Int, duration: Int, completed: Boolean) = synchronized(book) {
        val old = book.get(key)
        val seconds = if (completed) 0 else position.coerceAtLeast(0)
        if (old?.local == seconds && old.completed == completed) return@synchronized
        if (seconds == 0 && !completed && old == null) return@synchronized
        val mark = Bookmark(key, seconds, duration.takeIf { it > 0 } ?: old?.duration ?: 0,
            old?.base, pending = true, completed = completed, awaitingReadback = old?.awaitingReadback)
        book.save(mark)
        saveLocal(key, seconds)
    }

    private fun accept(original: Bookmark, seconds: Int, duration: Int, sent: Boolean) = synchronized(book) {
        val latest = book.get(original.key)
        if (latest != null && latest != original) {
            if (sent) book.save(latest.copy(base = seconds, pending = latest.local != seconds, awaitingReadback = null))
            return@synchronized
        }
        if (!cacheExists(original.key)) {
            if (latest != null) {
                book.save(latest.copy(pending = false, awaitingReadback = null))
                book.removeIfSynced(original.key)
            }
            return@synchronized
        }
        val mark = original.copy(seconds = seconds, base = seconds, pending = false,
            completed = false, duration = duration.takeIf { it > 0 } ?: original.duration, awaitingReadback = null)
        book.save(mark)
        saveLocal(mark.key, seconds)
    }

    suspend fun reconcile(
        initial: Bookmark,
        service: ProgressRemote?,
        choice: ResumeConflict? = null,
        useLocal: Boolean = false,
        canPull: () -> Boolean = { true },
    ): ResumeResult {
        val key = initial.key
        fun local() = ResumeResult((book.get(key) ?: initial).local)
        // Re-check before a chosen local write. If the connection disappeared,
        // preserve both records and the viewer's explicit starting point.
        fun unavailable() = if (choice == null || useLocal) local() else ResumeResult(choice.remote)
        if (service == null || !service.active(key)) return unavailable()
        return locks[key.item.hashCode().mod(locks.size)].withLock {
            try {
                var mark = book.get(key) ?: initial
                val remote = service.read(key) ?: return@withLock unavailable()
                if (!service.active(key) || (book.get(key) ?: initial) != mark) return@withLock unavailable()
                if (remote.duration <= 0 && mark.duration > 0 && remote.seconds > mark.duration) {
                    return@withLock unavailable()
                }
                // A reconnect may have finished and removed a deleted copy's journal while
                // its online playback was waiting for this lock. Never replay the stale mark.
                if (book.get(key) == null && !cacheExists(key)) {
                    return@withLock ResumeResult(remote.seconds, verified = true)
                }
                // A connection can drop between /record and its read-back. If the viewer has
                // already sought again, the server echo only confirms the previous baseline.
                if (mark.awaitingReadback != null) synchronized(book) {
                    if (book.get(key) != mark) return@withLock local()
                    val confirmed = remote.seconds == mark.awaitingReadback
                    mark = mark.copy(base = if (confirmed) remote.seconds else mark.base, awaitingReadback = null)
                    book.save(mark)
                }
                if (choice != null && choice.mark == mark && choice.remote == remote.seconds) {
                    if (!useLocal) {
                        accept(mark, remote.seconds, remote.duration, false)
                        return@withLock ResumeResult(remote.seconds, verified = true)
                    }
                    // This specific server value was explicitly superseded. On failure it is
                    // still safe to retry against that value, but never against a later edit.
                    synchronized(book) {
                        if (book.get(key) != mark) return@withLock local()
                        mark = mark.copy(base = remote.seconds)
                        book.save(mark)
                    }
                }
                when (val merge = mark.decide(remote.seconds)) {
                    Merge.AGREE, Merge.PULL -> {
                        // A local start can beat a slow background history request.
                        if (merge == Merge.PULL && !canPull()) return@withLock local()
                        accept(mark, remote.seconds, remote.duration, false)
                        ResumeResult(book.get(key)?.local ?: remote.seconds, verified = true)
                    }
                    Merge.KEEP -> local()
                    Merge.ASK -> ResumeResult(mark.local, ResumeConflict(mark, remote.seconds))
                    Merge.PUSH -> {
                        currentCoroutineContext().ensureActive()
                        if (!service.active(key) || book.get(key) != mark) return@withLock local()
                        if (service.write(mark, remote)) {
                            synchronized(book) {
                                val latest = book.get(key) ?: return@withLock local()
                                book.save(latest.copy(awaitingReadback = mark.local))
                                mark = mark.copy(awaitingReadback = mark.local)
                            }
                            if (!service.active(key)) return@withLock local()
                            val check = service.read(key)
                            if (check?.seconds == mark.local && service.active(key)) {
                                accept(mark, mark.local, check.duration, true)
                                return@withLock ResumeResult(book.get(key)?.local ?: mark.local, verified = true)
                            }
                        }
                        local()
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // A failed read, write or read-back must never turn a full download into an error.
                unavailable()
            }
        }
    }
}
