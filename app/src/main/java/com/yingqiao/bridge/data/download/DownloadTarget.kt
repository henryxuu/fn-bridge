package com.yingqiao.bridge.data.download

/**
 * Everything the downloader needs to fetch one source version of a title.
 *
 * [url] points at the NAS range endpoint (`/v/api/v1/media/range/{mediaGuid}`) which was
 * verified on a real device to answer `206 Partial Content` with `Accept-Ranges: bytes`,
 * so resume works at the protocol level.
 */
data class DownloadTarget(
    val url: String,
    val headers: Map<String, String>,
    val fileName: String,
    val bytesTotal: Long,
    /** Which source version this target belongs to (after "smallest" resolution). */
    val sourceIndex: Int = 0,
)
