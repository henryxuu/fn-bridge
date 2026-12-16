package com.yingqiao.bridge

import com.yingqiao.bridge.data.local.OfflineCatalog
import com.yingqiao.bridge.data.remote.parseCredits
import com.yingqiao.bridge.data.remote.parseMediaItem
import com.yingqiao.bridge.data.remote.resolveCredits
import com.yingqiao.bridge.domain.model.Credit
import com.yingqiao.bridge.domain.model.MediaItem
import com.yingqiao.bridge.domain.model.MediaType
import com.yingqiao.bridge.domain.model.Season
import com.yingqiao.bridge.ui.common.formatRating
import com.yingqiao.bridge.ui.detail.DetailUiState
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PosterAndCastTest {
    @get:Rule val tmp = TemporaryFolder()
    private val episode = MediaItem("episode", "序章", parentGuid = "season_1", type = MediaType.EPISODE)
    private val actor = Credit("演员甲", "饰 角色甲", "")
    private val director = Credit("导演乙", "导演", "")
    private val seasons = listOf(Season("season_1", "第一季"), Season("season_2", "第二季"))

    @Test fun ratingsAreConsistentAndRejectPlaceholders() {
        for (score in listOf("8.34", 8.34)) {
            val film = parseMediaItem(JSONObject().put("vote_average", score))
            assertEquals("8.3", formatRating(film.voteAverage))
        }
        assertEquals("8.9", formatRating(" 8.85 "))
        assertEquals("10.0", formatRating("10"))
        for (score in listOf("", "0", "0.01", "NaN", "-2", "Infinity", "89", "N/A", "null")) {
            assertEquals("", formatRating(score))
        }
    }

    @Test fun seasonSwitchRejectsLateCreditsAndPreservesEpisodeList() {
        val start = DetailUiState(item = MediaItem("series", "剧名", type = MediaType.TV), seasons = seasons)
        val selected = start.withSeasonCredits("season_1", listOf(actor))
        assertEquals(listOf(actor), selected.visibleCredits)
        val next = selected.selectingSeason(1)
        assertTrue(next.visibleCredits.isEmpty())
        assertSame(next, next.withSeasonCredits("season_1", listOf(actor)))
        val finished = next.withSeasonCredits("season_2", listOf(director))
        assertEquals(listOf(director), finished.visibleCredits)
        assertEquals(next.episodes, finished.episodes)
    }

    @Test fun seasonTakesPrecedenceOverSeriesAndEmptyResultsStayEmpty() {
        val series = MediaItem("series", "剧名", type = MediaType.TV, credits = listOf(actor))
        val state = DetailUiState(item = series, seasons = seasons)
        assertEquals(listOf(actor), state.withSeasonCredits("season_1", emptyList()).visibleCredits)
        assertEquals(listOf(director), state.withSeasonCredits("season_1", listOf(director)).visibleCredits)
        assertTrue(DetailUiState(item = episode).visibleCredits.isEmpty())
    }

    @Test fun episodeUsesOwnCastFirstAndOnlyFallsBackToTheDeclaredParent() = runBlocking {
        val ids = mutableListOf<String>()
        val own = episode.resolveCredits { ids += it; listOf(actor) }
        assertEquals(listOf("episode"), ids)
        assertFalse(own.creditsFromParent)
        assertEquals(listOf(actor), own.credits)
        ids.clear()
        val fallback = episode.resolveCredits { id ->
            ids += id
            if (id == "season_1") listOf(director) else emptyList()
        }
        assertEquals(listOf("episode", "season_1"), ids)
        assertTrue(fallback.creditsFromParent)
        assertEquals(listOf(director), fallback.credits)
    }

    @Test fun invalidOrUnrelatedParentIsNeverQueried() = runBlocking {
        for (item in listOf(episode.copy(parentGuid = ""), episode.copy(parentGuid = "../season"),
            episode.copy(parentGuid = episode.guid), episode.copy(type = MediaType.MOVIE))) {
            val ids = mutableListOf<String>()
            val missing = item.resolveCredits { ids += it; emptyList() }
            assertTrue(missing.credits.isEmpty())
            assertFalse(missing.creditsFromParent)
            assertEquals(listOf("episode"), ids)
        }
    }

    @Test fun duplicateAndBlankNamesDoNotFillTheCastRow() {
        val data = JSONArray("""[{"name":" 演员甲 ","role":"角色甲"},{"name":"演员甲","role":"角色甲"},
            {"name":" "},{"original_name":"导演乙","job":"Director"}]""")
        assertEquals(listOf(director, actor), parseCredits(data))
    }

    @Test fun parentAttributionSurvivesOfflineReloadButNeverMovesToAnotherSeason() {
        val folder = tmp.newFolder()
        val catalog = OfflineCatalog(folder)
        val saved = episode.copy(voteAverage = "8.3", credits = listOf(actor), creditsFromParent = true)
        catalog.save(listOf(saved), true) { "" }
        assertEquals(saved, OfflineCatalog(folder).get(episode.guid))
        catalog.save(listOf(episode), true) { "" }
        assertTrue(catalog.get(episode.guid)!!.creditsFromParent)
        catalog.save(listOf(episode.copy(parentGuid = "season_2")), true) { "" }
        val replaced = catalog.get(episode.guid)!!
        assertTrue(replaced.credits.isEmpty())
        assertFalse(replaced.creditsFromParent)
    }
}
