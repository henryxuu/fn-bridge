package com.yingqiao.bridge.domain.usecase

import com.yingqiao.bridge.domain.model.MediaItem
import com.yingqiao.bridge.domain.model.MediaLibrary
import com.yingqiao.bridge.domain.model.MediaType
import com.yingqiao.bridge.domain.model.PlayListItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

internal const val HOME_ADDITIONS = 16

/** fnOS sorts by create_time even on versions that omit it from the returned rows.
 * An empty ancestor requests one ordered page across all libraries in the signed-in account. */
internal suspend fun loadAdditions(
    libraries: List<MediaLibrary>,
    read: suspend (String, Int) -> List<MediaItem>,
): List<MediaItem>? = coroutineScope {
    val ids = libraries.map { it.guid }.filter { it.isNotBlank() }.distinct()
    if (ids.isEmpty()) return@coroutineScope emptyList()

    suspend fun page(id: String): List<MediaItem>? = try {
        // Extra candidates fill gaps left by items in the playback carousel.
        withTimeoutOrNull(10_000) { read(id, HOME_ADDITIONS + 12) }
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        null
    }

    if (ids.size == 1) return@coroutineScope page(ids.single())?.titles()
    val combined = page("")?.titles().orEmpty()
    if (combined.isNotEmpty()) return@coroutineScope combined

    // Older servers may only accept explicit library IDs. Keep all successful responses.
    val slots = Semaphore(3)
    val pages = ids.map { id -> async { slots.withPermit { page(id) } } }.awaitAll().filterNotNull()
    if (pages.isEmpty()) return@coroutineScope null
    // Preserve the rank within each library for ties and missing timestamps.
    val candidates = buildList {
        for (rank in 0 until pages.maxOf { it.size }) {
            for (page in pages) page.getOrNull(rank)?.let { add(it) }
        }
    }
    candidates.sortedByDescending { it.addedAtMillis }.titles()
}

private fun List<MediaItem>.titles(): List<MediaItem> =
    asSequence()
        .filter { it.guid.isNotBlank() && it.title.isNotBlank() }
        // The server groups episodes by TV show. Never fill the row with raw episodes or folders.
        .filter { it.type == MediaType.MOVIE || it.type == MediaType.TV || it.type == MediaType.VIDEO }
        .distinctBy { it.guid }
        .distinctBy { if (it.imdbId.startsWith("tt")) it.type.name + ":" + it.imdbId else it.guid }
        .toList()

internal fun List<MediaItem>.withoutPlayback(history: List<PlayListItem>): List<MediaItem> {
    val ids = history.flatMap { listOf(it.guid, it.parentGuid) }.filter { it.isNotBlank() }.toSet()
    // An episode's parent can be a season ID, not the ID of the show in /item/list.
    val shows = history.mapNotNull { it.tvTitle.trim().takeIf(String::isNotEmpty) }.toSet()
    return asSequence().filterNot { item ->
        item.guid in ids || (item.type == MediaType.TV && item.title.trim() in shows)
    }.take(HOME_ADDITIONS).toList()
}
