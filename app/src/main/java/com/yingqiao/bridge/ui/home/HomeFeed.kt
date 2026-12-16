package com.yingqiao.bridge.ui.home

import com.yingqiao.bridge.data.repository.PosterRequest
import com.yingqiao.bridge.domain.model.MediaItem
import com.yingqiao.bridge.domain.model.PlayListItem
import com.yingqiao.bridge.ui.common.BACKDROP_WIDTH

internal val PlayListItem.thumbnail get() = stillPath.ifBlank { poster }

internal val MediaItem.landscape get() = stillPath.ifBlank { poster }

// The carousel paints at full width. Do not decode the other pages as small shelf images.
internal fun List<PlayListItem>.firstImages(): List<PosterRequest> =
    take(2).map { PosterRequest(it.thumbnail, BACKDROP_WIDTH) }.filter { it.path.isNotBlank() }.distinct()

/** Keep the active dot in view without letting a long history span the whole banner. */
internal fun pageDots(page: Int, count: Int): IntRange {
    val width = minOf(7, count)
    val first = (page - width / 2).coerceIn(0, count - width)
    return first until first + width
}
