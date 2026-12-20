package com.yingqiao.bridge

import com.yingqiao.bridge.data.repository.PosterRequest
import com.yingqiao.bridge.domain.model.MediaLibrary
import com.yingqiao.bridge.domain.model.PlayListItem
import com.yingqiao.bridge.ui.common.BACKDROP_WIDTH
import com.yingqiao.bridge.ui.home.HomeUiState
import com.yingqiao.bridge.ui.home.hasResumePosition
import com.yingqiao.bridge.ui.home.firstImages
import com.yingqiao.bridge.ui.home.pageDots
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeHistoryTest {
    @Test fun libraryCoversDoNotFillAnEmptyHome() {
        val libraries = listOf(
            MediaLibrary("movie", "电影", poster = "/movie"),
            MediaLibrary("series", "电视剧", poster = "/series"),
        )
        val state = HomeUiState(libraries = libraries).withLocalHistory(emptyList())
        assertTrue(state.continueWatching.isEmpty())
        assertTrue(state.continueWatching.firstImages().isEmpty())
        assertEquals(libraries, state.libraries)
    }

    @Test fun singleRecordUsesOnlyItsFullSizeStill() {
        val item = PlayListItem("a", "A", poster = "/poster", stillPath = "/scene")
        val history = HomeUiState(continueWatching = listOf(item)).withLocalHistory(listOf(item)).continueWatching
        assertEquals(listOf(item), history)
        assertEquals(listOf(PosterRequest("/scene", BACKDROP_WIDTH)), history.firstImages())
    }

    @Test fun localCopyKeepsItsPositionAndOtherEpisodesRemainAvailable() {
        val remote = PlayListItem("a", "A", parentGuid = "show", tsSec = 20)
        val other = PlayListItem("b", "B", parentGuid = "show", tsSec = 30)
        val local = remote.copy(tsSec = 85)
        val state = HomeUiState(continueWatching = listOf(other, remote, other))
        assertEquals(listOf(local, other), state.withLocalHistory(listOf(local)).continueWatching)
    }

    @Test fun doNotOfferAnotherCutOrACompletedLocalCopy() {
        val remote = PlayListItem("movie", "Film", fileGuid = "a", tsSec = 3600, durationSec = 7200)
        val state = HomeUiState(continueWatching = listOf(remote))
        val other = remote.copy(fileGuid = "b", tsSec = 1200)
        assertEquals(listOf(remote), state.withLocalHistory(listOf(other)).continueWatching)
        assertTrue(state.withLocalHistory(emptyList(), setOf("movie")).continueWatching.isEmpty())
        assertTrue(remote.copy(tsSec = 7199).hasResumePosition())
        assertTrue(!remote.copy(tsSec = 7200).hasResumePosition())
    }

    @Test fun carouselWarmsOnlyFirstTwoFullSizeImages() {
        val history = (0..9).map { PlayListItem("$it", "Title $it", poster = "/$it") }
        val expected = listOf(PosterRequest("/0", BACKDROP_WIDTH), PosterRequest("/1", BACKDROP_WIDTH))
        assertEquals(expected, history.firstImages())
    }

    @Test fun emptyOrRepeatedArtDoesNotProduceExtraRequests() {
        val a = PlayListItem("1", "A", poster = "/x")
        val b = PlayListItem("2", "B", stillPath = "/x")
        assertEquals(listOf(PosterRequest("/x", BACKDROP_WIDTH)), listOf(a, b).firstImages())
        assertTrue(listOf(PlayListItem("3", "C")).firstImages().isEmpty())
    }

    @Test fun indicatorFollowsTheSelectedPageWithoutOverflow() {
        assertTrue(pageDots(0, 0).isEmpty())
        for (size in 1..40) for (index in 0 until size) {
            val dots = pageDots(index, size)
            assertTrue(index in dots && dots.first >= 0 && dots.last < size)
            assertEquals(minOf(7, size), dots.count())
        }
    }
}
