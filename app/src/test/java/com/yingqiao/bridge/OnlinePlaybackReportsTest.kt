package com.yingqiao.bridge

import com.yingqiao.bridge.domain.model.MediaItem
import com.yingqiao.bridge.ui.detail.DetailUiState
import com.yingqiao.bridge.ui.player.OnlinePlaybackReports
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class OnlinePlaybackReportsTest {
    @Test fun lastSeekWinsEvenIfAnOlderReportIsSlow() = runBlocking {
        var now = 0L
        val reports = OnlinePlaybackReports(this, { now }) { "A" }
        val first = CompletableDeferred<Unit>()
        val sent = mutableListOf<Int>()
        reports.submit("episode", 91) { first.await(); sent.add(91) }
        val rewind = reports.submit("episode", 12) { sent.add(12) }
        reports.submit("other", 42) { sent.add(42) }.join()
        assertEquals(listOf(42), sent)
        assertEquals(12, reports.recentPosition("episode"))
        now += 16_000
        assertNull(reports.recentPosition("other"))
        // Even after the grace period, a pending seek is more recent than the server.
        assertEquals(12, reports.recentPosition("episode"))
        first.complete(Unit)
        rewind.join()
        assertEquals(listOf(42, 91, 12), sent)
        assertNull(reports.recentPosition("episode"))
    }

    @Test fun accountChangeDoesNotReplayQueuedPositionsOnTheNextAccount() = runBlocking {
        var session = "A"
        val reports = OnlinePlaybackReports(this, { 0L }) { session }
        val first = CompletableDeferred<Unit>()
        reports.submit("same-id", 1) { first.await() }
        yield()
        val queued = reports.submit("same-id", 42) { fail("Report crossed accounts") }
        session = "B"
        assertNull(reports.recentPosition("same-id"))
        reports.submit("same-id", 77) {}.join()
        first.complete(Unit)
        queued.join()
        assertEquals(77, reports.recentPosition("same-id"))
    }

    @Test fun quickReturnDoesNotApplyThePreviousCutsSeek() = runBlocking {
        val reports = OnlinePlaybackReports(this, { 0L }) { "session" }
        reports.submit("film", 6960, "director") {}.join()
        assertEquals(6960, reports.recentPosition("film", "director"))
        assertNull(reports.recentPosition("film", "theatrical"))
    }

    @Test fun cachedDetailDoesNotOverrideFreshPlayInfo() {
        val page = DetailUiState(item = MediaItem("id", "movie", watchedTs = 12))
        assertNull(page.onlineStartSeconds("id"))
        val recent = page.withResumePosition(91)
        assertEquals(91, recent.item?.watchedTs)
        assertNull(recent.onlineStartSeconds("id"))
        val watched = page.copy(isWatched = true)
        assertEquals(0, watched.onlineStartSeconds("id"))
        assertNull(watched.onlineStartSeconds("other"))
    }
}
