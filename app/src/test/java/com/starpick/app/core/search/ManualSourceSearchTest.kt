package com.starpick.app.core.search

import com.starpick.app.core.model.DoubanSubject
import com.starpick.app.core.model.SourceSite
import com.starpick.app.core.model.VodItem
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualSourceSearchTest {
    private fun site(id: String, enabled: Boolean = true) =
        SourceSite(id, id, "https://example.com/$id", enabled)

    private fun item(source: String, id: String, title: String, year: String = "", category: String = "") =
        VodItem(source, source, id, title, year = year, category = category)

    @Test fun weakNonEmptyOriginalShowsBeforeBoundedRetryAndKeepsBothFilms() = runBlocking {
        val query = "魔法少年"
        val sequel = item("a", "2", "魔法少年2密林")
        val film = item("b", "1", "魔法·少年与星石")
        val events = mutableListOf<String>()
        val updates = mutableListOf<ManualSearchUpdate>()
        manualSourceSearch(listOf(site("a"), site("b"), site("off", false)), query, { emptyList() }) { sources, word ->
            assertFalse(sources.any { it.id == "off" })
            synchronized(events) { events += word }
            when (word) {
                query -> SearchOutcome(listOf(sequel), pageCount = 3, total = 50)
                "魔法·少年" -> SearchOutcome(listOf(film, film), pageCount = 20, total = 900)
                else -> SearchOutcome()
            }
        }.collect {
            events += "display"
            updates += it
        }
        assertEquals(listOf(query, "display"), events.take(2))
        assertEquals(2, updates.size)
        assertEquals(listOf(sequel), updates[0].outcome.items)
        assertEquals(listOf(sequel, film), updates[1].outcome.items)
        assertEquals(3, updates.last().outcome.pageCount)
        assertEquals(50, updates.last().outcome.total)
        assertTrue(updates.last().canPageOriginal)
    }

    @Test fun exactTitleNormalizesSeparatorWithoutRetry() = runBlocking {
        var requests = 0
        val results = manualSourceSearch(listOf(site("a")), "魔法少年", { error("metadata not needed") }) { _, _ ->
            requests++
            SearchOutcome(listOf(item("a", "1", "魔法•少年")))
        }.toList()
        assertEquals(1, requests)
        assertEquals(1, results.size)
    }

    @Test fun knownOriginalTitleAddsARealAlternateSpellingWithoutRepeatingStrongSources() = runBlocking {
        val dub = item("b", "1", "El viaje", "2019")
        val preview = item("a", "2", "远山之旅", "2019", "电影解说")
        val canonical = item("c", "3", "远山之旅", "2019")
        val hint = DoubanSubject("mapped", "远山之旅", year = "2019", originalTitle = "El viaje")
        val updates = manualSourceSearch(listOf(site("a"), site("b"), site("c")), "远山之旅", { listOf(hint) }) { sources, word ->
            when (word) {
                "远山之旅" -> SearchOutcome(listOf(preview, dub))
                "El viaje" -> {
                    assertEquals(listOf("a", "c"), sources.map(SourceSite::id))
                    SearchOutcome(listOf(canonical))
                }
                else -> SearchOutcome()
            }
        }.toList()
        assertEquals(canonical, updates.last().outcome.groups.first().items.first())
        assertEquals(preview, updates.last().outcome.groups.last().items.first())
    }

    @Test fun sameNameDifferentYearSeasonAndExtrasStaySeparateAndExactYearRanksFirst() {
        val entries = listOf(
            item("a", "1", "山海之旅", "2001"),
            item("b", "2", "山海·之旅", "2025"),
            item("a", "3", "山海之旅", "2025", "电影解说"),
            item("b", "4", "山海之旅 第1季", "2025"),
            item("c", "5", "山海之旅 第2季", "2025"),
            item("d", "6", "山海之旅[国语]", "2025"),
        )
        val result = rankManualSearch(SearchOutcome(entries), "山海之旅（2025）")
        assertEquals(5, result.groups.size)
        assertEquals(listOf(entries[1], entries[5]), result.groups.first().items)
        assertEquals(entries[2], result.groups.last().items.single())
    }

    @Test fun ambiguousMetadataDoesNotGuessARemakeAndRetryBudgetIsGlobal() = runBlocking {
        val sources = (1..12).map { site(it.toString()) }
        var extraRequests = 0
        val result = manualSourceSearch(
            sources, "远山之旅",
            { listOf(DoubanSubject("1", "远山之旅", originalTitle = "A"), DoubanSubject("2", "远山之旅", originalTitle = "B")) },
        ) { targets, word ->
            if (word != "远山之旅") {
                assertTrue(word.contains('·'))
                synchronized(sources) { extraRequests += targets.size }
            }
            SearchOutcome()
        }.toList()
        assertEquals(8, extraRequests)
        assertEquals(1, result.size)
        assertFalse(result.single().canPageOriginal)
    }

    @Test fun seriesPreviewPrefersOriginalReleaseOrderOverMirrorCount() {
        val films = (1..8).map { n ->
            val title = "银河旅人第${n}部"
            val year = "${2000 + n}"
            (1..n).map { mirror -> item("source-$mirror", "movie-$n", title, year, "冒险") }
        }
        val reunion = (1..10).map { mirror ->
            item("source-$mirror", "special", "银河旅人重聚", "1999", "纪录片,真人秀")
        }
        val chapterWithoutYear = item("a", "unknown", "银河旅人番外篇")
        val result = rankManualSearch(
            SearchOutcome(reunion + films.reversed().flatten() + chapterWithoutYear),
            "银河旅人",
        )
        assertEquals(films.take(5).map { it.first().title }, result.groups.take(5).map { it.title })
        assertEquals(reunion.first().title, result.groups.last().title)
        // An explicit documentary query must not demote its exact title.
        assertEquals(
            reunion.first().title,
            rankManualSearch(SearchOutcome(films.flatten() + reunion), "银河旅人重聚").groups.first().title,
        )
    }

    @Test fun unbracketedNumberInFilmTitleIsNotTreatedAsReleaseYear() {
        val film = item("a", "1", "银翼杀手 2049", "2017")
        val original = item("b", "2", "银翼杀手", "1982")
        val outcome = rankManualSearch(SearchOutcome(listOf(original, film)), "银翼杀手 2049")
        assertEquals(film, outcome.groups.first().items.single())
        assertEquals(2, outcome.groups.size)
    }
}
