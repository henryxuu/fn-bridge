package com.yingqiao.bridge

import com.yingqiao.bridge.data.download.DownloadEntry
import com.yingqiao.bridge.data.download.DownloadStatus
import com.yingqiao.bridge.data.download.OfflineMedia
import com.yingqiao.bridge.data.remote.FntvApi
import com.yingqiao.bridge.data.remote.StreamTarget
import com.yingqiao.bridge.domain.model.AccountConfig
import com.yingqiao.bridge.domain.model.MediaSourceOption
import com.yingqiao.bridge.domain.model.StreamFileInfo
import com.yingqiao.bridge.ui.player.onlineRetryFor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OnlineRetryTest {
    private val owner = AccountConfig("me", "nas", "session", serverGuid = "server", profileGuid = "profile")
    private val entry = DownloadEntry(
        DownloadEntry.idOf("nas", "me", "movie", "cut"), "movie", 0, "Film", "film.mkv",
        42, 42, DownloadStatus.DONE, 0, sourceId = "cut", positionSec = 60,
        metadata = """{"audio":[],"subs":[],"duration":7200}""",
    )
    private val key = OfflineMedia.PREFIX + entry.id
    private val cut = StreamFileInfo("cut", fileName = "film.mkv", size = 42)

    @Test fun noNetworkForManualOfflineDemoOtherAccountsOrUnknownOwnership() = runBlocking {
        var requests = 0
        suspend fun checkHidden(
            who: AccountConfig? = owner, copy: DownloadEntry = entry, active: Boolean = true, item: String = key,
        ) {
            assertNull(onlineRetryFor(item, copy, who, active, 80) {
                requests++
                FntvApi.StreamList(files = listOf(cut))
            })
        }
        checkHidden(active = false)
        checkHidden(item = "demo")
        checkHidden(who = null)
        checkHidden(who = owner.copy(profileGuid = ""))
        checkHidden(who = owner.copy(serverGuid = ""))
        checkHidden(who = owner.copy(cacheServer = "other"))
        checkHidden(who = owner.copy(cacheUser = "other"))
        checkHidden(copy = entry.copy(status = DownloadStatus.PAUSED))
        checkHidden(copy = entry.copy(storageVersion = 1))
        checkHidden(copy = entry.copy(mediaGuid = "next"))
        assertEquals(0, requests)
    }

    @Test fun unreachableDeletedDuplicateReplacedAndUnavailableFilesDoNotOfferRetry() = runBlocking {
        assertNull(onlineRetryFor(key, entry, owner, true, null) { throw java.io.IOException() })
        for (files in listOf(
            emptyList(), listOf(cut.copy(guid = "other")), listOf(cut, cut),
            listOf(cut.copy(size = 44)), listOf(cut.copy(canPlay = false)), listOf(cut.copy(playError = "denied")),
        )) {
            assertNull(onlineRetryFor(key, entry, owner, true, null) { FntvApi.StreamList(files = files) })
        }
    }

    @Test fun metadataOnlyBeforeChoiceKeepsExactFileAndLastValidPosition() = runBlocking {
        val files = listOf(cut.copy(guid = "other"), cut)
        val retry = checkNotNull(onlineRetryFor(key, entry, owner, true, 6_960) {
            assertEquals("movie", it)
            FntvApi.StreamList(files = files)
        })
        assertEquals("cut", retry.fileGuid)
        assertEquals(6_960, retry.positionSec)
        assertEquals(60, onlineRetryFor(key, entry, owner, true, null) { FntvApi.StreamList(files = files) }?.positionSec)
        assertEquals(0, onlineRetryFor(key, entry, owner, true, 0) { FntvApi.StreamList(files = files) }?.positionSec)

        val local = OfflineMedia.localPlan(entry, "file:///offline", null, null, false)
        assertFalse(retry.matches(local))
        val track = local.videoTracks.single()
        val online = local.copy(
            itemGuid = "movie", target = StreamTarget("https://example.invalid/stream", emptyMap(), false, 0, "film.mkv"),
            sourceOptions = files.mapIndexed { i, file -> MediaSourceOption(i, file.guid, label = "", fileSize = file.size) },
            videoTracks = listOf(track.copy(mediaGuid = "other"), track), sourceIndex = 1,
        )
        assertTrue(retry.matches(online))
        assertTrue(retry.matches(online.copy(isTranscoding = true)))
        assertFalse(retry.matches(online.copy(target = local.target)))
        assertFalse(retry.matches(online.copy(itemGuid = "other")))
        assertFalse(retry.matches(online.copy(sourceIndex = 0)))
        assertFalse(retry.matches(online.copy(playInfo = online.playInfo.copy(mediaGuid = "other"))))
        assertFalse(retry.matches(online.copy(sourceOptions = online.sourceOptions.map { it.copy(fileSize = 43) })))
    }
}
