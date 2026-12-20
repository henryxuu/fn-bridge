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

    fun remember(
        key: ProgressKey, position: Int, duration: Int, completed: Boolean, previousPosition: Int = 0,
    ) = synchronized(book) {
        val old = book.get(key)
        val seconds = if (completed) 0 else position.coerceAtLeast(0)
        if (old?.local == seconds && old.completed == completed) return@synchronized
        // A legacy download can have a non-zero position without a journal or a known NAS baseline.
        if (seconds == 0 && !completed && old == null && previousPosition <= 0) return@synchronized
        val mark = Bookmark(key, seconds, duration.takeIf { it > 0 } ?: old?.duration ?: 0,
            old?.base, pending = true, completed = completed, awaitingReadback = old?.awaitingReadback,
            writeUncertain = old?.writeUncertain == true, needsChoice = old?.needsChoice == true)
        book.save(mark)
        saveLocal(key, seconds)
    }

    private fun accept(original: Bookmark, seconds: Int, duration: Int, sent: Boolean) = synchronized(book) {
        val latest = book.get(original.key)
        if (latest != null && latest != original) {
            if (sent) book.save(latest.copy(base = seconds, pending = latest.local != seconds,
                awaitingReadback = null, writeUncertain = false))
            return@synchronized
        }
        if (!cacheExists(original.key)) {
            if (latest != null) {
                book.save(latest.copy(pending = false, awaitingReadback = null, writeUncertain = false,
                    needsChoice = false))
                book.removeIfSynced(original.key)
            }
            return@synchronized
        }
        val mark = original.copy(seconds = seconds, base = seconds, pending = false,
            completed = false, duration = duration.takeIf { it > 0 } ?: original.duration,
            awaitingReadback = null, writeUncertain = false, needsChoice = false)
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
                val attempted = mark.awaitingReadback
                if (attempted != null) synchronized(book) {
                    if (book.get(key) != mark) return@withLock local()
                    // Only a matching, acknowledged write can rebase a subsequent seek. If the
                    // response was lost, the same timestamp could also be another viewer's edit.
                    val confirmed = !mark.writeUncertain && remote.seconds == attempted
                    val disputedSeek = !confirmed && mark.local != attempted &&
                        remote.seconds != mark.base && remote.seconds != mark.local
                    mark = mark.copy(base = if (confirmed) remote.seconds else mark.base,
                        awaitingReadback = null, writeUncertain = false, needsChoice = mark.needsChoice || disputedSeek)
                    book.save(mark)
                }
                val chosen = choice != null && choice.mark == mark && choice.remote == remote.seconds
                if (chosen) {
                    if (!useLocal) {
                        accept(mark, remote.seconds, remote.duration, false)
                        return@withLock ResumeResult(remote.seconds, verified = true)
                    }
                    // This specific server value was explicitly superseded. On failure it is
                    // still safe to retry against that value, but never against a later edit.
                    synchronized(book) {
                        if (book.get(key) != mark) return@withLock local()
                        mark = mark.copy(base = remote.seconds, needsChoice = false)
                        book.save(mark)
                    }
                }
                val stale = choice != null && !chosen && mark.pending && mark.local != remote.seconds
                when (val merge = if (stale) Merge.ASK else mark.decide(remote.seconds)) {
                    Merge.AGREE, Merge.PULL -> {
                        // A local start can beat a slow background history request.
                        if (merge == Merge.PULL && !canPull()) return@withLock local()
                        accept(mark, remote.seconds, remote.duration, false)
                        ResumeResult(book.get(key)?.local ?: remote.seconds, verified = true)
                    }
                    Merge.KEEP -> local()
                    Merge.ASK -> synchronized(book) {
                        if (book.get(key) != mark) return@withLock local()
                        // A background refresh must not resolve an open or cancelled prompt.
                        mark = mark.copy(needsChoice = true)
                        book.save(mark)
                        ResumeResult(mark.local, ResumeConflict(mark, remote.seconds))
                    }
                    Merge.PUSH -> {
                        currentCoroutineContext().ensureActive()
                        if (!service.active(key)) return@withLock local()
                        synchronized(book) {
                            if (book.get(key) != mark) return@withLock local()
                            mark = mark.copy(awaitingReadback = mark.local, writeUncertain = true)
                            book.save(mark)
                        }
                        if (service.write(mark, remote)) {
                            synchronized(book) {
                                val latest = book.get(key) ?: return@withLock local()
                                book.save(latest.copy(writeUncertain = false))
                                mark = mark.copy(writeUncertain = false)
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
