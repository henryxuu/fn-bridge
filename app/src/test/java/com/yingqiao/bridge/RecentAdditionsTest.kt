package com.yingqiao.bridge

import com.yingqiao.bridge.data.remote.parseMediaItem
import com.yingqiao.bridge.data.repository.BackdropResolver
import com.yingqiao.bridge.domain.model.MediaItem
import com.yingqiao.bridge.domain.model.MediaLibrary
import com.yingqiao.bridge.domain.model.MediaType
import com.yingqiao.bridge.domain.model.PlayListItem
import com.yingqiao.bridge.domain.usecase.loadAdditions
import com.yingqiao.bridge.ui.home.HomeUiState
import com.yingqiao.bridge.ui.home.landscape
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RecentAdditionsTest {
    private val libraries = listOf(MediaLibrary("m", "电影"), MediaLibrary("s", "电视"))
    private fun film(id: String, time: Long = 0) = MediaItem(id, "影片$id", type = MediaType.MOVIE, addedAtMillis = time)
    private val series = MediaItem("tv", "系列", type = MediaType.TV, addedAtMillis = 20)

    @Test fun readsServerTimeAndPrefersLandscapeOverPortrait() {
        for (stamp in listOf(1761000000L, "1761000000000")) {
            val item = parseMediaItem(JSONObject().put("create_time", stamp).put("poster", "/poster")
                .put("backdrops", JSONArray().put("/scene")))
            assertEquals(1761000000000L, item.addedAtMillis)
            assertEquals("/scene", item.landscape)
            assertEquals("/poster", item.copy(stillPath = "").landscape)
        }
        assertEquals(0L, parseMediaItem(JSONObject().put("create_time", -1)).addedAtMillis)
    }

    @Test fun requestsOneServerSortedPageAndPreservesItsUndatedOrder() = runBlocking {
        val expected = listOf(series, film("a"), film("b"))
        val calls = mutableListOf<String>()
        val rows = loadAdditions(libraries) { id, count ->
            assertTrue(count >= 16)
            calls.add(id)
            expected + series
        }
        assertEquals(listOf(""), calls)
        assertEquals(expected, rows)
    }

    @Test fun singleCollectionNeverReadsOutsideItsScope() = runBlocking {
        val seen = mutableListOf<String>()
        val items = loadAdditions(libraries.take(1)) { id, _ ->
            seen.add(id)
            listOf(film("a"))
        }
        assertEquals(listOf("m"), seen)
        assertEquals(listOf(film("a")), items)
    }

    @Test fun mergesByDateRatherThanResponseOrderAndUsesOneCardPerShow() = runBlocking {
        val rows = loadAdditions(libraries) { id, _ ->
            if (id.isBlank()) error("missing library")
            if (id == "m") {
                delay(10)
                listOf(film("new", 30), film("old", 10), film("folder").copy(type = MediaType.DIRECTORY))
            } else listOf(series, series.copy(addedAtMillis = 15),
                film("ep").copy(type = MediaType.EPISODE, parentGuid = "tv"),
                film("season").copy(type = MediaType.SEASON, parentGuid = "tv"))
        }
        assertEquals(listOf(film("new", 30), series, film("old", 10)), rows)
    }

    @Test fun missingTimesInterleaveServerRanksAndDuplicateLibrariesReadOnce() = runBlocking {
        val seen = mutableListOf<String>()
        val rows = loadAdditions(libraries + libraries) { id, _ ->
            if (id.isBlank()) return@loadAdditions emptyList()
            seen.add(id)
            listOf(film(id + 1), film(id + 2))
        }
        assertEquals(2, seen.size)
        assertEquals(listOf("m1", "s1", "m2", "s2"), rows?.map { it.guid })
    }

    @Test fun noHistoryStillShowsNewTitlesAndDeduplicationPrecedesTheLimit() {
        val films = (0..19).map { film("$it") }
        val state = HomeUiState(additions = listOf(series) + films)
        assertEquals(series, state.withLocalHistory(emptyList()).additions.first())
        val local = PlayListItem("0", "本机")
        val episode = PlayListItem("ep", "剧集", parentGuid = "season", tvTitle = series.title)
        val home = state.copy(continueWatching = listOf(episode)).withLocalHistory(listOf(local))
        assertEquals(listOf(local, episode), home.continueWatching)
        assertEquals(films.drop(1).take(16), home.additions)
    }

    @Test fun emptyLibraryIsDistinctFromUnavailableLibrary() = runBlocking {
        assertEquals(emptyList<MediaItem>(), loadAdditions(libraries) { _, _ -> emptyList() })
        assertNull(loadAdditions(libraries) { _, _ -> error("offline") })
        assertEquals(listOf(series), loadAdditions(libraries) { id, _ ->
            if (id != "s") error("timeout")
            listOf(series)
        })
    }

    @Test(expected = CancellationException::class)
    fun cancelledRequestsAreNeverTreatedAsEmptyResults() {
        runBlocking { loadAdditions(libraries) { _, _ -> throw CancellationException() } }
    }

    @Test fun visibleAndPrefetchedImagesShareOneLookupAndPreferExistingArt() = runBlocking {
        var calls = 0
        val lookup = BackdropResolver { calls++; delay(10); "/still" }
        assertEquals("/scene", lookup.resolve(film("a").copy(stillPath = "/scene")))
        assertEquals(0, calls)
        val results = (1..3).map { async { lookup.resolve(film("a")) } }.awaitAll()
        assertEquals(listOf("/still", "/still", "/still"), results)
        assertEquals("/still", lookup.known(film("a")))
        assertEquals(1, calls)
    }

    @Test fun failedArtworkLookupsUseThePosterAndRecoverOnNextVisit() = runBlocking {
        val item = film("a").copy(poster = "/poster")
        var calls = 0
        val lookup = BackdropResolver { if (calls++ == 0) error("offline") else "/wide" }
        assertEquals("/poster", lookup.resolve(item))
        assertNull(lookup.known(item))
        assertEquals("/wide", lookup.resolve(item))
        assertNull(BackdropResolver { null }.known(item))
    }
}
