package com.yingqiao.bridge

import com.yingqiao.bridge.data.repository.MediaSourceCatalog
import com.yingqiao.bridge.data.repository.forPlaybackFile
import com.yingqiao.bridge.data.repository.resumeSeconds
import com.yingqiao.bridge.domain.model.MediaItem
import com.yingqiao.bridge.domain.model.MediaSourceOption
import com.yingqiao.bridge.domain.model.PlayInfo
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
        assertNull(reports.recentPosition("film"))

        val files = listOf(
            MediaSourceOption(0, "director", label = "导演版", fileSize = 2_000_000_000L),
            MediaSourceOption(1, "theatrical", label = "院线版", fileSize = 5_000_000_000L),
        )
        val choice = MediaSourceCatalog.playbackSource(files, -1, "", false, "director")
        assertEquals("theatrical", choice.mediaGuid)
        val history = PlayInfo("film", mediaGuid = "director", tsSec = 19)
        val snapshot = reports.recentPositions("film")
        assertEquals(0, history.forPlaybackFile(choice.mediaGuid).resumeSeconds(snapshot))
        val director = history.forPlaybackFile("director", singleFile = true)
        assertEquals(6960, director.resumeSeconds(snapshot))
        assertEquals(19, director.tsSec)
    }

    @Test fun pendingSeeksAreIndependentButWritesStayOrderedAcrossCuts() = runBlocking {
        var now = 0L
        val reports = OnlinePlaybackReports(this, { now }) { "account" }
        val gate = CompletableDeferred<Unit>()
        val sent = mutableListOf<Int>()
        reports.submit("film", 5400, "director") { gate.await(); sent.add(5400) }
        val second = reports.submit("film", 120, "theatrical") { sent.add(120) }
        try {
            yield()
            now += 16_000
            assertTrue(sent.isEmpty())
            assertEquals(5400, reports.recentPosition("film", "director"))
            assertEquals(120, reports.recentPosition("film", "theatrical"))
            val snapshot = reports.recentPositions("film")
            val history = PlayInfo("film", mediaGuid = "director", tsSec = 9, audioGuid = "a")
            val other = history.forPlaybackFile("theatrical")
            assertEquals(120, other.resumeSeconds(snapshot))
            assertEquals(0, other.tsSec)
            assertEquals("", other.audioGuid)
            assertEquals(5400, history.forPlaybackFile("director").resumeSeconds(snapshot))
        } finally {
            gate.complete(Unit)
        }
        second.join()
        assertEquals(listOf(5400, 120), sent)
        assertTrue(reports.recentPositions("film").isEmpty())
    }

    @Test fun completedPlaybackOverridesStaleServerSeekOnlyForMatchingFileAndAccount() = runBlocking {
        var session = "a"
        val reports = OnlinePlaybackReports(this, { 0L }) { session }
        reports.submit("film", 0, "cut") {}.join()
        val history = PlayInfo("film", mediaGuid = "cut", tsSec = 4600)
        fun resume() = history.forPlaybackFile("cut").resumeSeconds(reports.recentPositions("film"))
        assertEquals(0, resume())
        session = "b"
        assertEquals(4600, resume())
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
