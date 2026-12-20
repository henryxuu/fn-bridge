package com.yingqiao.bridge.data.repository

import com.yingqiao.bridge.domain.model.ItemListPage
import com.yingqiao.bridge.domain.model.MediaItem
import com.yingqiao.bridge.domain.model.MediaType
import com.yingqiao.bridge.domain.model.PlayInfo
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal const val VIDEO_DIRECTORY_PAGE_SIZE = 500

/**
 * Keep the existing picker for a single page. For a larger directory, retain only
 * the current video and its neighbours. Never infer identity from title or index.
 */
internal suspend fun videoPlaybackItems(
    info: PlayInfo,
    load: suspend (page: Int) -> ItemListPage,
): List<MediaItem> {
    if (info.guid.isBlank() || info.parentGuid.isBlank()) return emptyList()
    val seen = HashSet<String>()
    var previous: ItemListPage? = null
    var beforeSingleton: MediaItem? = null
    var page = 1
    while (true) {
        currentCoroutineContext().ensureActive()
        val batch = load(page)
        val items = batch.list
        val prior = previous
        // Reject changing totals, overlapping/replayed pages and mixed directories.
        if (prior != null && batch.total != prior.total) return emptyList()
        if (items.any {
                it.type != MediaType.VIDEO || it.guid.isBlank() || !seen.add(it.guid) ||
                    (it.parentGuid.isNotBlank() && it.parentGuid != info.parentGuid)
            }) return emptyList()
        if (batch.total > 0 && seen.size > batch.total) return emptyList()

        val index = items.indexOfFirst { it.guid == info.guid }
        // A server may cap the requested page size and omit total. A short page
        // by itself does not prove the current video (or the next one) is absent.
        val last = if (batch.total > 0) seen.size == batch.total else items.isEmpty()
        if (prior == null && last) return if (index >= 0) items else emptyList()
        if (prior != null && (index == 0 || prior.list.last().guid == info.guid)) {
            // Two requests can straddle a directory edit even if the total didn't
            // change. Check the seam before joining results from different pages.
            val check = load(page - 1)
            if (check.total != prior.total || check.list.map { it.guid } != prior.list.map { it.guid }) {
                return emptyList()
            }
            if (prior.list.last().guid == info.guid) {
                return listOfNotNull(beforeSingleton) + prior.list.takeLast(2) + items.take(1)
            }
            if (items.size > 1 || last) return prior.list.takeLast(1) + items.take(2)
            // The current video occupies a page of its own. Keep the verified
            // predecessor while checking whether a following page exists.
            beforeSingleton = prior.list.last()
        }
        if (index >= 0 && (index < items.lastIndex || last)) {
            return items.subList((index - 1).coerceAtLeast(0), (index + 2).coerceAtMost(items.size)).toList()
        }
        if (items.isEmpty() || last) return emptyList()
        previous = batch
        page++
    }
}
