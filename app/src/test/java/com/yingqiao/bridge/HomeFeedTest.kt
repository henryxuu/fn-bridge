package com.yingqiao.bridge

import com.yingqiao.bridge.data.repository.PosterRequest
import com.yingqiao.bridge.domain.model.MediaItem
import com.yingqiao.bridge.domain.model.MediaLibrary
import com.yingqiao.bridge.domain.model.MediaType
import com.yingqiao.bridge.domain.model.PlayListItem
import com.yingqiao.bridge.domain.usecase.loadAdditions
import com.yingqiao.bridge.ui.common.BACKDROP_WIDTH
import com.yingqiao.bridge.ui.home.firstImages
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class HomeFeedTest {
    private val libraries = List(10) { MediaLibrary("$it", "Library $it") }

    @Test fun prefetchOnlyTwoCarouselCardsAtBackdropSize() {
        val hero = PlayListItem("a", "Hero", poster = "cover", stillPath = "backdrop")
        val history = listOf(hero) + List(15) { PlayListItem("$it", "Film", poster = "p$it") }
        assertEquals(listOf("backdrop","p0").map { PosterRequest(it, BACKDROP_WIDTH) }, history.firstImages())
        assertEquals(listOf(PosterRequest("cover", BACKDROP_WIDTH)), listOf(hero.copy(stillPath = "")).firstImages())
        assertEquals(listOf(PosterRequest("backdrop", BACKDROP_WIDTH)), listOf(hero, hero).firstImages())
    }

    @Test fun slowLibraryDoesNotBlockOtherRequestsOrReorderTies() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val last = CompletableDeferred<Unit>()
        val job = async {
            loadAdditions(libraries) { id, _ ->
                if (id.isEmpty()) return@loadAdditions emptyList()
                if (id == "1") release.await()
                if (id == "9") last.complete(Unit)
                listOf(MediaItem(id, "Film $id", type = MediaType.MOVIE))
            }
        }
        withTimeout(2000) { last.await() }
        release.complete(Unit)
        assertEquals(libraries.map { it.guid }, job.await()?.map { it.guid })
    }

    @Test fun refreshDistinguishesOutageFromEmptyCatalog() = runBlocking {
        assertNull(loadAdditions(libraries) { _, _ -> error("offline") })
        assertEquals(emptyList<MediaItem>(), loadAdditions(libraries) { _, _ -> emptyList() })
        val movie = MediaItem("only", "Film", type = MediaType.VIDEO)
        assertEquals(listOf(movie), loadAdditions(libraries) { id, _ ->
            if (id == "1") listOf(movie) else error("offline")
        })
    }
}
